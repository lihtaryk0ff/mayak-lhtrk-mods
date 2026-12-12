package lhtrk_sndct.profile;

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import lhtrk_sndct.access.LhtrkAccessMod;
import lhtrk_sndct.afk.LhtrkAfkMod;
import net.minecraft.advancements.AdvancementHolder;
import net.minecraft.advancements.DisplayInfo;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentContents;
import net.minecraft.network.chat.FontDescription;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.dialog.ActionButton;
import net.minecraft.server.dialog.CommonButtonData;
import net.minecraft.server.dialog.CommonDialogData;
import net.minecraft.server.dialog.Dialog;
import net.minecraft.server.dialog.DialogAction;
import net.minecraft.server.dialog.Input;
import net.minecraft.server.dialog.MultiActionDialog;
import net.minecraft.server.dialog.action.CustomAll;
import net.minecraft.server.dialog.body.DialogBody;
import net.minecraft.server.dialog.body.PlainMessage;
import net.minecraft.server.dialog.input.SingleOptionInput;
import net.minecraft.server.dialog.input.TextInput;
import net.minecraft.server.level.ServerPlayer;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

public final class ProfileDialog {
    private static final String NS = "lhtrk_profile";
    private static final int MAX_SHOWCASE = 5;
    private static final int WALL_PER_PAGE = 4;
    private static final int PICKER_PER_PAGE = 10;

    // 2-Column Unified Layout Grid (identical across ALL 3 themes: light, dark, book!)
    private static final int GRID_WIDTH = 380;        // Left 156 + Gap 6 + Right 218 = 380px
    private static final int LEFT_COL_W = 156;
    private static final int RIGHT_COL_X = 162;       // 156 + 6
    private static final int RIGHT_COL_W = 218;
    private static final int OUTER_WIN_HALF = 202;    // 404 / 2
    private static final int UNIFIED_WIDGET_WIDTH = 500; // > 405+8 so overlays never line-wrap

    private static final int LEFT_PAD = 10;
    private static final int BIO_PAD = 8;
    private static final int RIGHT_HDR_X = RIGHT_COL_X + 8;    // 170
    private static final int RIGHT_AV_X = RIGHT_COL_X + 7;     // 169 (inside 22x22 avatar box at x_rel=6..27)
    private static final int RIGHT_NOTE_X = RIGHT_COL_X + 36;  // 198 (inside 180x22 speech bubble at x_rel=32..211)
    private static final int AVATAR_LEFT_X = 14;               // (156 - 128) / 2 = 14

    // 10 Badge-style 16x16 icons (height 10, ascent 8 -> exact 11px advance!)
    private static final String ICON_BIO = "\uE150";
    private static final String ICON_TROPHY = "\uE151";
    private static final String ICON_MEDAL = "\uE152";
    private static final String ICON_WALL = "\uE153";
    private static final String ICON_STATS = "\uE154";
    private static final String ICON_PEN = "\uE155";
    private static final String ICON_GEAR = "\uE156";
    private static final String ICON_CLOSE = "\uE157";
    private static final String ICON_STAR = "\uE158";
    private static final String ICON_PROFILE = "\uE159";
    private static final char BAR_SEG = '\uE15A'; // 1x5 white pixel (advance 2 -> + \uE130 = +1px)
    private static final String ICON_ADV_TASK = "\uE15B";      // 32x32 Task advancement frame (adv 33)
    private static final String ICON_ADV_GOAL = "\uE15C";      // 32x32 Goal advancement frame (adv 33)
    private static final String ICON_ADV_CHALLENGE = "\uE15D"; // 32x32 Challenge advancement frame (adv 33)
    private static final String ICON_RPBIO = "\uE15E";         // 16x16 Parchment scroll RP bio icon (adv 11)
    private static final String ICON_BADGE_FRAME = "\uE15F";   // 32x32 Ornate badge frame (adv 33)
    // Bigger Header Icons (13px height -> adv 14px; 16px title icon -> adv 17px)
    private static final String ICON_HDR_BIO = "\uE170";
    private static final String ICON_HDR_TROPHY = "\uE171";
    private static final String ICON_HDR_MEDAL = "\uE172";
    private static final String ICON_HDR_WALL = "\uE173";
    private static final String ICON_HDR_STATS = "\uE174";
    private static final String ICON_HDR_PEN = "\uE175";
    private static final String ICON_HDR_GEAR = "\uE176";
    private static final String ICON_HDR_RPBIO = "\uE177";
    private static final String ICON_TITLE_PROFILE = "\uE178";
    private static final int MAX_PINNED_STATS = 5;

    private static final FontDescription FONT_HEADER_SANS =
            new FontDescription.Resource(Identifier.fromNamespaceAndPath("mayak", "header"));
    private static final FontDescription FONT_HEADER_BOOK =
            new FontDescription.Resource(Identifier.fromNamespaceAndPath("mayak", "book_header"));
    private static final FontDescription FONT_TITLE_SANS =
            new FontDescription.Resource(Identifier.fromNamespaceAndPath("mayak", "title"));
    private static final FontDescription FONT_TITLE_BOOK =
            new FontDescription.Resource(Identifier.fromNamespaceAndPath("mayak", "book_title"));

    private static final String DEFAULT_RP_BIO =
            "Останнє, що лишилося в пам'яті — глухий шум хвиль і холодне світло десь високо над горизонтом. " +
            "Як і чому я опинився на берегах Маяка — суцільна біла пляма. Ні минулого, ні маршруту назад, " +
            "лише дивне відчуття, що цей острів пам'ятає мене краще, ніж я сам.\n\n" +
            "Поки спогади не повернулися, я просто живу далі — будую, досліджую й залишаю власний слід у цих землях.";

    private enum WindowKind { MAIN, VISITOR, SUB, SMALL }

    private record ItemGlyph(String ch, int adv) {}

    private record ThemeSpec(
            String id,
            char glyphBase,
            boolean lightBg,
            int primaryText,
            int secondaryText,
            int mutedText,
            int onlineColor,
            int btnTextPrimary,
            int outerHalfW,
            FontDescription headerFont,
            FontDescription titleFont
    ) {
        char winMainTl() { return (char) (glyphBase + 0); }
        char winMainTr() { return (char) (glyphBase + 1); }
        char winMainBl() { return (char) (glyphBase + 2); }
        char winMainBr() { return (char) (glyphBase + 3); }
        char winVisTl()  { return (char) (glyphBase + 4); }
        char winVisTr()  { return (char) (glyphBase + 5); }
        char winVisBl()  { return (char) (glyphBase + 6); }
        char winVisBr()  { return (char) (glyphBase + 7); }
        char winSubTl()  { return (char) (glyphBase + 8); }
        char winSubTr()  { return (char) (glyphBase + 9); }
        char winSubBl()  { return (char) (glyphBase + 10); }
        char winSubBr()  { return (char) (glyphBase + 11); }
        char winSmTl()   { return (char) (glyphBase + 12); }
        char winSmTr()   { return (char) (glyphBase + 13); }
        char cardInfo()    { return (char) (glyphBase + 14); }
        char cardBio()     { return (char) (glyphBase + 15); }
        char cardShEmpty() { return (char) (glyphBase + 16); }
        char cardShFull()  { return (char) (glyphBase + 17); }
        char cardWall()    { return (char) (glyphBase + 18); }
        String btn189()    { return String.valueOf((char) (glyphBase + 19)); }
        String btn150()    { return String.valueOf((char) (glyphBase + 20)); }
    }

    private static final ThemeSpec THEME_LIGHT = new ThemeSpec(
            "light", '\uE180', true,
            0x2B231D, 0x6B5D50, 0x8A7A6B, 0x1F8A4C, 0x2B231D,
            202, FONT_HEADER_SANS, FONT_TITLE_SANS
    );

    private static final ThemeSpec THEME_DARK = new ThemeSpec(
            "dark", '\uE1A0', false,
            0xE6E9EF, 0x9AA1AE, 0x6E7685, 0x4ADE80, 0xE6E9EF,
            202, FONT_HEADER_SANS, FONT_TITLE_SANS
    );

    private static final ThemeSpec THEME_MIDNIGHT = new ThemeSpec(
            "midnight", '\uE1E0', false,
            0xE2F1FA, 0x8AB4CC, 0x567B94, 0x00F5D4, 0xE2F1FA,
            202, FONT_HEADER_SANS, FONT_TITLE_SANS
    );

    private static final ThemeSpec THEME_BOOK = new ThemeSpec(
            "book", '\uE1C0', true,
            0x362312, 0x694E32, 0x856647, 0x237A3E, 0xF5E6C8,
            212, FONT_HEADER_BOOK, FONT_TITLE_BOOK
    );

    private static final ThemeSpec THEME_GRIMOIRE = new ThemeSpec(
            "grimoire", '\uE200', false,
            0xF2E7D3, 0xC4A8E0, 0x8A72A8, 0x5EEAD4, 0xF5E6C8,
            212, FONT_HEADER_BOOK, FONT_TITLE_BOOK
    );

    private static final DateTimeFormatter DATE_SHORT =
            DateTimeFormatter.ofPattern("dd.MM.yyyy").withZone(ZoneId.of("Europe/Kyiv"));
    private static final DateTimeFormatter DATE_TIME =
            DateTimeFormatter.ofPattern("dd.MM HH:mm").withZone(ZoneId.of("Europe/Kyiv"));

    private static final String[][] THEME_OPTIONS = {
            {"dark",     "Неоновий Графіт"},
            {"light",    "Теплий Шовк (Світла)"},
            {"midnight", "Нічний Маяк (Океан)"},
            {"book",     "Старовинний Сувій (РП)"},
            {"grimoire", "Аметистовий Гримуар (РП)"}
    };

    private static final String[][] ACCENT_PALETTE = {
            // Основні зрозумілі кольори
            {"#EF7FAA", "Рожевий (Маяк)"},
            {"#EF4444", "Червоний"},
            {"#F97316", "Помаранчевий"},
            {"#FEE440", "Золотий"},
            {"#4ADE80", "Зелений"},
            {"#00F5D4", "Бірюзовий"},
            {"#38BDF8", "Небесний"},
            {"#60A5FA", "Синій"},
            {"#C77DFF", "Фіолетовий"},
            {"#F43F5E", "Малиновий"},
            // Тони та напівтони
            {"#FB7185", "Кораловий"},
            {"#FDBA74", "Персиковий"},
            {"#6EE7B7", "М'ятний"},
            {"#A3E635", "Оливковий"},
            {"#DDD6FE", "Лавандовий"},
            {"#D946EF", "Сливовий"},
            {"#D97706", "Бронзовий"},
            {"#CBD5E1", "Сріблястий"},
            // Багатоколірні градієнти!
            {"grad:#EF7FAA-#FEE440", "Градієнт: Світанок"},
            {"grad:#00F5D4-#38BDF8", "Градієнт: Океан"},
            {"grad:#C77DFF-#EF7FAA", "Градієнт: Неон"},
            {"grad:#FF5555-#FEE440", "Градієнт: Полум'я"},
            {"grad:#4ADE80-#00F5D4", "Градієнт: Смарагд"},
            {"grad:#F59E0B-#B45309", "Градієнт: Золото"}
    };

    private static final Map<String, String> BADGE_ICON_GLYPHS = Map.of(
            "badge:event_winner", "\uE160",
            "badge:builder",      "\uE161",
            "badge:helper",       "\uE162",
            "badge:og",           "\uE163",
            "badge:bug_hunter",   "\uE164",
            "badge:explorer",     "\uE165",
            "badge:redstoner",    "\uE166",
            "badge:trader",       "\uE167",
            "badge:artist",       "\uE168",
            "badge:chronicle",    "\uE169"
    );

    private static final String[][] ALL_STAT_DEFS = {
            {"playtime",         "Награний час"},
            {"advancements",     "Досягнення"},
            {"blocks_broken",    "Зламано блоків"},
            {"blocks_placed",    "Поставлено блоків"},
            {"walk",             "Пішки / бігом"},
            {"elytra",           "На елітрах"},
            {"boat_swim",        "Водою (човен/плав.)"},
            {"horse_km",         "Верхи на коні"},
            {"minecart_km",      "На вагонетці"},
            {"mob_kills",        "Переможено мобів"},
            {"deaths",           "Смертей"},
            {"time_since_death", "Без смертей"},
            {"diamonds",         "Видобуто алмазів"},
            {"debris",           "Древні уламки"},
            {"fish",             "Спіймано риби"},
            {"trades",           "Угод із селянами"},
            {"jumps",            "Стрибків"},
            {"damage_dealt",     "Завдано шкоди"},
            {"damage_taken",     "Отримано шкоди"},
            {"animals_bred",     "Вирощено тварин"},
            {"sleeps",           "Ночей у ліжку"},
            {"chests_opened",    "Відкрито скринь"},
            {"crafted",          "Скрафчено предметів"},
            {"enchanted",        "Зачаровано предметів"}
    };

    private static final List<String> DEFAULT_PINNED_STATS = List.of(
            "playtime", "advancements", "blocks_broken", "elytra", "diamonds"
    );

    private static final Map<String, String> UK_LANG = new HashMap<>();
    private static final Map<Integer, Integer> EXACT_CHAR_WIDTHS = new HashMap<>();
    private static final Map<Integer, Integer> HEADER_SANS_WIDTHS = new HashMap<>();
    private static final Map<Integer, Integer> HEADER_BOOK_WIDTHS = new HashMap<>();
    private static final Map<Integer, Integer> TITLE_SANS_WIDTHS = new HashMap<>();
    private static final Map<Integer, Integer> TITLE_BOOK_WIDTHS = new HashMap<>();
    private static final Map<String, ItemGlyph> ITEM_GLYPHS = new HashMap<>();
    private static final Map<Integer, Integer> ITEM_GLYPH_ADV_BY_CHAR = new HashMap<>();

