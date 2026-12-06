package world.potato.mapartguard.render;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.world.level.chunk.storage.RegionFileVersion;

final class AnvilReader implements AutoCloseable {
    private static final int SECTOR_BYTES = 4096;
    private static final long MAX_NBT_BYTES = 32L * 1024 * 1024;
    private final Path directory;
    private final RandomAccessFile file;

    AnvilReader(Path directory, int regionX, int regionZ) throws IOException {
        this.directory = directory;
        Path path = directory.resolve("r." + regionX + "." + regionZ + ".mca");
        file = Files.exists(path) ? new RandomAccessFile(path.toFile(), "r") : null;
    }

    CompoundTag read(int x, int z) throws IOException {
        if (file == null || file.length() < 2 * SECTOR_BYTES) return null;
        long entry = 4L * ((x & 31) + (z & 31) * 32);
        file.seek(entry);
        int location = file.readInt();
        if (location == 0) return null;
        int sector = location >>> 8;
        int sectors = location & 255;
        long start = (long) sector * SECTOR_BYTES;
        if (sector < 2 || sectors == 0 || start + 5 > file.length()) {
            throw new IOException("Invalid region entry at " + x + "," + z);
        }
        file.seek(start);
        int length = file.readInt();
        int marker = file.readUnsignedByte();
        boolean external = (marker & 128) != 0;
        if (length < 1 || length > sectors * SECTOR_BYTES - 4 || start + 4 + length > file.length()
                || external && length != 1) {
            throw new IOException("Invalid region chunk length at " + x + "," + z);
        }
        var format = RegionFileVersion.fromId(marker & 127);
        if (format == null || format == RegionFileVersion.VERSION_CUSTOM) {
            throw new IOException("Unsupported region chunk compression at " + x + "," + z);
        }
        byte[] bytes;
        if (external) {
            Path path = directory.resolve("c." + x + "." + z + ".mcc");
            if (Files.size(path) > MAX_NBT_BYTES) throw new IOException("External chunk is too large at " + x + "," + z);
            bytes = Files.readAllBytes(path);
        } else {
            bytes = new byte[length - 1];
            file.readFully(bytes);
        }
        file.seek(entry);
        if (file.readInt() != location) throw new IOException("Region changed while reading " + x + "," + z);
        try (var decoded = new DataInputStream(format.wrap(new ByteArrayInputStream(bytes)))) {
            var result = NbtIo.read(decoded, NbtAccounter.create(MAX_NBT_BYTES));
            if (result.getIntOr("xPos", x) != x || result.getIntOr("zPos", z) != z) {
                throw new IOException("Region chunk coordinates do not match " + x + "," + z);
            }
            return result;
        }
    }

    @Override
    public void close() throws IOException {
        if (file != null) file.close();
    }
}
