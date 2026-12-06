package world.potato.mapartguard.render;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import net.minecraft.SharedConstants;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.StringTag;
import net.minecraft.server.Bootstrap;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class RegionFileSamplerTest {
    @BeforeAll
    static void bootstrapMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void readsMigratedPaletteAndPreservesBlockProperties() {
        var legacy = new CompoundTag();
        legacy.putString("Name", "minecraft:oak_log");
        var properties = new CompoundTag();
        properties.putString("axis", "x");
        legacy.put("Properties", properties);

        var actual = RegionFileSampler.decodeState(legacy, 3955);
        var expected = Blocks.OAK_LOG.defaultBlockState().setValue(BlockStateProperties.AXIS, Direction.Axis.X);
        assertEquals(expected, actual);
        assertFalse(legacy.contains("id"));
        assertEquals(expected, RegionFileSampler.decodeState(NbtUtils.writeBlockState(expected),
                SharedConstants.getCurrentVersion().dataVersion().version()));
        assertEquals(Blocks.GLASS.defaultBlockState(), RegionFileSampler.decodeState(StringTag.valueOf("minecraft:glass"),
                SharedConstants.getCurrentVersion().dataVersion().version()));
    }
}
