package world.potato.mapartguard.archive;

import com.google.gson.Gson;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.MapMeta;
import org.bukkit.map.MapView;
import world.potato.mapartguard.PotatoMapArtGuard;
import world.potato.mapartguard.db.ArchiveStore;
import world.potato.mapartguard.db.ArchiveStore.Area;
import world.potato.mapartguard.db.ArchiveStore.ArchiveJob;
import world.potato.mapartguard.db.ArchiveStore.Image;
import world.potato.mapartguard.db.ArchiveStore.MapIdentity;
import world.potato.mapartguard.db.ArchiveStore.Written;
import world.potato.mapartguard.db.Database;
import world.potato.mapartguard.map.MapLore;
import world.potato.mapartguard.map.MapPixels;
import world.potato.mapartguard.region.Application;
import world.potato.mapartguard.region.Bounds;
import world.potato.mapartguard.render.RenderService;

public final class ArchiveService implements Listener, AutoCloseable {
    public record Result(String state, long blocks, int maps, long elapsedMillis, Long archiveId, String message) {}
    private record Action(String action, long id) {}
    private record View(MapPixels.Snapshot pixels, String world, boolean locked) {}
    private static final Gson JSON = new Gson();
    private final PotatoMapArtGuard plugin;
    private final Database db;
    private final ArchiveStore store;
    private final MapPixels pixels;
    private final RenderService renderer;
    private final BlockStructures structures;
    private final MapLore lore = new MapLore();
    private final java.util.concurrent.ExecutorService worker = Executors.newSingleThreadExecutor(
            Thread.ofPlatform().daemon().name("pmag-archive").factory());
    private final ConcurrentHashMap<Action, Result> operations = new ConcurrentHashMap<>();
    private final java.util.Set<String> archiving = ConcurrentHashMap.newKeySet();
    private final java.util.Set<Long> producing = ConcurrentHashMap.newKeySet();
    private final java.util.Set<UUID> delivering = ConcurrentHashMap.newKeySet();
    private final java.util.Set<UUID> resend = ConcurrentHashMap.newKeySet();

    public ArchiveService(PotatoMapArtGuard plugin, Database db, MapPixels pixels, RenderService renderer) {
        this.plugin = plugin;
        this.db = db;
        this.pixels = pixels;
        this.renderer = renderer;
        store = new ArchiveStore(db);
        structures = new BlockStructures(plugin);
    }

    public void resume() {
        enqueue(() -> {
            if (plugin.settings().archive().restoreOnStart()) checkMaps();
            for (Application app : db.applications()) {
                if (db.destroying(app.id())) destroy(app.id());
            }
            for (long id : store.pendingGenerations().get()) generate(db.application(id));
            for (var job : store.archiveJobs().get()) runJob(job);
            return null;
        });
    }

    public CompletableFuture<List<ArchiveStore.ArchiveInfo>> list(Integer mapId) {
        return store.list(mapId);
    }

    public CompletableFuture<Long> saveMap(int id, String source) {
        return enqueue(() -> saveMapNow(id, source));
    }

    public void registerMap(Written map) {
        boolean archive = plugin.settings().archiveEnabled();
        store.register(map, archive).whenComplete((unused, failure) -> {
            if (failure != null) plugin.getLogger().log(Level.WARNING, "Could not register map #" + map.id(), failure);
            else if (archive) runJob(ArchiveJob.map(map.id(), "map_write_success"));
        });
    }

    public void finishMapArchive(int id, String source) {
        runJob(ArchiveJob.map(id, source));
    }

    public void attempt(String world, Bounds bounds, UUID player) {
        if (!plugin.settings().archiveEnabled()) return;
        var job = ArchiveJob.area(world, bounds, "map_write_attempt", JSON.toJson(java.util.Map.of("player", player.toString())));
        store.queue(job).whenComplete((unused, failure) -> {
            if (failure == null) runJob(job);
            else if (plugin.isEnabled()) plugin.getLogger().log(Level.WARNING, "Could not queue map write archive", failure);
        });
    }