    static {
        Gson gson = new Gson();
        try (InputStream in = ProfileDialog.class.getClassLoader().getResourceAsStream("lhtrk_profile_uk_ua.json")) {
            if (in != null) {
                Map<String, String> loaded = gson.fromJson(
                        new InputStreamReader(in, StandardCharsets.UTF_8),
                        new TypeToken<Map<String, String>>() {}.getType()
                );
                if (loaded != null) UK_LANG.putAll(loaded);
            }
        } catch (Exception ignored) {
        }

        try (InputStream in = ProfileDialog.class.getClassLoader().getResourceAsStream("lhtrk_profile_font_widths.json")) {
            if (in != null) {
                Map<String, Map<String, Integer>> loaded = gson.fromJson(
                        new InputStreamReader(in, StandardCharsets.UTF_8),
                        new TypeToken<Map<String, Map<String, Integer>>>() {}.getType()
                );
                if (loaded != null) {
                    if (loaded.get("sans") != null) loaded.get("sans").forEach((k, v) -> HEADER_SANS_WIDTHS.put(Integer.parseInt(k), v));
                    if (loaded.get("book") != null) loaded.get("book").forEach((k, v) -> HEADER_BOOK_WIDTHS.put(Integer.parseInt(k), v));
                    if (loaded.get("title_sans") != null) loaded.get("title_sans").forEach((k, v) -> TITLE_SANS_WIDTHS.put(Integer.parseInt(k), v));
                    if (loaded.get("title_book") != null) loaded.get("title_book").forEach((k, v) -> TITLE_BOOK_WIDTHS.put(Integer.parseInt(k), v));
                }
            }
        } catch (Exception ignored) {
        }

        try (InputStream in = ProfileDialog.class.getClassLoader().getResourceAsStream("lhtrk_profile_item_glyphs.json")) {
            if (in != null) {
                Map<String, ItemGlyph> loaded = gson.fromJson(
                        new InputStreamReader(in, StandardCharsets.UTF_8),
                        new TypeToken<Map<String, ItemGlyph>>() {}.getType()
                );
                if (loaded != null) {
                    for (var e : loaded.entrySet()) {
                        ItemGlyph raw = e.getValue();
                        if (raw != null && raw.ch() != null && !raw.ch().isEmpty()) {
                            // Scale 16px advance to 22px height: floor(0.5 + actualW16 * 22/16) + 1
                            int adv22 = (int) Math.floor(0.5 + Math.max(1, raw.adv() - 1) * (22.0 / 16.0)) + 1;
                            ItemGlyph scaled = new ItemGlyph(raw.ch(), adv22);
                            ITEM_GLYPHS.put(e.getKey(), scaled);
                            ITEM_GLYPH_ADV_BY_CHAR.put((int) raw.ch().charAt(0), adv22);
                        }
                    }
                }
            }
        } catch (Exception ignored) {
        }

        // Java-exact extracted glyph widths from MC 26.3 ascii.png + nonlatin_european.png + accented.png
        int[] pairs = {
                0x0020, 4, 0x0021, 2, 0x0022, 4, 0x0027, 2, 0x0028, 4, 0x0029, 4, 0x002A, 4, 0x002C, 2,
                0x002E, 2, 0x003A, 2, 0x003B, 2, 0x003C, 5, 0x003E, 5, 0x0040, 7, 0x0049, 4, 0x005B, 4,
                0x005D, 4, 0x0060, 3, 0x0066, 5, 0x0069, 2, 0x006B, 5, 0x006C, 3, 0x0074, 4, 0x007B, 4,
                0x007C, 2, 0x007D, 4, 0x007E, 7, 0x00A1, 2, 0x00A4, 8, 0x00A6, 2, 0x00A8, 4, 0x00A9, 8,
                0x00AA, 5, 0x00AB, 7, 0x00AD, 4, 0x00AE, 8, 0x00B0, 5, 0x00B2, 5, 0x00B3, 5, 0x00B4, 3,
                0x00B6, 7, 0x00B7, 2, 0x00B9, 4, 0x00BA, 5, 0x00BB, 7, 0x00BC, 8, 0x00BD, 8, 0x00BE, 8,
                0x0402, 8, 0x0406, 4, 0x0407, 4, 0x0409, 8, 0x040A, 7, 0x040B, 7, 0x0414, 7, 0x0416, 8,
                0x0424, 8, 0x0426, 7, 0x0428, 8, 0x0429, 9, 0x042A, 7, 0x042B, 8, 0x042E, 8, 0x0433, 5,
                0x0434, 7, 0x043A, 5, 0x0449, 7, 0x044A, 7, 0x044B, 7, 0x044E, 8, 0x0452, 7, 0x0453, 5,
                0x0456, 2, 0x0457, 4, 0x0459, 8, 0x045A, 7, 0x045B, 7, 0x045C, 5, 0x0492, 7, 0x0495, 5,
                0x0496, 9, 0x0497, 7, 0x049A, 7, 0x2010, 4, 0x2011, 4, 0x2013, 7, 0x2014, 9, 0x2018, 3,
                0x2019, 3, 0x201A, 3, 0x201C, 5, 0x201D, 5, 0x201E, 5, 0x2022, 3, 0x2026, 8, 0x2039, 4,
                0x203A, 4, 0x2116, 10, 0x2190, 8, 0x2192, 8, 0x2500, 9, 0x2588, 9, 0x25B8, 6, 0x25C0, 7,
                0x25C6, 7, 0x25CB, 6, 0x25CF, 5, 0x2605, 8, 0x2714, 7, 0x2718, 7, 0x274C, 7, 0x2764, 8,
                0xFF0B, 8,
                // Mayak 10px role/world/time icons (advance 11px)
                0x2600, 11, 0x2618, 11, 0x2668, 11, 0x2727, 11, 0x2756, 11, 0x2726, 11,
                0x25B6, 11, 0x25C9, 11, 0x25C7, 10, 0x263E, 11, 0x26A0, 11, 0x231A, 11,
                // 10 New Badge-style 16x16 profile icons (\uE150..\uE159 -> height 10 -> exact 11px advance!)
                0xE150, 11, 0xE151, 11, 0xE152, 11, 0xE153, 11, 0xE154, 11,
                0xE155, 11, 0xE156, 11, 0xE157, 11, 0xE158, 11, 0xE159, 11,
                // Advancement & Badge frames (32x32 -> adv 33px) + RP Bio (\uE15E -> 11px)
                0xE15B, 33, 0xE15C, 33, 0xE15D, 33, 0xE15E, 11, 0xE15F, 33,
                // 10 Custom 22x22 Badge Icons (\uE160..\uE169 -> adv 23px)
                0xE160, 23, 0xE161, 23, 0xE162, 23, 0xE163, 23, 0xE164, 23,
                0xE165, 23, 0xE166, 23, 0xE167, 23, 0xE168, 23, 0xE169, 23,
                // Bigger Header Icons (\uE170..\uE177 -> 13px -> adv 14px) + Big Title Icon (\uE178 -> 16px -> adv 17px)
                0xE170, 14, 0xE171, 14, 0xE172, 14, 0xE173, 14,
                0xE174, 14, 0xE175, 14, 0xE176, 14, 0xE177, 14, 0xE178, 17
        };
        for (int i = 0; i < pairs.length; i += 2) {
            EXACT_CHAR_WIDTHS.put(pairs[i], pairs[i + 1]);
        }
    }

    private ProfileDialog() {
    }

    private static ThemeSpec themeOf(ProfileStorage.ProfileData data) {
        if (data == null || data.theme == null) return THEME_DARK;
        return switch (data.theme) {
            case "light" -> THEME_LIGHT;
            case "midnight" -> THEME_MIDNIGHT;
            case "book" -> THEME_BOOK;
            case "grimoire" -> THEME_GRIMOIRE;
            default -> THEME_DARK;
        };
    }

    /**
     * Parses primary RGB color from either "#RRGGBB" or "grad:#HEX1-#HEX2".
     */
    private static int primaryAccentRgb(String spec) {
        if (spec == null || spec.isEmpty()) return 0xEF7FAA;
        if (spec.startsWith("grad:") && spec.contains("-")) {
            String first = spec.substring(5, spec.indexOf('-'));
            return parseColor(first, 0xEF7FAA);
        }
        return parseColor(spec, 0xEF7FAA);
    }

    private static int adjustForThemeBg(int rgb, ThemeSpec theme) {
        if (!theme.lightBg()) return rgb;
        int r = (rgb >> 16) & 0xFF;
        int g = (rgb >> 8) & 0xFF;
        int b = rgb & 0xFF;
        double lum = (0.299 * r + 0.587 * g + 0.114 * b) / 255.0;
        if (lum > 0.46) {
            double factor = 0.44 / lum;
            r = Math.max(0, Math.min(255, (int) (r * factor)));
            g = Math.max(0, Math.min(255, (int) (g * factor)));
            b = Math.max(0, Math.min(255, (int) (b * factor)));
        }
        return (r << 16) | (g << 8) | b;
    }

    private static int headerAccentOf(ProfileStorage.ProfileData data, ThemeSpec theme) {
        return adjustForThemeBg(primaryAccentRgb(data.accentColor), theme);
    }

    // ==================== ACTION ROUTER ====================

