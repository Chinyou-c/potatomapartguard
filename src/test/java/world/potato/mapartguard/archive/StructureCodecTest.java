package world.potato.mapartguard.archive;

import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.List;
import org.junit.jupiter.api.Test;

class StructureCodecTest {
    @Test
    void preservesNegativeChunksAndBlockStateProperties() throws Exception {
        var buffer = new ByteArrayOutputStream();
        var output = new DataOutputStream(buffer);
        var original = new StructureCodec.Columns(-8, -1, List.of("minecraft:oak_log[axis=x]", "minecraft:white_wool"),
                new int[]{5, 16770}, new int[]{0, 1}, 2);
        StructureCodec.write(output, original);
        output.writeByte(0);
        var input = new DataInputStream(new ByteArrayInputStream(buffer.toByteArray()));
        var decoded = StructureCodec.read(input, 256 * 384);
        assertEquals(-8, decoded.chunkX());
        assertEquals(-1, decoded.chunkZ());
        assertEquals(original.palette(), decoded.palette());
        assertArrayEquals(original.offsets(), decoded.offsets());
        assertArrayEquals(original.states(), decoded.states());
        assertNull(StructureCodec.read(input, 256 * 384));
        assertThrows(IOException.class, () -> StructureCodec.read(
                new DataInputStream(new ByteArrayInputStream(buffer.toByteArray())), 256));
    }
}