    private void runJob(ArchiveJob job) {
        if (!archiving.add(job.key())) return;
        enqueue(() -> {
            if (job.mapId() == null) saveAreaNow(job.world(), job.bounds(), job.source(), job.metadata());
            else if (!db.blanked(job.mapId())) {
                var archived = image(job.mapId());
                if (archived == null) throw new IllegalArgumentException("找不到可存档的地图 #" + job.mapId());
                archiveImage(archived, job.source(), job.bounds(), job.metadata());
            }
            store.finish(job).get();
            return null;
        }).whenComplete((unused, failure) -> archiving.remove(job.key()));
    }

    public CompletableFuture<Long> saveArea(String name, Bounds bounds, String source, String metadata) {
        return enqueue(() -> saveAreaNow(name, bounds, source, metadata));
    }

    private long saveAreaNow(String name, Bounds bounds, String source, String metadata) throws Exception {
        World world = world(name);
        var area = worldArea(world, bounds);
        byte[] blocks = capture(world, area);
        long id = store.archive(null, area, source, metadata, blocks, List.of()).get();
        logged(id, source, blocks);
        return id;
    }

    private long saveMapNow(int id, String source) throws Exception {
        var image = image(id);
        if (image == null || db.blanked(id)) throw new IllegalArgumentException("找不到可存档的地图 #" + id);
        return archiveImage(image, source, null, null);
    }

    private long archiveImage(Image image, String source, Bounds selected, String metadata) throws Exception {
        var identity = image.identity();
        World world = world(identity.written().world());
        var bounds = bounds(identity);
        if (MapPixels.empty(image.pixels()) && identity.scale() == 0 && !identity.locked()) {
            image = new Image(identity, renderer.mapTile(world, bounds));
        }
        var area = worldArea(world, selected == null ? bounds : selected);
        byte[] blocks = capture(world, area);
        long archive = store.archive(identity.written().id(), area, source,
                metadata == null ? JSON.toJson(identity) : metadata, blocks, List.of(image)).get();
        logged(archive, source, blocks);
        return archive;
    }

    private Bounds bounds(MapIdentity identity) {
        var map = identity.written();
        int half = 64 << identity.scale();
        return new Bounds(map.x() - half, map.z() - half, map.x() + half - 1, map.z() + half - 1);
    }

    private Area worldArea(World world, Bounds bounds) {
        return new Area(plugin.settings().artWorld().identify(world), bounds, world.getMinHeight(), world.getMaxHeight() - 1);
    }

    private Area destroyArea(World world, Bounds bounds) {
        var settings = plugin.settings().destroy();
        int minY = settings.minY() == null ? world.getMinHeight() : Math.max(world.getMinHeight(), settings.minY());
        int maxY = settings.maxY() == null ? world.getMaxHeight() - 1 : Math.min(world.getMaxHeight() - 1, settings.maxY());
        if (minY > maxY) throw new IllegalArgumentException("销毁高度范围无效。");
        return new Area(plugin.settings().artWorld().identify(world), bounds, minY, maxY);
    }

    private byte[] capture(World world, Area area) throws Exception {
        return structures.capture(world, area, plugin.settings().archive().maxBytes(), rate());
    }

    private int rate() {
        return plugin.settings().destroy().blocksPerTick();
    }

    private Image image(int id) throws Exception {
        var view = global(() -> {
            var map = Bukkit.getMap(id);
            return map == null || map.getWorld() == null ? null
                    : new View(pixels.read(map), plugin.settings().artWorld().identify(map.getWorld()), map.isLocked());
        });
        var backup = store.latest(id).get();
        if (view == null) return backup == null ? reconstructMap(id) : backup;
        var original = db.original(id);
        var map = store.written(id).get();
        if (map == null) map = new Written(id, view.world(), view.pixels().centerX(), view.pixels().centerZ(),
                original == null ? null : original.owner(), null);
        var identity = new MapIdentity(map, view.pixels().scale().ordinal(), view.locked() || original != null,
                original, store.source(id).get());
        byte[] colors = view.pixels().pixels();
        if (MapPixels.empty(colors) && backup != null && !db.blanked(id)) colors = backup.pixels();
        return new Image(identity, colors);
    }