    public static void handleAction(ServerPlayer viewer, String action, CompoundTag tag) {
        MinecraftServer server = viewer.level().getServer();
        if (server == null) return;

        String targetUuidStr = tag.getStringOr("target", viewer.getUUID().toString());
        ProfileStorage.ProfileData target = resolveByUuid(server, targetUuidStr);
        if (target == null) {
            viewer.sendSystemMessage(Component.literal("◇ Профіль не знайдено.").withColor(0xFF5555));
            return;
        }

        boolean isOwner = viewer.getUUID().toString().equals(target.uuid);
        boolean isStaff = LhtrkAccessMod.hasStaffAccess(viewer.createCommandSourceStack());

        switch (action) {
            case "open" -> openProfile(viewer, target);
            case "stats" -> openStatsDialog(viewer, target);
            case "stats_pin" -> {
                if (isOwner) openPinStatsDialog(viewer, target, Math.max(0, tag.getIntOr("page", 0)));
            }
            case "stats_pin_toggle" -> {
                if (!isOwner) return;
                String key = tag.getStringOr("stat", "");
                int page = Math.max(0, tag.getIntOr("page", 0));
                if (!key.isEmpty()) {
                    if (target.pinnedStats.contains(key)) {
                        target.pinnedStats.remove(key);
                        ProfileStorage.save(target);
                    } else if (target.pinnedStats.size() < MAX_PINNED_STATS) {
                        target.pinnedStats.add(key);
                        ProfileStorage.save(target);
                    } else {
                        viewer.sendSystemMessage(Component.literal("◇ Максимум " + MAX_PINNED_STATS + "/" + MAX_PINNED_STATS + " закріплених пунктів статистики.").withColor(0xFEE440));
                    }
                }
                openPinStatsDialog(viewer, target, page);
            }
            case "stats_pin_reset" -> {
                if (!isOwner) return;
                target.pinnedStats.clear();
                ProfileStorage.save(target);
                openPinStatsDialog(viewer, target, 0);
            }
            case "theme_picker" -> {
                if (isOwner) openThemePicker(viewer, target);
            }
            case "theme_set" -> {
                if (!isOwner) return;
                String newTheme = tag.getStringOr("theme", target.theme);
                if (newTheme.equals("light") || newTheme.equals("dark") || newTheme.equals("midnight")
                        || newTheme.equals("book") || newTheme.equals("grimoire")) {
                    target.theme = newTheme;
                    ProfileStorage.save(target);
                }
                openThemePicker(viewer, target);
            }
            case "accent_picker" -> {
                if (isOwner) openAccentPicker(viewer, target, Math.max(0, tag.getIntOr("page", 0)));
            }
            case "accent_set" -> {
                if (!isOwner) return;
                String newAcc = tag.getStringOr("accent", target.accentColor);
                int page = Math.max(0, tag.getIntOr("page", 0));
                if (isValidAccent(newAcc)) {
                    target.accentColor = newAcc;
                    ProfileStorage.save(target);
                }
                openAccentPicker(viewer, target, page);
            }
            case "rp_bio" -> openRpBioDialog(viewer, target);
            case "rp_bio_edit" -> {
                if (isOwner) openEditRpBioDialog(viewer, target);
            }
            case "rp_bio_save" -> {
                if (!isOwner) return;
                target.rpBio = sanitizeMultiline(tag.getStringOr("rp_bio", ""), 800);
                ProfileStorage.save(target);
                viewer.sendSystemMessage(Component.literal("✦ РП біографію оновлено!").withColor(0xEF7FAA));
                openRpBioDialog(viewer, target);
            }
            case "rp_bio_reset" -> {
                if (!isOwner) return;
                target.rpBio = "";
                ProfileStorage.save(target);
                viewer.sendSystemMessage(Component.literal("✦ РП біографію скинуто до стандартної історії.").withColor(0xEF7FAA));
                openRpBioDialog(viewer, target);
            }
            case "wall" -> openWallDialog(viewer, target, Math.max(0, tag.getIntOr("page", 0)));
            case "wall_write" -> {
                long rem = ProfileStorage.getRemainingWallCooldownMs(target, viewer.getUUID());
                if (rem > 0L) {
                    viewer.sendSystemMessage(Component.literal("◇ Залишати запис на стіні " + target.name + " можна раз на 24 год (залишилось: " + ProfileStorage.formatCooldown(rem) + ").").withColor(0xFF5555));
                    openProfile(viewer, target);
                    return;
                }
                openWriteWallDialog(viewer, target);
            }
            case "wall_submit" -> {
                long rem = ProfileStorage.getRemainingWallCooldownMs(target, viewer.getUUID());
                if (rem > 0L) {
                    viewer.sendSystemMessage(Component.literal("◇ Залишати запис на стіні " + target.name + " можна раз на 24 год (залишилось: " + ProfileStorage.formatCooldown(rem) + ").").withColor(0xFF5555));
                    openProfile(viewer, target);
                    return;
                }
                String text = sanitizeText(tag.getStringOr("comment", ""), 160);
                if (!text.isEmpty()) {
                    ProfileStorage.addWallComment(target, viewer, text);
                    viewer.sendSystemMessage(Component.literal("✦ Коментар додано на стіну " + target.name + "!").withColor(0xEF7FAA));
                }
                openWallDialog(viewer, target, 0);
            }
            case "wall_delete" -> {
                int idx = tag.getIntOr("idx", -1);
                int page = Math.max(0, tag.getIntOr("page", 0));
                if (idx >= 0 && idx < target.wall.size()) {
                    ProfileStorage.WallComment c = target.wall.get(idx);
                    // Owner can manage their own wall; on someone else's wall ONLY your own posts can be deleted!
                    if (isOwner || viewer.getUUID().toString().equals(c.authorUuid)) {
                        target.wall.remove(idx);
                        ProfileStorage.save(target);
                    }
                }
                openWallDialog(viewer, target, page);
            }
            case "edit" -> {
                if (isOwner) openEditProfileDialog(viewer, target);
            }
            case "edit_save" -> {
                if (!isOwner) return;
                String bio = sanitizeMultiline(tag.getStringOr("bio", ""), 200);
                String newAvatarUrl = tag.getStringOr("avatar_url", "").trim();

                target.bio = bio;
                ProfileStorage.save(target);

                String oldUrl = target.avatarUrl != null ? target.avatarUrl : "";
                if (!newAvatarUrl.equals(oldUrl)) {
                    if (newAvatarUrl.isEmpty()) {
                        AvatarManager.setCustomAvatarFromUrlAsync(target, "clear", () -> {
                            AvatarManager.ensureSkinAvatarAsync(target, viewer);
                            server.execute(() -> {
                                viewer.sendSystemMessage(Component.literal("✦ Профіль оновлено (аватарку скинуто до скіна)!").withColor(0xEF7FAA));
                                openProfile(viewer, target);
                            });
                        }, err -> server.execute(() -> viewer.sendSystemMessage(Component.literal("◇ " + err).withColor(0xFF5555))));
                        return;
                    } else {
                        viewer.sendSystemMessage(Component.literal("⏳ Завантажую картинку аватарки (256×256)...").withColor(0x94A3B8));
                        AvatarManager.setCustomAvatarFromUrlAsync(target, newAvatarUrl,
                                () -> server.execute(() -> {
                                    viewer.sendSystemMessage(Component.literal("✦ Профіль та аватарку (256×256 HD) оновлено!").withColor(0xEF7FAA));
                                    openProfile(viewer, target);
                                }),
                                err -> server.execute(() -> {
                                    viewer.sendSystemMessage(Component.literal("◇ " + err).withColor(0xFF5555));
                                    openProfile(viewer, target);
                                }));
                        return;
                    }
                }

                viewer.sendSystemMessage(Component.literal("✦ Профіль оновлено!").withColor(0xEF7FAA));
                openProfile(viewer, target);
            }
            case "showcase" -> {
                if (!isOwner) return;
                ProfileStorage.updateSnapshot(viewer);
                openShowcasePicker(viewer, target, Math.max(0, tag.getIntOr("page", 0)), tag.getStringOr("filter", "").trim());
            }
            case "showcase_toggle" -> {
                if (!isOwner) return;
                String advId = tag.getStringOr("adv", "");
                int page = Math.max(0, tag.getIntOr("page", 0));
                String filter = tag.getStringOr("filter", "").trim();
                if (!advId.isEmpty()) {
                    if (target.showcaseAdvancements.contains(advId)) {
                        target.showcaseAdvancements.remove(advId);
                        ProfileStorage.save(target);
                    } else if (target.showcaseAdvancements.size() < MAX_SHOWCASE) {
                        target.showcaseAdvancements.add(advId);
                        ProfileStorage.save(target);
                    } else {
                        viewer.sendSystemMessage(Component.literal("◇ Максимум " + MAX_SHOWCASE + "/" + MAX_SHOWCASE + " досягнень на вітрині.").withColor(0xFEE440));
                    }
                }
                openShowcasePicker(viewer, target, page, filter);
            }
            case "showcase_clear" -> {
                if (!isOwner) return;
                target.showcaseAdvancements.clear();
                ProfileStorage.save(target);
                openShowcasePicker(viewer, target, 0, "");
            }
            case "badges_picker" -> {
                if (isOwner) openBadgeShowcasePicker(viewer, target);
            }
            case "badge_toggle" -> {
                if (!isOwner) return;
                String bId = tag.getStringOr("badge", "");
                if (!bId.isEmpty() && target.customBadges.contains(bId)) {
                    if (target.showcaseBadges.contains(bId)) {
                        target.showcaseBadges.remove(bId);
                        ProfileStorage.save(target);
                    } else if (target.showcaseBadges.size() < MAX_SHOWCASE) {
                        target.showcaseBadges.add(bId);
                        ProfileStorage.save(target);
                    }
                }
                openBadgeShowcasePicker(viewer, target);
            }
            case "badge_clear" -> {
                if (!isOwner) return;
                target.showcaseBadges.clear();
                ProfileStorage.save(target);
                openBadgeShowcasePicker(viewer, target);
            }
            case "mod_clearbio" -> {
                if (!isStaff) return;
                target.bio = "";
                ProfileStorage.save(target);
                viewer.sendSystemMessage(Component.literal("✦ Біо гравця " + target.name + " очищено.").withColor(0xEF7FAA));
                openProfile(viewer, target);
            }
        }
    }

    // ==================== 2-COLUMN UNIFIED PROFILE (ALL 3 THEMES) ====================

    public static void openProfile(ServerPlayer viewer, ProfileStorage.ProfileData data) {
        MinecraftServer server = viewer.level().getServer();
        ServerPlayer targetOnline = server != null ? server.getPlayerList().getPlayer(UUID.fromString(data.uuid)) : null;
        if (targetOnline != null) {
            ProfileStorage.updateSnapshot(targetOnline);
        }
        AvatarManager.ensureSkinAvatarAsync(data, targetOnline);

        ThemeSpec theme = themeOf(data);
        int rawAccent = primaryAccentRgb(data.accentColor);
        String accSpec = data.accentColor != null ? data.accentColor : "#EF7FAA";
        boolean isOwner = viewer.getUUID().toString().equals(data.uuid);
        boolean isStaff = LhtrkAccessMod.hasStaffAccess(viewer.createCommandSourceStack());

        // Collect showcased advancements & badges
        List<AdvancementHolder> showcasedAdvs = new ArrayList<>();
        if (server != null && data.showcaseAdvancements != null) {
            for (String advIdStr : data.showcaseAdvancements) {
                if (showcasedAdvs.size() >= MAX_SHOWCASE) break;
                Identifier id = Identifier.tryParse(advIdStr);
                if (id == null) continue;
                AdvancementHolder holder = server.getAdvancements().get(id);
                if (holder != null && holder.value().display().isPresent()) {
                    showcasedAdvs.add(holder);
                }
            }
        }
        List<ProfileStorage.BadgeDef> showcasedBadges = collectShowcasedBadges(data);
        List<String> wrappedBio = (data.bio != null && !data.bio.isBlank()) ? wrapByPixels(data.bio, 138, 5) : List.of();

        List<Component> avatarLayers = AvatarManager.getOrBuildAvatarLayers(data, rawAccent);

        // Build exact 34-line 2-column grid (380px wide)
        MutableComponent[] rows = new MutableComponent[34];

        // Line 0: Pure-space anchor for Left Info Card (X=0, 156x210) + 256x256 HD Avatar (X=14) + Right Ach Showcase Card (X=162, 218x84)
        char achCardChar = showcasedAdvs.isEmpty() ? theme.cardShEmpty() : theme.cardShFull();
        rows[0] = buildTopAnchorLine(theme.cardInfo(), achCardChar, avatarLayers);

        // Line 1: Right Card 1 Header ("шапка") -> Вітрина досягнень (bigger 13px icon + 12px bold header font!)
        rows[1] = rightLeftLine(RIGHT_HDR_X,
                iconPrefix(ICON_HDR_TROPHY)
                        .append(headerText(" Вітрина досягнень ", theme, accSpec))
                        .append(styledText("(" + showcasedAdvs.size() + "/" + MAX_SHOWCASE + ")", theme, theme.secondaryText(), false, false)));
        rows[2] = blankGridLine();

        // Lines 3..8: Right Card 1 Body (Empty: skeleton slots + bottom caption; Filled: icons ONLY, zero text below!)
        if (showcasedAdvs.isEmpty()) {
            String hint = isOwner ? "Обери ачівки кнопкою «Вітрина ачівок»" : "Немає виставлених досягнень";
            rows[3] = blankGridLine();
            rows[4] = blankGridLine();
            rows[5] = blankGridLine();
            rows[6] = blankGridLine();
            rows[7] = rightCenteredLine(styledText(trimToPixels(hint, 204, false), theme, theme.mutedText(), false, true));
            rows[8] = blankGridLine();
        } else {
            rows[3] = blankGridLine();
            rows[4] = blankGridLine();
            rows[5] = rightCenteredLine(buildShowcaseAdvIcons(showcasedAdvs, theme));
            rows[6] = blankGridLine();
            rows[7] = blankGridLine();
            rows[8] = blankGridLine();
        }
        rows[9] = blankGridLine(); // 6px gap between Right Card 1 and Right Card 2

        // Line 10: Pure-space anchor for Right Card 2 (Вітрина бейджів, X=162, 218x84)
        char badgeCardChar = showcasedBadges.isEmpty() ? theme.cardShEmpty() : theme.cardShFull();
        rows[10] = rightCardAnchorLine(badgeCardChar);

        // Line 11: Right Card 2 Header ("шапка") -> Вітрина бейджів (bigger 13px icon + 12px bold header font!)
        rows[11] = rightLeftLine(RIGHT_HDR_X,
                iconPrefix(ICON_HDR_MEDAL)
                        .append(headerText(" Вітрина бейджів ", theme, accSpec))
                        .append(styledText("(" + showcasedBadges.size() + "/" + MAX_SHOWCASE + ")", theme, theme.secondaryText(), false, false)));
        rows[12] = blankGridLine();

        // Lines 13..15: Right Card 2 Body (Empty: skeleton slots only; Filled: 5 big centered badge icons on line 14!)
        if (showcasedBadges.isEmpty()) {
            rows[13] = blankGridLine();
            rows[14] = blankGridLine();
            rows[15] = blankGridLine();
        } else {
            rows[13] = blankGridLine();
            rows[14] = rightCenteredLine(buildShowcaseBadgeIcons(showcasedBadges, theme));
            rows[15] = blankGridLine();
        }

        // Line 16: Left Player Name (cleanly below 256x256 avatar — ZERO overlap!)
        String displayName = trimToPixels(data.name, 134, true);
        MutableComponent leftName = headerText(displayName, theme, accSpec);
        if (data.title != null && !data.title.isEmpty()) {
            int remPx = 136 - exactPixelWidth(leftName) - 8;
            if (remPx >= 24) {
                leftName.append(styledText(" «" + trimToPixels(data.title, remPx, false) + "»",
                        theme, theme.lightBg() ? 0x9A6B16 : 0xFEE440, false, false));
            }
        }
        rows[16] = twoColLine(LEFT_PAD, leftName, RIGHT_HDR_X, null);

        // Line 17: Left Online Status & World + Right Card 2 bottom caption (7 lines below card start -> cleanly BELOW 32x32 skeleton slots!)
        MutableComponent leftStatus = Component.empty();
        if (targetOnline != null) {
            if (LhtrkAfkMod.isAfk(targetOnline)) {
                leftStatus.append(styledText("● AFK ", theme, theme.secondaryText(), false, false));
            } else {
                leftStatus.append(styledText("● У грі ", theme, theme.onlineColor(), false, false));
            }
            String dimId = targetOnline.level().dimension().identifier().toString();
            String wLbl = worldLabel(dimId);
            leftStatus.append(iconPrefix(worldIcon(dimId)))
                    .append(styledText(" " + trimToPixels(wLbl, 74, false), theme, theme.secondaryText(), false, false));
        } else {
            leftStatus.append(styledText("○ Офлайн", theme, theme.mutedText(), false, false));
            if (data.lastSeenMs > 0) {
                leftStatus.append(styledText(" • " + DATE_TIME.format(Instant.ofEpochMilli(data.lastSeenMs)), theme, theme.mutedText(), false, false));
            }
        }
        MutableComponent rightLine17 = null;
        if (showcasedBadges.isEmpty()) {
            String bHint = (isOwner && !data.customBadges.isEmpty())
                    ? "Обери бейджі кнопкою «Вітрина бейджів»"
                    : "Особливі бейджі ще не отримано";
            rightLine17 = styledText(trimToPixels(bHint, 204, false), theme, theme.mutedText(), false, true);
        }
        rows[17] = twoColLineRightCentered(LEFT_PAD, leftStatus, rightLine17);

        // Line 18: Left Role Badge
        MutableComponent leftRole = iconPrefix(roleIcon(data.stats.role))
                .append(styledText(" " + roleText(data.stats.role), theme, roleColor(data.stats.role, theme), false, false));
        rows[18] = twoColLine(LEFT_PAD, leftRole, RIGHT_HDR_X, null);

        // Line 19: Left Playtime
        MutableComponent leftTime = iconPrefix("\u231A")
                .append(styledText(" " + formatMinutes(data.stats.playTimeMinutes),
                        theme, theme.lightBg() ? 0x8F5E0A : 0xFEE440, false, false));
        rows[19] = twoColLine(LEFT_PAD, leftTime, RIGHT_HDR_X, null);

        // Line 20: Right Card 3 (Стіна профілю, X=162, 218x114) overlay + Left Advancements (yellow star aligned with 11px icons!)
        MutableComponent leftAdv = noShadowShift(1)
                .append(styledText("★", theme, theme.lightBg() ? 0xB47B00 : 0xFEE440, false, false))
                .append(noShadowShift(2))
                .append(styledText(" " + data.stats.advancements + " ачівок", theme, theme.lightBg() ? 0xB83B6A : 0xEF7FAA, false, false));
        rows[20] = rightCardOverlayWithLeft(theme.cardWall(), LEFT_PAD, leftAdv);

        // Line 21: Clean vertical breathing room on Left (separates stats from join date!) + Right Card 3 Header
        MutableComponent wallHdr = iconPrefix(ICON_HDR_WALL)
                .append(headerText(" Стіна профілю ", theme, accSpec))
                .append(styledText("(" + data.wall.size() + ")", theme, theme.secondaryText(), false, false));
        rows[21] = twoColLine(LEFT_PAD, null, RIGHT_HDR_X, wallHdr);

        // Prepare up to 3 Wall Comments + their 64x64->20x20 GUI px mini-avatars!
        MutableComponent[] wallTop = new MutableComponent[3];
        MutableComponent[] wallBot = new MutableComponent[3];
        @SuppressWarnings("unchecked")
        List<Component>[] wallAvatars = new List[3];
        if (data.wall.isEmpty()) {
            wallTop[0] = styledText("На стіні ще немає записів —", theme, theme.mutedText(), false, true);
            wallBot[0] = styledText("напиши першим!", theme, theme.mutedText(), false, true);
        } else {
            int cnt = Math.min(3, data.wall.size());
            for (int i = 0; i < cnt; i++) {
                ProfileStorage.WallComment c = data.wall.get(i);
                wallAvatars[i] = AvatarManager.getOrBuildWallMiniAvatarLayers(c, rawAccent);
                String auth = trimToPixels(c.authorName, 84, true);
                wallTop[i] = headerText(auth, theme, accSpec)
                        .append(styledText(" • " + DATE_TIME.format(Instant.ofEpochMilli(c.timestampMs)), theme, theme.mutedText(), false, false));
                wallBot[i] = styledText("«" + trimToPixels(c.text, 160, false) + "»", theme, theme.primaryText(), false, false);
            }
        }

        // Line 22: Left First Joined Date (cleanly separated at bottom of Left Card 1!) + Right Wall Mini-Avatar #1
        MutableComponent leftJoined = data.firstJoinedMs > 0
                ? styledText("На Маяку з " + DATE_SHORT.format(Instant.ofEpochMilli(data.firstJoinedMs)), theme, theme.mutedText(), false, false)
                : null;
        rows[22] = withWallMiniAvatar(twoColLine(LEFT_PAD, leftJoined, RIGHT_HDR_X, null), wallAvatars[0]);

        // Line 23: Left 6px gap + Right Wall Comment #1 top
        rows[23] = twoColLine(LEFT_PAD, null, RIGHT_NOTE_X, wallTop[0]);

        // Line 24: Left Card 2 (Про себе, X=0, 156x78) overlay + Right Wall Comment #1 bottom
        rows[24] = leftCardOverlayWithRight(theme.cardBio(), RIGHT_NOTE_X, wallBot[0]);

        // Line 25: Left Card 2 Header ("шапка": Про себе) + Right Wall Mini-Avatar #2
        MutableComponent bioHdr = iconPrefix(ICON_HDR_BIO)
                .append(headerText(" Про себе", theme, accSpec));
        rows[25] = withWallMiniAvatar(twoColLine(BIO_PAD, bioHdr, RIGHT_NOTE_X, null), wallAvatars[1]);

        // Line 26: Left space below bio header + Right Wall Comment #2 top
        rows[26] = twoColLine(BIO_PAD, null, RIGHT_NOTE_X, wallTop[1]);

        // Lines 27..31: Left Wrapped Bio (up to 4 lines!) + Right Wall Comments #2/#3 + Mini-Avatar #3
        MutableComponent[] bioComps = new MutableComponent[5];
        if (wrappedBio.isEmpty()) {
            bioComps[0] = styledText("Гравець ще не додав", theme, theme.mutedText(), false, true);
            bioComps[1] = styledText("опис профілю.", theme, theme.mutedText(), false, true);
        } else {
            for (int i = 0; i < Math.min(5, wrappedBio.size()); i++) {
                bioComps[i] = styledText(wrappedBio.get(i), theme, theme.primaryText(), false, false);
            }
        }

        rows[27] = twoColLine(BIO_PAD, bioComps[0], RIGHT_NOTE_X, wallBot[1]);
        rows[28] = withWallMiniAvatar(twoColLine(BIO_PAD, bioComps[1], RIGHT_NOTE_X, null), wallAvatars[2]);
        rows[29] = twoColLine(BIO_PAD, bioComps[2], RIGHT_NOTE_X, wallTop[2]);
        rows[30] = twoColLine(BIO_PAD, bioComps[3], RIGHT_NOTE_X, wallBot[2]);
        rows[31] = twoColLine(BIO_PAD, bioComps[4], RIGHT_NOTE_X, null);
        rows[32] = blankGridLine();
        rows[33] = blankGridLine();

        MutableComponent unified = Component.empty();
        for (int i = 0; i < rows.length; i++) {
            if (i > 0) unified.append(Component.literal("\n"));
            unified.append(rows[i]);
        }
        List<DialogBody> body = List.of(new PlainMessage(unified, UNIFIED_WIDGET_WIDTH));

        // Bottom Action Buttons (189 + 2 + 189 = 380px exact width! Owner: 8 btns = 4 exact rows of 2!)
        int bCol = theme.btnTextPrimary();
        List<ActionButton> actions = new ArrayList<>();
        actions.add(styledBtn189(theme, ICON_STATS, "Статистика", bCol, "stats", targetTag(data.uuid)));
        actions.add(styledBtn189(theme, ICON_RPBIO, "РП біо", bCol, "rp_bio", targetTag(data.uuid)));
        actions.add(styledBtn189(theme, ICON_WALL, "Стіна (" + data.wall.size() + ")", bCol, "wall", targetTag(data.uuid)));
        actions.add(styledBtn189(theme, ICON_PEN, "Написати на стіні", bCol, "wall_write", targetTag(data.uuid)));

        if (isOwner) {
            actions.add(styledBtn189(theme, ICON_TROPHY, "Вітрина ачівок", bCol, "showcase", targetTag(data.uuid)));
            actions.add(styledBtn189(theme, ICON_MEDAL, "Вітрина бейджів", bCol, "badges_picker", targetTag(data.uuid)));
            actions.add(styledBtn189(theme, ICON_GEAR, "Редагувати профіль", bCol, "edit", targetTag(data.uuid)));
        } else if (isStaff) {
            actions.add(styledBtn189(theme, ICON_GEAR, "Очистити біо", 0xFF5555, "mod_clearbio", targetTag(data.uuid)));
        }

        MutableComponent cleanTitle = iconPrefix(ICON_TITLE_PROFILE)
                .append(titleText(" Профіль • " + data.name, theme, accSpec));
        showDialog(viewer, withOuterWindow(cleanTitle, theme, WindowKind.MAIN), body, List.of(), actions, 2, styledCloseBtn189(theme));
    }

