package world.potato.mapartguard.archive;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import net.minecraft.world.level.chunk.LevelChunk;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.data.BlockData;
import org.bukkit.craftbukkit.block.data.CraftBlockData;
import world.potato.mapartguard.PotatoMapArtGuard;
import world.potato.mapartguard.db.ArchiveStore.Area;

final class BlockStructures {
    private final ChunkWork chunks;

    BlockStructures(PotatoMapArtGuard plugin) {
        chunks = new ChunkWork(plugin);
    }

    byte[] capture(World world, Area area, int limit, int rate) throws Exception {
        var storage = new BoundedBuffer(limit);
        try (var output = new DataOutputStream(new GZIPOutputStream(storage, 16384))) {
            output.writeInt(StructureCodec.MAGIC);
            for (int z = area.bounds().minZ() >> 4; z <= area.bounds().maxZ() >> 4; z++) {
                for (int x = area.bounds().minX() >> 4; x <= area.bounds().maxX() >> 4; x++) {
                    StructureCodec.write(output, chunks.run(world, x, z, false, new Capture(area, x, z, rate)));
                }
            }
            output.writeByte(0);
        } catch (TooLarge skipped) {
            return null;
        }
        return storage.toByteArray();
    }

    long clear(World world, Area area, int rate) throws Exception {
        long cleared = 0;
        for (int z = area.bounds().minZ() >> 4; z <= area.bounds().maxZ() >> 4; z++) {
            for (int x = area.bounds().minX() >> 4; x <= area.bounds().maxX() >> 4; x++) {
                cleared += chunks.run(world, x, z, false, new Clear(world, area, x, z, rate));
            }
        }
        return cleared;
    }

    long restore(World world, Area area, byte[] bytes, int rate) throws Exception {
        if (bytes == null) return 0;
        if (area.minY() < world.getMinHeight() || area.maxY() >= world.getMaxHeight() || area.minY() > area.maxY()) {
            throw new IOException("Archive height range no longer fits the world");
        }
        int capacity = Math.multiplyExact(area.maxY() - area.minY() + 1, 256);
        // Validate the whole stream before changing the first block.
        walkArchive(area, bytes, capacity, columns -> {});
        long[] changed = {0};
        walkArchive(area, bytes, capacity, columns -> changed[0] += chunks.run(world, columns.chunkX(), columns.chunkZ(),
                true, new Restore(world, area, columns, rate)));
        return changed[0];
    }

    @FunctionalInterface
    private interface ArchivedChunk { void accept(StructureCodec.Columns columns) throws Exception; }

    private void walkArchive(Area area, byte[] bytes, int capacity, ArchivedChunk action) throws Exception {
        try (var input = new DataInputStream(new GZIPInputStream(new ByteArrayInputStream(bytes), 16384))) {
            if (input.readInt() != StructureCodec.MAGIC) throw new IOException("Unknown map art archive format");
            StructureCodec.Columns columns;
            int previousZ = Integer.MIN_VALUE;
            int previousX = Integer.MIN_VALUE;
            while ((columns = StructureCodec.read(input, capacity)) != null) {
                int x = columns.chunkX();
                int z = columns.chunkZ();
                var bounds = area.bounds();
                if (x < (bounds.minX() >> 4) || x > (bounds.maxX() >> 4) || z < (bounds.minZ() >> 4) || z > (bounds.maxZ() >> 4)
                        || z < previousZ || z == previousZ && x <= previousX) {
                    throw new IOException("Archive chunk order or bounds are invalid");
                }
                for (int offset : columns.offsets()) {
                    if (!bounds.contains((x << 4) | (offset & 15), (z << 4) | ((offset >> 4) & 15))) {
                        throw new IOException("Archive block lies outside its area");
                    }
                }
                previousZ = z;
                previousX = x;
                action.accept(columns);
            }
            if (input.read() != -1) throw new IOException("Unexpected block archive trailing data");
        }
    }

    private abstract static class Scan<T> implements ChunkWork.Work<T> {
        final Area area;
        final int chunkX;
        final int chunkZ;
        final int capacity;
        private final int rate;
        private int offset;

        Scan(Area area, int chunkX, int chunkZ, int rate) {
            this.area = area;
            this.chunkX = chunkX;
            this.chunkZ = chunkZ;
            this.rate = rate;
            capacity = Math.multiplyExact(area.maxY() - area.minY() + 1, 256);
        }

