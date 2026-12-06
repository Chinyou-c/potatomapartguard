package world.potato.mapartguard.region;

import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Projectile;
import org.bukkit.entity.ItemFrame;
import org.bukkit.entity.ArmorStand;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockBurnEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockIgniteEvent;
import org.bukkit.event.block.BlockMultiPlaceEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.block.BlockFromToEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.hanging.HangingBreakEvent;
import org.bukkit.event.hanging.HangingBreakByEntityEvent;
import org.bukkit.event.player.PlayerBucketEmptyEvent;
import org.bukkit.event.player.PlayerBucketFillEvent;
import org.bukkit.event.player.PlayerArmorStandManipulateEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import world.potato.mapartguard.PotatoMapArtGuard;
import world.potato.mapartguard.db.Database;

public final class ProtectionListener implements Listener {
    private final PotatoMapArtGuard plugin;
    private final Database database;

    public ProtectionListener(PotatoMapArtGuard plugin, Database database) {
        this.plugin = plugin;
        this.database = database;
    }

    private boolean denied(Block block, Player player) {
        var art = plugin.settings().artWorld();
        if (!art.contains(block.getWorld())) return false;
        String world = art.storageName();
        boolean bypass = player != null && player.hasPermission("potatomapartguard.bypass");
        for (Application app : database.applications()) {
            if (app.protects() && app.world().equals(world) && app.bounds().contains(block.getX(), block.getZ())
                    && (database.destroying(app.id())
                        || !bypass && (player == null || !database.authorized(app.owner(), player.getUniqueId())))) return true;
        }
        return false;
    }

    private void warn(Player player) {
        plugin.tell(player, plugin.settings().message("region-denied"));
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void breakBlock(BlockBreakEvent event) {
        if (denied(event.getBlock(), event.getPlayer())) {
            event.setCancelled(true);
            warn(event.getPlayer());
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void placeBlock(BlockPlaceEvent event) {
        if (denied(event.getBlockPlaced(), event.getPlayer())
                || event instanceof BlockMultiPlaceEvent multi && multi.getReplacedBlockStates().stream()
                    .anyMatch(state -> denied(state.getBlock(), event.getPlayer()))) {
            event.setCancelled(true);
            warn(event.getPlayer());
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void entityExplode(EntityExplodeEvent event) {
        if (event.blockList().removeIf(block -> denied(block, null)) && event.blockList().isEmpty()) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void blockExplode(BlockExplodeEvent event) {
        if (event.blockList().removeIf(block -> denied(block, null)) && event.blockList().isEmpty()) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void burn(BlockBurnEvent event) {
        if (plugin.settings().protection().fire() && denied(event.getBlock(), null)) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void ignite(BlockIgniteEvent event) {
        if (plugin.settings().protection().fire() && denied(event.getBlock(), event.getPlayer())) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void bucketEmpty(PlayerBucketEmptyEvent event) {
        if (plugin.settings().protection().buckets() && denied(event.getBlock(), event.getPlayer())) {
            event.setCancelled(true);
            warn(event.getPlayer());
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void bucketFill(PlayerBucketFillEvent event) {
        if (plugin.settings().protection().buckets() && denied(event.getBlock(), event.getPlayer())) {
            event.setCancelled(true);
            warn(event.getPlayer());
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void pistonExtend(BlockPistonExtendEvent event) {
        if (!plugin.settings().protection().pistons()) return;
        var direction = event.getDirection();
        if (denied(event.getBlock().getRelative(direction), null)
                || event.getBlocks().stream().anyMatch(block -> denied(block, null) || denied(block.getRelative(direction), null))) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void pistonRetract(BlockPistonRetractEvent event) {
        if (!plugin.settings().protection().pistons()) return;
        var direction = event.getDirection().getOppositeFace();
        if (event.getBlocks().stream().anyMatch(block -> denied(block, null) || denied(block.getRelative(direction), null))) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void liquid(BlockFromToEvent event) {
        if (plugin.settings().protection().buckets() && !denied(event.getBlock(), null)
                && denied(event.getToBlock(), null)) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void hanging(HangingBreakEvent event) {
        if (!plugin.settings().protection().entities()) return;
        Player player = event instanceof HangingBreakByEntityEvent caused ? source(caused.getRemover()) : null;
        if (denied(event.getEntity().getLocation().getBlock(), player)) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void damage(EntityDamageByEntityEvent event) {
        if (plugin.settings().protection().entities()
                && (event.getEntity() instanceof ItemFrame || event.getEntity() instanceof ArmorStand)
                && denied(event.getEntity().getLocation().getBlock(), source(event.getDamager()))) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void frame(PlayerInteractEntityEvent event) {
        if (plugin.settings().protection().entities() && event.getRightClicked() instanceof ItemFrame
                && denied(event.getRightClicked().getLocation().getBlock(), event.getPlayer())) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void armor(PlayerArmorStandManipulateEvent event) {
        if (plugin.settings().protection().entities()
                && denied(event.getRightClicked().getLocation().getBlock(), event.getPlayer())) event.setCancelled(true);
    }

    private Player source(Entity entity) {
        if (entity instanceof Player player) return player;
        return entity instanceof Projectile projectile && projectile.getShooter() instanceof Player player ? player : null;
    }
}