    private static MutableComponent titleText(String text, ThemeSpec theme, String accentSpec) {
        return styledFontText(text, theme, accentSpec, theme.titleFont());
    }

    private static MutableComponent headerText(String text, ThemeSpec theme, String accentSpec) {
        return styledFontText(text, theme, accentSpec, theme.headerFont());
    }

    private static MutableComponent styledFontText(String text, ThemeSpec theme, String accentSpec, FontDescription font) {
        if (accentSpec != null && accentSpec.startsWith("grad:") && accentSpec.contains("-")) {
            int dash = accentSpec.indexOf('-');
            int c1 = adjustForThemeBg(parseColor(accentSpec.substring(5, dash), 0xEF7FAA), theme);
            int c2 = adjustForThemeBg(parseColor(accentSpec.substring(dash + 1), 0xFEE440), theme);
            int r1 = (c1 >> 16) & 0xFF, g1 = (c1 >> 8) & 0xFF, b1 = c1 & 0xFF;
            int r2 = (c2 >> 16) & 0xFF, g2 = (c2 >> 8) & 0xFF, b2 = c2 & 0xFF;
            MutableComponent out = Component.empty();
            int len = text.length();
            for (int i = 0; i < len; i++) {
                double t = len <= 1 ? 0.0 : (double) i / (len - 1);
                int r = (int) Math.round(r1 + (r2 - r1) * t);
                int g = (int) Math.round(g1 + (g2 - g1) * t);
                int b = (int) Math.round(b1 + (b2 - b1) * t);
                Style st = Style.EMPTY.withColor((r << 16) | (g << 8) | b).withFont(font);
                if (theme.lightBg()) st = st.withoutShadow();
                out.append(Component.literal(String.valueOf(text.charAt(i))).setStyle(st));
            }
            return out;
        }
        Style st = Style.EMPTY.withColor(adjustForThemeBg(primaryAccentRgb(accentSpec), theme)).withFont(font);
        if (theme.lightBg()) st = st.withoutShadow();
        return Component.literal(text).setStyle(st);
    }

    private static MutableComponent headerText(String text, ThemeSpec theme, int color) {
        Style st = Style.EMPTY.withColor(color).withFont(theme.headerFont());
        if (theme.lightBg()) {
            st = st.withoutShadow();
        }
        return Component.literal(text).setStyle(st);
    }

    private static MutableComponent styledText(String text, ThemeSpec theme, int color, boolean bold, boolean italic) {
        Style st = Style.EMPTY.withColor(color).withBold(bold).withItalic(italic);
        if (theme.lightBg()) {
            st = st.withoutShadow();
        }
        return Component.literal(text).setStyle(st);
    }

    private static MutableComponent withWallMiniAvatar(MutableComponent baseLine, List<Component> miniLayers) {
        if (miniLayers == null || miniLayers.isEmpty()) return baseLine;
        MutableComponent out = Component.empty();
        out.append(noShadowShift(RIGHT_AV_X));
        for (Component layer : miniLayers) {
            out.append(layer);
        }
        out.append(noShadowShift(-RIGHT_AV_X)); // net shift 0px before baseLine!
        out.append(baseLine);
        return out;
    }

    // ==================== 2-COLUMN LINE BUILDERS ====================

    private static MutableComponent buildTopAnchorLine(char leftInfoCard, char rightShowcaseCard, List<Component> avatarLayers) {
        MutableComponent line = Component.empty();
        // 1) Left Info Card (156px -> advance 157px, rewind -157px to X=0)
        line.append(Component.literal(leftInfoCard + pxShift(-157)).setStyle(Style.EMPTY.withColor(0xFFFFFF).withoutShadow()));
        // 2) Right Showcase Card at X=162 (shift +162, draw 218px -> advance 219 -> reaches 381, rewind -381 to X=0)
        line.append(Component.literal(pxShift(RIGHT_COL_X) + rightShowcaseCard + pxShift(-(RIGHT_COL_X + 219)))
                .setStyle(Style.EMPTY.withColor(0xFFFFFF).withoutShadow()));
        // 3) Move to X=14 (avatar origin) and emit all cached 256x256 2x2-subpixel layers (each net width = 0px!)
        line.append(noShadowShift(AVATAR_LEFT_X));
        for (Component layer : avatarLayers) {
            line.append(layer);
        }
        // 4) Pad from X=14 to exact GRID_WIDTH (380px)
        line.append(noShadowShift(GRID_WIDTH - AVATAR_LEFT_X));
        return line;
    }

    private static MutableComponent rightCardAnchorLine(char rightCard) {
        return Component.empty()
                .append(Component.literal(pxShift(RIGHT_COL_X) + rightCard + pxShift(-(RIGHT_COL_X + 219)))
                        .setStyle(Style.EMPTY.withColor(0xFFFFFF).withoutShadow()))
                .append(noShadowShift(GRID_WIDTH));
    }

    private static MutableComponent rightCardOverlayWithLeft(char rightCard, int leftX, MutableComponent leftContent) {
        MutableComponent line = Component.empty();
        line.append(Component.literal(pxShift(RIGHT_COL_X) + rightCard + pxShift(-(RIGHT_COL_X + 219)))
                .setStyle(Style.EMPTY.withColor(0xFFFFFF).withoutShadow()));
        line.append(twoColLine(leftX, leftContent, RIGHT_HDR_X, null));
        return line;
    }

    private static MutableComponent leftCardOverlayWithRight(char leftCard, int rightX, MutableComponent rightContent) {
        MutableComponent line = Component.empty();
        line.append(Component.literal(leftCard + pxShift(-157)).setStyle(Style.EMPTY.withColor(0xFFFFFF).withoutShadow()));
        line.append(twoColLine(BIO_PAD, null, rightX, rightContent));
        return line;
    }

    private static MutableComponent twoColLine(int leftX, MutableComponent leftContent, int rightX, MutableComponent rightContent) {
        MutableComponent row = Component.empty();
        int cur = 0;
        if (leftContent != null) {
            if (leftX > cur) {
                row.append(noShadowShift(leftX - cur));
                cur = leftX;
            }
            row.append(leftContent);
            cur += exactPixelWidth(leftContent);
        }
        if (rightContent != null) {
            int dx = rightX - cur;
            if (dx != 0) {
                row.append(noShadowShift(dx));
                cur = rightX;
            }
            row.append(rightContent);
            cur += exactPixelWidth(rightContent);
        }
        int rem = GRID_WIDTH - cur;
        if (rem != 0) {
            row.append(noShadowShift(rem));
        }
        return row;
    }

    private static MutableComponent twoColLineRightCentered(int leftX, MutableComponent leftContent, MutableComponent rightCentered) {
        if (rightCentered == null) {
            return twoColLine(leftX, leftContent, RIGHT_HDR_X, null);
        }
        int rw = exactPixelWidth(rightCentered);
        int rx = RIGHT_COL_X + Math.max(4, (RIGHT_COL_W - rw) / 2);
        return twoColLine(leftX, leftContent, rx, rightCentered);
    }

    private static MutableComponent rightLeftLine(int rightX, MutableComponent rightContent) {
        return twoColLine(LEFT_PAD, null, rightX, rightContent);
    }

    private static MutableComponent rightCenteredLine(MutableComponent rightContent) {
        int rw = exactPixelWidth(rightContent);
        int rx = RIGHT_COL_X + Math.max(4, (RIGHT_COL_W - rw) / 2);
        return twoColLine(LEFT_PAD, null, rx, rightContent);
    }

