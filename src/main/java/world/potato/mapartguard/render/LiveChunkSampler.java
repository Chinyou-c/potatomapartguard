package world.potato.mapartguard.render;

import java.util.ArrayList;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import net.minecraft.world.level.levelgen.Heightmap;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.craftbukkit.CraftWorld;
import world.potato.mapartguard.PotatoMapArtGuard;

final class LiveChunkSampler {
    private final PotatoMapArtGuard plugin;

    LiveChunkSampler(PotatoMapArtGuard plugin) {
        this.plugin = plugin;
    }

    void sample(World world, MapArtRaster raster) throws Exception {
        var batch = new ArrayList<CompletableFuture<Void>>(16);
        for (int z = raster.firstChunkZ(); z <= raster.lastChunkZ(); z++) {
            for (int x = raster.firstChunkX(); x <= raster.lastChunkX(); x++) {
                batch.add(read(world, raster, x, z));
                if (batch.size() == 16) await(batch);
            }
        }
        await(batch);
    }

    private void await(ArrayList<CompletableFuture<Void>> batch) throws Exception {
        CompletableFuture.allOf(batch.toArray(CompletableFuture[]::new)).get(45, TimeUnit.SECONDS);
        batch.clear();
    }

    private CompletableFuture<Void> read(World world, MapArtRaster raster, int x, int z) {
        var finished = new CompletableFuture<Void>();
        Bukkit.getAsyncScheduler().runNow(plugin, task -> {
            try {
                world.getChunkAtAsync(x, z, false).whenComplete((chunk, error) -> {
                    if (error != null) {
                        finished.completeExceptionally(error);
                    } else if (chunk == null) {
                        finished.complete(null);
                    } else {
                        try {
                            Bukkit.getRegionScheduler().run(plugin, world, x, z, scheduled -> {
                                try {
                                    var level = ((CraftWorld) world).getHandle();
                                    var loaded = level.getChunkIfLoaded(x, z);
                                    if (loaded == null) {
                                        throw new IllegalStateException("Chunk unloaded before preview capture at " + x + "," + z);
                                    }
                                    var sampler = new ColumnSampler(level, level.getMinY(), loaded::getBlockState);
                                    raster.visitChunk(x, z, (bx, bz, index) -> sampler.sample(raster, bx, bz, index,
                                            loaded.getHeight(Heightmap.Types.WORLD_SURFACE, bx, bz)));
                                    finished.complete(null);
                                } catch (RuntimeException failure) {
                                    finished.completeExceptionally(failure);
                                }
                            });
                        } catch (RuntimeException failure) {
                            finished.completeExceptionally(failure);
                        }
                    }
                });
            } catch (RuntimeException failure) {
                finished.completeExceptionally(failure);
            }
        });
        return finished;
    }
}
