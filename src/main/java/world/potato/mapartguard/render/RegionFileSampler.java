package world.potato.mapartguard.render;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import com.mojang.serialization.Dynamic;
import net.minecraft.SharedConstants;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.Tag;
import net.minecraft.util.datafix.DataFixers;
import net.minecraft.util.datafix.fixes.References;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

final class RegionFileSampler {
    private record Section(BlockState[] palette, long[] states) {
        BlockState get(int x, int y, int z) {
            if (palette.length == 1) return palette[0];
            int bits = Math.max(4, Integer.SIZE - Integer.numberOfLeadingZeros(palette.length - 1));
            int index = ((y & 15) << 8) | ((z & 15) << 4) | (x & 15);
            return palette[unpack(states, index, bits)];
        }
    }

    private record ChunkColumns(Map<Integer, Section> sections, long[] heights, int minY, int height) {
        int top(int x, int z) {
            if (heights.length > 0) {
                int bits = Integer.SIZE - Integer.numberOfLeadingZeros(height);
                return minY + unpack(heights, (x & 15) + (z & 15) * 16, bits) - 1;
            }
            for (int y = minY + height - 1; y >= minY; y--) {
                if (!state(x, y, z).isAir()) return y;
            }
            return minY - 1;
        }

        BlockState state(int x, int y, int z) {
            var section = sections.get(y >> 4);
            return section == null ? Blocks.AIR.defaultBlockState() : section.get(x, y, z);
        }
    }

    static int unpack(long[] words, int index, int bits) {
        int perWord = Long.SIZE / bits;
        return (int) ((words[index / perWord] >>> (index % perWord * bits)) & ((1L << bits) - 1));
    }

    void sample(Path regionDirectory, MapArtRaster raster, int minY, int height, int threads) throws Exception {
        var tasks = new ArrayList<Callable<Void>>();
        for (int z = raster.firstChunkZ() >> 5; z <= raster.lastChunkZ() >> 5; z++) {
            for (int x = raster.firstChunkX() >> 5; x <= raster.lastChunkX() >> 5; x++) {
                int regionX = x;
                int regionZ = z;
                tasks.add(() -> {
                    sampleRegion(regionDirectory, raster, minY, height, regionX, regionZ);
                    return null;
                });
            }
        }
        try (var pool = Executors.newFixedThreadPool(threads, Thread.ofPlatform().daemon().name("pmag-anvil-", 0).factory())) {
            for (var job : pool.invokeAll(tasks)) job.get();
        }
    }

    private void sampleRegion(Path directory, MapArtRaster raster, int minY, int height, int rx, int rz) throws Exception {
        int firstX = Math.max(rx << 5, raster.firstChunkX());
        int lastX = Math.min((rx << 5) | 31, raster.lastChunkX());
        int firstZ = Math.max(rz << 5, raster.firstChunkZ());
        int lastZ = Math.min((rz << 5) | 31, raster.lastChunkZ());
        try (var reader = new AnvilReader(directory, rx, rz)) {
            var stateCaches = new HashMap<Integer, Map<Tag, BlockState>>();
            for (int z = firstZ; z <= lastZ; z++) {
                for (int x = firstX; x <= lastX; x++) {
                    if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
                    var nbt = reader.read(x, z);
                    if (nbt == null) continue;
                    int version = NbtUtils.getDataVersion(nbt, -1);
                    var stateCache = stateCaches.computeIfAbsent(version, ignored -> new HashMap<>());
                    var chunk = decode(nbt, minY, height, version, stateCache);
                    var sampler = new ColumnSampler(EmptyBlockGetter.INSTANCE, minY, chunk::state);
                    raster.visitChunk(x, z, (bx, bz, index) -> sampler.sample(raster, bx, bz, index, chunk.top(bx, bz)));
                }
            }
        }
    }

    static BlockState decodeState(Tag encoded, int sourceVersion) {
        int currentVersion = SharedConstants.getCurrentVersion().dataVersion().version();
        var input = new Dynamic<>(NbtOps.INSTANCE, encoded);
        if (sourceVersion < currentVersion && encoded instanceof CompoundTag compound && compound.contains("Name")) {
            // Upgrade the palette entry in memory. The region file and packed block indices stay intact.
            input = DataFixers.getDataFixer().update(References.BLOCK_STATE, input, sourceVersion, currentVersion);
        }
        return BlockState.CODEC.parse(input).getOrThrow();
    }

    private ChunkColumns decode(CompoundTag tag, int minY, int height, int version, Map<Tag, BlockState> stateCache) {
        long[] heights = tag.getCompound("Heightmaps").flatMap(value -> value.getLongArray("WORLD_SURFACE")).orElseGet(() -> new long[0]);
        var sections = new HashMap<Integer, Section>();
        var entries = tag.getListOrEmpty("sections");
        for (int i = 0; i < entries.size(); i++) {
            var entry = entries.getCompoundOrEmpty(i);
            var states = entry.getCompoundOrEmpty("block_states");
            var list = states.getListOrEmpty("palette");
            if (list.isEmpty()) continue;
            BlockState[] palette = new BlockState[list.size()];
            for (int j = 0; j < palette.length; j++) {
                var encoded = list.get(j);
                palette[j] = stateCache.computeIfAbsent(encoded, key -> decodeState(key, version));
            }
            sections.put((int) entry.getByteOr("Y", (byte) 0),
                    new Section(palette, states.getLongArray("data").orElseGet(() -> new long[0])));
        }
        return new ChunkColumns(sections, heights, minY, height);
    }
}
