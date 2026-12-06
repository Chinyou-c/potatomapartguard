package world.potato.mapartguard.render;

import java.awt.image.BufferedImage;
import net.minecraft.world.level.material.MapColor;
import net.minecraft.world.level.material.MapColor.Brightness;
import world.potato.mapartguard.region.Bounds;

final class MapArtRaster {
    interface Columns {
        void sample(int x, int z, int index);
    }
    interface Pixels {
        void set(int x, int z, byte packed);
    }

    private final Bounds bounds;
    private final int step;
    private final int width;
    private final int height;
    private final int[] elevations;
    private final byte[] colors;
    private final byte[] depths;

    MapArtRaster(Bounds bounds, int limit) {
        this.bounds = bounds;
        step = Math.toIntExact(Math.ceilDiv(Math.max(bounds.width(), bounds.length()), limit));
        width = Math.toIntExact(Math.ceilDiv(bounds.width(), step));
        height = Math.toIntExact(Math.ceilDiv(bounds.length(), step));
        int count = width * (height + 1);
        elevations = new int[count];
        colors = new byte[count];
        depths = new byte[count];
    }

    int firstChunkX() { return bounds.minX() >> 4; }
    int lastChunkX() { return bounds.maxX() >> 4; }
    int firstChunkZ() { return (bounds.minZ() - 1) >> 4; }
    int lastChunkZ() { return bounds.maxZ() >> 4; }

    void visitChunk(int chunkX, int chunkZ, Columns columns) {
        int minX = Math.max(chunkX << 4, bounds.minX());
        int maxX = Math.min((chunkX << 4) | 15, bounds.maxX());
        int minZ = Math.max(chunkZ << 4, bounds.minZ());
        int maxZ = Math.min((chunkZ << 4) | 15, bounds.maxZ());
        int northZ = bounds.minZ() - 1;
        int firstX = bounds.minX() + Math.ceilDiv(minX - bounds.minX(), step) * step;
        for (int x = firstX; x <= maxX; x += step) {
            int column = (x - bounds.minX()) / step;
            if (chunkZ == northZ >> 4) columns.sample(x, northZ, column);
            for (int z = bounds.minZ() + Math.ceilDiv(minZ - bounds.minZ(), step) * step; z <= maxZ; z += step) {
                int row = ((z - bounds.minZ()) / step) + 1;
                columns.sample(x, z, row * width + column);
            }
        }
    }

    void put(int index, MapColor color, int elevation, int depth) {
        colors[index] = (byte) color.id;
        elevations[index] = elevation;
        depths[index] = (byte) Math.min(10, depth);
    }

    BufferedImage image() {
        var image = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        render((x, z, pixel) -> image.setRGB(x, z, MapColor.getColorFromPackedId(Byte.toUnsignedInt(pixel))));
        return image;
    }

    byte[] mapPixels() {
        if (width > 128 || height > 128 || step != 1) throw new IllegalStateException("Expected one unscaled map tile");
        byte[] data = new byte[16384];
        render((x, z, pixel) -> data[z * 128 + x] = pixel);
        return data;
    }

    private void render(Pixels output) {
        boolean found = false;
        for (int x = 0; x < width; x++) {
            int previous = elevations[x];
            for (int z = 0; z < height; z++) {
                int index = (z + 1) * width + x;
                if (colors[index] == 0) continue;
                MapColor color = MapColor.byId(Byte.toUnsignedInt(colors[index]));
                int parity = ((bounds.minX() + bounds.minZ()) + (x + z) * step) & 1;
                int elevation = elevations[index];
                output.set(x, z, color.getPackedId(brightness(color == MapColor.WATER, elevation - previous, depths[index], parity)));
                previous = elevation;
                found = true;
            }
        }
        if (!found) throw new IllegalStateException("No map-colored blocks were found in the selected area");
    }

    static Brightness brightness(boolean water, int rise, int depth, int parity) {
        if (water) {
            double value = depth * 0.1 + parity * 0.2;
            return value < 0.5 ? Brightness.HIGH : value > 0.9 ? Brightness.LOW : Brightness.NORMAL;
        }
        double value = rise + (parity - 0.5) * 0.4;
        return value > 0.6 ? Brightness.HIGH : value < -0.6 ? Brightness.LOW : Brightness.NORMAL;
    }
}
