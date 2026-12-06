package world.potato.mapartguard.command;

import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.Particle;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import world.potato.mapartguard.PotatoMapArtGuard;
import world.potato.mapartguard.Settings;

public final class BorderService implements Listener, AutoCloseable {
    private static final int INTERVAL = 5;
    private static final int MAP_SIDE = 128;
    private static final int WALL_HEIGHT = 100;
    private static final int WALL_PARTICLES = 192;
    private static final int EDGE_PARTICLES = 32;
    private static final Particle.DustOptions NORTH_COLOR = new Particle.DustOptions(Color.fromRGB(0xccff33), 1.8f);
    private record Viewer(Player player, AtomicBoolean scheduled) {}

    private final PotatoMapArtGuard plugin;
    private final Map<UUID, Viewer> viewers = new ConcurrentHashMap<>();
    private final ScheduledTask refresh;

    public BorderService(PotatoMapArtGuard plugin) {
        this.plugin = plugin;
        this.refresh = Bukkit.getGlobalRegionScheduler().runAtFixedRate(plugin, task -> refresh(), 1, INTERVAL);
    }

    public void toggle(Player player) {
        if (!plugin.settings().artWorld().contains(player.getWorld())) {
            plugin.tell(player, "§c该功能只能在地图画世界使用。");
            return;
        }
        UUID id = player.getUniqueId();
        if (viewers.remove(id) != null) {
            plugin.tell(player, "§7地图边界已隐藏");
            return;
        }
        viewers.put(id, new Viewer(player, new AtomicBoolean()));
        plugin.tell(player, "§a地图边界已显示");
    }

    private void refresh() {
        viewers.forEach((id, viewer) -> {
            if (!viewer.scheduled().compareAndSet(false, true)) return;
            if (viewer.player().getScheduler().run(plugin, task -> {
                try {
                    if (viewers.get(id) != viewer) return;
                    var settings = plugin.settings();
                    var at = viewer.player().getLocation();
                    if (settings.artWorld().contains(at.getWorld())) {
                        draw(viewer.player(), at.getBlockX(), at.getBlockY(), at.getBlockZ(), settings.border());
                    } else {
                        viewers.remove(id, viewer);
                    }
                } finally {
                    viewer.scheduled().set(false);
                }
            }, () -> viewers.remove(id, viewer)) == null) viewers.remove(id, viewer);
        });
    }

    private void draw(Player player, int x, int y, int z, Settings.Border grid) {
        int minX = x - Math.floorMod((long) x - grid.originX(), MAP_SIDE);
        int minZ = z - Math.floorMod((long) z - grid.originZ(), MAP_SIDE);
        // Draw along block edges so adjacent 128-block tiles share the same line.
        int maxX = minX + MAP_SIDE;
        int maxZ = minZ + MAP_SIDE;
        wall(player, Particle.DUST, NORTH_COLOR, minX, y, minZ, MAP_SIDE, 0);
        wall(player, Particle.END_ROD, null, minX, y, maxZ, MAP_SIDE, 0);
        wall(player, Particle.END_ROD, null, minX, y, minZ, 0, MAP_SIDE);
        wall(player, Particle.END_ROD, null, maxX, y, minZ, 0, MAP_SIDE);
        spray(player, Particle.DUST, NORTH_COLOR, minX, y, minZ, EDGE_PARTICLES, 0, WALL_HEIGHT, 0);
        spray(player, Particle.DUST, NORTH_COLOR, maxX, y, minZ, EDGE_PARTICLES, 0, WALL_HEIGHT, 0);
        spray(player, Particle.FLAME, null, minX, y, maxZ, EDGE_PARTICLES, 0, WALL_HEIGHT, 0);
        spray(player, Particle.FLAME, null, maxX, y, maxZ, EDGE_PARTICLES, 0, WALL_HEIGHT, 0);
    }

    private void wall(Player player, Particle particle, Particle.DustOptions data, int x, int y, int z, int widthX, int widthZ) {
        spray(player, particle, data, x, y, z, WALL_PARTICLES, widthX, WALL_HEIGHT, widthZ);
        spray(player, particle, data, x, y, z, EDGE_PARTICLES, widthX, 0, widthZ);
        spray(player, particle, data, x, y + WALL_HEIGHT, z, EDGE_PARTICLES, widthX, 0, widthZ);
    }

    private void spray(Player player, Particle particle, Particle.DustOptions data, int x, int y, int z,
                       int count, int spanX, int spanY, int spanZ) {
        // The client distributes particles uniformly from the origin to its positive offsets.
        player.spawnParticle(particle, x, y, z, count, spanX, spanY, spanZ, 0, 0, 0,
                data, true, Particle.RandomizationType.ALTERNATIVE);
    }

    @EventHandler
    public void quit(PlayerQuitEvent event) {
        viewers.remove(event.getPlayer().getUniqueId());
    }

    @EventHandler
    public void changedWorld(PlayerChangedWorldEvent event) {
        viewers.remove(event.getPlayer().getUniqueId());
    }

    @Override
    public void close() {
        refresh.cancel();
        viewers.clear();
    }
}
