package world.potato.mapartguard.archive;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.List;

final class StructureCodec {
    static final int MAGIC = 0x504D4101;

    record Columns(int chunkX, int chunkZ, List<String> palette, int[] offsets, int[] states, int count) {}

    static void write(DataOutputStream output, Columns blocks) throws IOException {
        if (blocks.count() == 0) return;
        output.writeByte(1);
        output.writeInt(blocks.chunkX());
        output.writeInt(blocks.chunkZ());
        output.writeInt(blocks.palette().size());
        for (String state : blocks.palette()) output.writeUTF(state);
        output.writeInt(blocks.count());
        for (int index = 0; index < blocks.count(); index++) {
            output.writeInt(blocks.offsets()[index]);
            output.writeInt(blocks.states()[index]);
        }
    }

    static Columns read(DataInputStream input, int maxBlocks) throws IOException {
        int marker = input.readUnsignedByte();
        if (marker == 0) return null;
        if (marker != 1) throw new IOException("Invalid block archive marker");
        int x = input.readInt();
        int z = input.readInt();
        int entries = input.readInt();
        if (entries < 1 || entries > maxBlocks) throw new IOException("Invalid block palette size");
        var palette = new java.util.ArrayList<String>(entries);
        for (int index = 0; index < entries; index++) palette.add(input.readUTF());
        int count = input.readInt();
        if (count < 1 || count > maxBlocks) throw new IOException("Invalid archived block count");
        int[] offsets = new int[count];
        int[] states = new int[count];
        int prior = -1;
        for (int index = 0; index < count; index++) {
            int offset = input.readInt();
            int state = input.readInt();
            if (offset <= prior || offset >= maxBlocks || state < 0 || state >= entries) {
                throw new IOException("Invalid archived block coordinate or state");
            }
            offsets[index] = prior = offset;
            states[index] = state;
        }
        return new Columns(x, z, List.copyOf(palette), offsets, states, count);
    }
}
