package world.potato.mapartguard.render;

import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import java.util.logging.Level;
import javax.imageio.ImageIO;
import org.bukkit.Bukkit;
import org.bukkit.World;
import world.potato.mapartguard.PotatoMapArtGuard;
import world.potato.mapartguard.Settings;
import world.potato.mapartguard.db.Database;
import world.potato.mapartguard.region.Application;
import world.potato.mapartguard.region.Preview;

public final class RenderService implements AutoCloseable {
    private final PotatoMapArtGuard plugin;
    private final Database database;
    private final Path directory;
    private final LiveChunkSampler live;
    private final RegionFileSampler disk = new RegionFileSampler();
    private final Set<Long> queued = ConcurrentHashMap.newKeySet();
    private final java.util.concurrent.ExecutorService thread = Executors.newSingleThreadExecutor(
            Thread.ofPlatform().name("pmag-render").daemon().factory());
    private final BiConsumer<Application, Path> onReady;
    private volatile boolean closed;

    public RenderService(PotatoMapArtGuard plugin, Database database, Path directory, BiConsumer<Application, Path> onReady) throws IOException {
        this.plugin = plugin;
        this.database = database;
        this.directory = Files.createDirectories(directory).toRealPath();
        this.onReady = onReady;
        live = new LiveChunkSampler(plugin);
    }

    public Path directory() {
        return directory;
    }

    public byte[] mapTile(World world, world.potato.mapartguard.region.Bounds bounds) throws Exception {
        var raster = new MapArtRaster(bounds, 128);
        live.sample(world, raster);
        return raster.mapPixels();
    }

    public boolean request(Application app) {
        if (closed || database.application(app.id()) == null || !queued.add(app.id())) return false;
        try {
            thread.execute(() -> render(app));
            return true;
        } catch (java.util.concurrent.RejectedExecutionException closedExecutor) {
            queued.remove(app.id());
            return false;
        }
    }

    public void resume() {
        for (Application app : database.applications()) {
            if (app.preview().state().equals("rendering")
                    || app.status().equals("pending") && app.preview().state().equals("queued")) {
                request(app);
            }
        }
    }

    private void render(Application app) {
        long start = System.nanoTime();
        Settings.Render options = plugin.settings().render();
        try {
            if (closed || database.application(app.id()) == null) return;
            World world = world(app.world());
            var raster = new MapArtRaster(app.bounds(), options.maxImageSize());
            long chunks = (app.bounds().width() / 16) * (app.bounds().length() / 16);
            String mode = switch (options.mode()) {
                case "live-chunks", "region-file" -> options.mode();
                case "auto" -> chunks <= options.maxLiveChunks() ? "live-chunks" : "region-file";
                default -> throw new IllegalArgumentException("Unknown configured render mode");
            };
            database.updatePreview(app.id(), new Preview("rendering", null, null, null, null, mode, null)).get();
            if (mode.equals("live-chunks")) {
                if (chunks > options.maxLiveChunks()) throw new IllegalArgumentException("Selected area exceeds the configured live-chunks limit");
                live.sample(world, raster);
            } else {
                disk.sample(world.getWorldPath().resolve("region"), raster,
                        world.getMinHeight(), world.getMaxHeight() - world.getMinHeight(), options.threads());
            }
            var image = raster.image();
            if (closed || database.application(app.id()) == null) return;
            String filename = app.id() + ".png";
            String thumbnail = app.id() + ".thumb.png";
            write(image, filename);
            write(thumbnail(image, options.thumbnailSize()), thumbnail);
            long millis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
            database.updatePreview(app.id(), new Preview("ready", filename, thumbnail,
                    image.getWidth(), image.getHeight(), mode, millis)).get();
            var current = database.application(app.id());
            if (current == null) return;
            plugin.getLogger().info("Preview #" + app.id() + " rendered " + image.getWidth() + "x"
                    + image.getHeight() + " via " + mode + " in " + millis + " ms");
            onReady.accept(current, directory);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (Exception failure) {
            if (!closed && database.application(app.id()) != null) {
                plugin.getLogger().log(Level.WARNING, "Preview #" + app.id() + " failed", failure);
                database.updatePreview(app.id(), Preview.failed()).exceptionally(databaseFailure -> {
                    plugin.getLogger().log(Level.WARNING, "Could not save preview failure for #" + app.id(), databaseFailure);
                    return null;
                });
            }
        } finally {
            queued.remove(app.id());
            if (database.application(app.id()) == null) discardPreview(app.id());
        }
    }

    public void discardPreview(long id) {
        for (String suffix : java.util.List.of(".png", ".thumb.png")) {
            try {
                Files.deleteIfExists(directory.resolve(id + suffix));
            } catch (IOException failure) {
                plugin.getLogger().log(Level.WARNING, "Could not delete cancelled preview #" + id + suffix, failure);
            }
        }
    }

    private World world(String name) throws Exception {
        var found = new CompletableFuture<World>();
        Bukkit.getGlobalRegionScheduler().run(plugin, task -> found.complete(plugin.settings().artWorld().resolve(name)));
        var world = found.get(20, TimeUnit.SECONDS);
        if (world == null) throw new IllegalStateException("Map art world is not loaded");
        return world;
    }

    private void write(BufferedImage image, String filename) throws IOException {
        Path temporary = Files.createTempFile(directory, "render-", ".tmp");
        try {
            if (!ImageIO.write(image, "png", temporary.toFile())) throw new IOException("PNG writer is unavailable");
            Files.move(temporary, directory.resolve(filename), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private BufferedImage thumbnail(BufferedImage source, int limit) {
        int side = Math.max(source.getWidth(), source.getHeight());
        if (side <= limit) return source;
        int width = Math.max(1, (int) Math.round(source.getWidth() * (double) limit / side));
        int height = Math.max(1, (int) Math.round(source.getHeight() * (double) limit / side));
        var result = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        var graphics = result.createGraphics();
        try {
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR);
            graphics.drawImage(source, 0, 0, width, height, null);
        } finally {
            graphics.dispose();
        }
        return result;
    }

    @Override
    public void close() {
        closed = true;
        thread.shutdownNow();
    }
}
