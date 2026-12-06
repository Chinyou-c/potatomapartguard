package world.potato.mapartguard.region;

import java.util.UUID;

public record Application(long id, UUID owner, String applicantName, String world, Bounds bounds,
                          int x, int y, int z, String status, long appliedAt, Preview preview,
                          String displayName, Long reviewedAt, String reviewer, String reviewNote) {
    public boolean protects() {
        return switch (status) {
            case "pending", "approved", "rejected" -> true;
            default -> false;
        };
    }

    public Application withPreview(Preview updated) {
        return new Application(id, owner, applicantName, world, bounds, x, y, z, status, appliedAt,
                updated, displayName, reviewedAt, reviewer, reviewNote);
    }

    public Application reviewed(String state, long time, String by, String note) {
        return new Application(id, owner, applicantName, world, bounds, x, y, z, state, appliedAt,
                preview, displayName, time, by, note);
    }

    public Application named(String name) {
        return new Application(id, owner, applicantName, world, bounds, x, y, z, status, appliedAt,
                preview, name, reviewedAt, reviewer, reviewNote);
    }
}
