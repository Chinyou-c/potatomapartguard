package world.potato.mapartguard.map;

import static org.junit.jupiter.api.Assertions.*;

import java.io.InputStreamReader;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.NamespacedKey;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.inventory.meta.MapMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.junit.jupiter.api.Test;
import world.potato.mapartguard.Settings;
import world.potato.mapartguard.db.Database;
import world.potato.mapartguard.region.Application;
import world.potato.mapartguard.region.Bounds;
import world.potato.mapartguard.region.Preview;

class MapItemsTest {
    private static final class Metadata {
        private final HashMap<String, Object> pdc = new HashMap<>();
        private List<Component> lore = List.of(Component.text("手绘的土豆"));
        private final PersistentDataContainer container = (PersistentDataContainer) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[]{PersistentDataContainer.class}, (proxy, method, args) -> {
                    return switch (method.getName()) {
                        case "set" -> { pdc.put(args[0].toString(), args[2]); yield null; }
                        case "get" -> pdc.get(args[0].toString());
                        default -> throw new UnsupportedOperationException(method.getName());
                    };
                });
        private final MapMeta meta = (MapMeta) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{MapMeta.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getMapId" -> 27;
                    case "getPersistentDataContainer" -> container;
                    case "displayName" -> Component.text("土豆");
                    case "lore" -> {
                        if (args == null) yield lore;
                        lore = List.copyOf((List<Component>) args[0]);
                        yield null;
                    }
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }

    @Test
    void signaturePreservesDescriptionAndTagsOriginalForEveryCopyGuard() {
        UUID owner = UUID.randomUUID();
        var before = new Metadata();
        assertFalse(CartographyGuard.protectedMap(before.meta, id -> false));
        assertTrue(CartographyGuard.protectedMap(before.meta, id -> id == 27));
        var signed = new Metadata();
        new MapLore().stampOriginal(signed.meta, new Database.Original(27, owner, "Artist", 100L, "土豆"), settings());
        var lines = signed.lore.stream().map(PlainTextComponentSerializer.plainText()::serialize).toList();
        assertEquals(List.of("编号 #27", "手绘的土豆", "受版权保护 · 原版", "作者: Artist"), lines.subList(0, 4));
        assertEquals("original", signed.pdc.get("pmag:kind"));
        assertEquals(27, signed.pdc.get("pmag:map_id"));
        assertEquals(owner.toString(), signed.pdc.get("pmag:owner"));
        assertEquals("土豆", signed.pdc.get("pmag:display_name"));
        assertTrue(CartographyGuard.protectedMap(signed.meta, id -> false));
        signed.pdc.put(new NamespacedKey("pmag", "kind").toString(), "copy");
        assertTrue(CartographyGuard.protectedMap(signed.meta, id -> false));
    }

    @Test
    void plansEmptyMapDebitAndCapacityWithoutChangingOriginalInventory() {
        assertEquals(64, MapItems.parseCount("64", 64));
        assertEquals(0, MapItems.parseCount("65", 64));
        assertEquals(0, MapItems.parseCount("0", 64));
        assertEquals(0, MapItems.parseCount("很多", 64));
        int[] contents = {-1, 3, 0};
        var copies = CopyInventory.layout(contents, 2, true, 64);
        assertArrayEquals(new int[]{0, 2, 0}, copies.debit());
        assertArrayEquals(new int[]{0, 0, 2}, copies.delivery());
        assertArrayEquals(new int[]{-1, 3, 0}, contents);
        assertEquals(CopyInventory.Failure.INSUFFICIENT_MAPS, CopyInventory.layout(contents, 4, true, 64).failure());
        assertEquals("您准备的空地图不足！请准备足量的空地图！", settings().message("copy-no-maps"));
        assertEquals(CopyInventory.Failure.NO_SPACE, CopyInventory.layout(new int[]{-1, 3}, 2, true, 64).failure());
        assertArrayEquals(new int[]{0, 3}, CopyInventory.layout(new int[]{-1, 3}, 3, true, 64).delivery());
    }

    @Test
    void checksRealMapGridAndStatusPriorityAcrossTheWholeTile() {
        var tile = MapWritePolicy.coverage(-65, 64);
        assertEquals(new Bounds(-192, 64, -65, 191), tile);
        var approved = application(1, tile, "approved");
        var pending = application(2, Bounds.aligned(-192, 64, -177, 79), "pending");
        var rejected = application(3, pending.bounds(), "rejected");
        assertEquals(MapWritePolicy.Result.UNSUBMITTED, MapWritePolicy.decide(tile, List.of(), app -> true, id -> false));
        assertEquals(MapWritePolicy.Result.PENDING, MapWritePolicy.decide(tile, List.of(pending), app -> true, id -> false));
        assertEquals(MapWritePolicy.Result.REJECTED, MapWritePolicy.decide(tile, List.of(pending, rejected), app -> true, id -> false));
        assertEquals(MapWritePolicy.Result.UNAUTHORIZED, MapWritePolicy.decide(tile, List.of(approved), app -> false, id -> false));
        assertEquals(MapWritePolicy.Result.ALLOW, MapWritePolicy.decide(tile, List.of(approved), app -> true, id -> false));
        assertEquals(MapWritePolicy.Result.REJECTED, MapWritePolicy.decide(tile, List.of(approved), app -> true, id -> id == 1));
    }

    private Application application(long id, Bounds bounds, String state) {
        return new Application(id, UUID.randomUUID(), "Artist", "art", bounds, bounds.minX(), 64, bounds.minZ(), state,
                1L, Preview.queued(), null, null, null, null);
    }

    private Settings settings() {
        return Settings.read(YamlConfiguration.loadConfiguration(new InputStreamReader(
                getClass().getResourceAsStream("/config.yml"), StandardCharsets.UTF_8)));
    }
}
