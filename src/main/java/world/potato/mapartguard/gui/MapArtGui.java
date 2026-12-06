package world.potato.mapartguard.gui;

import static world.potato.mapartguard.gui.MapArtLayout.Button.*;

import io.papermc.paper.event.player.AsyncChatEvent;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.logging.Level;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Sound;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.SkullMeta;
import world.potato.mapartguard.PotatoMapArtGuard;
import world.potato.mapartguard.command.PMagCommand;
import world.potato.mapartguard.db.Database;
import world.potato.mapartguard.map.MapItems;
import world.potato.mapartguard.gui.MapArtLayout.Button;
import world.potato.mapartguard.gui.MapArtLayout.Face;
import world.potato.mapartguard.region.Application;

public final class MapArtGui implements Listener {
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
            .withZone(ZoneId.systemDefault());
    private static final LegacyComponentSerializer COLORS = LegacyComponentSerializer.legacyAmpersand();
    private static final String USE = "potatomapartguard.use";
    private static final String HELP_TITLE = "说明与帮助";
    private static final Key SPACING_FONT = Key.key("potatomapart", "spacing");
    private static final Key UI_FONT = Key.key("potatomapart", "gui");
    private static final NamespacedKey BLANK_MODEL = new NamespacedKey("potatomapart", "blank");
    private static final List<Button> GUIDE_SECTIONS = List.of(
            GUIDE_SUBMIT, GUIDE_CREATE, GUIDE_COPY, GUIDE_TRUST, GUIDE_RULES);
    private final PotatoMapArtGuard plugin;
    private final Database db;
    private final MapItems maps;
    private final ConcurrentHashMap<UUID, Input> inputs = new ConcurrentHashMap<>();

    private record Input(Consumer<String> handle, Runnable back) {}

    private static final class Menu implements InventoryHolder {
        private final Inventory inventory;
        private final UUID player;
        private final Runnable[] actions;
        private final boolean textured;

        Menu(Player player, Component title, boolean textured) {
            this.player = player.getUniqueId();
            this.textured = textured;
            actions = new Runnable[54];
            inventory = Bukkit.createInventory(this, actions.length, title);
        }

        void set(int slot, ItemStack item, Runnable action) {
            inventory.setItem(slot, item);
            actions[slot] = action;
        }

        void card(Button area, ItemStack item, Runnable action) {
            if (!textured) {
                set(area.slot + (area.rows - 1) / 2 * 9 + (area.width - 1) / 2, item, action);
                return;
            }
            item.setType(Material.PAPER);
            item.editMeta(meta -> meta.setItemModel(BLANK_MODEL));
            for (int row = 0; row < area.rows; row++) {
                for (int column = 0; column < area.width; column++) {
                    set(area.slot + row * 9 + column, item, action);
                }
            }
        }

        @Override
        public Inventory getInventory() { return inventory; }
    }

    public MapArtGui(PotatoMapArtGuard plugin, Database db, MapItems maps) {
        this.plugin = plugin;
        this.db = db;
        this.maps = maps;
    }

    public void open(Player player) {
        cancel(player);
        var options = plugin.settings().gui();
        var menu = menu(player, Face.HOME, options.title(), false);
        menu.card(OWN, item(material(options.own(), Material.FILLED_MAP), "我的地图画",
                hint("查看自己的作品、审核进度和坐标")),
                () -> works(player, player.getUniqueId(), 0, () -> open(player)));
        menu.card(SHARED, item(material(options.others(), Material.PLAYER_HEAD), "共享地图画",
                hint("查看已信任你的作者及其作品")), () -> authors(player, 0));
        menu.card(TRUSTED, item(Material.SHIELD, "信任列表",
                hint("查看你已授权的玩家，或取消信任")), () -> trusted(player, 0));
        menu.card(ADD_TRUST, item(Material.EMERALD, "添加信任",
                hint("在聊天栏输入要授权的玩家 ID")), () -> read(player, "请输入要信任的玩家 ID",
                () -> open(player), name -> trust(player, name, true, () -> open(player))));
        menu.card(GUIDE, item(material(options.help(), Material.WRITABLE_BOOK), HELP_TITLE,
                hint("查看审核、拍图、复制和协作规则")), () -> instructions(player));
        commands(menu, player);
        if (menu.textured || !options.trMenuReturnMenu().isEmpty()) {
            menu.card(WORLD_BACK, item(Material.ARROW, "返回世界传送"), () -> backToWorlds(player));
        }
        close(menu, CLOSE, player);
        player.openInventory(menu.inventory);
    }