    private static MutableComponent buildProgressBar(int widthPx, int done, int total, int barColor) {
        int filled = total <= 0 ? 0 : Math.max(0, Math.min(widthPx, (int) Math.round((done * (double) widthPx) / total)));
        if (done > 0 && filled == 0) filled = 2;
        MutableComponent bar = Component.empty();
        if (filled > 0) {
            StringBuilder sb = new StringBuilder(filled * 2);
            for (int i = 0; i < filled; i++) {
                sb.append(BAR_SEG).append('\uE130'); // +2 - 1 = +1px exact!
            }
            bar.append(Component.literal(sb.toString()).setStyle(Style.EMPTY.withColor(barColor).withoutShadow()));
        }
        if (filled < widthPx) {
            bar.append(noShadowShift(widthPx - filled));
        }
        return bar;
    }

    private static MutableComponent buildShowcaseAdvIcons(List<AdvancementHolder> list, ThemeSpec theme) {
        MutableComponent row = Component.empty();
        for (int i = 0; i < list.size(); i++) {
            if (i > 0) {
                row.append(noShadowShift(7)); // 5 * 33 + 4 * 7 = 193px -> dead-centered in 218px!
            }
            DisplayInfo disp = list.get(i).value().display().get();
            String frameGlyph = switch (disp.type()) {
                case CHALLENGE -> ICON_ADV_CHALLENGE;
                case GOAL -> ICON_ADV_GOAL;
                case TASK -> ICON_ADV_TASK;
            };
            String typeLabel = switch (disp.type()) {
                case CHALLENGE -> "Виклик";
                case GOAL -> "Ціль";
                case TASK -> "Завдання";
            };
            int hoverColor = switch (disp.type()) {
                case CHALLENGE -> 0xC77DFF;
                case GOAL -> 0x38BDF8;
                case TASK -> 0x4ADE80;
            };
            String ukTitle = resolveUkrainian(disp.title());
            String ukDesc = resolveUkrainian(disp.description());
            Component hover = Component.literal(ukTitle).withStyle(s -> s.withColor(hoverColor).withBold(true))
                    .append(Component.literal("  •  " + typeLabel).withColor(0x94A3B8))
                    .append(Component.literal("\n" + ukDesc).withColor(0xE2E8F0));

            String itemId = BuiltInRegistries.ITEM.getKey(disp.icon().item().value()).toString();
            ItemGlyph ig = ITEM_GLYPHS.get(itemId);
            StringBuilder slotSeq = new StringBuilder();
            slotSeq.append(frameGlyph); // 32x32 frame -> advances +33px
            if (ig != null) {
                int drawnW = Math.max(1, ig.adv() - 1);
                int offX = 5 + (22 - drawnW) / 2;
                slotSeq.append(pxShift(-(33 - offX)));
                slotSeq.append(ig.ch());
                slotSeq.append(pxShift(33 - (offX + ig.adv())));
            } else {
                slotSeq.append(pxShift(-23)).append(ICON_HDR_TROPHY).append(pxShift(9));
            }
            Style slotStyle = Style.EMPTY.withColor(0xFFFFFF).withoutShadow()
                    .withHoverEvent(new HoverEvent.ShowText(hover));
            row.append(Component.literal(slotSeq.toString()).setStyle(slotStyle));
        }
        return row;
    }

    private static MutableComponent buildShowcaseBadgeIcons(List<ProfileStorage.BadgeDef> list, ThemeSpec theme) {
        MutableComponent row = Component.empty();
        for (int i = 0; i < list.size(); i++) {
            if (i > 0) {
                row.append(noShadowShift(7)); // 5 * 33 + 4 * 7 = 193px -> dead-centered in 218px!
            }
            ProfileStorage.BadgeDef b = list.get(i);
            int rawCol = parseColor(b.color, 0xFEE440);
            String cleanName = stripUnsupportedEmoji(b.name);
            Component hover = Component.literal(cleanName).withStyle(s -> s.withColor(rawCol).withBold(true))
                    .append(Component.literal("  •  Особливий бейдж").withColor(0x94A3B8))
                    .append(Component.literal("\n" + b.description).withColor(0xE2E8F0));

            String customGlyph = BADGE_ICON_GLYPHS.get(b.iconItem);
            if (customGlyph == null) {
                customGlyph = BADGE_ICON_GLYPHS.get("badge:" + b.id);
            }
            ItemGlyph itemFallback = customGlyph == null ? ITEM_GLYPHS.get(b.iconItem) : null;

            StringBuilder slotSeq = new StringBuilder();
            slotSeq.append(ICON_BADGE_FRAME); // 32x32 frame -> advances +33px
            if (customGlyph != null) {
                // 22x22 badge icon (adv 23): center inside 32x32 frame at +5px!
                slotSeq.append(pxShift(-28)).append(customGlyph).append(pxShift(5));
            } else if (itemFallback != null) {
                int drawnW = Math.max(1, itemFallback.adv() - 1);
                int offX = 5 + (22 - drawnW) / 2;
                slotSeq.append(pxShift(-(33 - offX))).append(itemFallback.ch()).append(pxShift(33 - (offX + itemFallback.adv())));
            } else {
                slotSeq.append(pxShift(-23)).append(ICON_HDR_MEDAL).append(pxShift(9));
            }
            Style slotStyle = Style.EMPTY.withColor(0xFFFFFF).withoutShadow()
                    .withHoverEvent(new HoverEvent.ShowText(hover));
            row.append(Component.literal(slotSeq.toString()).setStyle(slotStyle));
        }
        return row;
    }

    private static int clampForLightBg(int rgb) {
        int r = (rgb >> 16) & 0xFF, g = (rgb >> 8) & 0xFF, b = rgb & 0xFF;
        double lum = (0.299 * r + 0.587 * g + 0.114 * b) / 255.0;
        if (lum > 0.48) {
            double f = 0.45 / lum;
            r = (int) (r * f); g = (int) (g * f); b = (int) (b * f);
        }
        return ((r & 0xFF) << 16) | ((g & 0xFF) << 8) | (b & 0xFF);
    }

    private static MutableComponent iconPrefix(String iconGlyph) {
        return Component.literal(iconGlyph).setStyle(Style.EMPTY.withColor(0xFFFFFF).withoutShadow());
    }

    private static MutableComponent noShadowShift(int px) {
        return Component.literal(pxShift(px)).setStyle(Style.EMPTY.withoutShadow());
    }

    private static MutableComponent blankGridLine() {
        return noShadowShift(GRID_WIDTH);
    }

    /**
     * Wraps dialog title with the 404px outer themed window frame, compensating for the
     * 20px warning button + 10px gap (+15px offset) so the 404px window sits dead-center!
     */
    private static Component withOuterWindow(MutableComponent cleanTitle, ThemeSpec theme, WindowKind kind) {
        int titleW = exactPixelWidth(cleanTitle);
        int halfW = theme.outerHalfW(); // 202 for light/dark (404px), 212 for book (424px with bookmark tabs!)
        int dx = (titleW + 30) / 2 - halfW;
        int pairAdv = halfW * 2 + 1;
        StringBuilder win = new StringBuilder();
        win.append(pxShift(dx));
        switch (kind) {
            case MAIN -> {
                win.append(theme.winMainTl()).append('\uE130').append(theme.winMainTr()).append(pxShift(-pairAdv));
                win.append(theme.winMainBl()).append('\uE130').append(theme.winMainBr()).append(pxShift(-(dx + pairAdv)));
            }
            case VISITOR -> {
                win.append(theme.winVisTl()).append('\uE130').append(theme.winVisTr()).append(pxShift(-pairAdv));
                win.append(theme.winVisBl()).append('\uE130').append(theme.winVisBr()).append(pxShift(-(dx + pairAdv)));
            }
            case SUB -> {
                win.append(theme.winSubTl()).append('\uE130').append(theme.winSubTr()).append(pxShift(-pairAdv));
                win.append(theme.winSubBl()).append('\uE130').append(theme.winSubBr()).append(pxShift(-(dx + pairAdv)));
            }
            case SMALL -> {
                win.append(theme.winSmTl()).append('\uE130').append(theme.winSmTr()).append(pxShift(-(dx + pairAdv)));
            }
        }
        return Component.literal(win.toString()).setStyle(Style.EMPTY.withColor(0xFFFFFF).withoutShadow())
                .append(cleanTitle);
    }

    // ==================== THEMED ACTION BUTTONS ====================

    private static ActionButton styledBtn189(ThemeSpec theme, String iconGlyph, String text, int color, String actionPath, CompoundTag payload) {
        return styledBtn(189, theme.btn189(), iconGlyph, text, color, actionPath, payload, Optional.empty());
    }

    private static ActionButton styledBtn150(ThemeSpec theme, String iconGlyph, String text, int color, String actionPath, CompoundTag payload) {
        return styledBtn(150, theme.btn150(), iconGlyph, text, color, actionPath, payload, Optional.empty());
    }

    private static ActionButton styledBtn(int width, String skinGlyph, String iconGlyph, String text, int color,
                                          String actionPath, CompoundTag payload, Optional<Component> tooltip) {
        MutableComponent content = Component.empty();
        if (iconGlyph != null && !iconGlyph.isEmpty()) {
            content.append(iconPrefix(iconGlyph)).append(Component.literal(" "));
        }
        content.append(Component.literal(text).withColor(color));

        int contentW = exactPixelWidth(content);
        int dx = -(width - contentW) / 2;
        int skinAdv = width + 1;
        MutableComponent skinned = Component.literal(pxShift(dx) + skinGlyph + pxShift(-(dx + skinAdv)))
                .setStyle(Style.EMPTY.withColor(0xFFFFFF).withoutShadow())
                .append(content);

        return new ActionButton(
                new CommonButtonData(skinned, tooltip, width),
                Optional.of(new CustomAll(Identifier.fromNamespaceAndPath(NS, actionPath), Optional.of(payload)))
        );
    }

    private static ActionButton styledCloseBtn(ThemeSpec theme) {
        return styledCloseBtnWidth(150, theme.btn150(), theme);
    }

    private static ActionButton styledCloseBtn189(ThemeSpec theme) {
        return styledCloseBtnWidth(189, theme.btn189(), theme);
    }

    private static ActionButton styledCloseBtnWidth(int width, String skinGlyph, ThemeSpec theme) {
        int closeCol = (theme == THEME_LIGHT) ? 0xB91C1C : 0xFF6B6B;
        MutableComponent content = iconPrefix(ICON_CLOSE).append(Component.literal(" Закрити").withColor(closeCol));
        int contentW = exactPixelWidth(content);
        int dx = -(width - contentW) / 2;
        MutableComponent skinned = Component.literal(pxShift(dx) + skinGlyph + pxShift(-(dx + width + 1)))
                .setStyle(Style.EMPTY.withColor(0xFFFFFF).withoutShadow())
                .append(content);
        return new ActionButton(new CommonButtonData(skinned, width), Optional.empty());
    }

    // ==================== THEMED SUB-MENUS ====================

    private static void openRpBioDialog(ServerPlayer viewer, ProfileStorage.ProfileData data) {
        ThemeSpec theme = themeOf(data);
        int hdrAccent = headerAccentOf(data, theme);
        boolean isOwner = viewer.getUUID().toString().equals(data.uuid);
        boolean usingDefault = (data.rpBio == null || data.rpBio.isBlank());
        String text = usingDefault ? DEFAULT_RP_BIO : data.rpBio;

        List<String> wrapped = wrapByPixels(text, 344, 15);
        List<MutableComponent> lines = new ArrayList<>();
        lines.add(subLeftLine(iconPrefix(ICON_RPBIO).append(headerText(" Історія мандрівника", theme, hdrAccent))));
        lines.add(blankGridLine());
        for (String line : wrapped) {
            lines.add(subLeftLine(styledText(line, theme, theme.primaryText(), false, usingDefault)));
        }
        if (usingDefault) {
            lines.add(blankGridLine());
            String hint = isOwner
                    ? "Це стандартна історія — ти можеш змінити її кнопкою нижче."
                    : "Гравець ще не розкрив власні спогади.";
            lines.add(subLeftLine(styledText(hint, theme, theme.mutedText(), false, true)));
        }

        MutableComponent unified = Component.empty();
        for (int i = 0; i < lines.size(); i++) {
            if (i > 0) unified.append(Component.literal("\n"));
            unified.append(lines.get(i));
        }

        List<ActionButton> actions = new ArrayList<>();
        if (isOwner) {
            actions.add(styledBtn150(theme, ICON_PEN, "Редагувати РП біо", theme.btnTextPrimary(), "rp_bio_edit", targetTag(data.uuid)));
        }

        ActionButton backFooter = styledBtn150(theme, "", "← Назад до профілю", theme.btnTextPrimary(), "open", targetTag(data.uuid));
        MutableComponent title = iconPrefix(ICON_HDR_RPBIO).append(headerText(" РП біо • " + data.name, theme, data.accentColor));
        showDialogWithFooter(viewer, withOuterWindow(title, theme, WindowKind.MAIN), List.of(new PlainMessage(unified, UNIFIED_WIDGET_WIDTH)), List.of(), actions, 2, backFooter);
    }

