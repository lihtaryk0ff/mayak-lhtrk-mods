package lhtrk_sndct.zones;

import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;

import java.util.Arrays;
import java.util.List;

/**
 * Architectural &amp; thematic styles selectable for player zones in {@link ZoneMenuGui}
 * and {@code /zone style <style>}.
 *
 * <p>Each constant defines its serialized config ID, Ukrainian display label, SGUI menu icon item,
 * RGB/hex accent color (used for ActionBar notifications and BlueMap polygon fill/outline), and
 * BlueMap SVG marker icon path under {@code assets/zones/}.
 */
public enum ZoneStyle {
    MEDIEVAL("medieval", "Середньовіччя", Items.STONE_BRICKS, 0xF4C430, "#F4C430", "assets/zones/medieval.svg"),
    FANTASY("fantasy", "Фентезі", Items.AMETHYST_CLUSTER, 0xA855F7, "#A855F7", "assets/zones/fantasy.svg"),
    HITECH("hitech", "Хай-тек", Items.QUARTZ_BLOCK, 0x38BDF8, "#38BDF8", "assets/zones/modern.svg"),
    MODERN("modern", "Модерн", Items.PRISMARINE_BRICKS, 0x00F5D4, "#00F5D4", "assets/zones/modern.svg"),
    EASTERN("eastern", "Східний", Items.CHERRY_SAPLING, 0xFF4D6D, "#FF4D6D", "assets/zones/eastern.svg"),
    NORDIC("nordic", "Скандинавія", Items.SPRUCE_LOG, 0x60A5FA, "#60A5FA", "assets/zones/nordic.svg"),
    STEAMPUNK("steampunk", "Стімпанк", Items.COPPER_INGOT, 0xD97706, "#D97706", "assets/zones/steampunk.svg"),
    CYBERPUNK("cyberpunk", "Кіберпанк", Items.SEA_LANTERN, 0xEC4899, "#EC4899", "assets/zones/cyberpunk.svg"),
    GOTHIC("gothic", "Готика", Items.DEEPSLATE_BRICKS, 0x818CF8, "#818CF8", "assets/zones/gothic.svg"),
    DESERT("desert", "Античний / Пустеля", Items.CHISELED_SANDSTONE, 0xFBBF24, "#FBBF24", "assets/zones/desert.svg"),
    NATURE("nature", "Природний / Ельфійський", Items.MOSS_BLOCK, 0x22C55E, "#22C55E", "assets/zones/nature.svg"),
    NAUTICAL("nautical", "Морський / Портовий", Items.OAK_BOAT, 0x38BDF8, "#38BDF8", "assets/zones/nautical.svg"),
    FARM("farm", "Ферми / Техно", Items.WHEAT, 0x4ADE80, "#4ADE80", "assets/zones/farm.svg"),
    CITY("city", "Спільне місто", Items.BELL, 0xF97316, "#F97316", "assets/zones/city.svg"),
    OTHER("other", "Вільний стиль", Items.PAINTING, 0x94A3B8, "#94A3B8", "assets/zones/other.svg");

    public final String id;
    public final String displayName;
    public final Item icon;
    public final int colorRgb;
    public final String hex;
    public final String iconPath;

    ZoneStyle(String id, String displayName, Item icon, int colorRgb, String hex, String iconPath) {
        this.id = id;
        this.displayName = displayName;
        this.icon = icon;
        this.colorRgb = colorRgb;
        this.hex = hex;
        this.iconPath = iconPath;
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

    public static final List<ZoneStyle> CORE_7 = List.of(
            MEDIEVAL, FANTASY, HITECH, CYBERPUNK, STEAMPUNK, EASTERN, GOTHIC
    );

    public static final List<ZoneStyle> CORE_10 = List.of(
            MEDIEVAL, FANTASY, MODERN, EASTERN, NORDIC,
            STEAMPUNK, GOTHIC, NATURE, NAUTICAL, CITY
    );

    public static List<String> ids() {
        return Arrays.stream(values()).map(s -> s.id).toList();
    }
}