    private void works(Player player, UUID owner, int page, Runnable back) {
        if (!db.authorized(owner, player.getUniqueId())) {
            plugin.tell(player, "你已没有权限查看这位作者的地图画。");
            open(player);
            return;
        }
        var apps = db.applications().reversed().stream().filter(app -> app.owner().equals(owner)).toList();
        boolean own = owner.equals(player.getUniqueId());
        String title = own ? "我的地图画" : playerName(owner) + " 的地图画";
        var menu = paged(player, own ? Face.OWN : Face.SHARED, title, page, apps.size(),
                index -> works(player, owner, index, back), back);
        fill(menu, apps, page, (slot, app) -> menu.set(slot, item(Material.FILLED_MAP, title(app),
                Component.text(status(app.status()), color(app.status())), Component.text(app.world() + " · " + coordinates(app), NamedTextColor.GRAY)),
                () -> detail(player, app.id(), () -> works(player, owner, page, back))));
        if (apps.isEmpty() && !menu.textured) menu.set(22, item(Material.PAPER, "暂无地图画申请"), null);
        player.openInventory(menu.inventory);
    }

    private void authors(Player player, int page) {
        var authors = db.trusting(player.getUniqueId()).stream().sorted(java.util.Comparator.comparing(this::playerName)).toList();
        var menu = paged(player, Face.AUTHORS, "共享地图画", page, authors.size(),
                index -> authors(player, index), () -> open(player));
        fill(menu, authors, page, (slot, owner) -> menu.set(slot, head(owner, playerName(owner), Component.text("查看该作者的作品")),
                () -> works(player, owner, 0, () -> authors(player, page))));
        if (authors.isEmpty() && !menu.textured) menu.set(22, item(Material.PAPER, "暂无信任你的作者"), null);
        player.openInventory(menu.inventory);
    }

    private void detail(Player player, long id, Runnable back) {
        var app = db.application(id);
        if (app == null || !db.authorized(app.owner(), player.getUniqueId())) {
            plugin.tell(player, "该申请不存在或你没有查看权限。");
            open(player);
            return;
        }
        boolean own = app.owner().equals(player.getUniqueId());
        var menu = menu(player, own ? Face.DETAIL_OWNER : Face.DETAIL_SHARED, title(app), false);
        menu.card(WORK_INFO, item(Material.WRITABLE_BOOK, title(app),
                hint("作者  " + app.applicantName()),
                Component.text("审核状态  ", NamedTextColor.GRAY).append(Component.text(status(app.status()), color(app.status()))),
                hint("提交于  " + when(app.appliedAt())),
                hint(app.world() + "  " + coordinates(app))), null);
        menu.card(own ? TELEPORT_OWNER : TELEPORT_SHARED, item(Material.COMPASS, "传送到作品",
                hint(app.world() + "  " + coordinates(app))), () -> teleport(player, id));
        if (own) {
            Runnable reopen = () -> detail(player, id, back);
            menu.card(RENAME, item(Material.NAME_TAG, "重命名", hint("在聊天栏输入新的作品名称")),
                    () -> read(player, "请输入新的作品名称", reopen,
                            name -> rename(player, id, name, reopen)));
        }
        footer(menu, player, back);
        player.openInventory(menu.inventory);
    }

    private void trusted(Player player, int page) {
        var entries = db.trustDetails(player.getUniqueId());
        var menu = paged(player, Face.TRUSTED, "信任列表", page, entries.size(),
                index -> trusted(player, index), () -> open(player));
        fill(menu, entries, page, (slot, entry) -> {
            UUID id = entry.player();
            String name = entry.name() == null ? playerName(id) : entry.name();
            boolean online = Bukkit.getPlayer(id) != null;
            menu.set(slot, head(id, name, Component.text(online ? "在线" : "离线", online ? NamedTextColor.GREEN : NamedTextColor.GRAY),
                    hint("信任于 " + when(entry.createdAt())), hint("点击管理此玩家的信任")),
                    () -> confirm(player, entry, name, page));
        });
        if (entries.isEmpty() && !menu.textured) menu.set(22, item(Material.PAPER, "你还没有信任任何玩家",
                Component.text("返回主菜单点击「添加信任」", NamedTextColor.GRAY)), null);
        player.openInventory(menu.inventory);
    }