    private static void openEditRpBioDialog(ServerPlayer viewer, ProfileStorage.ProfileData data) {
        ThemeSpec theme = themeOf(data);
        int hdrAccent = headerAccentOf(data, theme);
        String current = (data.rpBio != null && !data.rpBio.isBlank()) ? data.rpBio : DEFAULT_RP_BIO;
        if (current.length() > 800) current = current.substring(0, 800);

        List<DialogBody> body = List.of(
                new PlainMessage(styledText("Напиши передісторію свого персонажа на Маяку (до 800 символів). Якщо стерти текст — повернеться стандартна історія.", theme, theme.secondaryText(), false, false), 350)
        );
        List<Input> inputs = List.of(
                new Input("rp_bio", new TextInput(
                        310,
                        headerText("РП біографія", theme, hdrAccent),
                        true,
                        current,
                        800,
                        Optional.of(new TextInput.MultilineOptions(Optional.of(6), Optional.of(108)))
                ))
        );
        List<ActionButton> actions = List.of(
                styledBtn150(theme, ICON_PEN, "Зберегти", theme.onlineColor(), "rp_bio_save", targetTag(data.uuid)),
                styledBtn150(theme, ICON_CLOSE, "Скинути до стандартної", (theme == THEME_LIGHT) ? 0xB91C1C : 0xFF6B6B, "rp_bio_reset", targetTag(data.uuid))
        );
        ActionButton backFooter = styledBtn150(theme, "", "← Назад до РП біо", theme.btnTextPrimary(), "rp_bio", targetTag(data.uuid));
        MutableComponent title = iconPrefix(ICON_HDR_RPBIO).append(headerText(" Редагування РП біо", theme, data.accentColor));
        showDialogWithFooter(viewer, withOuterWindow(title, theme, WindowKind.MAIN), body, inputs, actions, 2, backFooter);
    }

    private static void openStatsDialog(ServerPlayer viewer, ProfileStorage.ProfileData data) {
        ThemeSpec theme = themeOf(data);
        String accSpec = data.accentColor != null ? data.accentColor : "#EF7FAA";
        boolean isOwner = viewer.getUUID().toString().equals(data.uuid);

        List<String> pinned = (data.pinnedStats != null && !data.pinnedStats.isEmpty())
                ? new ArrayList<>(data.pinnedStats)
                : new ArrayList<>(DEFAULT_PINNED_STATS);

        List<MutableComponent> lines = new ArrayList<>();
        lines.add(subLeftLine(iconPrefix(ICON_STAR).append(headerText(" Закріплена статистика", theme, accSpec))));
        for (String key : pinned) {
            lines.add(subLeftLine(
                    styledText("  ★ ", theme, headerAccentOf(data, theme), false, false)
                            .append(styledText(statLabel(key) + ": ", theme, theme.secondaryText(), false, false))
                            .append(styledText(statValue(data.stats, key), theme, theme.primaryText(), true, false))
            ));
        }
        lines.add(blankGridLine());
        lines.add(subLeftLine(iconPrefix(ICON_STATS).append(headerText(" Уся інша статистика", theme, accSpec))));

        List<String> rest = new ArrayList<>();
        for (String[] def : ALL_STAT_DEFS) {
            if (!pinned.contains(def[0])) {
                rest.add(def[0]);
            }
        }
        for (int i = 0; i < rest.size(); i += 2) {
            String k1 = rest.get(i);
            MutableComponent row = styledText("  " + statLabel(k1) + ": ", theme, theme.mutedText(), false, false)
                    .append(styledText(statValue(data.stats, k1), theme, theme.primaryText(), false, false));
            if (i + 1 < rest.size()) {
                String k2 = rest.get(i + 1);
                int curW = exactPixelWidth(row);
                int pad = Math.max(8, 178 - curW);
                row.append(noShadowShift(pad))
                        .append(styledText(statLabel(k2) + ": ", theme, theme.mutedText(), false, false))
                        .append(styledText(statValue(data.stats, k2), theme, theme.primaryText(), false, false));
            }
            lines.add(subLeftLine(row));
        }

        MutableComponent unified = Component.empty();
        for (int i = 0; i < lines.size(); i++) {
            if (i > 0) unified.append(Component.literal("\n"));
            unified.append(lines.get(i));
        }

        List<ActionButton> actions = new ArrayList<>();
        if (isOwner) {
            actions.add(styledBtn150(theme, ICON_STAR, "Закріпити (" + data.pinnedStats.size() + "/" + MAX_PINNED_STATS + ")", theme.btnTextPrimary(), "stats_pin", targetTag(data.uuid)));
        }

        ActionButton backFooter = styledBtn150(theme, "", "← Назад до профілю", theme.btnTextPrimary(), "open", targetTag(data.uuid));
        MutableComponent title = iconPrefix(ICON_HDR_STATS).append(headerText(" Статистика • " + data.name, theme, accSpec));
        showDialogWithFooter(viewer, withOuterWindow(title, theme, WindowKind.MAIN), List.of(new PlainMessage(unified, UNIFIED_WIDGET_WIDTH)), List.of(), actions, 2, backFooter);
    }

    private static void openPinStatsDialog(ServerPlayer viewer, ProfileStorage.ProfileData data, int page) {
        ThemeSpec theme = themeOf(data);
        String accSpec = data.accentColor != null ? data.accentColor : "#EF7FAA";
        int perPage = 12;
        int totalPages = (ALL_STAT_DEFS.length + perPage - 1) / perPage;
        int safePage = Math.min(Math.max(0, page), totalPages - 1);

        List<DialogBody> body = List.of(
                new PlainMessage(styledText("Обери до " + MAX_PINNED_STATS + " пунктів для закріплення зверху (" + data.pinnedStats.size() + "/" + MAX_PINNED_STATS + "):", theme, theme.primaryText(), false, false), 350)
        );
        List<ActionButton> actions = new ArrayList<>();
        int start = safePage * perPage;
        int end = Math.min(ALL_STAT_DEFS.length, start + perPage);
        for (int i = start; i < end; i++) {
            String key = ALL_STAT_DEFS[i][0];
            String lbl = ALL_STAT_DEFS[i][1];
            boolean sel = data.pinnedStats.contains(key);
            CompoundTag t = targetTag(data.uuid);
            t.putString("stat", key);
            t.putInt("page", safePage);
            actions.add(styledBtn150(theme, "", (sel ? "✔ " : "+ ") + lbl, sel ? theme.onlineColor() : theme.btnTextPrimary(), "stats_pin_toggle", t));
        }
        int navCol = theme.secondaryText();
        if (safePage > 0) {
            CompoundTag prev = targetTag(data.uuid);
            prev.putInt("page", safePage - 1);
            actions.add(styledBtn150(theme, "", "← Попередня (" + safePage + "/" + totalPages + ")", navCol, "stats_pin", prev));
        }
        if (safePage + 1 < totalPages) {
            CompoundTag next = targetTag(data.uuid);
            next.putInt("page", safePage + 1);
            actions.add(styledBtn150(theme, "", "Наступна (" + (safePage + 2) + "/" + totalPages + ") →", navCol, "stats_pin", next));
        }
        if (!data.pinnedStats.isEmpty()) {
            int delCol = (theme == THEME_LIGHT) ? 0xB91C1C : 0xFF6B6B;
            actions.add(styledBtn150(theme, ICON_CLOSE, "Скинути закріплення", delCol, "stats_pin_reset", targetTag(data.uuid)));
        }

        ActionButton backFooter = styledBtn150(theme, "", "← Назад до статистики", theme.btnTextPrimary(), "stats", targetTag(data.uuid));
        MutableComponent title = iconPrefix(ICON_STAR).append(headerText(" Закріплення (" + (safePage + 1) + "/" + totalPages + ")", theme, accSpec));
        showDialogWithFooter(viewer, withOuterWindow(title, theme, WindowKind.MAIN), body, List.of(), actions, 2, backFooter);
    }

    private static String statLabel(String key) {
        for (String[] d : ALL_STAT_DEFS) {
            if (d[0].equals(key)) return d[1];
        }
        return key;
    }

    private static String statValue(ProfileStorage.StatsSnapshot s, String key) {
        return switch (key) {
            case "playtime" -> formatMinutes(s.playTimeMinutes);
            case "advancements" -> s.advancements + " / " + Math.max(s.advancements, s.totalAdvancements);
            case "blocks_broken" -> formatNum(s.blocksBroken);
            case "blocks_placed" -> formatNum(s.blocksPlaced);
            case "walk" -> formatKm(s.walkMeters);
            case "elytra" -> formatKm(s.elytraMeters);
            case "boat_swim" -> formatKm(s.boatSwimMeters);
            case "horse_km" -> formatKm(s.horseMeters);
            case "minecart_km" -> formatKm(s.minecartMeters);
            case "mob_kills" -> formatNum(s.mobKills);
            case "deaths" -> formatNum(s.deaths);
            case "time_since_death" -> formatMinutes(s.timeSinceDeathMinutes);
            case "diamonds" -> formatNum(s.diamondsMined);
            case "debris" -> formatNum(s.debrisMined);
            case "fish" -> formatNum(s.fishCaught);
            case "trades" -> formatNum(s.villagerTrades);
            case "jumps" -> formatNum(s.jumps);
            case "damage_dealt" -> formatNum(s.damageDealt);
            case "damage_taken" -> formatNum(s.damageTaken);
            case "animals_bred" -> formatNum(s.animalsBred);
            case "sleeps" -> formatNum(s.sleeps);
            case "chests_opened" -> formatNum(s.chestsOpened);
            case "crafted" -> formatNum(s.itemsCrafted);
            case "enchanted" -> formatNum(s.itemsEnchanted);
            default -> "0";
        };
    }

    private static MutableComponent subLeftLine(MutableComponent content) {
        MutableComponent row = Component.empty();
        row.append(noShadowShift(16));
        row.append(content);
        int rem = GRID_WIDTH - 16 - exactPixelWidth(content);
        if (rem > 0) row.append(noShadowShift(rem));
        return row;
    }

    private static void openBadgeShowcasePicker(ServerPlayer viewer, ProfileStorage.ProfileData data) {
        ThemeSpec theme = themeOf(data);
        int hdrAccent = headerAccentOf(data, theme);
        List<ProfileStorage.BadgeDef> granted = collectGrantedCustomBadges(data);

        List<DialogBody> body = new ArrayList<>();
        if (granted.isEmpty()) {
            body.add(new PlainMessage(Component.literal("У тебе поки немає виданих особливих бейджів.\nБейджі видаються окремо за івенти, будівництво та активність на Маяку.").withColor(theme.secondaryText()), 350));
        } else {
            body.add(new PlainMessage(Component.literal("Обери до " + MAX_SHOWCASE + " виданих бейджів для вітрини (" + data.showcaseBadges.size() + "/" + MAX_SHOWCASE + "):").withColor(theme.primaryText()), 350));
        }

        List<ActionButton> actions = new ArrayList<>();
        for (ProfileStorage.BadgeDef b : granted) {
            boolean sel = data.showcaseBadges.contains(b.id);
            CompoundTag t = targetTag(data.uuid);
            t.putString("badge", b.id);
            String cleanName = stripUnsupportedEmoji(b.name);
            actions.add(styledBtn(150, theme.btn150(), ICON_MEDAL, (sel ? "✔ " : "+ ") + cleanName,
                    sel ? theme.onlineColor() : theme.btnTextPrimary(), "badge_toggle", t, Optional.of(Component.literal(b.description))));
        }
        if (!data.showcaseBadges.isEmpty()) {
            int delCol = (theme == THEME_LIGHT) ? 0xB91C1C : 0xFF6B6B;
            actions.add(styledBtn150(theme, ICON_CLOSE, "Очистити вітрину", delCol, "badge_clear", targetTag(data.uuid)));
        }

        ActionButton backFooter = styledBtn150(theme, "", "← Назад до профілю", theme.btnTextPrimary(), "open", targetTag(data.uuid));
        MutableComponent title = iconPrefix(ICON_HDR_MEDAL).append(headerText(" Вітрина бейджів", theme, data.accentColor));
        showDialogWithFooter(viewer, withOuterWindow(title, theme, WindowKind.MAIN), body, List.of(), actions, 2, backFooter);
    }

    private static void openWallDialog(ServerPlayer viewer, ProfileStorage.ProfileData data, int page) {
        ThemeSpec theme = themeOf(data);
        int hdrAccent = headerAccentOf(data, theme);
        boolean isOwner = viewer.getUUID().toString().equals(data.uuid);

        int total = data.wall.size();
        int totalPages = Math.max(1, (total + WALL_PER_PAGE - 1) / WALL_PER_PAGE);
        int safePage = Math.min(Math.max(0, page), totalPages - 1);

        List<DialogBody> body = new ArrayList<>();
        List<ActionButton> actions = new ArrayList<>();

        actions.add(styledBtn150(theme, ICON_PEN, "Написати", theme.btnTextPrimary(), "wall_write", targetTag(data.uuid)));

        List<MutableComponent> wallLines = new ArrayList<>();
        if (total == 0) {
            wallLines.add(Component.literal("На стіні " + data.name + " ще немає записів.").withStyle(s -> s.withColor(theme.mutedText()).withItalic(true)));
        } else {
            int start = safePage * WALL_PER_PAGE;
            int end = Math.min(total, start + WALL_PER_PAGE);
            for (int i = start; i < end; i++) {
                if (i > start) wallLines.add(blankGridLine());
                ProfileStorage.WallComment c = data.wall.get(i);
                wallLines.add(subLeftLine(
                        Component.literal("#" + (i + 1) + " ").withColor(theme.mutedText())
                                .append(Component.literal(c.authorName).withStyle(s -> s.withColor(hdrAccent).withBold(true)))
                                .append(Component.literal("  •  " + DATE_TIME.format(Instant.ofEpochMilli(c.timestampMs))).withColor(theme.secondaryText()))));
                wallLines.add(subLeftLine(
                        Component.literal("«" + trimToPixels(c.text, 330, false) + "»").withColor(theme.primaryText())));

                // Owner can delete any post on their wall; on someone else's wall ONLY your own posts can be deleted!
                if (isOwner || viewer.getUUID().toString().equals(c.authorUuid)) {
                    CompoundTag delTag = targetTag(data.uuid);
                    delTag.putInt("idx", i);
                    delTag.putInt("page", safePage);
                    int delCol = (theme == THEME_LIGHT) ? 0xB91C1C : 0xFF6B6B;
                    actions.add(styledBtn150(theme, ICON_CLOSE, "Видалити #" + (i + 1), delCol, "wall_delete", delTag));
                }
            }
        }
        MutableComponent wallUnified = Component.empty();
        for (int i = 0; i < wallLines.size(); i++) {
            if (i > 0) wallUnified.append(Component.literal("\n"));
            wallUnified.append(wallLines.get(i));
        }
        body.add(new PlainMessage(wallUnified, UNIFIED_WIDGET_WIDTH));

        if (safePage > 0) {
            CompoundTag prev = targetTag(data.uuid);
            prev.putInt("page", safePage - 1);
            actions.add(styledBtn150(theme, "", "← Попередня", theme.secondaryText(), "wall", prev));
        }
        if (safePage + 1 < totalPages) {
            CompoundTag next = targetTag(data.uuid);
            next.putInt("page", safePage + 1);
            actions.add(styledBtn150(theme, "", "Наступна →", theme.secondaryText(), "wall", next));
        }

        ActionButton backFooter = styledBtn150(theme, "", "← Назад до профілю", theme.btnTextPrimary(), "open", targetTag(data.uuid));
        MutableComponent title = iconPrefix(ICON_HDR_WALL).append(headerText(" Стіна • " + data.name + " (" + (safePage + 1) + "/" + totalPages + ")", theme, data.accentColor));
        showDialogWithFooter(viewer, withOuterWindow(title, theme, WindowKind.MAIN), body, List.of(), actions, 2, backFooter);
    }

