package world.potato.mapartguard.region;

public record Bounds(int minX, int minZ, int maxX, int maxZ) {
    public static Bounds aligned(int x1, int z1, int x2, int z2) {
        return new Bounds(
                Math.min(x1, x2) & ~15, Math.min(z1, z2) & ~15,
                Math.max(x1, x2) | 15, Math.max(z1, z2) | 15);
    }

    public long width() {
        return (long) maxX - minX + 1;
    }

    public long length() {
        return (long) maxZ - minZ + 1;
    }

    public boolean contains(int x, int z) {
        return x >= minX && x <= maxX && z >= minZ && z <= maxZ;
    }

    public boolean intersects(Bounds other) {
        return minX <= other.maxX && maxX >= other.minX && minZ <= other.maxZ && maxZ >= other.minZ;
    }
}
