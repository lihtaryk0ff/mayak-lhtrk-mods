package lhtrk_sndct.zones;

import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;

import java.util.List;

public enum ZoneStyle {
    MEDIEVAL("medieval", "Середньовіччя", Items.STONE_BRICKS, 0xF4C430, "#F4C430"),
    FANTASY("fantasy", "Фентезі", Items.AMETHYST_CLUSTER, 0xA855F7, "#A855F7"),
    MODERN("modern", "Модерн", Items.PRISMARINE_BRICKS, 0x00F5D4, "#00F5D4"),
    EASTERN("eastern", "Східний", Items.CHERRY_SAPLING, 0xFF4D6D, "#FF4D6D"),
    NORDIC("nordic", "Скандинавія", Items.SPRUCE_LOG, 0x60A5FA, "#60A5FA"),
    FARM("farm", "Ферми / Техно", Items.WHEAT, 0x4ADE80, "#4ADE80"),
    CITY("city", "Спільне місто", Items.BELL, 0xF97316, "#F97316");

    public final String id;
    public final String displayName;
    public final Item icon;
    public final int colorRgb;
    public final String hex;

    ZoneStyle(String id, String displayName, Item icon, int colorRgb, String hex) {
        this.id = id;
        this.displayName = displayName;
        this.icon = icon;
        this.colorRgb = colorRgb;
        this.hex = hex;
    }

    public static ZoneStyle fromId(String raw) {
        if (raw == null || raw.isBlank()) return MEDIEVAL;
        String clean = raw.trim().toLowerCase();
        for (ZoneStyle s : values()) {
            if (s.id.equals(clean) || s.displayName.equalsIgnoreCase(clean)) {
                return s;
            }
        }
        return MEDIEVAL;
    }

    public static List<String> ids() {
        return List.of("medieval", "fantasy", "modern", "eastern", "nordic", "farm", "city");
    }
}
