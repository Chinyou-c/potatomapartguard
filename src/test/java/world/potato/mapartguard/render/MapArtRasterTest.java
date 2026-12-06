package world.potato.mapartguard.render;

import static org.junit.jupiter.api.Assertions.*;

import net.minecraft.world.level.material.MapColor;
import net.minecraft.world.level.material.MapColor.Brightness;
import org.junit.jupiter.api.Test;
import world.potato.mapartguard.region.Bounds;

class MapArtRasterTest {
    @Test
    void computesMapColorsAcrossNegativeChunkEdgesAndNorthHalo() {
        var raster = new MapArtRaster(Bounds.aligned(-1, -1, -1, -1), 512);
        raster.visitChunk(-1, -2, (x, z, index) -> raster.put(index, MapColor.GRASS, 64, 0));
        raster.visitChunk(-1, -1, (x, z, index) -> raster.put(index, MapColor.GRASS, z == -16 && x == -15 ? 65 : 64, 0));
        var image = raster.image();
        assertEquals(16, image.getWidth());
        assertEquals(16, image.getHeight());
        assertEquals(0xff6d9930, image.getRGB(0, 0));
        assertEquals(0xff7fb238, image.getRGB(1, 0));
        assertEquals(0xff597d27, image.getRGB(1, 1));
    }

    @Test
    void usesWaterDepthThresholdsAndPaddedAnvilWords() {
        assertEquals(Brightness.HIGH, MapArtRaster.brightness(true, 99, 4, 0));
        assertEquals(Brightness.NORMAL, MapArtRaster.brightness(true, 99, 4, 1));
        assertEquals(Brightness.LOW, MapArtRaster.brightness(true, 99, 10, 0));
        long[] words = { 412L << 54, 91L };
        assertEquals(412, RegionFileSampler.unpack(words, 6, 9));
        assertEquals(91, RegionFileSampler.unpack(words, 7, 9));
    }
}
