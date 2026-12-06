package world.potato.mapartguard.test;

import com.google.gson.Gson;
import java.util.ArrayList;
import java.util.List;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Material;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.MapMeta;
import org.bukkit.plugin.java.JavaPlugin;

public final class SmokeSupport extends JavaPlugin {
    private record Item(int slot, String type, int count, Integer mapId, String name, List<String> lore, List<String> keys) {}
    private static final Gson JSON = new Gson();
    private static final PlainTextComponentSerializer PLAIN = PlainTextComponentSerializer.plainText();

    @Override
    public void onEnable() {
        java.util.Objects.requireNonNull(getCommand("pmagtest")).setExecutor((sender, command, label, args) -> {
            if (!(sender instanceof ConsoleCommandSender) || args.length < 2) return true;
            if (args[0].equals("heap")) {
                getLogger().info("HEAP USED " + java.lang.management.ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed());
                return true;
            }
            if (args[0].equals("particle-ids")) {
                var particles = net.minecraft.core.registries.BuiltInRegistries.PARTICLE_TYPE;
                getLogger().info("PARTICLE IDS " + particles.getId(net.minecraft.core.particles.ParticleTypes.END_ROD)
                        + " " + particles.getId(net.minecraft.core.particles.ParticleTypes.FLAME)
                        + " " + particles.getId(net.minecraft.core.particles.ParticleTypes.DUST));
                return true;
            }
            if (args[0].equals("pixels")) {
                int id = Integer.parseInt(args[1]);
                var view = Bukkit.getMap(id);
                if (view == null) {
                    getLogger().info("PIXELS " + id + " MISSING");
                } else {
                    try {
                        var field = view.getClass().getDeclaredField("worldMap");
                        field.setAccessible(true);
                        var data = (net.minecraft.world.level.saveddata.maps.MapItemSavedData) field.get(view);
                        synchronized (data) {
                            int nonzero = 0;
                            for (byte color : data.colors) if (color != 0) nonzero++;
                            getLogger().info("PIXELS " + id + " " + nonzero + " " + view.isLocked());
                        }
                    } catch (ReflectiveOperationException failure) {
                        throw new IllegalStateException(failure);
                    }
                }
                return true;
            }
            var player = getServer().getPlayerExact(args[1]);
            if (player == null) return true;
            player.getScheduler().run(this, task -> {
                switch (args[0]) {
                    case "inventory" -> {
                        var items = new ArrayList<Item>();
                        var storage = player.getInventory().getStorageContents();
                        for (int slot = 0; slot < storage.length; slot++) {
                            var item = storage[slot];
                            if (item != null && !item.getType().isAir()) items.add(item(slot, item));
                        }
                        var offhand = player.getInventory().getItemInOffHand();
                        if (!offhand.getType().isAir()) items.add(item(40, offhand));
                        getLogger().info("INVENTORY " + JSON.toJson(items));
                    }
                    case "name" -> {
                        var held = player.getInventory().getItemInMainHand();
                        if (held.getItemMeta() instanceof MapMeta meta) {
                            meta.displayName(Component.text(args.length >= 3
                                    ? String.join(" ", java.util.Arrays.copyOfRange(args, 2, args.length)) : "PMag Smoke"));
                            held.setItemMeta(meta);
                            player.getInventory().setItemInMainHand(held);
                            getLogger().info("NAMED SELECTED MAP");
                        }
                    }
                    case "block", "table" -> {
                        int x = Integer.parseInt(args[2]);
                        int y = Integer.parseInt(args[3]);
                        int z = Integer.parseInt(args[4]);
                        var block = player.getWorld().getBlockAt(x, y, z);
                        if (args[0].equals("table")) block.setType(Material.CARTOGRAPHY_TABLE, false);
                        getLogger().info("BLOCK " + block.getType());
                    }
                    case "cartography" -> {
                        var inventory = player.getOpenInventory().getTopInventory();
                        getLogger().info("CARTOGRAPHY " + inventory.getType() + " "
                                + inventory.getItem(0) + " " + inventory.getItem(2));
                    }
                    case "menu" -> {
                        var inventory = player.getOpenInventory().getTopInventory();
                        var items = new ArrayList<Item>();
                        for (int slot = 0; slot < inventory.getSize(); slot++) {
                            var stack = inventory.getItem(slot);
                            if (stack != null && !stack.getType().isAir()) items.add(item(slot, stack));
                        }
                        getLogger().info("MENU " + JSON.toJson(items));
                    }
                    case "paint" -> {
                        paint(player.getWorld(), player.getLocation().getBlockY() - 1);
                        getLogger().info("PAINTED REVIEW FIXTURE");
                    }
                    case "set" -> {
                        int x = Integer.parseInt(args[2]);
                        int y = Integer.parseInt(args[3]);
                        int z = Integer.parseInt(args[4]);
                        var material = Material.valueOf(args[5]);
                        player.getWorld().getBlockAt(x, y, z).setType(material, false);
                        getLogger().info("SET " + material);
                    }
                    case "empty-map" -> {
                        int slot = Integer.parseInt(args[2]);
                        var item = new ItemStack(Material.MAP);
                        if (slot == 40) player.getInventory().setItemInOffHand(item);
                        else player.getInventory().setItem(slot, item);
                        getLogger().info("PLACED EMPTY MAP " + slot);
                    }
                    case "world" -> {
                        var world = Bukkit.getWorld(args[2]);
                        player.teleportAsync(new Location(world, 8.5, world == null ? 70 : 80, 8.5))
                            .thenAccept(result -> getLogger().info("WORLD TELEPORT " + result));
                    }
                    case "tnt" -> {
                        var at = new Location(player.getWorld(), Double.parseDouble(args[2]), Double.parseDouble(args[3]), Double.parseDouble(args[4]));
                        player.getWorld().spawn(at, org.bukkit.entity.TNTPrimed.class, tnt -> tnt.setFuseTicks(8));
                        getLogger().info("PRIMED TEST TNT");
                    }
                    case "pregen" -> {
                        generate(player.getWorld(), Integer.parseInt(args[2]), Integer.parseInt(args[3]),
                                Integer.parseInt(args[4]), Integer.parseInt(args[5]), 0);
                        getLogger().info("PREGEN START");
                    }
                    default -> { }
                }
            }, null);
            return true;
        });
        getServer().getPluginManager().registerEvents(new org.bukkit.event.Listener() {
            @org.bukkit.event.EventHandler(priority = org.bukkit.event.EventPriority.MONITOR)
            public void exploded(org.bukkit.event.entity.EntityExplodeEvent event) {
                if (event.getEntity() instanceof org.bukkit.entity.TNTPrimed) getLogger().info("TEST TNT EXPLODED");
            }
        }, this);
    }

