package world.potato.mapartguard.map;

import com.google.gson.Gson;
import io.papermc.paper.event.player.AsyncChatEvent;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;
import world.potato.mapartguard.PotatoMapArtGuard;
import world.potato.mapartguard.Settings;
import world.potato.mapartguard.archive.ArchiveService;
import world.potato.mapartguard.db.Database;
import world.potato.mapartguard.db.Database.Archive;
import world.potato.mapartguard.db.Database.Original;
import world.potato.mapartguard.db.ArchiveStore.Written;

public final class MapItems implements Listener {
    private record Request(int source, long until) {}

    private static final long CHAT_TIMEOUT = Duration.ofSeconds(30).toNanos();
    private static final Gson JSON = new Gson();
    private final PotatoMapArtGuard plugin;
    private final Database database;
    private final MapPixels pixels;
    private final ArchiveService archives;
    private final MapLore lore = new MapLore();
    private final Map<UUID, Request> requests = new ConcurrentHashMap<>();
    private final java.util.Set<UUID> copying = ConcurrentHashMap.newKeySet();

    public MapItems(PotatoMapArtGuard plugin, Database database, MapPixels pixels, ArchiveService archives) {
        this.plugin = plugin;
        this.database = database;
        this.pixels = pixels;
        this.archives = archives;
    }

    public void protect(Player player) {
        Settings settings = plugin.settings();
        var meta = MapLore.meta(player.getInventory().getItemInMainHand());
        if (meta == null) {
            plugin.tell(player, "请手持一张已填写的地图。");
            return;
        }
        int id = meta.getMapId();
        var owner = player.getUniqueId();
        if (MapLore.kind(meta) != null || database.protectedMap(id)) {
            var original = database.original(id);
            if (MapLore.kind(meta) == null && original != null && original.owner().equals(owner)) {
                global(player, () -> {
                    var view = Bukkit.getMap(id);
                    if (view == null) throw new IllegalStateException("Missing map " + id);
                    pixels.lock(view);
                    applyOriginal(player, original, settings);
                });
            } else {
                plugin.tell(player, "这张地图已受保护。");
            }
            return;
        }
        var original = new Original(id, owner, player.getName(), System.currentTimeMillis(), MapLore.displayName(meta));
        global(player, () -> {
            var view = Bukkit.getMap(id);
            if (view == null || view.getWorld() == null || !settings.artWorld().contains(view.getWorld())) {
                plugin.later(player, () -> plugin.tell(player, "这张地图没有可用的地图画世界像素。"));
                return;
            }
            var snapshot = pixels.read(view);
            String artName = settings.artWorld().storageName();
            var position = new Written(id, artName, snapshot.centerX(), snapshot.centerZ(), owner, null);
            if (database.clearingAt(artName, position.x(), position.z())) {
                plugin.later(player, () -> plugin.tell(player, "该地图画正在销毁。"));
                return;
            }
            Archive archive = settings.archiveEnabled() ? archive(id, artName, snapshot, original, "protect") : null;
            database.registerOriginal(original, archive, position).whenComplete((inserted, failure) -> {
                if (failure != null) {
                    failed(player, "register original " + id, failure);
                } else if (!inserted) {
                    plugin.later(player, () -> plugin.tell(player, "这张地图已受保护。"));
                } else {
                    global(player, () -> {
                        pixels.lock(view);
                        applyOriginal(player, original, settings);
                        if (archive != null) archives.finishMapArchive(id, "protect");
                    });
                }
            });
        });
    }

    private void applyOriginal(Player player, Original original, Settings settings) {
        plugin.later(player, () -> {
            var inventory = player.getInventory();
            for (int slot = 0; slot < inventory.getStorageContents().length; slot++) {
                var item = inventory.getItem(slot);
                var meta = MapLore.meta(item);
                if (meta == null || meta.getMapId() != original.id() || MapLore.kind(meta) != null) continue;
                lore.original(item, meta, original, settings);
                inventory.setItem(slot, item);
            }
            var offHand = inventory.getItemInOffHand();
            var offMeta = MapLore.meta(offHand);
            if (offMeta != null && offMeta.getMapId() == original.id() && MapLore.kind(offMeta) == null) {
                lore.original(offHand, offMeta, original, settings);
                inventory.setItemInOffHand(offHand);
            }
            plugin.tell(player, settings.message("protect-success").replace("{id}", Integer.toString(original.id())));
        });
    }

