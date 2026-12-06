package world.potato.mapartguard.region;

public record Preview(String state, String image, String thumbnail, Integer width, Integer height,
                      String mode, Long elapsedMillis) {
    public static Preview queued() {
        return new Preview("queued", null, null, null, null, null, null);
    }

    public static Preview failed() {
        return new Preview("failed", null, null, null, null, null, null);
    }

    public boolean ready() {
        return state.equals("ready") && image != null && thumbnail != null;
    }
}