    private void confirm(Player player, Database.Trust entry, String name, int page) {
        var menu = menu(player, Face.TRUST_CONFIRM, "取消信任", false);
        Runnable back = () -> trusted(player, page);
        menu.set(4, head(entry.player(), name, hint("确认取消对该玩家的信任？")), null);
        menu.card(KEEP_TRUST, item(Material.LIME_WOOL, "保留信任"), back);
        menu.card(REVOKE_TRUST, item(Material.RED_WOOL, "取消信任", hint("收回对 " + name + " 的授权")),
                () -> changeTrust(player, entry.player(), name, false, back));
        footer(menu, player, back);
        player.openInventory(menu.inventory);
    }

    private void instructions(Player player) {
        var options = plugin.settings().gui();
        var menu = menu(player, Face.INSTRUCTIONS, HELP_TITLE, false);
        var bookMaterial = material(options.help(), Material.WRITABLE_BOOK);
        for (int index = 0; index < GUIDE_SECTIONS.size(); index++) {
            var book = options.instructions().get(index);
            var text = book.lines().stream().map(COLORS::deserialize).toArray(Component[]::new);
            menu.card(GUIDE_SECTIONS.get(index), item(bookMaterial, book.title(), text),
                    () -> showText(player, book.title(), text));
        }
        commands(menu, player);
        footer(menu, player, () -> open(player));
        player.openInventory(menu.inventory);
    }

    private Menu menu(Player player, Face face, String label, boolean empty) {
        boolean textured = plugin.settings().gui().textured()
                && player.hasResourcePack() && Bukkit.getPluginManager().isPluginEnabled("CraftEngine");
        Component title = textured ? Component.text("a", NamedTextColor.WHITE).font(SPACING_FONT)
                .append(Component.text(String.valueOf(empty ? face.emptyGlyph : face.glyph), NamedTextColor.WHITE).font(UI_FONT))
                : Component.text(label);
        return new Menu(player, title, textured);
    }

    private void close(Menu menu, Button button, Player player) {
        menu.card(button, item(Material.BARRIER, "关闭"), player::closeInventory);
    }

    private void footer(Menu menu, Player player, Runnable back) {
        menu.card(BACK, item(Material.ARROW, "返回"), back);
        close(menu, CLOSE, player);
    }

    private void commands(Menu menu, Player player) {
        var help = PMagCommand.playerHelp().stream()
                .map(LegacyComponentSerializer.legacySection()::deserialize).toArray(Component[]::new);
        menu.card(COMMANDS, item(Material.KNOWLEDGE_BOOK, "常用指令", help),
                () -> showText(player, "地图画常用指令", help));
    }

    private void showText(Player player, String title, Component[] lines) {
        player.closeInventory();
        player.sendMessage(Component.text(title, NamedTextColor.GOLD));
        for (Component line : lines) player.sendMessage(line);
        player.sendMessage(Component.text("【返回地图画中心】", NamedTextColor.AQUA)
                .clickEvent(ClickEvent.runCommand("/pmag gui")));
    }

    private void backToWorlds(Player player) {
        player.closeInventory();
        String menu = plugin.settings().gui().trMenuReturnMenu();
        if (!menu.matches("[A-Za-z0-9_.-]+")) return;
        String command = "trmenu open " + menu + " " + player.getName();
        Bukkit.getGlobalRegionScheduler().execute(plugin, () -> {
            if (Bukkit.getPluginManager().isPluginEnabled("TrMenu")) {
                Bukkit.dispatchCommand(Bukkit.getConsoleSender(), command);
            }
        });
    }

