package world.potato.mapartguard;

import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.World;

public record ArtWorld(String storageName, NamespacedKey key) {
    public static ArtWorld configured(String value) {
        String name = value.strip();
        if (!name.contains(":")) return new ArtWorld(name, null);
        var key = NamespacedKey.fromString(name);
        if (key == null) throw new IllegalArgumentException("Invalid map-art-world: " + value);
        // Keep persisted world names compatible with existing applications and archives.
        return new ArtWorld(key.getKey(), key);
    }

    public boolean contains(World world) {
        return key == null ? storageName.equals(world.getName()) : key.equals(world.getKey());
    }

    public String identify(World world) {
        if (contains(world)) return storageName;
        return storageName.equals(world.getName()) ? world.getKey().toString() : world.getName();
    }

    public World resolve(String name) {
        if (key != null && storageName.equals(name)) return Bukkit.getWorld(key);
        if (!name.contains(":")) return Bukkit.getWorld(name);
        var worldKey = NamespacedKey.fromString(name);
        return worldKey == null ? null : Bukkit.getWorld(worldKey);
    }
}