    private static void openWriteWallDialog(ServerPlayer viewer, ProfileStorage.ProfileData data) {
        ThemeSpec theme = themeOf(data);
        int hdrAccent = headerAccentOf(data, theme);
        List<DialogBody> body = List.of(
                new PlainMessage(Component.literal("Напиши коментар на стіну гравця " + data.name + " (до 160 символів):").withColor(theme.primaryText()), 350)
        );
        List<Input> inputs = List.of(
                new Input("comment", new TextInput(
                        310,
                        Component.literal("Коментар").withColor(hdrAccent),
                        true,
                        "",
                        160,
                        Optional.of(new TextInput.MultilineOptions(Optional.of(3), Optional.of(60)))
                ))
        );
        List<ActionButton> actions = List.of(
                styledBtn150(theme, ICON_PEN, "Надіслати", theme.onlineColor(), "wall_submit", targetTag(data.uuid))
        );
        ActionButton backFooter = styledBtn150(theme, "", "← Назад до стіни", theme.btnTextPrimary(), "wall", targetTag(data.uuid));
        MutableComponent title = iconPrefix(ICON_HDR_PEN).append(headerText(" Коментар для " + data.name, theme, data.accentColor));
        showDialogWithFooter(viewer, withOuterWindow(title, theme, WindowKind.MAIN), body, inputs, actions, 2, backFooter);
    }

    private static void openEditProfileDialog(ServerPlayer viewer, ProfileStorage.ProfileData data) {
        ThemeSpec theme = themeOf(data);
        String accSpec = data.accentColor != null ? data.accentColor : "#EF7FAA";

        String currentBio = data.bio != null ? data.bio : "";
        if (currentBio.length() > 200) currentBio = currentBio.substring(0, 200);
        String currentAvatarUrl = data.avatarUrl != null ? data.avatarUrl : "";
        if (currentAvatarUrl.length() > 256) currentAvatarUrl = currentAvatarUrl.substring(0, 256);

        List<Input> inputs = List.of(
                new Input("bio", new TextInput(
                        310,
                        headerText("Біо / Про себе (до 200 символів)", theme, accSpec),
                        true,
                        currentBio,
                        200,
                        Optional.of(new TextInput.MultilineOptions(Optional.of(3), Optional.of(52)))
                )),
                new Input("avatar_url", new TextInput(
                        310,
                        headerText("URL аватарки 256×256 (пусто = скін)", theme, accSpec),
                        true,
                        currentAvatarUrl,
                        256,
                        Optional.empty()
                ))
        );

        String themeTitle = themeDisplayName(data.theme);
        String accentTitle = accentDisplayName(data.accentColor);
        List<ActionButton> actions = List.of(
                styledBtn150(theme, ICON_PROFILE, "Тема: " + trimToPixels(themeTitle, 82, false), theme.btnTextPrimary(), "theme_picker", targetTag(data.uuid)),
                styledBtn150(theme, ICON_STAR, "Колір: " + trimToPixels(accentTitle, 80, false), headerAccentOf(data, theme), "accent_picker", targetTag(data.uuid)),
                styledBtn150(theme, ICON_GEAR, "Зберегти біо й аватар", theme.onlineColor(), "edit_save", targetTag(data.uuid))
        );
        ActionButton backFooter = styledBtn150(theme, "", "← Назад до профілю", theme.btnTextPrimary(), "open", targetTag(data.uuid));
        MutableComponent title = iconPrefix(ICON_HDR_GEAR).append(headerText(" Редагування профілю", theme, accSpec));
        showDialogWithFooter(viewer, withOuterWindow(title, theme, WindowKind.MAIN), List.of(), inputs, actions, 2, backFooter);
    }

    private static void openThemePicker(ServerPlayer viewer, ProfileStorage.ProfileData data) {
        ThemeSpec theme = themeOf(data);
        String accSpec = data.accentColor != null ? data.accentColor : "#EF7FAA";

        List<DialogBody> body = List.of(
                new PlainMessage(styledText("Обери стиль оформлення свого профілю (змінюється миттєво):", theme, theme.primaryText(), false, false), 350)
        );
        List<ActionButton> actions = new ArrayList<>();
        for (String[] pair : THEME_OPTIONS) {
            boolean sel = pair[0].equalsIgnoreCase(data.theme);
            CompoundTag t = targetTag(data.uuid);
            t.putString("theme", pair[0]);
            actions.add(styledBtn150(theme, "", (sel ? "✔ " : "○ ") + pair[1],
                    sel ? theme.onlineColor() : theme.btnTextPrimary(), "theme_set", t));
        }

        ActionButton backFooter = styledBtn150(theme, "", "← Назад до налаштувань", theme.btnTextPrimary(), "edit", targetTag(data.uuid));
        MutableComponent title = iconPrefix(ICON_TITLE_PROFILE).append(headerText(" Тема профілю", theme, accSpec));
        showDialogWithFooter(viewer, withOuterWindow(title, theme, WindowKind.MAIN), body, List.of(), actions, 2, backFooter);
    }

    private static void openAccentPicker(ServerPlayer viewer, ProfileStorage.ProfileData data, int page) {
        ThemeSpec theme = themeOf(data);
        String accSpec = data.accentColor != null ? data.accentColor : "#EF7FAA";
        int perPage = 12;
        int totalPages = (ACCENT_PALETTE.length + perPage - 1) / perPage;
        int safePage = Math.min(Math.max(0, page), totalPages - 1);

        List<DialogBody> body = List.of(
                new PlainMessage(styledText("Обери колір або градієнт для заголовків (" + (safePage + 1) + "/" + totalPages + "):", theme, theme.primaryText(), false, false), 350)
        );
        List<ActionButton> actions = new ArrayList<>();
        int start = safePage * perPage;
        int end = Math.min(ACCENT_PALETTE.length, start + perPage);
        for (int i = start; i < end; i++) {
            String spec = ACCENT_PALETTE[i][0];
            String name = ACCENT_PALETTE[i][1];
            boolean sel = spec.equalsIgnoreCase(data.accentColor);
            int swatchCol = adjustForThemeBg(primaryAccentRgb(spec), theme);
            CompoundTag t = targetTag(data.uuid);
            t.putString("accent", spec);
            t.putInt("page", safePage);
            actions.add(styledBtn150(theme, "", (sel ? "✔ " : "■ ") + trimToPixels(name, 114, false), swatchCol, "accent_set", t));
        }
        int navCol = theme.secondaryText();
        if (safePage > 0) {
            CompoundTag prev = targetTag(data.uuid);
            prev.putInt("page", safePage - 1);
            actions.add(styledBtn150(theme, "", "← Попередня (" + safePage + "/" + totalPages + ")", navCol, "accent_picker", prev));
        }
        if (safePage + 1 < totalPages) {
            CompoundTag next = targetTag(data.uuid);
            next.putInt("page", safePage + 1);
            actions.add(styledBtn150(theme, "", "Наступна (" + (safePage + 2) + "/" + totalPages + ") →", navCol, "accent_picker", next));
        }

        ActionButton backFooter = styledBtn150(theme, "", "← Назад до налаштувань", theme.btnTextPrimary(), "edit", targetTag(data.uuid));
        MutableComponent title = iconPrefix(ICON_STAR).append(headerText(" Колір заголовків (" + (safePage + 1) + "/" + totalPages + ")", theme, accSpec));
        showDialogWithFooter(viewer, withOuterWindow(title, theme, WindowKind.MAIN), body, List.of(), actions, 2, backFooter);
    }

    private static String themeDisplayName(String id) {
        if (id != null) {
            for (String[] pair : THEME_OPTIONS) {
                if (pair[0].equalsIgnoreCase(id)) return pair[1];
            }
        }
        return "Темна";
    }

    private static String accentDisplayName(String spec) {
        if (spec != null) {
            for (String[] pair : ACCENT_PALETTE) {
                if (pair[0].equalsIgnoreCase(spec)) return pair[1];
            }
        }
        return "Рожевий";
    }

    private static void openShowcasePicker(ServerPlayer viewer, ProfileStorage.ProfileData data, int page, String filter) {
        MinecraftServer server = viewer.level().getServer();
        ThemeSpec theme = themeOf(data);
        int hdrAccent = headerAccentOf(data, theme);
        String normFilter = filter == null ? "" : filter.trim().toLowerCase(Locale.ROOT);

        List<AdvancementHolder> matching = new ArrayList<>();
        if (server != null && data.earnedAdvancementIds != null) {
            for (String idStr : data.earnedAdvancementIds) {
                Identifier id = Identifier.tryParse(idStr);
                if (id == null) continue;
                AdvancementHolder holder = server.getAdvancements().get(id);
                if (holder == null || holder.value().display().isEmpty()) continue;
                DisplayInfo disp = holder.value().display().get();
                if (!normFilter.isEmpty()) {
                    String ukTitle = resolveUkrainian(disp.title()).toLowerCase(Locale.ROOT);
                    String enTitle = disp.title().getString().toLowerCase(Locale.ROOT);
                    if (!ukTitle.contains(normFilter) && !enTitle.contains(normFilter) && !idStr.toLowerCase(Locale.ROOT).contains(normFilter)) {
                        continue;
                    }
                }
                matching.add(holder);
            }
        }

        int total = matching.size();
        int totalPages = Math.max(1, (total + PICKER_PER_PAGE - 1) / PICKER_PER_PAGE);
        int safePage = Math.min(Math.max(0, page), totalPages - 1);

        List<DialogBody> body = new ArrayList<>();
        MutableComponent info = Component.literal("Обрано для вітрини: ").withColor(theme.primaryText())
                .append(Component.literal(data.showcaseAdvancements.size() + "/" + MAX_SHOWCASE).withStyle(s -> s.withColor(hdrAccent).withBold(true)))
                .append(Component.literal("  •  Виконано: " + total).withColor(theme.secondaryText()));
        body.add(new PlainMessage(info, 350));

        List<Input> inputs = List.of(
                new Input("filter", new TextInput(
                        310,
                        Component.literal("Пошук по українській назві / ID ачівки").withColor(hdrAccent),
                        true,
                        filter != null ? filter : "",
                        48,
                        Optional.empty()
                ))
        );

        List<ActionButton> actions = new ArrayList<>();
        int start = safePage * PICKER_PER_PAGE;
        int end = Math.min(total, start + PICKER_PER_PAGE);
        for (int i = start; i < end; i++) {
            AdvancementHolder holder = matching.get(i);
            DisplayInfo disp = holder.value().display().get();
            String idStr = holder.id().toString();
            boolean selected = data.showcaseAdvancements.contains(idStr);

            String ukTitle = trimToPixels(resolveUkrainian(disp.title()), 116, false);
            String ukDesc = resolveUkrainian(disp.description());

            int btnColor = selected ? theme.onlineColor() : theme.btnTextPrimary();
            CompoundTag tog = targetTag(data.uuid);
            tog.putString("adv", idStr);
            tog.putInt("page", safePage);
            tog.putString("filter", filter != null ? filter : "");
            actions.add(styledBtn(150, theme.btn150(), "", (selected ? "✔ " : "+ ") + ukTitle,
                    btnColor, "showcase_toggle", tog, Optional.of(Component.literal(ukDesc))));
        }

        // Dedicated navigation & search row below options
        CompoundTag searchTag = targetTag(data.uuid);
        searchTag.putInt("page", 0);
        actions.add(styledBtn150(theme, ICON_TROPHY, "Шукати", theme.btnTextPrimary(), "showcase", searchTag));
        if (!data.showcaseAdvancements.isEmpty()) {
            int delCol = (theme == THEME_LIGHT) ? 0xB91C1C : 0xFF6B6B;
            actions.add(styledBtn150(theme, ICON_CLOSE, "Очистити", delCol, "showcase_clear", targetTag(data.uuid)));
        }
        int navCol = theme.secondaryText();
        if (safePage > 0) {
            CompoundTag prev = targetTag(data.uuid);
            prev.putInt("page", safePage - 1);
            prev.putString("filter", filter != null ? filter : "");
            actions.add(styledBtn150(theme, "", "← Попередня", navCol, "showcase", prev));
        }
        if (safePage + 1 < totalPages) {
            CompoundTag next = targetTag(data.uuid);
            next.putInt("page", safePage + 1);
            next.putString("filter", filter != null ? filter : "");
            actions.add(styledBtn150(theme, "", "Наступна →", navCol, "showcase", next));
        }

        ActionButton backFooter = styledBtn150(theme, "", "← Назад до профілю", theme.btnTextPrimary(), "open", targetTag(data.uuid));
        MutableComponent title = iconPrefix(ICON_HDR_TROPHY).append(headerText(" Вітрина ачівок (" + (safePage + 1) + "/" + totalPages + ")", theme, data.accentColor));
        showDialogWithFooter(viewer, withOuterWindow(title, theme, WindowKind.MAIN), body, inputs, actions, 2, backFooter);
    }

    // ==================== HELPERS ====================

    private static String resolveUkrainian(Component comp) {
        if (comp == null) return "";
        StringBuilder sb = new StringBuilder();
        appendUkrainian(comp, sb);
        return sb.toString();
    }