    private Image reconstructMap(int id) throws Exception {
        var written = store.written(id).get();
        if (written == null) return null;
        var original = db.original(id);
        var identity = new MapIdentity(written, 0, original != null, original, null);
        byte[] colors = renderer.mapTile(world(written.world()), bounds(identity));
        return new Image(identity, colors);
    }

    private MapPixels.Snapshot pixels(Image image) {
        var identity = image.identity();
        return new MapPixels.Snapshot(identity.written().x(), identity.written().z(),
                MapView.Scale.values()[identity.scale()], image.pixels());
    }

    private void restoreMap(Image image, boolean blank) throws Exception {
        var identity = image.identity();
        var map = identity.written();
        var snapshot = blank ? new MapPixels.Snapshot(map.x(), map.z(), MapView.Scale.values()[identity.scale()], new byte[16384]) : pixels(image);
        global(() -> {
            var world = plugin.settings().artWorld().resolve(map.world());
            if (world == null) throw new IllegalStateException("World not loaded: " + map.world());
            pixels.restore(world, map.id(), snapshot, blank || identity.locked());
            return null;
        });
    }

    private void checkMaps() throws Exception {
        for (int id : store.activeMapIds().get()) {
            boolean broken = global(() -> {
                var map = Bukkit.getMap(id);
                return map == null || MapPixels.empty(pixels.read(map).pixels());
            });
            if (!broken) continue;
            try {
                var backup = store.latest(id).get();
                if (backup == null) backup = reconstructMap(id);
                if (backup == null) continue;
                restoreMap(backup, false);
                plugin.getLogger().info("Recovered saved map #" + id);
            } catch (Exception failure) {
                plugin.getLogger().log(Level.WARNING, "Could not recover map #" + id, failure);
            }
        }
    }

    public Result operation(String action, long id) {
        return operations.get(new Action(action, id));
    }

    public CompletableFuture<Result> destroy(long id) {
        return start("destroy", id, () -> destroyNow(id));
    }

    private Result destroyNow(long id) throws Exception {
        long start = System.nanoTime();
        var app = db.application(id);
        if (app == null || !app.protects()) throw new IllegalArgumentException("申请不存在或当前状态无法销毁。");
        World world = world(app.world());
        Area configured = destroyArea(world, app.bounds());
        var journal = store.reserveDestroy(id).get();
        if (journal == null) throw new IllegalArgumentException("区域与另一处保护重叠，或当前状态无法销毁。");
        long archiveId;
        if (journal.archiveId() == null) {
            List<Integer> ids = store.inArea(app).get();
            var images = new ArrayList<Image>();
            for (int mapId : ids) {
                Image snapshot = image(mapId);
                if (snapshot == null) throw new IOException("Could not archive map #" + mapId);
                images.add(snapshot);
            }
            byte[] blocks = capture(world, configured);
            archiveId = store.saveBeforeDestroy(app, configured, blocks, images).get();
            logged(archiveId, "before_destroy", blocks);
        } else {
            archiveId = journal.archiveId();
        }
        var snapshot = store.snapshot(archiveId).get();
        plugin.getLogger().info("Destroying application #" + id + " from archive #" + archiveId);
        long removed = structures.clear(world, snapshot.info().area(), rate());
        for (var image : snapshot.images()) restoreMap(image, true);
        var ids = snapshot.images().stream().map(image -> image.identity().written().id()).toList();
        store.finishDestroy(app, ids).get();
        plugin.notifyApplicant(app.owner());
        var report = new Result("done", removed, ids.size(), elapsed(start), archiveId, "申请已销毁。");
        plugin.getLogger().info("Destroyed application #" + id + ": " + removed + " blocks, " + ids.size() + " maps");
        return report;
    }

