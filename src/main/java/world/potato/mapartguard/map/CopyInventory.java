package world.potato.mapartguard.map;

import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;

final class CopyInventory {
    enum Failure { INSUFFICIENT_MAPS, NO_SPACE }
    record Result(ItemStack[] contents, Failure failure) {}
    record Layout(int[] debit, int[] delivery, Failure failure) {}

    static Result plan(ItemStack[] current, int copies, boolean requireEmptyMaps, ItemStack output) {
        int[] slots = new int[current.length];
        for (int slot = 0; slot < current.length; slot++) {
            var item = current[slot];
            if (item == null || item.getType().isAir()) slots[slot] = 0;
            else slots[slot] = item.getType() == Material.MAP ? item.getAmount() : -1;
        }
        var layout = layout(slots, copies, requireEmptyMaps, output.getMaxStackSize());
        if (layout.failure() != null) return new Result(null, layout.failure());
        var updated = current.clone();
        for (int slot = 0; slot < current.length; slot++) {
            if (layout.delivery()[slot] > 0) {
                updated[slot] = output.asQuantity(layout.delivery()[slot]);
            } else if (layout.debit()[slot] > 0) {
                int left = slots[slot] - layout.debit()[slot];
                updated[slot] = left == 0 ? null : current[slot].asQuantity(left);
            }
        }
        return new Result(updated, null);
    }

    static Layout layout(int[] slots, int copies, boolean requireEmptyMaps, int maxStack) {
        int[] debit = new int[slots.length];
        int[] delivery = new int[slots.length];
        if (requireEmptyMaps) {
            int remaining = copies;
            for (int slot = 0; slot < slots.length && remaining > 0; slot++) {
                if (slots[slot] <= 0) continue;
                int removed = Math.min(slots[slot], remaining);
                debit[slot] = removed;
                remaining -= removed;
            }
            if (remaining > 0) return new Layout(null, null, Failure.INSUFFICIENT_MAPS);
        }
        int remaining = copies;
        for (int slot = 0; slot < slots.length && remaining > 0; slot++) {
            if (slots[slot] != debit[slot]) continue;
            int added = Math.min(remaining, maxStack);
            delivery[slot] = added;
            remaining -= added;
        }
        if (remaining > 0) return new Layout(null, null, Failure.NO_SPACE);
        return new Layout(debit, delivery, null);
    }
}
