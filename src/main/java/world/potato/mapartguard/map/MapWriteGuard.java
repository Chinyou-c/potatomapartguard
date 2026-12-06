package world.potato.mapartguard.map;

import io.papermc.paper.event.player.PlayerMapFilledEvent;
import java.util.List;
import org.bukkit.Material;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerInteractEvent;
import world.potato.mapartguard.PotatoMapArtGuard;
import world.potato.mapartguard.archive.ArchiveService;
import world.potato.mapartguard.db.ArchiveStore.Written;
import world.potato.mapartguard.db.Database;
import world.potato.mapartguard.region.Application;
import world.potato.mapartguard.region.Bounds;

public final class MapWriteGuard implements Listener {
    private final PotatoMapArtGuard plugin;
    private final Database database;
    private final ArchiveService archives;

    public MapWriteGuard(PotatoMapArtGuard plugin, Database database, ArchiveService archives) {
        this.plugin = plugin;
        this.database = database;
        this.archives = archives;
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void interact(PlayerInteractEvent event) {
        if (!event.getAction().isRightClick() || event.getMaterial() != Material.MAP) return;
        var player = event.getPlayer();
        var settings = plugin.settings();
        if (!settings.mapWrite().enabled() || !settings.artWorld().contains(player.getWorld())) return;
        String world = settings.artWorld().storageName();
        var at = player.getLocation();
        var tile = MapWritePolicy.coverage(at.getBlockX(), at.getBlockZ());
        var result = MapWritePolicy.decide(tile, touching(world, tile),
                app -> database.authorized(app.owner(), player.getUniqueId()), database::destroying);
        var messages = settings.mapWrite();
        String message = switch (result) {
            case ALLOW -> messages.allowApproved() ? null : messages.disabled();
            case UNAUTHORIZED -> messages.unauthorized();
            case UNSUBMITTED -> messages.unsubmitted();
            case PENDING -> messages.pending();
            case REJECTED -> messages.rejected();
        };
        if (message == null) return;
        event.setUseItemInHand(Event.Result.DENY);
        plugin.tell(player, message);
        archives.attempt(world, tile, player.getUniqueId());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void filled(PlayerMapFilledEvent event) {
        var player = event.getPlayer();
        var art = plugin.settings().artWorld();
        if (!art.contains(player.getWorld())) return;
        String world = art.storageName();
        int id = MapLore.id(event.getCreatedMap());
        if (id < 0) return;
        var at = player.getLocation();
        var tile = MapWritePolicy.coverage(at.getBlockX(), at.getBlockZ());
        int x = tile.minX() + 64;
        int z = tile.minZ() + 64;
        var region = touching(world, tile).stream().filter(app -> app.bounds().contains(x, z)).findFirst().orElse(null);
        archives.registerMap(new Written(id, world, x, z, region == null ? player.getUniqueId() : region.owner(),
                region == null ? null : region.id()));
    }

    private List<Application> touching(String world, Bounds tile) {
        return database.applications().stream().filter(app -> app.protects() && app.world().equals(world)
                && app.bounds().intersects(tile)).toList();
    }
}