    public void promptCopy(Player player) {
        var meta = MapLore.meta(player.getInventory().getItemInMainHand());
        var original = meta == null ? null : database.original(meta.getMapId());
        if (original == null || !"original".equals(MapLore.kind(meta))
                || !database.authorized(original.owner(), player.getUniqueId())) {
            plugin.tell(player, "请手持你有权复制的受保护原版地图。");
            return;
        }
        if (copying.contains(player.getUniqueId())) {
            plugin.tell(player, "上一批副本正在处理。");
            return;
        }
        var request = new Request(original.id(), System.nanoTime() + CHAT_TIMEOUT);
        requests.put(player.getUniqueId(), request);
        player.getScheduler().runDelayed(plugin, task -> {
            if (requests.remove(player.getUniqueId(), request)) plugin.tell(player, "复制输入已超时。");
        }, null, 600);
        plugin.tell(player, plugin.settings().message("copy-prompt"));
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void chat(AsyncChatEvent event) {
        Player player = event.getPlayer();
        Request request = requests.get(player.getUniqueId());
        if (request == null || System.nanoTime() - request.until() >= 0) return;
        event.setCancelled(true);
        String message = PlainTextComponentSerializer.plainText().serialize(event.message()).trim();
        plugin.later(player, () -> answer(player, request, message));
    }

    private void answer(Player player, Request request, String message) {
        UUID owner = player.getUniqueId();
        if (requests.get(owner) != request || System.nanoTime() - request.until() >= 0) return;
        if (message.equals("取消")) {
            requests.remove(owner, request);
            plugin.tell(player, "已取消复制。");
            return;
        }
        Settings settings = plugin.settings();
        int count = parseCount(message, settings.maxCopies());
        if (count == 0) {
            plugin.tell(player, "请输入 1 至 " + settings.maxCopies() + " 的整数，或输入「取消」。");
            return;
        }
        if (!requests.remove(owner, request) || !copying.add(owner)) return;
        copy(player, request.source(), count, settings);
    }

    static int parseCount(String message, int max) {
        try {
            int count = Integer.parseInt(message);
            return count >= 1 && count <= max ? count : 0;
        } catch (NumberFormatException invalid) {
            return 0;
        }
    }

    private boolean validSource(Player player, int id, Settings settings) {
        var meta = MapLore.meta(player.getInventory().getItemInMainHand());
        var original = database.original(id);
        return settings.artWorld().contains(player.getWorld()) && original != null
                && database.authorized(original.owner(), player.getUniqueId())
                && meta != null && meta.getMapId() == id && "original".equals(MapLore.kind(meta));
    }

    private void copy(Player player, int id, int count, Settings settings) {
        UUID copier = player.getUniqueId();
        if (!validSource(player, id, settings)) {
            copying.remove(copier);
            plugin.tell(player, "原版地图或复制权限已变化，请重新执行 /pmag copy。");
            return;
        }
        var original = database.original(id);
        var provisional = new ItemStack(Material.FILLED_MAP);
        var check = CopyInventory.plan(player.getInventory().getStorageContents(), count, settings.requireEmptyMaps(), provisional);
        if (check.failure() != null) {
            copying.remove(copier);
            inventoryFailure(player, check.failure(), settings);
            return;
        }
        global(player, () -> {
            try {
                var source = Bukkit.getMap(id);
                var art = settings.artWorld();
                var world = art.resolve(art.storageName());
                if (source == null || world == null) throw new IllegalStateException("Missing source map or map-art world");
                var snapshot = pixels.read(source);
                var position = new Written(id, art.storageName(), snapshot.centerX(), snapshot.centerZ(), original.owner(), null);
                if (database.clearingAt(position.world(), position.x(), position.z())) {
                    copying.remove(copier);
                    plugin.later(player, () -> plugin.tell(player, "该地图画正在销毁。"));
                    return;
                }
                var view = Bukkit.createMap(world);
                pixels.initializeCopy(view, snapshot);
                long createdAt = System.currentTimeMillis();
                int copyId = view.getId();
                Archive archive = settings.archiveEnabled() ? archive(copyId, art.storageName(), snapshot, original, "copy") : null;
                database.registerCopy(copyId, id, archive, createdAt, position).whenComplete((unused, failure) -> {
                    if (failure != null) {
                        copying.remove(copier);
                        if (failure.getCause() instanceof IllegalArgumentException denied) {
                            plugin.later(player, () -> plugin.tell(player, denied.getMessage()));
                        } else {
                            failed(player, "register copy " + copyId, failure);
                        }
                        return;
                    }
                    if (archive != null) archives.finishMapArchive(copyId, "copy");
                    var task = player.getScheduler().run(plugin, scheduled -> {
                        try {
                            if (!validSource(player, id, settings)) {
                                plugin.tell(player, "原版地图或复制权限已变化，请重新执行 /pmag copy。");
                                return;
                            }
                            var inventory = player.getInventory();
                            var meta = MapLore.meta(inventory.getItemInMainHand());
                            var output = lore.copy(copyId, meta, original, copier, createdAt, settings);
                            var result = CopyInventory.plan(inventory.getStorageContents(), count, settings.requireEmptyMaps(), output);
                            if (result.failure() == null) {
                                inventory.setStorageContents(result.contents());
                                plugin.tell(player, "§a已复制 " + count + " 张地图。");
                            } else {
                                inventoryFailure(player, result.failure(), settings);
                            }
                        } finally {
                            copying.remove(copier);
                        }
                    }, () -> copying.remove(copier));
                    if (task == null) copying.remove(copier);
                });
            } catch (RuntimeException failure) {
                copying.remove(copier);
                throw failure;
            }
        });
    }

    private void inventoryFailure(Player player, CopyInventory.Failure failure, Settings settings) {
        plugin.tell(player, failure == CopyInventory.Failure.INSUFFICIENT_MAPS
                ? settings.message("copy-no-maps") : "背包空间不足，请清理后再试。");
    }

    private Archive archive(int id, String world, MapPixels.Snapshot snapshot, Original original, String trigger) {
        return new Archive(id, world, snapshot.bounds(), snapshot.pixels(), JSON.toJson(original), trigger);
    }

    private void global(Player player, Runnable action) {
        Bukkit.getGlobalRegionScheduler().run(plugin, task -> {
            try {
                action.run();
            } catch (RuntimeException failure) {
                failed(player, "map operation", failure);
            }
        });
    }

    private void failed(Player player, String operation, Throwable failure) {
        plugin.getLogger().log(Level.WARNING, "Failed to " + operation, failure);
        plugin.later(player, () -> plugin.tell(player, "地图操作失败，请联系 OP。"));
    }

    public boolean cancel(Player player) {
        return requests.remove(player.getUniqueId()) != null;
    }

    @EventHandler
    public void quit(PlayerQuitEvent event) {
        cancel(event.getPlayer());
    }
}
