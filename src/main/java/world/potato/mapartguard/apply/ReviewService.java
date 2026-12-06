package world.potato.mapartguard.apply;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import world.potato.mapartguard.PotatoMapArtGuard;
import world.potato.mapartguard.db.Database;
import world.potato.mapartguard.archive.ArchiveService;
import world.potato.mapartguard.region.Application;

public final class ReviewService implements Listener {
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
            .withZone(ZoneId.systemDefault());
    private final PotatoMapArtGuard plugin;
    private final Database database;
    private final ArchiveService archives;
    private final Set<UUID> delivering = ConcurrentHashMap.newKeySet();
    private final Set<UUID> redeliver = ConcurrentHashMap.newKeySet();

    public ReviewService(PotatoMapArtGuard plugin, Database database, ArchiveService archives) {
        this.plugin = plugin;
        this.database = database;
        this.archives = archives;
    }

    public CompletableFuture<Application> review(long id, String state, String reviewer, String note, boolean requirePreview) {
        var settings = plugin.settings();
        return database.review(id, state, reviewer, note, requirePreview, settings.autoGenerateMaps(), app -> switch (state) {
            case "approved" -> settings.message("approved").replace("{time}", TIME.format(Instant.ofEpochMilli(app.appliedAt())));
            case "rejected" -> settings.message("rejected");
            default -> null;
        }).thenApply(app -> {
            if (app != null && !state.equals("unlocked") && plugin.isEnabled()) {
                dispatch(app.owner());
                if (state.equals("approved") && settings.autoGenerateMaps()) archives.generate(app);
            }
            return app;
        });
    }

    public void dispatch(UUID id) {
        if (plugin.isEnabled()) Bukkit.getGlobalRegionScheduler().run(plugin, task -> deliverOnline(id));
    }

    @EventHandler
    public void join(PlayerJoinEvent event) {
        deliver(event.getPlayer());
    }

    private void deliverOnline(UUID id) {
        var player = Bukkit.getPlayer(id);
        if (player != null) deliver(player);
    }

    private void deliver(Player player) {
        UUID uuid = player.getUniqueId();
        redeliver.add(uuid);
        if (!delivering.add(uuid)) return;
        redeliver.remove(uuid);
        database.notifications(uuid).whenComplete((notifications, failure) -> {
            if (failure != null) {
                plugin.getLogger().log(Level.WARNING, "Could not load map art notifications", failure);
                deliveryFinished(uuid);
            } else if (notifications.isEmpty() || !plugin.isEnabled()) {
                deliveryFinished(uuid);
            } else {
                var task = player.getScheduler().run(plugin, scheduled -> {
                    notifications.forEach(notification -> plugin.tell(player, notification.message()));
                    database.acknowledge(notifications).whenComplete((unused, error) -> {
                        if (error != null) plugin.getLogger().log(Level.WARNING, "Could not acknowledge notifications", error);
                        deliveryFinished(uuid);
                    });
                }, () -> deliveryFinished(uuid));
                if (task == null) deliveryFinished(uuid);
            }
        });
    }

    private void deliveryFinished(UUID uuid) {
        delivering.remove(uuid);
        if (redeliver.remove(uuid) && plugin.isEnabled()) {
            Bukkit.getGlobalRegionScheduler().run(plugin, task -> deliverOnline(uuid));
        }
    }
}
