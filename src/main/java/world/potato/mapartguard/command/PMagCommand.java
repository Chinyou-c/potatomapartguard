package world.potato.mapartguard.command;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.stream.Stream;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import world.potato.mapartguard.PotatoMapArtGuard;
import world.potato.mapartguard.apply.ReviewService;
import world.potato.mapartguard.archive.ArchiveService;
import world.potato.mapartguard.db.Database;
import world.potato.mapartguard.map.MapItems;
import world.potato.mapartguard.map.MapLore;
import world.potato.mapartguard.gui.MapArtGui;
import world.potato.mapartguard.region.Application;
import world.potato.mapartguard.region.Bounds;
import world.potato.mapartguard.render.RenderService;

public final class PMagCommand implements CommandExecutor, TabCompleter, Listener {
    private static final int SELECTION_TIMEOUT_MINUTES = 5;
    private static final long SELECTION_TIMEOUT_MILLIS = SELECTION_TIMEOUT_MINUTES * 60_000L;
    private static final Set<String> ADMIN = Set.of("approve", "reject", "unlock", "list", "reload", "review", "web", "archive", "destroy");
    private static final Set<String> WORLD = Set.of("pos1", "pos2", "protect", "copy");
    private record PlayerCommand(String action, String arguments, String description) {}
    private static final List<PlayerCommand> PLAYER = List.of(
            new PlayerCommand("help", "", "查看指令帮助"),
            new PlayerCommand("gui", "", "打开地图画中心"),
            new PlayerCommand("border", "", "显示或隐藏地图边界"),
            new PlayerCommand("pos1", "", "记录选区的第一个角"),
            new PlayerCommand("pos2", "", "在 " + SELECTION_TIMEOUT_MINUTES + " 分钟内记录对角并提交审核"),
            new PlayerCommand("status", "", "查看自己的申请"),
            new PlayerCommand("protect", "", "给手持地图署名"),
            new PlayerCommand("copy", "", "复制手持的受保护原版"),
            new PlayerCommand("name", " <编号> <名称>", "修改作品名称"),
            new PlayerCommand("tp", " <作品名>", "传送到作品"),
            new PlayerCommand("trust", " <玩家ID>", "添加信任"),
            new PlayerCommand("untrust", " <玩家ID>", "移除信任"),
            new PlayerCommand("cancel", "", "取消选区或当前输入"));
    private record Point(String world, int x, int y, int z, long since) {}
    private final PotatoMapArtGuard plugin;
    private final Database database;
    private final MapItems maps;
    private final ReviewService reviews;
    private final RenderService renderer;
    private final ArchiveService archives;
    private final MapArtGui gui;
    private final BorderService borders;
    private final Map<UUID, Point> points = new ConcurrentHashMap<>();
    private final Set<UUID> submitting = ConcurrentHashMap.newKeySet();

