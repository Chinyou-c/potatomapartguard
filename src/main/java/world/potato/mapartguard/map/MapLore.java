package world.potato.mapartguard.map;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.MapMeta;
import org.bukkit.persistence.PersistentDataType;
import world.potato.mapartguard.Settings;
import world.potato.mapartguard.db.Database.Original;

public final class MapLore {
    private static final NamespacedKey KIND = key("kind");
    private static final NamespacedKey MAP_ID = key("map_id");
    private static final NamespacedKey OWNER = key("owner");
    private static final NamespacedKey OWNER_NAME = key("owner_name");
    private static final NamespacedKey CREATED = key("created_at");
    private static final NamespacedKey DISPLAY_NAME = key("display_name");
    private static final NamespacedKey SOURCE_ID = key("source_id");
    private static final NamespacedKey DESCRIPTION = key("description");
    private static final NamespacedKey APPLICATION = key("application_id");
    public static final LegacyComponentSerializer COLORS = LegacyComponentSerializer.legacySection();
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
            .withZone(ZoneId.systemDefault());

    private static NamespacedKey key(String key) {
        return new NamespacedKey("pmag", key);
    }

    public static MapMeta meta(ItemStack item) {
        if (item == null || item.getType() != Material.FILLED_MAP) return null;
        return item.getItemMeta() instanceof MapMeta map && map.hasMapId() ? map : null;
    }

    public static int id(ItemStack item) {
        MapMeta meta = meta(item);
        return meta == null ? -1 : meta.getMapId();
    }

    public static String kind(MapMeta meta) {
        return meta.getPersistentDataContainer().get(KIND, PersistentDataType.STRING);
    }

    public static String displayName(MapMeta meta) {
        Component name = meta.displayName();
        return name == null ? null : PlainTextComponentSerializer.plainText().serialize(name);
    }

    public void original(ItemStack item, MapMeta meta, Original original, Settings settings) {
        stampOriginal(meta, original, settings);
        item.setItemMeta(meta);
    }

    public void application(MapMeta meta, long id) {
        meta.getPersistentDataContainer().set(APPLICATION, PersistentDataType.LONG, id);
    }

    void stampOriginal(MapMeta meta, Original original, Settings settings) {
        var description = meta.lore() == null ? java.util.List.<Component>of() : meta.lore();
        decorate(meta, original.id(), original, original.owner(), original.createdAt(), false, settings, description);
    }

    public ItemStack copy(int id, MapMeta source, Original original, UUID copier, long createdAt, Settings settings) {
        var item = new ItemStack(Material.FILLED_MAP);
        var meta = (MapMeta) item.getItemMeta();
        meta.setMapId(id);
        meta.displayName(source.displayName());
        var description = source.getPersistentDataContainer().get(DESCRIPTION, PersistentDataType.LIST.strings());
        var inherited = description == null ? java.util.List.<Component>of() : description.stream().map(COLORS::deserialize).toList();
        decorate(meta, id, original, copier, createdAt, true, settings, inherited);
        item.setItemMeta(meta);
        return item;
    }

    private void decorate(MapMeta meta, int id, Original original, UUID owner, long createdAt,
                          boolean copy, Settings settings, java.util.List<? extends Component> description) {
        var pdc = meta.getPersistentDataContainer();
        pdc.set(KIND, PersistentDataType.STRING, copy ? "copy" : "original");
        pdc.set(MAP_ID, PersistentDataType.INTEGER, id);
        pdc.set(OWNER, PersistentDataType.STRING, owner.toString());
        pdc.set(OWNER_NAME, PersistentDataType.STRING, original.author());
        pdc.set(CREATED, PersistentDataType.LONG, createdAt);
        String name = displayName(meta);
        pdc.set(DISPLAY_NAME, PersistentDataType.STRING, name == null ? "" : name);
        if (copy) pdc.set(SOURCE_ID, PersistentDataType.INTEGER, original.id());
        if (!description.isEmpty()) pdc.set(DESCRIPTION, PersistentDataType.LIST.strings(), description.stream().map(COLORS::serialize).toList());

        var lines = new ArrayList<Component>();
        String tag = copy ? settings.copyTag() : settings.originalTag();
        String time = TIME.format(Instant.ofEpochMilli(original.createdAt()));
        for (String template : settings.lore()) {
            lines.add(COLORS.deserialize(template.replace("{mapId}", Integer.toString(id)).replace("{tag}", tag)
                    .replace("{author}", original.author()).replace("{time}", time).replace("{brand}", settings.brand())));
            if (template.contains("{mapId}")) lines.addAll(description);
        }
        if (copy) lines.add(COLORS.deserialize("§7复制自: 编号 #" + original.id()));
        meta.lore(lines);
    }
}
