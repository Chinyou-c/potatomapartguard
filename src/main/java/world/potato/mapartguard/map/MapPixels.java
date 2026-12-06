package world.potato.mapartguard.map;

import java.lang.reflect.Field;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.world.level.saveddata.maps.MapId;
import net.minecraft.world.level.saveddata.maps.MapIndex;
import net.minecraft.world.level.saveddata.maps.MapItemSavedData;
import org.bukkit.World;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.craftbukkit.map.CraftMapView;
import org.bukkit.map.MapView;
import world.potato.mapartguard.region.Bounds;

public final class MapPixels {
    public record Snapshot(int centerX, int centerZ, MapView.Scale scale, byte[] pixels) {
        public Bounds bounds() {
            int half = 64 << scale.ordinal();
            return new Bounds(centerX - half, centerZ - half, centerX + half - 1, centerZ + half - 1);
        }
    }

    private final Field worldMap;
    private final Field mapIndex;

    public MapPixels() throws ReflectiveOperationException {
        worldMap = CraftMapView.class.getDeclaredField("worldMap");
        worldMap.setAccessible(true);
        mapIndex = MapIndex.class.getDeclaredField("lastMapId");
        mapIndex.setAccessible(true);
    }

    public Snapshot read(MapView view) {
        var data = data(view);
        synchronized (data) {
            return new Snapshot(view.getCenterX(), view.getCenterZ(), view.getScale(), data.colors.clone());
        }
    }

    public void lock(MapView view) {
        var data = data(view);
        synchronized (data) {
            view.setLocked(true);
            data.setDirty();
        }
    }

    public void initializeCopy(MapView view, Snapshot source) {
        write(view, source, true);
    }

    public void write(MapView view, Snapshot source, boolean locked) {
        if (source.pixels().length != 16384) throw new IllegalArgumentException("Expected 128×128 map pixels");
        var data = data(view);
        synchronized (data) {
            view.setCenterX(source.centerX());
            view.setCenterZ(source.centerZ());
            view.setScale(source.scale());
            view.setLocked(locked);
            System.arraycopy(source.pixels(), 0, data.colors, 0, data.colors.length);
            data.setColorsDirty(0, 0, false);
            data.setColorsDirty(127, 127, false);
            data.setDirty();
        }
    }

    public MapView restore(World world, int id, Snapshot snapshot, boolean locked) {
        var level = ((CraftWorld) world).getHandle();
        var storage = level.getServer().getDataStorage();
        var index = storage.computeIfAbsent(MapIndex.TYPE);
        try {
            var lastId = (AtomicInteger) mapIndex.get(index);
            if (lastId.getAndAccumulate(id, Math::max) < id) index.setDirty();
        } catch (IllegalAccessException failure) {
            throw new IllegalStateException("Cannot reserve restored map ID", failure);
        }
        var mapId = new MapId(id);
        var data = level.getMapData(mapId);
        if (data == null) {
            data = MapItemSavedData.createFresh(snapshot.centerX(), snapshot.centerZ(), (byte) snapshot.scale().ordinal(),
                    !locked, false, level.dimension());
            level.setMapData(mapId, data);
        }
        if (!data.dimension.equals(level.dimension())) throw new IllegalStateException("Map ID belongs to a different world: " + id);
        write(data.mapView, snapshot, locked);
        return data.mapView;
    }

    public static boolean empty(byte[] colors) {
        for (byte color : colors) if (color != 0) return false;
        return true;
    }

    private MapItemSavedData data(MapView view) {
        try {
            return (MapItemSavedData) worldMap.get(view);
        } catch (IllegalAccessException failure) {
            throw new IllegalStateException("Cannot access map saved data", failure);
        }
    }
}