        @Override
        public boolean slice(LevelChunk chunk) {
            int examined = 0;
            while (offset < capacity && examined < rate) {
                int y = area.minY() + (offset >> 8);
                var section = chunk.getSections()[(y >> 4) - chunk.getMinSectionY()];
                if (section.hasOnlyAir()) {
                    int nextSectionY = ((y >> 4) + 1) << 4;
                    offset = (nextSectionY - area.minY()) << 8;
                    continue;
                }
                int index = offset++;
                examined++;
                int localX = index & 15;
                int localZ = (index >> 4) & 15;
                int x = (chunkX << 4) | localX;
                int z = (chunkZ << 4) | localZ;
                if (!area.bounds().contains(x, z)) continue;
                var state = section.getBlockState(localX, y & 15, localZ);
                if (!state.isAir()) take(index, x, y, z, state);
            }
            return offset >= capacity;
        }

        abstract void take(int offset, int x, int y, int z, net.minecraft.world.level.block.state.BlockState state);
    }

    private static final class Capture extends Scan<StructureCodec.Columns> {
        private final HashMap<net.minecraft.world.level.block.state.BlockState, Integer> known = new HashMap<>();
        private final List<String> palette = new ArrayList<>();
        private int[] offsets;
        private int[] indexes;
        private int count;

        Capture(Area area, int x, int z, int rate) {
            super(area, x, z, rate);
        }

        @Override
        void take(int offset, int x, int y, int z, net.minecraft.world.level.block.state.BlockState state) {
            if (offsets == null) {
                offsets = new int[Math.min(4096, capacity)];
                indexes = new int[offsets.length];
            } else if (count == offsets.length) {
                int size = Math.min(capacity, count * 2);
                offsets = java.util.Arrays.copyOf(offsets, size);
                indexes = java.util.Arrays.copyOf(indexes, size);
            }
            offsets[count] = offset;
            indexes[count++] = known.computeIfAbsent(state, key -> {
                palette.add(CraftBlockData.createData(key).getAsString());
                return palette.size() - 1;
            });
        }

        @Override
        public StructureCodec.Columns result() {
            return new StructureCodec.Columns(chunkX, chunkZ, palette, offsets, indexes, count);
        }
    }

    private static final class Clear extends Scan<Long> {
        private final World world;
        private long count;

        Clear(World world, Area area, int x, int z, int rate) {
            super(area, x, z, rate);
            this.world = world;
        }

        @Override
        void take(int offset, int x, int y, int z, net.minecraft.world.level.block.state.BlockState state) {
            world.getBlockAt(x, y, z).setType(Material.AIR, false);
            count++;
        }

        @Override
        public Long result() { return count; }
    }

    private static final class Restore implements ChunkWork.Work<Long> {
        private final World world;
        private final Area area;
        private final StructureCodec.Columns columns;
        private final int rate;
        private BlockData[] palette;
        private int index;
        private long count;

        Restore(World world, Area area, StructureCodec.Columns columns, int rate) {
            this.world = world;
            this.area = area;
            this.columns = columns;
            this.rate = rate;
        }

        @Override
        public boolean slice(LevelChunk chunk) {
            if (palette == null) palette = columns.palette().stream().map(Bukkit::createBlockData).toArray(BlockData[]::new);
            int end = Math.min(columns.count(), index + rate);
            while (index < end) {
                int offset = columns.offsets()[index];
                BlockData wanted = palette[columns.states()[index++]];
                int x = (columns.chunkX() << 4) | (offset & 15);
                int y = area.minY() + (offset >> 8);
                int z = (columns.chunkZ() << 4) | ((offset >> 4) & 15);
                var block = world.getBlockAt(x, y, z);
                if (!block.getBlockData().equals(wanted)) {
                    block.setBlockData(wanted, false);
                    count++;
                }
            }
            return index == columns.count();
        }

        @Override
        public Long result() { return count; }
    }

    private static final class TooLarge extends RuntimeException {}

    private static final class BoundedBuffer extends ByteArrayOutputStream {
        private final int limit;

        BoundedBuffer(int limit) { this.limit = limit; }

        @Override
        public synchronized void write(byte[] bytes, int offset, int length) {
            if (count + length > limit) throw new TooLarge();
            super.write(bytes, offset, length);
        }

        @Override
        public synchronized void write(int value) {
            if (count == limit) throw new TooLarge();
            super.write(value);
        }
    }
}