    private static void appendUkrainian(Component comp, StringBuilder out) {
        ComponentContents contents = comp.getContents();
        if (contents instanceof TranslatableContents tc) {
            String fmt = UK_LANG.get(tc.getKey());
            if (fmt == null) {
                fmt = tc.getFallback() != null ? tc.getFallback() : tc.getKey();
            }
            Object[] args = tc.getArgs();
            if (args != null && args.length > 0) {
                Object[] strArgs = new Object[args.length];
                for (int i = 0; i < args.length; i++) {
                    strArgs[i] = (args[i] instanceof Component c) ? resolveUkrainian(c) : String.valueOf(args[i]);
                }
                try {
                    out.append(String.format(Locale.ROOT, fmt, strArgs));
                } catch (Exception e) {
                    out.append(fmt);
                }
            } else {
                out.append(fmt);
            }
        } else {
            contents.visit(str -> {
                out.append(str);
                return Optional.empty();
            });
        }
        for (Component sib : comp.getSiblings()) {
            appendUkrainian(sib, out);
        }
    }

    private static String stripUnsupportedEmoji(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (Character.isHighSurrogate(ch)) {
                i++;
                continue;
            }
            sb.append(ch);
        }
        return sb.toString().trim();
    }

    private static List<ProfileStorage.BadgeDef> collectGrantedCustomBadges(ProfileStorage.ProfileData data) {
        List<ProfileStorage.BadgeDef> list = new ArrayList<>();
        if (data.customBadges != null) {
            for (String id : data.customBadges) {
                ProfileStorage.BadgeDef def = ProfileStorage.getBadge(id);
                if (def != null) list.add(def);
            }
        }
        return list;
    }

    private static List<ProfileStorage.BadgeDef> collectShowcasedBadges(ProfileStorage.ProfileData data) {
        List<ProfileStorage.BadgeDef> list = new ArrayList<>();
        if (data.showcaseBadges != null && !data.showcaseBadges.isEmpty()) {
            for (String id : data.showcaseBadges) {
                if (list.size() >= MAX_SHOWCASE) break;
                if (data.customBadges != null && data.customBadges.contains(id)) {
                    ProfileStorage.BadgeDef def = ProfileStorage.getBadge(id);
                    if (def != null) list.add(def);
                }
            }
        }
        return list;
    }

    private static int exactPixelWidth(Component comp) {
        final int[] total = {0};
        comp.visit((style, text) -> {
            boolean bold = style.isBold();
            FontDescription font = style.getFont();
            Map<Integer, Integer> customFontMap = null;
            if (FONT_HEADER_SANS.equals(font)) {
                customFontMap = HEADER_SANS_WIDTHS;
            } else if (FONT_HEADER_BOOK.equals(font)) {
                customFontMap = HEADER_BOOK_WIDTHS;
            } else if (FONT_TITLE_SANS.equals(font)) {
                customFontMap = TITLE_SANS_WIDTHS;
            } else if (FONT_TITLE_BOOK.equals(font)) {
                customFontMap = TITLE_BOOK_WIDTHS;
            }
            for (int i = 0; i < text.length(); i++) {
                int cp = text.charAt(i);
                if (cp == BAR_SEG) {
                    total[0] += 2;
                    continue;
                }
                // Positive pixel shifts (\uE120..\uE127 -> +1, +2, +4, +8, +16, +32, +64, +128)
                if (cp >= 0xE120 && cp <= 0xE127) {
                    total[0] += (1 << (cp - 0xE120));
                    continue;
                }
                // Negative pixel shifts (\uE130..\uE138 -> -1, -2, -4, -8, -16, -32, -64, -128, -256)
                if (cp >= 0xE130 && cp <= 0xE138) {
                    total[0] -= (1 << (cp - 0xE130));
                    continue;
                }
                // Vanilla item icon glyphs (\uEB00..\uEFFF -> 22px height)
                if (cp >= 0xEB00 && cp <= 0xEFFF) {
                    total[0] += ITEM_GLYPH_ADV_BY_CHAR.getOrDefault(cp, 23);
                    continue;
                }
                // Ignore other PUA overlays except profile icons, adv/badge frames, badge icons & header icons (\uE150..\uE178)
                if (cp >= 0xE000 && cp <= 0xF8FF && (cp < 0xE150 || cp > 0xE178)) continue;

                boolean isIcon = (cp >= 0xE150 && cp <= 0xE178)
                        || cp == 0x2600 || cp == 0x2618 || cp == 0x2668 || cp == 0x2727
                        || cp == 0x2756 || cp == 0x2726 || cp == 0x25B6 || cp == 0x25C9
                        || cp == 0x25C7 || cp == 0x263E || cp == 0x26A0 || cp == 0x231A;
                int w;
                if (customFontMap != null && !isIcon && customFontMap.containsKey(cp)) {
                    w = customFontMap.get(cp);
                } else {
                    w = EXACT_CHAR_WIDTHS.getOrDefault(cp, 6);
                }
                total[0] += w + (bold && !isIcon ? 1 : 0);
            }
            return Optional.empty();
        }, Style.EMPTY);
        return total[0];
    }

    private static int plainStringPixels(String s, boolean bold) {
        int w = 0;
        for (int i = 0; i < s.length(); i++) {
            int cp = s.charAt(i);
            w += EXACT_CHAR_WIDTHS.getOrDefault(cp, 6) + (bold ? 1 : 0);
        }
        return w;
    }

    private static String trimToPixels(String s, int maxPx, boolean bold) {
        if (s == null) return "";
        String c = stripUnsupportedEmoji(s.replace("\r", "").replace("\n", " ").trim());
        if (plainStringPixels(c, bold) <= maxPx) return c;
        int ellPx = EXACT_CHAR_WIDTHS.getOrDefault(0x2026, 8) + (bold ? 1 : 0);
        StringBuilder sb = new StringBuilder();
        int cur = 0;
        for (int i = 0; i < c.length(); i++) {
            int cw = EXACT_CHAR_WIDTHS.getOrDefault((int) c.charAt(i), 6) + (bold ? 1 : 0);
            if (cur + cw + ellPx > maxPx) break;
            sb.append(c.charAt(i));
            cur += cw;
        }
        return sb.append('…').toString();
    }

    private static List<String> wrapByPixels(String text, int maxLinePx, int maxLines) {
        List<String> out = new ArrayList<>();
        for (String rawLine : text.split("\n")) {
            String[] words = stripUnsupportedEmoji(rawLine).split("\\s+");
            StringBuilder cur = new StringBuilder();
            for (String w : words) {
                if (w.isEmpty()) continue;
                String candidate = cur.length() == 0 ? w : (cur + " " + w);
                if (plainStringPixels(candidate, false) <= maxLinePx) {
                    cur.setLength(0);
                    cur.append(candidate);
                } else {
                    if (cur.length() > 0) {
                        out.add(cur.toString());
                        if (out.size() >= maxLines) return out;
                        cur.setLength(0);
                    }
                    if (plainStringPixels(w, false) <= maxLinePx) {
                        cur.append(w);
                    } else {
                        out.add(trimToPixels(w, maxLinePx, false));
                        if (out.size() >= maxLines) return out;
                    }
                }
            }
            if (cur.length() > 0 && out.size() < maxLines) {
                out.add(cur.toString());
            }
            if (out.size() >= maxLines) break;
        }
        return out;
    }

    private static String pxShift(int px) {
        if (px == 0) return "";
        StringBuilder sb = new StringBuilder();
        if (px > 0) {
            int rem = px;
            int[] vals = {128, 64, 32, 16, 8, 4, 2, 1};
            char[] chs = {'\uE127', '\uE126', '\uE125', '\uE124', '\uE123', '\uE122', '\uE121', '\uE120'};
            for (int i = 0; i < vals.length; i++) {
                while (rem >= vals[i]) {
                    sb.append(chs[i]);
                    rem -= vals[i];
                }
            }
        } else {
            int rem = -px;
            int[] vals = {256, 128, 64, 32, 16, 8, 4, 2, 1};
            char[] chs = {'\uE138', '\uE137', '\uE136', '\uE135', '\uE134', '\uE133', '\uE132', '\uE131', '\uE130'};
            for (int i = 0; i < vals.length; i++) {
                while (rem >= vals[i]) {
                    sb.append(chs[i]);
                    rem -= vals[i];
                }
            }
        }
        return sb.toString();
    }

    private static void showDialog(
            ServerPlayer player,
            Component title,
            List<DialogBody> body,
            List<Input> inputs,
            List<ActionButton> actions,
            int columns,
            ActionButton exitButton
    ) {
        List<ActionButton> fullActions = new ArrayList<>(actions);
        if (exitButton != null) {
            fullActions.add(exitButton);
        }
        CommonDialogData common = new CommonDialogData(
                title,
                Optional.empty(),
                true,
                false,
                DialogAction.CLOSE,
                body,
                inputs
        );
        Dialog dialog = new MultiActionDialog(common, fullActions, Optional.empty(), columns);
        player.openDialog(Holder.direct(dialog));
    }

    /**
     * Shows a dialog with a physically separated bottom footer button (using MC's native exitAction bar)
     * so navigation ('← Назад') is cleanly separated from option buttons above!
     */
    private static void showDialogWithFooter(
            ServerPlayer player,
            Component title,
            List<DialogBody> body,
            List<Input> inputs,
            List<ActionButton> actions,
            int columns,
            ActionButton footerButton
    ) {
        // MultiActionDialog codec strictly requires a NON-EMPTY actions list!
        // When a visitor opens Stats / RP Bio (no owner edit buttons), place footerButton in actions.
        List<ActionButton> safeActions = new ArrayList<>(actions);
        Optional<ActionButton> safeExit = Optional.ofNullable(footerButton);
        if (safeActions.isEmpty()) {
            if (footerButton != null) {
                safeActions.add(footerButton);
                safeExit = Optional.empty();
            } else {
                safeActions.add(styledCloseBtn(THEME_DARK));
            }
        }
        CommonDialogData common = new CommonDialogData(
                title,
                Optional.empty(),
                true,
                false,
                DialogAction.CLOSE,
                body,
                inputs
        );
        Dialog dialog = new MultiActionDialog(common, safeActions, safeExit, columns);
        player.openDialog(Holder.direct(dialog));
    }

    private static CompoundTag targetTag(String uuid) {
        CompoundTag tag = new CompoundTag();
        tag.putString("target", uuid);
        return tag;
    }

    private static ProfileStorage.ProfileData resolveByUuid(MinecraftServer server, String uuidStr) {
        try {
            UUID uuid = UUID.fromString(uuidStr);
            ServerPlayer online = server.getPlayerList().getPlayer(uuid);
            if (online != null) {
                ProfileStorage.updateSnapshot(online);
                return ProfileStorage.getOrCreate(uuid, online.getName().getString());
            }
            return ProfileStorage.findByUuid(uuid);
        } catch (Exception e) {
            return null;
        }
    }

    private static String sanitizeText(String raw, int maxLen) {
        if (raw == null) return "";
        String cleaned = raw.replace("\r", "").replace("\n", " ").trim();
        return cleaned.length() > maxLen ? cleaned.substring(0, maxLen) : cleaned;
    }

    private static String sanitizeMultiline(String raw, int maxLen) {
        if (raw == null) return "";
        String cleaned = raw.replace("\r", "").trim();
        return cleaned.length() > maxLen ? cleaned.substring(0, maxLen) : cleaned;
    }

    private static boolean isValidAccent(String val) {
        if (val == null) return false;
        if (val.matches("#[0-9A-Fa-f]{6}")) return true;
        return val.matches("grad:#[0-9A-Fa-f]{6}-#[0-9A-Fa-f]{6}");
    }

    private static String roleIcon(String role) {
        return switch (role) {
            case "moder" -> "\u2756";
            case "media" -> "\u25B6";
            case "player" -> "\u2726";
            default -> "\u25C7";
        };
    }

    private static String roleText(String role) {
        return switch (role) {
            case "moder" -> "Модер";
            case "media" -> "Медіа";
            case "player" -> "Гравець";
            default -> "Гість";
        };
    }

    private static int roleColor(String role, ThemeSpec theme) {
        return switch (role) {
            case "moder" -> theme.lightBg() ? 0x15803D : 0x55FF55;
            case "media" -> theme.lightBg() ? 0x7E22CE : 0xC77DFF;
            case "player" -> theme.lightBg() ? 0x0E7490 : 0x00F5D4;
            default -> theme.secondaryText();
        };
    }

    private static String worldIcon(String dim) {
        return switch (dim) {
            case "mayak:mayak" -> "\u2600";
            case "minecraft:overworld" -> "\u2618";
            case "minecraft:the_nether" -> "\u2668";
            case "minecraft:the_end" -> "\u2727";
            default -> "\u2600";
        };
    }

    private static String worldLabel(String dim) {
        return switch (dim) {
            case "mayak:mayak" -> "Маяк";
            case "minecraft:overworld" -> "Великі Землі";
            case "minecraft:the_nether" -> "Незер";
            case "minecraft:the_end" -> "Енд";
            default -> dim;
        };
    }

    private static int parseColor(String hex, int fallback) {
        if (hex == null || hex.isEmpty()) return fallback;
        try {
            return Integer.parseInt(hex.startsWith("#") ? hex.substring(1) : hex, 16) & 0xFFFFFF;
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static String formatMinutes(long mins) {
        long h = mins / 60L;
        long m = mins % 60L;
        return h > 0 ? (h + " год " + m + " хв") : (m + " хв");
    }

    private static String formatNum(long n) {
        if (n >= 1_000_000) return String.format(Locale.ROOT, "%.1fM", n / 1_000_000.0);
        if (n >= 1_000) return String.format(Locale.ROOT, "%.1fk", n / 1_000.0);
        return String.valueOf(n);
    }

    private static String formatKm(long meters) {
        if (meters >= 1000) return String.format(Locale.ROOT, "%.1f км", meters / 1000.0);
        return meters + " м";
    }
}