    public PMagCommand(PotatoMapArtGuard plugin, Database database, MapItems maps, ReviewService reviews, RenderService renderer,
                       ArchiveService archives, MapArtGui gui, BorderService borders) {
        this.plugin = plugin;
        this.database = database;
        this.maps = maps;
        this.reviews = reviews;
        this.renderer = renderer;
        this.archives = archives;
        this.gui = gui;
        this.borders = borders;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        String action = args.length == 0 ? "help" : args[0].toLowerCase(Locale.ROOT);
        if (action.equals("help")) {
            help(sender);
            return true;
        }
        boolean admin = ADMIN.contains(action);
        if (!sender.hasPermission(admin ? "potatomapartguard.admin" : "potatomapartguard.use")) {
            plugin.tell(sender, plugin.settings().message("no-permission"));
            return true;
        }
        if (admin) {
            admin(sender, action, args);
            return true;
        }
        if (!(sender instanceof Player player)) {
            plugin.tell(sender, "请在游戏内执行此命令。");
            return true;
        }
        if (WORLD.contains(action) && !plugin.settings().artWorld().contains(player.getWorld())) {
            plugin.tell(player, plugin.settings().message("only-art-world"));
            return true;
        }
        switch (action) {
            case "border" -> borders.toggle(player);
            case "protect" -> maps.protect(player);
            case "copy" -> {
                gui.cancel(player);
                maps.promptCopy(player);
            }
            case "pos1" -> point1(player);
            case "pos2" -> point2(player);
            case "status" -> list(player, true);
            case "gui" -> gui.open(player);
            case "name" -> {
                long id = id(args, 1);
                if (id < 1 || args.length < 3) plugin.tell(player, "/pmag name <申请编号> <名称>");
                else gui.rename(player, id, String.join(" ", Arrays.copyOfRange(args, 2, args.length)), null);
            }
            case "tp" -> teleport(player, args);
            case "trust", "trus", "untrust" -> trust(player, args, !action.equals("untrust"));
            case "cancel" -> {
                boolean removed = points.remove(player.getUniqueId()) != null;
                boolean copyCancelled = maps.cancel(player);
                boolean guiCancelled = gui.cancel(player);
                plugin.tell(player, removed || copyCancelled || guiCancelled ? "已取消。" : "当前没有待取消的输入或选区。");
            }
            default -> help(player);
        }
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length == 0) return List.of();
        boolean admin = sender.hasPermission("potatomapartguard.admin");
        boolean player = sender instanceof Player && sender.hasPermission("potatomapartguard.use");
        if (args.length == 1) {
            var suggestions = player ? PLAYER.stream().map(PlayerCommand::action) : Stream.of("help");
            if (admin) suggestions = Stream.concat(suggestions, ADMIN.stream());
            return matching(suggestions, args[0]);
        }
        String action = args[0].toLowerCase(Locale.ROOT);
        if (ADMIN.contains(action) ? !admin : !player) return List.of();
        if (action.equals("tp")) {
            int last = args.length - 1;
            String previous = commandName(String.join(" ", Arrays.copyOfRange(args, 1, last)));
            String prefix = previous.isEmpty() ? "" : previous + " ";
            String input = prefix + args[last];
            return teleportWorks((Player) sender)
                    .map(app -> app.displayName() == null ? Long.toString(app.id()) : commandName(app.displayName()))
                    .filter(name -> name.regionMatches(true, 0, input, 0, input.length()))
                    .map(name -> name.substring(prefix.length()))
                    .distinct().sorted(String.CASE_INSENSITIVE_ORDER).toList();
        }
        if (args.length == 3 && action.equals("destroy") && id(args, 1) > 0) {
            return matching(Stream.of("DESTROY"), args[2]);
        }
        if (args.length != 2) return List.of();
        var suggestions = switch (action) {
            case "archive" -> Stream.of("list", "save", "restore");
            case "trust", "trus" -> Bukkit.getOnlinePlayers().stream()
                    .filter(target -> target != sender && ((Player) sender).canSee(target))
                    .map(Player::getName);
            case "untrust" -> database.trustDetails(((Player) sender).getUniqueId()).stream().map(Database.Trust::name);
            case "approve", "reject" -> applicationIds(app -> app.status().equals("pending"));
            case "unlock" -> applicationIds(app -> app.status().equals("approved"));
            case "destroy" -> applicationIds(Application::protects);
            case "review" -> applicationIds(app -> true);
            case "name" -> applicationIds(app -> app.owner().equals(((Player) sender).getUniqueId()));
            default -> Stream.<String>empty();
        };
        return matching(suggestions, args[1]);
    }

    private Stream<String> applicationIds(java.util.function.Predicate<Application> filter) {
        return database.applications().stream().filter(filter).map(app -> Long.toString(app.id()));
    }

    private List<String> matching(Stream<String> values, String input) {
        String prefix = input.toLowerCase(Locale.ROOT);
        return values.filter(value -> value != null && value.toLowerCase(Locale.ROOT).startsWith(prefix))
                .distinct().sorted(String.CASE_INSENSITIVE_ORDER).toList();
    }

    public static List<String> playerHelp() {
        return PLAYER.stream().map(command -> "§e/pmag " + command.action() + command.arguments()
                + " §7" + command.description()).toList();
    }

    private void help(CommandSender sender) {
        plugin.tell(sender, "§dPotatoMapArtGuard §7· §f地图画保护");
        for (String line : playerHelp()) plugin.tell(sender, line);
        if (sender.hasPermission("potatomapartguard.admin")) {
            plugin.tell(sender, "§e/pmag list §7查看待审，§e/pmag approve|reject|unlock <编号> §7处理申请。");
            plugin.tell(sender, "§e/pmag web §7查看审核后台地址，§e/pmag review <编号> §7重新渲染预览。");
            plugin.tell(sender, "§e/pmag destroy <编号> DESTROY §7销毁，§e/pmag archive list|save|restore §7管理存档。");
        }
    }

    private Stream<Application> teleportWorks(Player player) {
        return database.applications().stream().filter(app -> database.authorized(app.owner(), player.getUniqueId()));
    }

    private String commandName(String name) {
        return name.strip().replaceAll(" +", " ");
    }

    private void teleport(Player player, String[] args) {
        if (args.length < 2) {
            plugin.tell(player, "/pmag tp <作品名>");
            return;
        }
        String name = commandName(String.join(" ", Arrays.copyOfRange(args, 1, args.length)));
        var matches = teleportWorks(player).filter(app -> app.displayName() != null
                && commandName(app.displayName()).equalsIgnoreCase(name)).limit(2).toList();
        if (matches.size() > 1) {
            plugin.tell(player, "有多件作品使用这个名称，请在 /pmag gui 中选中要传送的作品。");
        } else if (matches.size() == 1) {
            gui.teleport(player, matches.getFirst().id());
        } else if (args.length == 2 && id(args, 1) > 0) {
            gui.teleport(player, id(args, 1));
        } else {
            plugin.tell(player, "找不到你可以传送的作品，请检查作品名。");
        }
    }

    private void point1(Player player) {
        Location at = player.getLocation();
        points.put(player.getUniqueId(), new Point(plugin.settings().artWorld().identify(at.getWorld()), at.getBlockX(), at.getBlockY(),
                at.getBlockZ(), System.currentTimeMillis()));
        plugin.tell(player, plugin.settings().message("pos1") + "（限时 " + SELECTION_TIMEOUT_MINUTES + " 分钟）");
    }

    private void point2(Player player) {
        UUID uuid = player.getUniqueId();
        Point point = points.get(uuid);
        Location at = player.getLocation();
        if (point == null || !point.world().equals(plugin.settings().artWorld().identify(at.getWorld()))
                || System.currentTimeMillis() - point.since() >= SELECTION_TIMEOUT_MILLIS) {
            if (point != null) points.remove(uuid, point);
            plugin.tell(player, "请先执行 /pmag pos1，并在 " + SELECTION_TIMEOUT_MINUTES + " 分钟内记录第二个点。");
            return;
        }
        Bounds bounds = Bounds.aligned(point.x(), point.z(), at.getBlockX(), at.getBlockZ());
        int max = plugin.settings().maxSelectionSide();
        if (bounds.width() > max || bounds.length() > max) {
            plugin.tell(player, "按区块对齐后，选区边长不能超过 " + max + " 格。");
            return;
        }
        if (!submitting.add(uuid)) {
            plugin.tell(player, "上一次申请正在提交。");
            return;
        }
        long now = System.currentTimeMillis();
        var selection = new Database.Selection(uuid, player.getName(), point.world(), bounds, point.x(), point.y(), point.z(), now);
        database.submit(selection, plugin.settings().maxRegions(), plugin.settings().allowOverlap()).whenComplete((result, failure) -> {
            if (failure == null && result.application() != null) points.remove(uuid, point);
            submitting.remove(uuid);
            if (failure != null) {
                failed(player, failure);
            } else {
                if (result.application() != null) renderer.request(result.application());
                reply(player, result.error() != null ? result.error() : plugin.settings().message("submitted")
                        .replace("{id}", Long.toString(result.application().id())));
            }
        });
    }

    private void list(CommandSender sender, boolean own) {
        var entries = database.applications().stream()
                .filter(app -> own ? app.owner().equals(((Player) sender).getUniqueId()) : app.status().equals("pending"))
                .toList();
        if (entries.isEmpty()) plugin.tell(sender, own ? "你还没有地图画申请。" : "当前没有待审申请。");
        for (Application app : entries) {
            var bounds = app.bounds();
            plugin.tell(sender, "#" + app.id() + " " + (app.displayName() == null ? app.applicantName() : app.displayName())
                    + " · " + status(app.status()) + " · "
                    + app.world() + " (" + bounds.minX() + ", " + bounds.minZ() + ") 至 ("
                    + bounds.maxX() + ", " + bounds.maxZ() + ")");
        }
    }

    private String status(String status) {
        return switch (status) {
            case "pending" -> "申请中";
            case "approved" -> "已通过";
            case "rejected" -> "已拒绝";
            case "unlocked" -> "已解除封锁";
            case "destroyed" -> "已销毁";
            default -> status;
        };
    }

    private void trust(Player player, String[] args, boolean add) {
        if (args.length != 2) {
            plugin.tell(player, add ? "/pmag trust <玩家ID>" : "/pmag untrust <玩家ID>");
            return;
        }
        gui.trust(player, args[1], add, null);
    }

    private void admin(CommandSender sender, String action, String[] args) {
        if (action.equals("archive")) {
            archive(sender, args);
            return;
        }
        if (action.equals("web")) {
            var web = plugin.settings().web();
            plugin.tell(sender, plugin.webOnline() ? web.baseUrl() + "/" : "审核后台未启动。");
            return;
        }
        if (action.equals("list")) {
            list(sender, false);
            return;
        }
        if (action.equals("reload")) {
            Bukkit.getGlobalRegionScheduler().run(plugin, task -> {
                plugin.refreshSettings();
                reply(sender, "已重载 PotatoMapArtGuard 配置。");
            });
            return;
        }
        long id = id(args, 1);
        if (id < 1) {
            plugin.tell(sender, "请输入有效的申请编号。");
            return;
        }
        if (action.equals("review")) {
            var app = database.application(id);
            plugin.tell(sender, app == null ? "未找到该申请。" : renderer.request(app)
                    ? "已将申请 #" + id + " 加入渲染队列。" : "该申请已在渲染队列中。");
            return;
        }
        if (action.equals("destroy")) {
            if (args.length < 3 || !args[2].equals("DESTROY")) {
                plugin.tell(sender, "确认销毁请执行 /pmag destroy " + id + " DESTROY");
                return;
            }
            operations(sender, archives.destroy(id));
            return;
        }
        String state = switch (action) {
            case "approve" -> "approved";
            case "reject" -> "rejected";
            case "unlock" -> "unlocked";
            default -> throw new IllegalArgumentException(action);
        };
        String note = args.length > 2 ? String.join(" ", java.util.Arrays.copyOfRange(args, 2, args.length)) : null;
        reviews.review(id, state, sender.getName(), note, false).whenComplete((app, failure) -> {
            if (failure != null) {
                failed(sender, failure);
            } else if (app == null) {
                reply(sender, "申请不存在，或当前状态不允许该操作。");
            } else {
                reply(sender, "申请 #" + app.id() + " " + status(state) + "。");
            }
        });
    }

    private long id(String[] args, int index) {
        if (args.length <= index) return -1;
        try { return Long.parseLong(args[index]); }
        catch (NumberFormatException invalid) { return -1; }
    }

    private void archive(CommandSender sender, String[] args) {
        if (args.length < 2) {
            plugin.tell(sender, "/pmag archive list [地图ID] | save [地图ID] | restore <存档ID>");
            return;
        }
        long number = id(args, 2);
        switch (args[1].toLowerCase(Locale.ROOT)) {
            case "list" -> {
                if (args.length > 2 && (number < 0 || number > Integer.MAX_VALUE)) {
                    plugin.tell(sender, "请输入有效地图ID。");
                    return;
                }
                archives.list(args.length > 2 ? (int) number : null).whenComplete((entries, failure) -> {
                    if (failure != null) failed(sender, failure);
                    else if (entries.isEmpty()) reply(sender, "没有符合条件的存档。");
                    else for (var archive : entries.stream().limit(20).toList()) {
                        reply(sender, "#" + archive.id() + " · " + (archive.mapId() == null ? "区域" : "地图 #" + archive.mapId())
                                + " · " + archive.source() + (archive.structure() ? " · 含方块结构" : ""));
                    }
                });
            }
            case "restore" -> {
                if (number < 1) plugin.tell(sender, "请输入有效存档ID。");
                else operations(sender, archives.restore(number));
            }
            case "save" -> {
                if (args.length > 2 && (number < 0 || number > Integer.MAX_VALUE)) {
                    plugin.tell(sender, "请输入有效地图ID。");
                    return;
                }
                java.util.concurrent.CompletableFuture<Long> saving;
                if (number >= 0) saving = archives.saveMap((int) number, "manual");
                else if (sender instanceof Player player) {
                    int map = MapLore.id(player.getInventory().getItemInMainHand());
                    if (map >= 0) saving = archives.saveMap(map, "manual");
                    else {
                        var point = points.get(player.getUniqueId());
                        var at = player.getLocation();
                        if (point == null || !point.world().equals(plugin.settings().artWorld().identify(at.getWorld()))) {
                            plugin.tell(sender, "请手持地图、指定地图ID，或用 /pmag pos1 选择区域起点。");
                            return;
                        }
                        var bounds = Bounds.aligned(point.x(), point.z(), at.getBlockX(), at.getBlockZ());
                        int max = plugin.settings().maxSelectionSide();
                        if (bounds.width() > max || bounds.length() > max) {
                            plugin.tell(sender, "存档选区超过最大边长。");
                            return;
                        }
                        saving = archives.saveArea(point.world(), bounds, "manual", "{}");
                    }
                } else {
                    plugin.tell(sender, "控制台存档需要指定地图ID。");
                    return;
                }
                plugin.tell(sender, "正在保存存档。");
                saving.whenComplete((archive, failure) -> reply(sender, failure == null ? "已保存存档 #" + archive : ArchiveService.message(failure)));
            }
            default -> plugin.tell(sender, "/pmag archive list [地图ID] | save [地图ID] | restore <存档ID>");
        }
    }

    private void operations(CommandSender sender, java.util.concurrent.CompletableFuture<ArchiveService.Result> operation) {
        plugin.tell(sender, "已提交后台任务。");
        operation.whenComplete((result, failure) -> reply(sender, failure == null
                ? result.message() + " 方块 " + result.blocks() + "，地图 " + result.maps() + "，存档 #" + result.archiveId()
                : ArchiveService.message(failure)));
    }

    @EventHandler
    public void quit(PlayerQuitEvent event) {
        points.remove(event.getPlayer().getUniqueId());
    }

    private void failed(CommandSender sender, Throwable failure) {
        plugin.getLogger().log(Level.WARNING, "PMag command failed", failure);
        reply(sender, "地图画操作失败，请联系 OP。");
    }

    private void reply(CommandSender sender, String message) {
        if (sender instanceof Player player) plugin.later(player, () -> plugin.tell(player, message));
        else Bukkit.getGlobalRegionScheduler().run(plugin, task -> plugin.tell(sender, message));
    }
}
