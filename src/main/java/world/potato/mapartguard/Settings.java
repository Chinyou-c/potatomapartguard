package world.potato.mapartguard;

import java.util.List;
import java.util.Map;
import org.bukkit.configuration.file.FileConfiguration;

public record Settings(
        ArtWorld artWorld, int maxSelectionSide, int maxRegions, int maxTrusts, int maxCopies, boolean requireEmptyMaps,
        boolean archiveEnabled, String brand, String originalTag, String copyTag,
        List<String> lore, Map<String, String> messages, Render render, Web web, Webhook webhook,
        Archive archive, Destroy destroy, MapWrite mapWrite, Border border, Gui gui, Protection protection,
        boolean autoGenerateMaps, boolean allowOverlap) {

    public record Render(String mode, int maxLiveChunks, int maxImageSize, int thumbnailSize, int threads) {}
    public record Web(boolean enabled, String bind, int port, String token, String publicUrl, boolean legacyQueryAuth) {
        public String baseUrl() {
            return publicUrl.isBlank() ? "http://127.0.0.1:" + port : publicUrl.replaceAll("/+$", "");
        }
    }
    public record Webhook(String url, String secret, boolean includeImage) {}
    public record Archive(int maxBytes, boolean restoreOnStart) {}
    public record Destroy(int blocksPerTick, Integer minY, Integer maxY) {}
    public record MapWrite(boolean enabled, boolean allowApproved, String unsubmitted, String pending, String rejected,
                           String unauthorized, String disabled) {}
    public record Border(int originX, int originZ) {}
    public record InstructionBook(String title, List<String> lines) {}
    public record Gui(String title, int pageSize, String own, String others, String help, List<InstructionBook> instructions,
                      boolean textured, String trMenuReturnMenu) {}
    public record Protection(boolean fire, boolean buckets, boolean entities, boolean pistons) {}

    public static Settings read(FileConfiguration config) {
        var texts = new java.util.HashMap<String, String>();
        if (config.getDefaults() != null) readMessages(config.getDefaults(), texts);
        readMessages(config, texts);
        int maxRegions = config.getInt("apply.max-per-player", 20);
        return new Settings(
                ArtWorld.configured(config.getString("map-art-world", "art")),
                Math.clamp(config.getInt("apply.max-blocks", 4096), 16, 16384),
                maxRegions == 0 ? 0 : Math.max(1, maxRegions),
                Math.max(1, config.getInt("trust.max-per-player", 10)),
                Math.clamp(config.getInt("copy.max-count", 64), 1, 2304),
                config.getBoolean("copy.require-empty-maps", true),
                config.getBoolean("archive.enabled", true),
                config.getString("brand", "PotatoMapArtGuard"),
                config.getString("lore.original-tag", "§d受版权保护 · 原版"),
                config.getString("lore.copy-tag", "§d受版权保护 · 副本"),
                List.copyOf(config.getStringList("lore.lines")), Map.copyOf(texts),
                new Render(config.getString("render.mode", "auto"), Math.max(1, config.getInt("render.max-live-chunks", 1024)),
                        Math.clamp(config.getInt("render.max-image-size", 4096), 16, 4096),
                        Math.clamp(config.getInt("render.thumbnail-size", 512), 16, 1024),
                        Math.clamp(config.getInt("render.threads", 8), 1, 16)),
                new Web(config.getBoolean("web.enabled", true), config.getString("web.bind", "127.0.0.1"),
                        Math.clamp(config.getInt("web.port", 8722), 1, 65535), config.getString("web.token", ""),
                        config.getString("web.public-url", ""), config.getBoolean("web.legacy-query-auth", false)),
                new Webhook(config.getString("qq.webhook-url", ""), config.getString("qq.webhook-secret", ""),
                        config.getBoolean("qq.include-image-base64", false)),
                new Archive(Math.clamp(config.getInt("archive.max-bytes", 20000000), 1024, 128 * 1024 * 1024),
                        config.getBoolean("archive.auto-restore-on-start", true)),
                new Destroy(Math.clamp(config.getInt("destroy.blocks-per-tick", 20000), 1, 20000),
                        coordinate(config.get("destroy.y-min")), coordinate(config.get("destroy.y-max"))),
                new MapWrite(config.getBoolean("map-write-guard.enabled", true),
                        config.getBoolean("map-write-guard.allow-create-in-approved", true),
                        config.getString("map-write-guard.messages.unsubmitted", "该地图画未提交审核！请在地图画的两个对角，依次输入 /pmag pos1、/pmag pos2 来提交审核！"),
                        config.getString("map-write-guard.messages.pending", "该地图画申请中！请耐心等待OP审核，如果长时间申请未通过请联系OP！"),
                        config.getString("map-write-guard.messages.rejected", "该地图画未通过审核！请联系OP处理！"),
                        config.getString("map-write-guard.messages.unauthorized", "该地图画已受保护，只有作者和信任玩家可以创建地图"),
                        config.getString("map-write-guard.messages.disabled", "当前只能由插件生成地图，请联系 OP。")),
                new Border(config.getInt("border.origin-x", -64), config.getInt("border.origin-z", -64)),
                new Gui(config.getString("gui.title", "地图画中心"), Math.clamp(config.getInt("gui.page-size", 45), 1, 45),
                        config.getString("gui.material-own", "FILLED_MAP"), config.getString("gui.material-others", "PLAYER_HEAD"),
                        config.getString("gui.material-help", "WRITABLE_BOOK"), List.of(
                                instructionBook(config, "submit", "提交审核"),
                                instructionBook(config, "create", "制作地图"),
                                instructionBook(config, "copy", "复制地图"),
                                instructionBook(config, "trust", "协作与信任"),
                                instructionBook(config, "prohibited", "严禁内容")),
                        config.getBoolean("gui.textured", false), config.getString("gui.trmenu-return-menu", "").strip()),
                new Protection(config.getBoolean("protect-fire", true), config.getBoolean("protect-buckets", true),
                        config.getBoolean("protect-entities", true), config.getBoolean("protect-pistons", true)),
                config.getBoolean("apply.auto-generate-maps", false), config.getBoolean("apply.allow-overlap", false));
    }

    private static InstructionBook instructionBook(FileConfiguration config, String key, String title) {
        return new InstructionBook(title, List.copyOf(config.getStringList("gui.instruction-books." + key)));
    }

    private static Integer coordinate(Object value) {
        if (value instanceof Number number) return number.intValue();
        if (value instanceof String text) {
            try { return Integer.valueOf(text); } catch (NumberFormatException symbolic) { return null; }
        }
        return null;
    }

    private static void readMessages(org.bukkit.configuration.Configuration configuration, Map<String, String> target) {
        var messages = configuration.getConfigurationSection("messages");
        if (messages == null) return;
        for (String key : messages.getKeys(false)) {
            String text = messages.getString(key);
            if (text != null) target.put(key, text);
        }
    }

    public String message(String key) {
        return messages.getOrDefault(key, key);
    }
}
