package world.potato.mapartguard.render;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.MapColor;

final class ColumnSampler {
    interface BlocksAt {
        BlockState get(int x, int y, int z);
    }

    private final BlockGetter level;
    private final int minY;
    private final BlocksAt blocks;
    private final BlockPos.MutableBlockPos position = new BlockPos.MutableBlockPos();

    ColumnSampler(BlockGetter level, int minY, BlocksAt blocks) {
        this.level = level;
        this.minY = minY;
        this.blocks = blocks;
    }

    void sample(MapArtRaster output, int x, int z, int index, int top) {
        if (top < minY) {
            output.put(index, Blocks.BEDROCK.defaultBlockState().getMapColor(level, BlockPos.ZERO), top + 1, 0);
            return;
        }
        int y = top;
        BlockState state;
        MapColor color;
        do {
            state = blocks.get(x, y, z);
            color = state.getMapColor(level, position.set(x, y, z));
            if (color != MapColor.NONE || y == minY) break;
            y--;
        } while (true);

        int depth = 0;
        var fluid = state.getFluidState();
        if (y > minY && !fluid.isEmpty()) {
            int below = y - 1;
            BlockState lower;
            do {
                lower = blocks.get(x, below--, z);
                depth++;
            } while (below > minY && depth < 10 && !lower.getFluidState().isEmpty());
            if (!state.isFaceSturdy(level, position, Direction.UP)) {
                color = fluid.createLegacyBlock().getMapColor(level, position);
            }
        }
        output.put(index, color, y, depth);
    }
}