    private Menu paged(Player player, Face face, String title, int requested, int size, Consumer<Integer> navigate, Runnable back) {
        int pages = Math.max(1, Math.ceilDiv(size, pageSize()));
        int page = Math.clamp(requested, 0, pages - 1);
        var menu = menu(player, face, title, size == 0);
        String pageText = "第 " + (page + 1) + " / " + pages + " 页";
        menu.card(PREVIOUS, item(page > 0 ? Material.ARROW : Material.GRAY_DYE, "上一页",
                hint(page > 0 ? pageText : "已经是第一页")), page > 0 ? () -> navigate.accept(page - 1) : null);
        menu.card(NEXT, item(page + 1 < pages ? Material.ARROW : Material.GRAY_DYE, "下一页",
                hint(page + 1 < pages ? pageText : "已经是最后一页")),
                page + 1 < pages ? () -> navigate.accept(page + 1) : null);
        menu.card(LIST_BACK, item(Material.ARROW, "返回", hint(title), hint(pageText)), back);
        close(menu, LIST_CLOSE, player);
        return menu;
    }

    private <T> void fill(Menu menu, List<T> entries, int requested, java.util.function.BiConsumer<Integer, T> put) {
        int size = pageSize();
        int start = Math.clamp(requested, 0, Math.max(0, Math.ceilDiv(entries.size(), size) - 1)) * size;
        for (int index = start; index < Math.min(entries.size(), start + size); index++) {
            put.accept(index - start, entries.get(index));
        }
    }

    private int pageSize() { return plugin.settings().gui().pageSize(); }

    private static Component hint(String text) { return Component.text(text, NamedTextColor.GRAY); }

    private ItemStack item(Material material, String name, Component... lines) {
        ItemStack item = new ItemStack(material);
        var meta = item.getItemMeta();
        meta.displayName(Component.text(name).decoration(TextDecoration.ITALIC, false));
        meta.lore(java.util.Arrays.stream(lines).map(line -> line.decoration(TextDecoration.ITALIC, false)).toList());
        item.setItemMeta(meta);
        return item;
    }

    private ItemStack head(UUID owner, String name, Component... lines) {
        var item = item(Material.PLAYER_HEAD, name, lines);
        var meta = (SkullMeta) item.getItemMeta();
        meta.setOwningPlayer(Bukkit.getOfflinePlayer(owner));
        item.setItemMeta(meta);
        return item;
    }

    private Material material(String name, Material fallback) {
        var found = Material.matchMaterial(name);
        return found == null || found.isAir() || !found.isItem() ? fallback : found;
    }

    private String coordinates(Application app) { return "(" + app.x() + ", " + app.y() + ", " + app.z() + ")"; }
    private String title(Application app) { return app.displayName() == null ? "编号 #" + app.id() : app.displayName(); }
    private String when(long time) { return TIME.format(Instant.ofEpochMilli(time)); }

    private String playerName(UUID uuid) {
        var player = Bukkit.getPlayer(uuid);
        if (player != null) return player.getName();
        return db.applications().stream().filter(app -> app.owner().equals(uuid)).map(Application::applicantName)
                .findFirst().orElseGet(() -> {
                    String cached = Bukkit.getOfflinePlayer(uuid).getName();
                    return cached == null ? uuid.toString() : cached;
                });
    }

    public static String status(String status) {
        return switch (status) {
            case "pending" -> "申请中";
            case "approved" -> "已通过";
            case "rejected" -> "已拒绝";
            case "destroyed" -> "已销毁";
            case "unlocked" -> "已解除封锁";
            default -> status;
        };
    }

    private NamedTextColor color(String status) {
        return switch (status) {
            case "pending" -> NamedTextColor.YELLOW;
            case "approved" -> NamedTextColor.GREEN;
            case "rejected" -> NamedTextColor.RED;
            default -> NamedTextColor.GRAY;
        };
    }

    public void teleport(Player player, long id) {
        var app = db.application(id);
        if (app == null || !db.authorized(app.owner(), player.getUniqueId())) {
            plugin.tell(player, "你没有权限传送到此申请。");
            return;
        }
        var world = plugin.settings().artWorld().resolve(app.world());
        if (world == null) {
            plugin.tell(player, "地图画世界未加载。");
            return;
        }
        player.closeInventory();
        player.teleportAsync(new Location(world, app.x() + 0.5, app.y(), app.z() + 0.5)).whenComplete((success, error) -> {
            if (error != null || !success) plugin.later(player, () -> plugin.tell(player, "传送失败。"));
        });
    }

