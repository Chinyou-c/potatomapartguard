package world.potato.mapartguard;

import java.nio.file.Files;
import java.io.IOException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.logging.Level;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import world.potato.mapartguard.apply.ReviewService;
import world.potato.mapartguard.apply.ReviewWebServer;
import world.potato.mapartguard.apply.WebhookNotifier;
import world.potato.mapartguard.archive.ArchiveService;
import world.potato.mapartguard.command.BorderService;
import world.potato.mapartguard.command.PMagCommand;
import world.potato.mapartguard.db.Database;
import world.potato.mapartguard.map.CartographyGuard;
import world.potato.mapartguard.map.MapItems;
import world.potato.mapartguard.map.MapLore;
import world.potato.mapartguard.map.MapPixels;
import world.potato.mapartguard.map.MapWriteGuard;
import world.potato.mapartguard.gui.MapArtGui;
import world.potato.mapartguard.region.ProtectionListener;
import world.potato.mapartguard.render.RenderService;

public final class PotatoMapArtGuard extends JavaPlugin {
    private Database database;
    private ReviewService reviews;
    private RenderService renderer;
    private ArchiveService archives;
    private WebhookNotifier webhook;
    private ReviewWebServer web;
    private BorderService borders;
    private volatile Settings settings;
    private volatile boolean webOnline;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        try {
            settings = loadSettings();
            Files.createDirectories(getDataFolder().toPath());
            database = new Database(getDataFolder().toPath().resolve("database.db"));
            webhook = new WebhookNotifier(this);
            renderer = new RenderService(this, database, getDataFolder().toPath().resolve("applications"), webhook::previewReady);
            var pixels = new MapPixels();
            archives = new ArchiveService(this, database, pixels, renderer);
            reviews = new ReviewService(this, database, archives);
            var mapItems = new MapItems(this, database, pixels, archives);
            var gui = new MapArtGui(this, database, mapItems);
            borders = new BorderService(this);
            var commands = new PMagCommand(this, database, mapItems, reviews, renderer, archives, gui, borders);
            var pmag = java.util.Objects.requireNonNull(getCommand("pmag"));
            pmag.setExecutor(commands);
            pmag.setTabCompleter(commands);
            var manager = getServer().getPluginManager();
            manager.registerEvents(mapItems, this);
            manager.registerEvents(new MapWriteGuard(this, database, archives), this);
            manager.registerEvents(new CartographyGuard(database), this);
            manager.registerEvents(new ProtectionListener(this, database), this);
            manager.registerEvents(commands, this);
            manager.registerEvents(borders, this);
            manager.registerEvents(reviews, this);
            manager.registerEvents(archives, this);
            manager.registerEvents(gui, this);
            restartWeb();
            renderer.resume();
            archives.resume();
            var art = settings.artWorld();
            var artWorld = art.resolve(art.storageName());
            if (artWorld != null) getLogger().info("Map art world: " + artWorld.getKey() + " (" + artWorld.getName() + ")");
            getLogger().info("PotatoMapArtGuard enabled");
        } catch (Exception failure) {
            getLogger().log(Level.SEVERE, "Could not start PotatoMapArtGuard", failure);
            getServer().getPluginManager().disablePlugin(this);
        }
    }

    @Override
    public void onDisable() {
        if (borders != null) borders.close();
        if (web != null) web.close();
        webOnline = false;
        if (renderer != null) renderer.close();
        if (archives != null) archives.close();
        if (webhook != null) webhook.close();
        if (database == null) return;
        try {
            database.close();
        } catch (Exception failure) {
            getLogger().log(Level.SEVERE, "Could not close PotatoMapArtGuard SQLite database", failure);
        }
    }

    public Settings settings() {
        return settings;
    }

    public void refreshSettings() {
        var previous = settings.web();
        reloadConfig();
        settings = loadSettings();
        if (!settings.web().equals(previous) || !webOnline) restartWeb();
    }

    private Settings loadSettings() {
        String token = getConfig().getString("web.token", "");
        if (token.isBlank() || token.equals("change-me")) {
            byte[] random = new byte[32];
            new SecureRandom().nextBytes(random);
            getConfig().set("web.token", Base64.getUrlEncoder().withoutPadding().encodeToString(random));
            saveConfig();
        }
        return Settings.read(getConfig());
    }

    private void restartWeb() {
        if (web != null) web.close();
        web = null;
        webOnline = false;
        var config = settings.web();
        if (!config.enabled()) return;
        try {
            web = new ReviewWebServer(config, database, reviews, renderer, archives, getLogger());
            webOnline = true;
            getLogger().info("Review WebUI listening on " + config.bind() + ":" + config.port());
        } catch (IOException | RuntimeException failure) {
            getLogger().log(Level.WARNING, "Could not start the map art review WebUI", failure);
        }
    }

    public void notifyApplicant(java.util.UUID id) {
        if (reviews != null) reviews.dispatch(id);
    }

    public boolean webOnline() {
        return webOnline;
    }

    public void tell(CommandSender sender, String message) {
        sender.sendMessage(MapLore.COLORS.deserialize(message));
    }

    public void later(Player player, Runnable action) {
        player.getScheduler().run(this, task -> action.run(), null);
    }
}
