package world.potato.mapartguard.map;

import java.util.List;
import java.util.function.Predicate;
import world.potato.mapartguard.region.Application;
import world.potato.mapartguard.region.Bounds;

public final class MapWritePolicy {
    public enum Result { ALLOW, UNAUTHORIZED, UNSUBMITTED, PENDING, REJECTED }

    private MapWritePolicy() {}

    public static Bounds coverage(int x, int z) {
        int minX = (Math.floorDiv(x + 64, 128) << 7) - 64;
        int minZ = (Math.floorDiv(z + 64, 128) << 7) - 64;
        return new Bounds(minX, minZ, minX + 127, minZ + 127);
    }

    public static Result decide(Bounds bounds, List<Application> apps, Predicate<Application> canUse,
                                java.util.function.LongPredicate destroying) {
        Result result = Result.ALLOW;
        for (int z = bounds.minZ(); z <= bounds.maxZ(); z += 16) {
            for (int x = bounds.minX(); x <= bounds.maxX(); x += 16) {
                boolean covered = false;
                for (var app : apps) {
                    if (!app.bounds().contains(x, z)) continue;
                    if (app.status().equals("rejected") || destroying.test(app.id())) return Result.REJECTED;
                    if (app.status().equals("pending")) result = Result.PENDING;
                    covered = true;
                    if (!canUse.test(app) && result.ordinal() < Result.UNAUTHORIZED.ordinal()) result = Result.UNAUTHORIZED;
                }
                if (!covered && result.ordinal() < Result.UNSUBMITTED.ordinal()) result = Result.UNSUBMITTED;
            }
        }
        return result;
    }
}
