package world.potato.mapartguard.map;

import java.util.Arrays;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.CraftItemEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryMoveItemEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.inventory.PrepareItemCraftEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import world.potato.mapartguard.db.Database;

public final class CartographyGuard implements Listener {
    private final Database database;

    public CartographyGuard(Database database) {
        this.database = database;
    }

    private boolean protectedMap(ItemStack item) {
        return protectedMap(MapLore.meta(item), database::protectedMap);
    }

    static boolean protectedMap(org.bukkit.inventory.meta.MapMeta meta, java.util.function.IntPredicate registered) {
        return meta != null && (MapLore.kind(meta) != null || registered.test(meta.getMapId()));
    }

    private boolean cartography(Inventory inventory) {
        return inventory.getType() == InventoryType.CARTOGRAPHY;
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void click(InventoryClickEvent event) {
        if (!cartography(event.getView().getTopInventory())) return;
        int slot = event.getRawSlot();
        if (slot == 2 && (protectedMap(event.getCurrentItem())
                || protectedMap(event.getInventory().getItem(0)) || protectedMap(event.getInventory().getItem(1)))) {
            event.setCancelled(true);
        } else if (slot >= 0 && slot < 2 && (protectedMap(event.getCursor())
                || event.getHotbarButton() >= 0 && protectedMap(event.getWhoClicked().getInventory().getItem(event.getHotbarButton()))
                || event.getClick() == org.bukkit.event.inventory.ClickType.SWAP_OFFHAND
                   && protectedMap(event.getWhoClicked().getInventory().getItemInOffHand()))) {
            event.setCancelled(true);
        } else if (slot > 2 && event.isShiftClick() && protectedMap(event.getCurrentItem())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void drag(InventoryDragEvent event) {
        if (cartography(event.getView().getTopInventory()) && protectedMap(event.getOldCursor())
                && event.getRawSlots().stream().anyMatch(slot -> slot < 3)) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void move(InventoryMoveItemEvent event) {
        if ((cartography(event.getSource()) || cartography(event.getDestination()))
                && protectedMap(event.getItem())) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void prepare(PrepareItemCraftEvent event) {
        if (blockedRecipe(event.getInventory().getResult(), event.getInventory().getMatrix())) {
            event.getInventory().setResult(null);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void craft(CraftItemEvent event) {
        if (blockedRecipe(event.getCurrentItem(), event.getInventory().getMatrix())) event.setCancelled(true);
    }

    private boolean blockedRecipe(ItemStack result, ItemStack[] matrix) {
        return result != null && result.getType() == org.bukkit.Material.FILLED_MAP
                && (protectedMap(result) || Arrays.stream(matrix).anyMatch(this::protectedMap));
    }
}