    private void generate(org.bukkit.World world, int x, int z, int width, int depth, int from) {
        Bukkit.getAsyncScheduler().runNow(this, task -> {
            int end = Math.min(width * depth, from + 32);
            var loads = new ArrayList<java.util.concurrent.CompletableFuture<?>>();
            for (int index = from; index < end; index++) {
                loads.add(world.getChunkAtAsync(x + index % width, z + index / width, true));
            }
            java.util.concurrent.CompletableFuture.allOf(loads.toArray(java.util.concurrent.CompletableFuture[]::new))
                    .whenComplete((unused, error) -> {
                        if (error != null) getLogger().log(java.util.logging.Level.SEVERE, "PREGEN FAILED", error);
                        else if (end == width * depth) getLogger().info("PREGEN COMPLETE " + end);
                        else {
                            if (end % 256 == 0) getLogger().info("PREGEN PROGRESS " + end);
                            generate(world, x, z, width, depth, end);
                        }
                    });
        });
    }

    private static void paint(org.bukkit.World world, int y) {
        String[] canvas = {
                "................",
                "........GG......",
                ".......G.G......",
                "......G.G.......",
                "....BBBBBB......",
                "...BOOOOOOB.....",
                "..BOOOYYOOOB....",
                "..BOOYYOOOOOB...",
                "..BOOYYOOYOOOB..",
                "...BOOOOOOOOB...",
                "....BOYOOOOOB...",
                ".....BOOOOOB....",
                "......BBBBB.....",
                "................",
                "................",
                "................"
        };
        for (int z = 0; z < canvas.length; z++) {
            for (int x = 0; x < canvas[z].length(); x++) {
                Material color = switch (canvas[z].charAt(x)) {
                    case 'B' -> Material.BROWN_CONCRETE;
                    case 'O' -> Material.ORANGE_CONCRETE;
                    case 'Y' -> Material.YELLOW_CONCRETE;
                    case 'G' -> Material.LIME_CONCRETE;
                    default -> null;
                };
                if (color != null) world.getBlockAt(x, y, z).setType(color, false);
            }
        }
        var log = (org.bukkit.block.data.Orientable) Material.DARK_OAK_LOG.createBlockData();
        log.setAxis(org.bukkit.Axis.X);
        world.getBlockAt(4, y, 4).setBlockData(log, false);
    }

    private static Item item(int slot, ItemStack stack) {
        var meta = stack.getItemMeta();
        Integer id = meta instanceof MapMeta map && map.hasMapId() ? map.getMapId() : null;
        var name = meta.displayName();
        var lore = meta.lore();
        var keys = meta.getPersistentDataContainer().getKeys().stream().map(Object::toString).sorted().toList();
        return new Item(slot, stack.getType().name(), stack.getAmount(), id, name == null ? null : PLAIN.serialize(name),
                lore == null ? List.of() : lore.stream().map(PLAIN::serialize).toList(), keys);
    }
}