    public CompletableFuture<Result> restore(long id) {
        return start("restore", id, () -> {
            long start = System.nanoTime();
            var snapshot = store.snapshot(id).get();
            if (snapshot == null) throw new IllegalArgumentException("找不到存档 #" + id);
            var area = snapshot.info().area();
            for (var app : db.applications()) {
                if (db.destroying(app.id()) && app.world().equals(area.world()) && app.bounds().intersects(area.bounds())) {
                    throw new IllegalArgumentException("该范围存在未完成的销毁任务。");
                }
            }
            if (snapshot.blocks() == null && snapshot.images().isEmpty()) {
                throw new IllegalArgumentException("该存档只有元数据，没有可恢复的方块或像素。");
            }
            World world = world(area.world());
            long count = structures.restore(world, area, snapshot.blocks(), rate());
            for (var image : snapshot.images()) restoreMap(image, false);
            store.registerRestored(snapshot.images()).get();
            plugin.getLogger().info("Restored archive #" + id + ": " + count + " blocks, " + snapshot.images().size() + " maps");
            return new Result("done", count, snapshot.images().size(), elapsed(start), id, "存档已恢复。");
        });
    }

    private CompletableFuture<Result> start(String action, long id, Callable<Result> request) {
        var key = new Action(action, id);
        var rejected = new Result("running", 0, 0, 0, null, "任务正在执行。");
        synchronized (operations) {
            var current = operations.get(key);
            if (current != null && current.state().equals("running")) {
                return CompletableFuture.failedFuture(new IllegalArgumentException("任务已在执行。"));
            }
            operations.put(key, rejected);
        }
        return enqueue(request).whenComplete((result, failure) -> {
            if (failure == null) operations.put(key, result);
            else operations.put(key, new Result("failed", 0, 0, 0, null, message(failure)));
        });
    }

    public static String message(Throwable failure) {
        Throwable cause = failure;
        while (cause.getCause() != null && (cause instanceof java.util.concurrent.ExecutionException
                || cause instanceof java.util.concurrent.CompletionException)) cause = cause.getCause();
        return cause instanceof IllegalArgumentException ? cause.getMessage() : "任务失败，请查看服务器日志后重试。";
    }

    public void generate(Application app) {
        if (app == null || !producing.add(app.id())) return;
        enqueue(() -> {
            try {
                generateNow(app);
            } finally {
                producing.remove(app.id());
            }
            return null;
        });
    }

    private void generateNow(Application app) throws Exception {
        if (!db.application(app.id()).status().equals("approved") || db.destroying(app.id())) {
            store.finishGeneration(app.id()).get();
            return;
        }
        World world = world(app.world());
        var bounds = app.bounds();
        var previous = store.generatedTiles(app.id()).get();
        int tile = 0;
        for (int z = bounds.minZ(); z <= bounds.maxZ(); z += 128) {
            for (int x = bounds.minX(); x <= bounds.maxX(); x += 128) {
                int tileIndex = tile++;
                if (previous.contains(tileIndex)) continue;
                if (!db.application(app.id()).status().equals("approved") || db.destroying(app.id())) break;
                var coverage = new Bounds(x, z, Math.min(x + 127, bounds.maxX()), Math.min(z + 127, bounds.maxZ()));
                byte[] colors = renderer.mapTile(world, coverage);
                var snapshot = new MapPixels.Snapshot(x + 64, z + 64, MapView.Scale.CLOSEST, colors);
                int id = global(() -> {
                    var view = Bukkit.createMap(world);
                    pixels.initializeCopy(view, snapshot);
                    return view.getId();
                });
                long now = System.currentTimeMillis();
                var original = new Database.Original(id, app.owner(), app.applicantName(), now, app.displayName());
                var written = new Written(id, app.world(), snapshot.centerX(), snapshot.centerZ(), app.owner(), app.id());
                var image = new Image(new MapIdentity(written, 0, true, original, null), colors);
                var area = worldArea(world, coverage);
                if (store.generate(app, tileIndex, area, image).get()) runJob(ArchiveJob.tile(id, area, app));
            }
        }
        store.finishGeneration(app.id()).get();
        dispatchMaps(app.owner());
    }

