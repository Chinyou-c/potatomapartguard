package world.potato.mapartguard.archive;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import net.minecraft.world.level.chunk.LevelChunk;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.craftbukkit.CraftWorld;
import world.potato.mapartguard.PotatoMapArtGuard;

final class ChunkWork {
    interface Work<T> {
        boolean slice(LevelChunk chunk);
        T result();
    }

    private final PotatoMapArtGuard plugin;

    ChunkWork(PotatoMapArtGuard plugin) {
        this.plugin = plugin;
    }

    <T> T run(World world, int x, int z, boolean generate, Work<T> job) throws Exception {
        var result = new CompletableFuture<T>();
        Bukkit.getAsyncScheduler().runNow(plugin, async -> {
            try {
                world.getChunkAtAsync(x, z, generate).whenComplete((chunk, error) -> {
                    if (error != null) result.completeExceptionally(error);
                    else if (chunk == null) result.complete(job.result());
                    else schedule(world, x, z, job, result);
                });
            } catch (RuntimeException failure) {
                result.completeExceptionally(failure);
            }
        });
        try {
            return result.get(60, TimeUnit.SECONDS);
        } catch (InterruptedException | java.util.concurrent.TimeoutException finished) {
            result.cancel(false);
            throw finished;
        }
    }

    private <T> void schedule(World world, int x, int z, Work<T> job, CompletableFuture<T> result) {
        try {
            Bukkit.getRegionScheduler().run(plugin, world, x, z, task -> slice(world, x, z, job, result, false, true));
        } catch (RuntimeException failure) {
            result.completeExceptionally(failure);
        }
    }

    private <T> void slice(World world, int x, int z, Work<T> job, CompletableFuture<T> result, boolean held, boolean first) {
        boolean ticket = held;
        boolean scheduled = false;
        try {
            if (result.isDone()) return;
            var chunk = ((CraftWorld) world).getHandle().getChunkIfLoaded(x, z);
            if (chunk == null) throw new IllegalStateException("Chunk unloaded during archive operation at " + x + "," + z);
            if (first) ticket = world.addPluginChunkTicket(x, z, plugin);
            if (job.slice(chunk)) {
                result.complete(job.result());
            } else {
                boolean retain = ticket;
                Bukkit.getRegionScheduler().runDelayed(plugin, world, x, z,
                        task -> slice(world, x, z, job, result, retain, false), 1);
                scheduled = true;
            }
        } catch (RuntimeException failure) {
            result.completeExceptionally(failure);
        } finally {
            if (!scheduled && ticket) world.removePluginChunkTicket(x, z, plugin);
        }
    }
}
