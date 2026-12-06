package world.potato.mapartguard.db;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import world.potato.mapartguard.region.Bounds;

class ArchiveStoreTest {
    @TempDir Path temp;

    @Test
    void persistsArchiveQueueAndResumableDestructionWithLinkedMaps() throws Exception {
        Path path = temp.resolve("journal.db");
        UUID owner = UUID.randomUUID();
        Bounds bounds = new Bounds(-64, -64, 63, 63);
        long archiveId;
        long application;
        byte[] pixels = new byte[16384];
        pixels[19] = 27;
        var original = new Database.Original(30, owner, "Artist", 1L, null);
        var area = new ArchiveStore.Area("art", bounds, -64, 319);
        try (var db = new Database(path)) {
            var store = new ArchiveStore(db);
            var app = db.submit(new Database.Selection(owner, "Artist", "art", bounds, -1, 80, 0, 1L), 20).join().application();
            application = app.id();
            var written = new ArchiveStore.Written(30, "art", 0, 0, owner, app.id());
            db.registerOriginal(original, new Database.Archive(30, "art", bounds, pixels, "{}", "protect"), written).join();
            db.registerCopy(31, 30, null, 1L, written).join();
            assertEquals(List.of(30, 31), store.inArea(app).join());
            assertTrue(store.archiveJobs().join().stream().anyMatch(job -> job.source().equals("protect")));
            assertNull(store.reserveDestroy(app.id()).join().archiveId());
            assertThrows(java.util.concurrent.CompletionException.class, () -> db.registerCopy(32, 30, null, 1L, written).join());
            var first = new ArchiveStore.Image(new ArchiveStore.MapIdentity(written, 0, true, original, null), pixels);
            var copy = new ArchiveStore.Image(new ArchiveStore.MapIdentity(
                    new ArchiveStore.Written(31, "art", 0, 0, owner, app.id()), 0, true, null, 30), pixels);
            archiveId = store.saveBeforeDestroy(app, area, new byte[]{1, 2, 3}, List.of(first, copy)).join();
        }
        try (var db = new Database(path)) {
            var store = new ArchiveStore(db);
            assertTrue(db.destroying(application));
            assertEquals(archiveId, store.reserveDestroy(application).join().archiveId());
            assertNull(db.review(application, "unlocked", "OP", null, app -> null).join());
            var archived = store.snapshot(archiveId).join();
            store.finishDestroy(db.application(application), List.of(30, 31)).join();
            assertEquals("destroyed", db.application(application).status());
            assertTrue(db.blanked(30));
            assertFalse(db.protectedMap(31));
            assertArrayEquals(pixels, archived.images().getFirst().pixels());
            store.registerRestored(archived.images()).join();
            assertFalse(db.blanked(31));
            assertTrue(db.protectedMap(31));
            assertEquals(30, store.source(31).join());
            assertEquals(List.of(30, 31), store.activeMapIds().join());
        }
    }
}
