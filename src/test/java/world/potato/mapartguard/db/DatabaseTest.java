package world.potato.mapartguard.db;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import world.potato.mapartguard.region.Bounds;

class DatabaseTest {
    @TempDir Path directory;

    @Test
    void registersOriginalAndArchiveOnceAndPersistsCopyLink() throws Exception {
        Path file = directory.resolve("maps.db");
        UUID owner = UUID.randomUUID();
        var bounds = new Bounds(-128, 0, -1, 127);
        byte[] pixels = new byte[16384];
        pixels[7] = 14;
        try (var database = new Database(file)) {
            var original = new Database.Original(1, owner, "Artist", 100L, "作品");
            var first = database.registerOriginal(original, new Database.Archive(1, "art", bounds, pixels, "{}", "protect"));
            var second = database.registerOriginal(original, null);
            assertTrue(first.join());
            assertFalse(second.join());
            database.registerCopy(2, 1, null, 101L).join();
            assertTrue(database.protectedMap(2));
        }
        try (var restarted = new Database(file)) {
            assertEquals(owner, restarted.original(1).owner());
            assertTrue(restarted.protectedMap(2));
        }
        try (var connection = DriverManager.getConnection("jdbc:sqlite:" + file);
             var statement = connection.createStatement();
             var rows = statement.executeQuery("SELECT pixels, min_x, source FROM map_archive")) {
            assertTrue(rows.next());
            assertArrayEquals(pixels, rows.getBytes(1));
            assertEquals(-128, rows.getInt(2));
            assertEquals("protect", rows.getString(3));
            assertFalse(rows.next());
        }
    }

    @Test
    void fixesConcurrentOverlapAndDeliversOfflineReviewAfterRestart() throws Exception {
        Path file = directory.resolve("reviews.db");
        UUID owner = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        var bounds = Bounds.aligned(-1, -1, 16, 15);
        assertEquals(new Bounds(-16, -16, 31, 15), bounds);
        assertEquals(48, bounds.width());
        assertTrue(bounds.contains(-16, 15));
        assertFalse(bounds.contains(-17, 15));
        assertFalse(bounds.intersects(Bounds.aligned(32, 0, 47, 15)));
        long id;
        try (var database = new Database(file)) {
            var first = database.submit(new Database.Selection(owner, "Artist", "art", bounds, -1, 80, -1, 10), 1);
            var second = database.submit(new Database.Selection(other, "Guest", "art", bounds, 1, 80, 1, 11), 1);
            var app = first.join().application();
            id = app.id();
            assertTrue(app.protects());
            assertNull(second.join().application());
            assertNotNull(second.join().error());
            var disjoint = new Database.Selection(owner, "Artist", "art", Bounds.aligned(100, 100, 103, 103), 100, 80, 100, 12);
            assertNull(database.submit(disjoint, 1).join().application());
            assertFalse(database.authorized(owner, other));
            assertEquals("已添加信任。", database.changeTrust(owner, other, true, 1).join());
            assertTrue(database.authorized(owner, other));
            assertNull(database.review(id, "approved", "Web API", null, true, ignored -> "不应发送").join());
            var preview = new world.potato.mapartguard.region.Preview("ready", "1.png", "1.thumb.png", 48, 32, "live-chunks", 11L);
            database.updatePreview(id, preview).join();
            assertEquals("rejected", database.review(id, "rejected", "OP", "原因", ignored -> "拒绝").join().status());
            assertNotNull(database.review(id, "approved", "OP", null, true, ignored -> "通过").join());
            assertNull(database.review(id, "approved", "OP", null, ignored -> "重复").join());
        }
        try (var restarted = new Database(file)) {
            assertTrue(restarted.authorized(owner, other));
            var app = restarted.applications().getFirst();
            assertTrue(app.protects());
            assertEquals("approved", app.status());
            assertEquals(48, app.preview().width());
            assertEquals("OP", app.reviewer());
            var pending = restarted.notifications(owner).join();
            assertEquals(java.util.List.of("拒绝", "通过"), pending.stream().map(Database.Notification::message).toList());
            restarted.acknowledge(pending).join();
            assertTrue(restarted.notifications(owner).join().isEmpty());
            assertFalse(restarted.review(id, "unlocked", "OP", null, ignored -> null).join().protects());
            assertEquals("已取消信任。", restarted.changeTrust(owner, other, false, 1).join());
            assertFalse(restarted.authorized(owner, other));
        }
    }
}