    public void rename(Player player, long id, String name, Runnable done) {
        String trimmed = name.strip();
        if (trimmed.isEmpty() || trimmed.codePointCount(0, trimmed.length()) > 48 || trimmed.codePoints().anyMatch(Character::isISOControl)) {
            plugin.tell(player, "作品名称需要 1 至 48 个字符。");
            return;
        }
        db.name(id, player.getUniqueId(), trimmed).whenComplete((updated, error) -> reply(player, error, () -> {
            plugin.tell(player, updated ? "作品名称已更新：" + trimmed : "只能给自己的作品改名。");
            if (updated && done != null) done.run();
        }));
    }

    public void trust(Player player, String name, boolean add, Runnable done) {
        var target = Bukkit.getOfflinePlayerIfCached(name.trim());
        UUID id;
        if (target != null) {
            id = target.getUniqueId();
        } else if (!add) {
            id = db.trustDetails(player.getUniqueId()).stream().filter(entry -> name.equalsIgnoreCase(entry.name()))
                    .map(Database.Trust::player).findFirst().orElse(null);
        } else {
            id = null;
        }
        if (id == null) {
            plugin.tell(player, "找不到该玩家。请检查玩家ID，或请对方先加入服务器。");
            return;
        }
        String known = target == null || target.getName() == null ? name : target.getName();
        changeTrust(player, id, known, add, done);
    }

    private void changeTrust(Player player, UUID target, String name, boolean add, Runnable done) {
        db.changeTrust(player.getUniqueId(), target, name, add, plugin.settings().maxTrusts())
                .whenComplete((message, error) -> reply(player, error, () -> {
                    plugin.tell(player, message);
                    if (done != null) done.run();
                }));
    }

    private void reply(Player player, Throwable error, Runnable success) {
        plugin.later(player, () -> {
            if (error == null) success.run();
            else {
                plugin.getLogger().log(Level.WARNING, "Game menu operation failed", error);
                plugin.tell(player, "操作失败，请联系 OP。");
            }
        });
    }

    private void read(Player player, String message, Runnable back, Consumer<String> action) {
        var input = new Input(action, back);
        maps.cancel(player);
        inputs.put(player.getUniqueId(), input);
        player.closeInventory();
        plugin.tell(player, message + "，或输入「取消」。");
        player.getScheduler().runDelayed(plugin, task -> {
            if (inputs.remove(player.getUniqueId(), input)) plugin.tell(player, "输入已超时。");
        }, null, 600);
    }

    public boolean cancel(Player player) { return inputs.remove(player.getUniqueId()) != null; }

    @EventHandler(priority = EventPriority.LOWEST)
    public void chat(AsyncChatEvent event) {
        var player = event.getPlayer();
        var input = inputs.remove(player.getUniqueId());
        if (input == null) return;
        event.setCancelled(true);
        String value = PlainTextComponentSerializer.plainText().serialize(event.message()).strip();
        plugin.later(player, () -> {
            if (!player.hasPermission(USE)) return;
            if (value.equals("取消")) {
                plugin.tell(player, "已取消。");
                input.back().run();
            } else input.handle().accept(value);
        });
    }

    @EventHandler
    public void quit(PlayerQuitEvent event) { cancel(event.getPlayer()); }

    @EventHandler(priority = EventPriority.HIGH)
    public void click(InventoryClickEvent event) {
        if (!(event.getView().getTopInventory().getHolder() instanceof Menu menu)) return;
        event.setCancelled(true);
        if (event.getClick() != ClickType.LEFT || !(event.getWhoClicked() instanceof Player player)
                || !menu.player.equals(player.getUniqueId())
                || !player.hasPermission(USE) || event.getRawSlot() < 0 || event.getRawSlot() >= menu.actions.length) return;
        Runnable next = menu.actions[event.getRawSlot()];
        if (next != null) plugin.later(player, () -> {
            if (player.hasPermission(USE) && player.getOpenInventory().getTopInventory().getHolder(false) == menu) {
                player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.6f, 1.0f);
                next.run();
            }
        });
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void drag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof Menu) event.setCancelled(true);
    }
}