    @EventHandler
    public void join(PlayerJoinEvent event) {
        deliver(event.getPlayer());
    }

    private void dispatchMaps(UUID uuid) {
        if (!plugin.isEnabled()) return;
        Bukkit.getGlobalRegionScheduler().run(plugin, task -> {
            var player = Bukkit.getPlayer(uuid);
            if (player != null) deliver(player);
        });
    }

    private void deliver(Player player) {
        var owner = player.getUniqueId();
        resend.add(owner);
        if (!delivering.add(owner)) return;
        resend.remove(owner);
        store.deliveries(owner).whenComplete((items, failure) -> {
            if (failure != null || items.isEmpty() || !plugin.isEnabled()) {
                deliveryFinished(owner);
                return;
            }
            var task = player.getScheduler().run(plugin, scheduled -> {
                for (var delivery : items) {
                    var item = new ItemStack(Material.FILLED_MAP);
                    var meta = (MapMeta) item.getItemMeta();
                    meta.setMapId(delivery.mapId());
                    var name = delivery.original().displayName();
                    if (name != null) meta.displayName(net.kyori.adventure.text.Component.text(name));
                    lore.application(meta, delivery.applicationId());
                    lore.original(item, meta, delivery.original(), plugin.settings());
                    for (var extra : player.getInventory().addItem(item).values()) {
                        player.getWorld().dropItemNaturally(player.getLocation(), extra);
                    }
                }
                plugin.tell(player, "§a已发放 " + items.size() + " 张审核通过的地图，背包放不下的地图已掉落在脚边。");
                store.markDelivered(items).whenComplete((unused, error) -> deliveryFinished(owner));
            }, () -> deliveryFinished(owner));
            if (task == null) deliveryFinished(owner);
        });
    }

    private void deliveryFinished(UUID owner) {
        delivering.remove(owner);
        if (resend.remove(owner)) dispatchMaps(owner);
    }

    private void logged(long id, String source, byte[] blocks) {
        plugin.getLogger().info("Saved archive #" + id + " (" + source + ")" + (blocks == null ? ", structure size limit exceeded" : ""));
    }

    private long elapsed(long start) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
    }

    private World world(String name) throws Exception {
        World world = global(() -> plugin.settings().artWorld().resolve(name));
        if (world == null) throw new IllegalArgumentException("地图画世界未加载：" + name);
        return world;
    }

    private <T> T global(Callable<T> action) throws Exception {
        var result = new CompletableFuture<T>();
        Bukkit.getGlobalRegionScheduler().run(plugin, task -> {
            try { result.complete(action.call()); }
            catch (Exception failure) { result.completeExceptionally(failure); }
        });
        return result.get(30, TimeUnit.SECONDS);
    }

    private <T> CompletableFuture<T> enqueue(Callable<T> action) {
        var result = new CompletableFuture<T>();
        if (worker.isShutdown()) return CompletableFuture.failedFuture(new IllegalStateException("Archive service is closed"));
        try {
            worker.execute(() -> {
                try { result.complete(action.call()); }
                catch (InterruptedException stopped) {
                    Thread.currentThread().interrupt();
                    result.completeExceptionally(stopped);
                } catch (Exception failure) {
                    if (!(failure instanceof IllegalArgumentException) && plugin.isEnabled()) {
                        plugin.getLogger().log(Level.WARNING, "Map art archive operation failed", failure);
                    }
                    result.completeExceptionally(failure);
                }
            });
        } catch (java.util.concurrent.RejectedExecutionException stopped) {
            result.completeExceptionally(stopped);
        }
        return result;
    }

    @Override
    public void close() { worker.shutdownNow(); }
}
