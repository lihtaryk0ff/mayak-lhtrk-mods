package lhtrk_sndct.profile;

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import lhtrk_sndct.access.LhtrkAccessMod;
import lhtrk_sndct.afk.LhtrkAfkMod;
import lhtrk_sndct.core.LhtrkText;
import net.minecraft.advancements.AdvancementHolder;
import net.minecraft.advancements.DisplayInfo;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentContents;
import net.minecraft.network.chat.FontDescription;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.server.dialog.ActionButton;
import net.minecraft.server.dialog.CommonButtonData;
import net.minecraft.server.dialog.CommonDialogData;
import net.minecraft.server.dialog.Dialog;
import net.minecraft.server.dialog.DialogAction;
import net.minecraft.server.dialog.Input;
import net.minecraft.server.dialog.MultiActionDialog;
import net.minecraft.server.dialog.action.CustomAll;
import net.minecraft.server.dialog.action.StaticAction;
import net.minecraft.server.dialog.body.DialogBody;
import net.minecraft.server.dialog.body.PlainMessage;
import net.minecraft.server.dialog.input.SingleOptionInput;
import net.minecraft.server.dialog.input.TextInput;
import net.minecraft.server.level.ServerPlayer;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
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
import java.util.concurrent.ConcurrentHashMap;

/**
 * Server-side Minecraft Dialog UI builder and custom-action router for {@code lhtrk-profile}.
 *
 * <p>Renders rich 2-column player profiles, RP biographies, pinned statistics, 5-slot advancement
 * &amp; badge showcases, guestbook walls, friends directory, and live-refreshing Private Messages (ПП)
 * using vanilla {@link MultiActionDialog} combined with custom resource-pack PUA glyphs.
 *
 * <p>Key design &amp; invariants:
 * <ul>
 *   <li><b>6 UI themes ({@link ThemeSpec}):</b> {@code dark} (Маяк Ніч, base {@code U+E1A0}),
 *       {@code mayak_light} (Маяк Шовк, {@code U+E220}), {@code light} (Шовк, {@code U+E180}),
 *       {@code midnight} (Ніч, {@code U+E1E0}), {@code book} (РП сувій, {@code U+E1C0}), and
 *       {@code grimoire} (РП аметист, {@code U+E200}). Each theme owns a contiguous PUA block of
 *       window frames, card backgrounds, and button skins.</li>
 *   <li><b>PUA font glyph ranges &amp; base font:</b>
 *       <ul>
 *         <li>{@code U+E120..U+E127} / {@code U+E130..U+E138} &mdash; positive/negative pixel advance shifts.</li>
 *         <li>{@code U+E140..U+E17C} &mdash; utility icons, theme icons, 10 custom badge icons,
 *             32&times;32 advancement/badge frames, and 13px/16px header icons.</li>
 *         <li>{@code U+E180..U+E23F} &mdash; 6 theme window/card/button glyph blocks.</li>
 *         <li>{@code U+E300+} &mdash; 2&times;2 avatar bitmap pixel cells (emitted by {@link AvatarManager}).</li>
 *       </ul>
 *       All dialog text is wrapped with {@link #PROFILE_UI_FONT} ({@code mayak:profile_ui}) via
 *       {@link #withProfileBaseFont} unless an explicit header/title/wall font is already set.</li>
 *   <li><b>{@code boldHeaders} toggle:</b> Controlled per-profile via {@link #USE_REGULAR_FONT}
 *       ({@code ThreadLocal}) set in {@link #themeOf}; when {@code boldHeaders == false}, header/title
 *       glyphs fall back to regular text weight instead of custom bold header fonts.</li>
 *   <li><b>4-row wall &amp; DM live-refresh:</b> Main profile shows up to 4 wall/note rows (full wall
 *       paginates 5/page via {@value #WALL_PER_PAGE}; DM chat paginates {@value #DM_PER_PAGE}/page).
 *       {@link #ACTIVE_DM_VIEWERS} tracks open DM dialogs along with player position/camera rotation so
 *       incoming DMs or mirrored {@code /msg} whispers ({@link #mirrorChatMsgToDm}) live-refresh the
 *       open dialog without stealing focus if the player pressed Esc and moved.</li>
 *   <li><b>Cross-module bridges:</b> Reads optional region/coop info via {@link ZonesBridge}, checks
 *       roles/staff via {@link LhtrkAccessMod}, notifies AFK activity via {@link LhtrkAfkMod}, and
 *       receives dialog clicks from {@link lhtrk_sndct.profile.mixin.ServerCommonPacketListenerMixin}.</li>
 *   <li><b>Sanitization:</b> User-supplied text passes through {@link #sanitizePua} to strip PUA
 *       characters and prevent players from forging UI frames or icons.</li>
 * </ul>
 */
public final class ProfileDialog {
    private static final String NS = "lhtrk_profile";
    private static final int MAX_SHOWCASE = 5;
    private static final int WALL_PER_PAGE = 5;
    private static final int FRIENDS_PER_PAGE = 5;
    private static final int DM_PER_PAGE = 4;
    private static final ThreadLocal<Boolean> USE_REGULAR_FONT = ThreadLocal.withInitial(() -> false);
    private static final int PICKER_PER_PAGE = 10;

    // 2-Column Unified Layout Grid (identical across ALL themes!)
    private static final int GRID_WIDTH = 380;        // Left 156 + Gap 6 + Right 218 = 380px
    private static final int CARD_PAD = 12;           // 12px transparent protrusion margin around all card bodies (ascent=16, zero hack pixels!)
    private static final int LEFT_COL_W = 156;
    private static final int RIGHT_COL_X = 162;       // 156 + 6
    private static final int RIGHT_COL_W = 218;
    private static final int RIGHT_SLOT_START_X = RIGHT_COL_X + 13; // 175 (5 slots * 33 + 4 * 7 = 193; 13px margin each side!)
    private static final int OUTER_WIN_HALF = 202;    // 404 / 2
    private static final int UNIFIED_WIDGET_WIDTH = 430; // > max running advance (393px) + widget padding so overlays never wrap, and <= 480px so 4x GUI scale stays centered!

    private static final int LEFT_PAD = 10;
    private static final int BIO_PAD = 8;
    private static final int RIGHT_HDR_X = RIGHT_COL_X + 8;    // 170
    private static final int RIGHT_AV_X = RIGHT_COL_X + 7;     // 169 (inside 22x22 avatar box at x_rel=6..27)
    private static final int RIGHT_NOTE_X = RIGHT_COL_X + 36;  // 198 (inside 180x22 speech bubble at x_rel=32..211)
    private static final int SUB_AV_X = 7;                     // 20x20 mini-avatar X inside 5-row card_*_list (box x=6..27)
    private static final int SUB_TEXT_X = 38;                  // Speech bubble text X inside 5-row card_*_list (bubble x=32..373)
    private static final int AVATAR_LEFT_X = 22;               // (156 - 112) / 2 = 22 (100% flush inside all 5 ornate avatar frames!)

    // 14 Dedicated Utility & Navigation Action Icons (\uE140..\uE14D -> height 10, ascent 8 -> exact 11px advance!)
    private static final String ICON_BACK = "\uE140";
    private static final String ICON_PREV = "\uE141";
    private static final String ICON_NEXT = "\uE142";
    private static final String ICON_SAVE = "\uE143";
    private static final String ICON_UPLOAD = "\uE144";
    private static final String ICON_THEME = "\uE145";
    private static final String ICON_THEME_MAYAK_NIGHT = "\uE16A";
    private static final String ICON_THEME_MAYAK_SILK = "\uE16B";
    private static final String ICON_THEME_SILK = "\uE16C";
    private static final String ICON_THEME_NIGHT = "\uE16D";
    private static final String ICON_THEME_SCROLL = "\uE16E";
    private static final String ICON_THEME_AMETHYST = "\uE16F";
    private static final String ICON_THEME_MONO_DARK = "\uE27F";
    private static final String ICON_REGION = "\uE14E";
    private static final String ICON_PALETTE = "\uE146";
    private static final String ICON_SEARCH = "\uE147";
    private static final String ICON_REFRESH = "\uE148";
    private static final String ICON_SEND = "\uE149";
    private static final String ICON_TRASH = "\uE14A";
    private static final String ICON_ADD_FRIEND = "\uE14B";
    private static final String ICON_FILTER = "\uE14C";
    private static final String ICON_PIN = "\uE14D";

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
    private static final String ICON_FRIENDS = "\uE179";       // 10px Friends icon (adv 11)
    private static final String ICON_DM = "\uE17A";            // 10px DM mail icon (adv 11)
    private static final String ICON_HDR_FRIENDS = "\uE17B";   // 13px Header Friends icon (adv 14)
    private static final String ICON_HDR_DM = "\uE17C";        // 13px Header DM mail icon (adv 14)
    private static final int MAX_PINNED_STATS = 5;

    private record ActiveDmView(UUID partnerUuid, double x, double y, double z, float yRot, float xRot, long openedAtMs) {
        static ActiveDmView capture(ServerPlayer p, UUID partnerUuid) {
            return new ActiveDmView(partnerUuid, p.getX(), p.getY(), p.getZ(), p.getYRot(), p.getXRot(), System.currentTimeMillis());
        }

        boolean isStillViewingPartner(ServerPlayer p, UUID expectedPartner) {
            if (p == null || p.hasDisconnected() || !partnerUuid.equals(expectedPartner)) return false;
            // While a MultiActionDialog is open on the client, mouse look and WASD movement are captured by the GUI.
            // If the player pressed Esc and moved or rotated their camera, do not steal focus!
            double moved = Math.abs(p.getX() - x) + Math.abs(p.getY() - y) + Math.abs(p.getZ() - z);
            float rotDiff = Math.abs(p.getYRot() - yRot) + Math.abs(p.getXRot() - xRot);
            return moved < 0.08 && rotDiff < 0.6f && (System.currentTimeMillis() - openedAtMs) < 15L * 60L * 1000L;
        }
    }

    private static final Map<UUID, ActiveDmView> ACTIVE_DM_VIEWERS = new ConcurrentHashMap<>();
    private static final long DIALOG_AVATAR_COOLDOWN_MS = 15_000L;
    private static final long DM_SEND_COOLDOWN_MS = 1_500L;
    private static final long FRIEND_ADD_COOLDOWN_MS = 3_000L;
    private static final Map<UUID, Long> DIALOG_AVATAR_COOLDOWNS = new ConcurrentHashMap<>();
    private static final Map<UUID, Long> DM_SEND_COOLDOWNS = new ConcurrentHashMap<>();
    private static final Map<UUID, Long> FRIEND_ADD_COOLDOWNS = new ConcurrentHashMap<>();

    /**
     * Clears the player's active DM live-refresh tracker and dialog rate-limit cooldowns on disconnect.
     */
    public static void clearActiveDmViewer(UUID viewerUuid) {
        if (viewerUuid != null) {
            ACTIVE_DM_VIEWERS.remove(viewerUuid);
            DIALOG_AVATAR_COOLDOWNS.remove(viewerUuid);
            DM_SEND_COOLDOWNS.remove(viewerUuid);
            FRIEND_ADD_COOLDOWNS.remove(viewerUuid);
        }
    }

    private static boolean isOnCooldown(Map<UUID, Long> map, UUID uuid, long cooldownMs) {
        long now = System.currentTimeMillis();
        Long last = map.get(uuid);
        if (last != null && now - last < cooldownMs) {
            return true;
        }
        map.put(uuid, now);
        return false;
    }

    /**
     * Plays a subtle private XP-orb chime directly to a single player (used for unread/incoming DM alerts).
     */
    public static void playPrivateChime(ServerPlayer sp, float volume, float pitch) {
        if (sp == null || sp.connection == null) return;
        sp.connection.send(new ClientboundSoundPacket(
                BuiltInRegistries.SOUND_EVENT.wrapAsHolder(SoundEvents.EXPERIENCE_ORB_PICKUP),
                SoundSource.PLAYERS,
                sp.getX(), sp.getY(), sp.getZ(),
                volume, pitch, sp.getRandom().nextLong()
        ));
    }

    private static final FontDescription FONT_HEADER_SANS =
            new FontDescription.Resource(Identifier.fromNamespaceAndPath("mayak", "header"));
    private static final FontDescription FONT_HEADER_BOOK =
            new FontDescription.Resource(Identifier.fromNamespaceAndPath("mayak", "book_header"));
    private static final FontDescription FONT_TITLE_SANS =
            new FontDescription.Resource(Identifier.fromNamespaceAndPath("mayak", "title"));
    private static final FontDescription FONT_TITLE_BOOK =
            new FontDescription.Resource(Identifier.fromNamespaceAndPath("mayak", "book_title"));
    private static final FontDescription FONT_WALL_TEXT =
            new FontDescription.Resource(Identifier.fromNamespaceAndPath("mayak", "wall_text"));
    private static final FontDescription FONT_WALL_HEADER_SANS =
            new FontDescription.Resource(Identifier.fromNamespaceAndPath("mayak", "wall_header"));
    private static final FontDescription FONT_WALL_HEADER_BOOK =
            new FontDescription.Resource(Identifier.fromNamespaceAndPath("mayak", "wall_book_header"));
    public static final Identifier PROFILE_UI_FONT = Identifier.fromNamespaceAndPath("mayak", "profile_ui");
    private static final FontDescription FONT_PROFILE_UI = new FontDescription.Resource(PROFILE_UI_FONT);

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
            int infoW,
            int bioW,
            int rightW,
            int rpbioRW,
            int listRW,
            FontDescription headerFont,
            FontDescription titleFont
    ) {
        char winMainTl()   { return (char) (glyphBase + 0); }
        char winMainTr()   { return (char) (glyphBase + 1); }
        char winMainBl()   { return (char) (glyphBase + 2); }
        char winMainBr()   { return (char) (glyphBase + 3); }
        char cardRpBioL()  { return (char) (glyphBase + 4); }
        char cardRpBioR()  { return (char) (glyphBase + 5); }
        char cardListL()   { return (char) (glyphBase + 6); }
        char cardListR()   { return (char) (glyphBase + 7); }
        char cardDmL()     { return (char) (glyphBase + 8); }
        char cardDmR()     { return (char) (glyphBase + 9); }
        char cardGuideL()  { return (char) (glyphBase + 10); }
        char cardGuideR()  { return (char) (glyphBase + 11); }
        char hdrBarL()     { return (char) (glyphBase + 12); }
        char hdrBarR()     { return (char) (glyphBase + 13); }
        char cardInfo()    { return (char) (glyphBase + 14); }
        char cardBio()     { return (char) (glyphBase + 15); }
        char cardShEmpty() { return (char) (glyphBase + 16); }
        char cardWall()    { return (char) (glyphBase + 18); }
        String btn189()    { return String.valueOf((char) (glyphBase + 19)); }
        String btn150()    { return String.valueOf((char) (glyphBase + 20)); }
        char cardStatsL()  { return (char) (glyphBase + 22); }
        char cardStatsR()  { return (char) (glyphBase + 23); }
        FontDescription wallHeaderFont() {
            return FONT_HEADER_BOOK.equals(headerFont) ? FONT_WALL_HEADER_BOOK : FONT_WALL_HEADER_SANS;
        }
    }

    private static final ThemeSpec THEME_MAYAK_LIGHT = new ThemeSpec(
            "mayak_light", '\uE220', true,
            0x181A1F, 0x555B66, 0x7A8290, 0x15803D, 0x181A1F,
            202, 169, 169, 231, 191, 191, FONT_HEADER_SANS, FONT_TITLE_SANS
    );

    private static final ThemeSpec THEME_MONO_DARK = new ThemeSpec(
            "mono_dark", '\uE260', false,
            0xEAECEF, 0xA0A6B2, 0x6E7582, 0x4ADE80, 0xEAECEF,
            202, 169, 169, 231, 191, 191, FONT_HEADER_SANS, FONT_TITLE_SANS
    );

    private static final ThemeSpec THEME_BOOK = new ThemeSpec(
            "book", '\uE1C0', true,
            0x362312, 0x694E32, 0x856647, 0x237A3E, 0xF5E6C8,
            240, 170, 175, 232, 197, 192, FONT_HEADER_BOOK, FONT_TITLE_BOOK
    );

    private static final ThemeSpec THEME_GRIMOIRE = new ThemeSpec(
            "grimoire", '\uE200', false,
            0xF2E7D3, 0xC4A8E0, 0x8A72A8, 0x5EEAD4, 0xF5E6C8,
            232, 180, 180, 242, 202, 202, FONT_HEADER_BOOK, FONT_TITLE_BOOK
    );

    private static final DateTimeFormatter DATE_SHORT =
            DateTimeFormatter.ofPattern("dd.MM.yyyy").withZone(ZoneId.of("Europe/Kyiv"));
    private static final DateTimeFormatter DATE_TIME =
            DateTimeFormatter.ofPattern("dd.MM HH:mm").withZone(ZoneId.of("Europe/Kyiv"));

    private static final String[][] THEME_OPTIONS = {
            {"mono_dark",   "Темна",                         ICON_THEME_MONO_DARK},
            {"mayak_light", "Світла",                        ICON_THEME_MAYAK_SILK},
            {"book",        "РП сувій",                      ICON_THEME_SCROLL},
            {"grimoire",    "РП аметист (на опрацюванні)",   ICON_THEME_AMETHYST}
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
            {"playtime",          "Награний час (разом)"},
            {"playtime_survival", "Час на Основі"},
            {"playtime_creative", "Час на Креативі"},
            {"advancements",      "Досягнення"},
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
                0x25C6, 7, 0x25A0, 6, 0x25CB, 6, 0x25CF, 5, 0x2605, 8, 0x2714, 7, 0x2718, 7, 0x274C, 7, 0x2764, 8,
                0xFF0B, 8,
                // Mayak 10px role/world/time icons (advance 11px)
                0x2600, 11, 0x2618, 11, 0x2668, 11, 0x2727, 11, 0x2756, 11, 0x2726, 11, 0x2736, 11,
                0x25B6, 11, 0x25C9, 11, 0x25C7, 10, 0x263E, 11, 0x26A0, 11, 0x231A, 11,
                // 14 New Action Badge Icons (\uE140..\uE14D -> height 10 -> exact 11px advance!)
                0xE140, 11, 0xE141, 11, 0xE142, 11, 0xE143, 11, 0xE144, 11, 0xE145, 11, 0xE146, 11,
                0xE147, 11, 0xE148, 11, 0xE149, 11, 0xE14A, 11, 0xE14B, 11, 0xE14C, 11, 0xE14D, 11, 0xE14E, 11,
                // 10 New Badge-style 16x16 profile icons (\uE150..\uE159 -> height 10 -> exact 11px advance!)
                0xE150, 11, 0xE151, 11, 0xE152, 11, 0xE153, 11, 0xE154, 11,
                0xE155, 11, 0xE156, 11, 0xE157, 11, 0xE158, 11, 0xE159, 11,
                // Advancement & Badge frames (32x32 -> adv 33px) + RP Bio (\uE15E -> 11px)
                0xE15B, 33, 0xE15C, 33, 0xE15D, 33, 0xE15E, 11, 0xE15F, 33,
                // 6 unique 16x16 theme selector icons (height 10 -> 10px + 1px gap = 11px)
                0xE16A, 11, 0xE16B, 11, 0xE16C, 11, 0xE16D, 11, 0xE16E, 11, 0xE16F, 11,
                // 10 Custom 22x22 Badge Icons (\uE160..\uE169 -> adv 23px)
                0xE160, 23, 0xE161, 23, 0xE162, 23, 0xE163, 23, 0xE164, 23,
                0xE165, 23, 0xE166, 23, 0xE167, 23, 0xE168, 23, 0xE169, 23,
                // Bigger Header Icons (\uE170..\uE177 -> 13px -> adv 14px) + Big Title Icon (\uE178 -> 16px -> adv 17px)
                // + Friends/DM icons (\uE179..\uE17A -> 10px -> adv 11px, \uE17B..\uE17C -> 13px -> adv 14px)
                0xE170, 14, 0xE171, 14, 0xE172, 14, 0xE173, 14,
                0xE174, 14, 0xE175, 14, 0xE176, 14, 0xE177, 14, 0xE178, 17,
                0xE179, 11, 0xE17A, 11, 0xE17B, 14, 0xE17C, 14,
                0xE27F, 11
        };
        for (int i = 0; i < pairs.length; i += 2) {
            EXACT_CHAR_WIDTHS.put(pairs[i], pairs[i + 1]);
        }
    }

    private ProfileDialog() {
    }

    /**
     * Resolves the {@link ThemeSpec} for {@code data} and synchronizes {@link #USE_REGULAR_FONT}
     * with the player's {@code boldHeaders} preference for the current render pass.
     */
    private static ThemeSpec themeOf(ProfileStorage.ProfileData data) {
        USE_REGULAR_FONT.set(data != null && !data.boldHeaders);
        if (data == null || data.theme == null) return THEME_MONO_DARK;
        return switch (data.theme) {
            case "mayak_light", "light" -> THEME_MAYAK_LIGHT;
            case "book" -> THEME_BOOK;
            case "grimoire" -> THEME_MONO_DARK;
            default -> THEME_MONO_DARK;
        };
    }

    private static String themeIconFor(String themeKey) {
        if (themeKey != null) {
            for (String[] opt : THEME_OPTIONS) {
                if (opt[0].equalsIgnoreCase(themeKey)) return opt[2];
            }
        }
        return ICON_THEME;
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

    /** Native custom click event that opens the viewer's Friends dialog without executing a chat command. */
    public static ClickEvent friendsClickEvent() {
        return new ClickEvent.Custom(Identifier.fromNamespaceAndPath(NS, "friends"), Optional.empty());
    }

    /** Native custom click event that opens the viewer's DM inbox dialog without executing a chat command. */
    public static ClickEvent dmInboxClickEvent() {
        return new ClickEvent.Custom(Identifier.fromNamespaceAndPath(NS, "dm_inbox"), Optional.empty());
    }

    /** Native custom click event that opens the viewer's DM chat with {@code partnerUuid} directly. */
    public static ClickEvent dmChatClickEvent(UUID partnerUuid) {
        if (partnerUuid == null) return dmInboxClickEvent();
        CompoundTag tag = new CompoundTag();
        tag.putString("partner", partnerUuid.toString());
        return new ClickEvent.Custom(Identifier.fromNamespaceAndPath(NS, "dm_chat"), Optional.of(tag));
    }

    // ==================== ACTION ROUTER ====================

    /**
     * Central dispatcher for all {@code lhtrk_profile:<action>} custom click packets sent from
     * Minecraft dialogs (invoked by {@link lhtrk_sndct.profile.mixin.ServerCommonPacketListenerMixin}).
     * Enforces owner/staff authorization, cooldowns, and re-opens the appropriate dialog view.
     */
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
                if ("grimoire".equals(newTheme)) {
                    viewer.sendSystemMessage(Component.literal("◇ Тема «РП аметист» тимчасово на опрацюванні.").withColor(0x94A3B8));
                } else if (newTheme.equals("light") || newTheme.equals("dark") || newTheme.equals("mayak_light")
                        || newTheme.equals("mono_dark") || newTheme.equals("midnight")
                        || newTheme.equals("book")) {
                    target.theme = newTheme;
                    ProfileStorage.save(target);
                }
                openThemePicker(viewer, target);
            }
            case "theme_wip" -> {
                if (!isOwner) return;
                viewer.sendSystemMessage(Component.literal("◇ Тема «РП аметист» тимчасово на опрацюванні.").withColor(0x94A3B8));
                openThemePicker(viewer, target);
            }
            case "toggle_font_bold" -> {
                if (!isOwner) return;
                target.boldHeaders = !target.boldHeaders;
                ProfileStorage.save(target);
                openEditProfileDialog(viewer, target);
            }
            case "toggle_ext_cmds" -> {
                if (!isOwner) return;
                target.extendedCommands = !target.extendedCommands;
                ProfileStorage.save(target);
                MinecraftServer srv = viewer.level().getServer();
                if (srv != null) {
                    srv.getCommands().sendCommands(viewer);
                }
                openEditProfileDialog(viewer, target);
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
            case "rp_bio" -> openRpBioDialog(viewer, target, Math.max(0, tag.getIntOr("page", 0)));
            case "rp_bio_edit" -> {
                if (isOwner) openEditRpBioDialog(viewer, target);
            }
            case "rp_bio_save" -> {
                if (!isOwner) return;
                target.rpBio = sanitizeMultiline(tag.getStringOr("rp_bio", ""), 3000);
                lhtrk_sndct.access.ProxyBridge.setCustomBio(viewer.getUUID(), !target.rpBio.isBlank());
                ProfileStorage.save(target);
                viewer.sendSystemMessage(Component.literal("✦ Біографію оновлено!").withColor(0xEF7FAA));
                openRpBioDialog(viewer, target, 0);
            }
            case "rp_bio_reset" -> {
                if (!isOwner) return;
                target.rpBio = "";
                lhtrk_sndct.access.ProxyBridge.setCustomBio(viewer.getUUID(), false);
                ProfileStorage.save(target);
                viewer.sendSystemMessage(Component.literal("✦ Біографію скинуто до стандартної історії.").withColor(0xEF7FAA));
                openRpBioDialog(viewer, target, 0);
            }
            case "wall" -> openWallDialog(viewer, target, Math.max(0, tag.getIntOr("page", 0)));
            case "wall_write" -> {
                if (!LhtrkAccessMod.isFullPlayer(viewer)) {
                    viewer.sendSystemMessage(Component.literal("◇ Залишати записи на стіні можуть лише гравці з доступом Гравця.").withColor(0xFF5555));
                    openProfile(viewer, target);
                    return;
                }
                long rem = ProfileStorage.getRemainingWallCooldownMs(target, viewer.getUUID());
                if (rem > 0L) {
                    viewer.sendSystemMessage(Component.literal("◇ Залишати запис на стіні " + target.name + " можна раз на 24 год (залишилось: " + ProfileStorage.formatCooldown(rem) + ").").withColor(0xFF5555));
                    openProfile(viewer, target);
                    return;
                }
                openWriteWallDialog(viewer, target);
            }
            case "wall_submit" -> {
                if (!LhtrkAccessMod.isFullPlayer(viewer)) {
                    viewer.sendSystemMessage(Component.literal("◇ Залишати записи на стіні можуть лише гравці з доступом Гравця.").withColor(0xFF5555));
                    openProfile(viewer, target);
                    return;
                }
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
                long ts = tag.getLongOr("ts", -1L);
                String authUuid = tag.getStringOr("author", "");
                int page = Math.max(0, tag.getIntOr("page", 0));
                if (ts >= 0L) {
                    for (int i = 0; i < target.wall.size(); i++) {
                        ProfileStorage.WallComment c = target.wall.get(i);
                        if (c.timestampMs == ts && (authUuid.isEmpty() || authUuid.equals(c.authorUuid))) {
                            if (isOwner || isStaff || viewer.getUUID().toString().equals(c.authorUuid)) {
                                target.wall.remove(i);
                                ProfileStorage.save(target);
                            }
                            break;
                        }
                    }
                }
                openWallDialog(viewer, target, page);
            }
            case "edit" -> {
                if (isOwner) openEditProfileDialog(viewer, target);
            }
            case "edit_save" -> {
                if (!isOwner) return;
                String bio = sanitizeMultiline(tag.getStringOr("bio", ""), 300);
                String newAvatarUrl = tag.getStringOr("avatar_url", "").trim();

                target.bio = bio;
                ProfileStorage.save(target);

                String oldUrl = target.avatarUrl != null ? target.avatarUrl : "";
                boolean wantsClear = newAvatarUrl.isEmpty()
                        || newAvatarUrl.equalsIgnoreCase("clear") || newAvatarUrl.equalsIgnoreCase("reset");
                if (!newAvatarUrl.equals(oldUrl)) {
                    if (wantsClear) {
                        AvatarManager.setCustomAvatarFromUrlAsync(target, "clear", () -> {
                            AvatarManager.ensureSkinAvatarAsync(target, viewer);
                            server.execute(() -> {
                                viewer.sendSystemMessage(Component.literal("✦ Профіль оновлено (аватарку скинуто до скіна)!").withColor(0xEF7FAA));
                                openProfile(viewer, target);
                            });
                        }, err -> server.execute(() -> viewer.sendSystemMessage(Component.literal("◇ " + err).withColor(0xFF5555))));
                        return;
                    } else if (!LhtrkAccessMod.isFullPlayer(viewer)) {
                        viewer.sendSystemMessage(Component.literal("◇ Змінювати аватарку можуть лише гравці з доступом Гравця.").withColor(0xFF5555));
                    } else if (isOnCooldown(DIALOG_AVATAR_COOLDOWNS, viewer.getUUID(), DIALOG_AVATAR_COOLDOWN_MS)) {
                        viewer.sendSystemMessage(Component.literal("◇ Зачекай кілька секунд перед наступним завантаженням аватарки.").withColor(0xFF5555));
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
            case "showcases", "showcase", "badges_picker" -> {
                if (!isOwner) return;
                ProfileStorage.updateSnapshot(viewer);
                openShowcasesEditor(viewer, target);
            }
            case "adv_slot_pick" -> {
                if (!isOwner) return;
                ProfileStorage.updateSnapshot(viewer);
                int slot = Math.max(0, Math.min(MAX_SHOWCASE - 1, tag.getIntOr("slot", 0)));
                openAdvSlotPicker(viewer, target, slot, Math.max(0, tag.getIntOr("page", 0)), tag.getStringOr("filter", "").trim());
            }
            case "adv_slot_set" -> {
                if (!isOwner) return;
                int slot = Math.max(0, Math.min(MAX_SHOWCASE - 1, tag.getIntOr("slot", 0)));
                String advId = tag.getStringOr("adv", "");
                ProfileStorage.setShowcaseSlot(target.showcaseAdvancements, slot, advId);
                ProfileStorage.save(target);
                openShowcasesEditor(viewer, target);
            }
            case "adv_slot_clear" -> {
                if (!isOwner) return;
                int slot = Math.max(0, Math.min(MAX_SHOWCASE - 1, tag.getIntOr("slot", 0)));
                ProfileStorage.setShowcaseSlot(target.showcaseAdvancements, slot, "");
                ProfileStorage.save(target);
                openShowcasesEditor(viewer, target);
            }
            case "badge_slot_pick" -> {
                if (!isOwner) return;
                int slot = Math.max(0, Math.min(MAX_SHOWCASE - 1, tag.getIntOr("slot", 0)));
                openBadgeSlotPicker(viewer, target, slot);
            }
            case "badge_slot_set" -> {
                if (!isOwner) return;
                int slot = Math.max(0, Math.min(MAX_SHOWCASE - 1, tag.getIntOr("slot", 0)));
                String bId = tag.getStringOr("badge", "");
                if (!bId.isEmpty() && target.customBadges.contains(bId)) {
                    ProfileStorage.setShowcaseSlot(target.showcaseBadges, slot, bId);
                    ProfileStorage.save(target);
                }
                openShowcasesEditor(viewer, target);
            }
            case "badge_slot_clear" -> {
                if (!isOwner) return;
                int slot = Math.max(0, Math.min(MAX_SHOWCASE - 1, tag.getIntOr("slot", 0)));
                ProfileStorage.setShowcaseSlot(target.showcaseBadges, slot, "");
                ProfileStorage.save(target);
                openShowcasesEditor(viewer, target);
            }
            case "showcases_clear_all" -> {
                if (!isOwner) return;
                ProfileStorage.clearAllSlots(target.showcaseAdvancements);
                ProfileStorage.clearAllSlots(target.showcaseBadges);
                ProfileStorage.save(target);
                openShowcasesEditor(viewer, target);
            }
            case "friends" -> {
                ProfileStorage.ProfileData me = ProfileStorage.getOrCreate(viewer.getUUID(), viewer.getName().getString());
                openFriendsDialog(viewer, me, Math.max(0, tag.getIntOr("page", 0)), tag.getBooleanOr("only_friends", false));
            }
            case "friend_add" -> {
                ProfileStorage.ProfileData me = ProfileStorage.getOrCreate(viewer.getUUID(), viewer.getName().getString());
                String friendUuidStr = tag.getStringOr("friend", target.uuid);
                ProfileStorage.ProfileData friendProf = resolveByUuid(server, friendUuidStr);
                if (isOnCooldown(FRIEND_ADD_COOLDOWNS, viewer.getUUID(), FRIEND_ADD_COOLDOWN_MS)) {
                    viewer.sendSystemMessage(Component.literal("◇ Зачекай кілька секунд.").withColor(0xFF5555));
                    String backTo = tag.getStringOr("from", "friends");
                    if ("profile".equals(backTo) && friendProf != null) {
                        openProfile(viewer, friendProf);
                    } else {
                        openFriendsDialog(viewer, me, Math.max(0, tag.getIntOr("page", 0)), tag.getBooleanOr("only_friends", false));
                    }
                    return;
                }
                if (friendProf != null && !me.uuid.equals(friendProf.uuid)) {
                    boolean wasAdded = ProfileStorage.addFriend(me, friendProf.uuid);
                    boolean nowMutual = ProfileStorage.hasFriend(friendProf, me.uuid);
                    if (wasAdded) {
                        UUID friendUuid = parseUuidOrNull(friendProf.uuid);
                        ServerPlayer onlineFriend = friendUuid != null ? server.getPlayerList().getPlayer(friendUuid) : null;
                        if (nowMutual) {
                            viewer.sendSystemMessage(Component.literal("✦ Ви з " + friendProf.name + " тепер друзі! Доступні приватні повідомлення (ПП).").withColor(0x4ADE80));
                            if (onlineFriend != null) {
                                MutableComponent toast = Component.literal("✦ " + viewer.getName().getString() + " прийняв(ла) твій запит у друзі! ").withColor(0x4ADE80)
                                        .append(Component.literal("[Написати в ПП]").withStyle(s -> s.withColor(0xFEE440).withBold(true)
                                                .withClickEvent(dmChatClickEvent(viewer.getUUID()))
                                                .withHoverEvent(new HoverEvent.ShowText(Component.literal("Відкрити чат ПП з " + viewer.getName().getString())))));
                                onlineFriend.sendSystemMessage(toast);
                                playPrivateChime(onlineFriend, 0.55f, 1.25f);
                            }
                        } else {
                            viewer.sendSystemMessage(Component.literal("✦ Запит у друзі надіслано гравцю " + friendProf.name + ".").withColor(0xEF7FAA));
                            if (onlineFriend != null) {
                                MutableComponent toast = Component.literal("✦ " + viewer.getName().getString() + " хоче додати тебе в друзі! ").withColor(0xEF7FAA)
                                        .append(Component.literal("[Відкрити Друзі]").withStyle(s -> s.withColor(0xFEE440).withBold(true)
                                                .withClickEvent(friendsClickEvent())
                                                .withHoverEvent(new HoverEvent.ShowText(Component.literal("Відкрити список друзів")))));
                                onlineFriend.sendSystemMessage(toast);
                                playPrivateChime(onlineFriend, 0.45f, 1.1f);
                            }
                        }
                    }
                }
                String backTo = tag.getStringOr("from", "friends");
                if ("profile".equals(backTo) && friendProf != null) {
                    openProfile(viewer, friendProf);
                } else {
                    openFriendsDialog(viewer, me, Math.max(0, tag.getIntOr("page", 0)), tag.getBooleanOr("only_friends", false));
                }
            }
            case "friend_remove" -> {
                ProfileStorage.ProfileData me = ProfileStorage.getOrCreate(viewer.getUUID(), viewer.getName().getString());
                String friendUuidStr = tag.getStringOr("friend", target.uuid);
                ProfileStorage.ProfileData friendProf = resolveByUuid(server, friendUuidStr);
                if (friendProf != null && ProfileStorage.removeFriend(me, friendProf.uuid)) {
                    viewer.sendSystemMessage(Component.literal("◇ Гравця " + friendProf.name + " прибрано зі списку друзів.").withColor(0x94A3B8));
                }
                String backTo = tag.getStringOr("from", "friends");
                if ("profile".equals(backTo) && friendProf != null) {
                    openProfile(viewer, friendProf);
                } else {
                    openFriendsDialog(viewer, me, Math.max(0, tag.getIntOr("page", 0)), tag.getBooleanOr("only_friends", false));
                }
            }
            case "dm_inbox" -> {
                ProfileStorage.ProfileData me = ProfileStorage.getOrCreate(viewer.getUUID(), viewer.getName().getString());
                openDmInboxDialog(viewer, me, Math.max(0, tag.getIntOr("page", 0)));
            }
            case "dm_chat" -> {
                String partnerUuidStr = tag.getStringOr("partner", target.uuid);
                ProfileStorage.ProfileData partner = resolveByUuid(server, partnerUuidStr);
                if (partner == null || viewer.getUUID().toString().equals(partner.uuid)) {
                    ProfileStorage.ProfileData me = ProfileStorage.getOrCreate(viewer.getUUID(), viewer.getName().getString());
                    openDmInboxDialog(viewer, me, 0);
                    return;
                }
                openDmChatDialog(viewer, partner, Math.max(0, tag.getIntOr("page", 0)));
            }
            case "dm_write" -> {
                String partnerUuidStr = tag.getStringOr("partner", target.uuid);
                ProfileStorage.ProfileData partner = resolveByUuid(server, partnerUuidStr);
                if (partner == null) return;
                UUID partnerUuid = parseUuidOrNull(partner.uuid);
                if (partnerUuid == null || !ProfileStorage.isMutualFriend(viewer.getUUID(), partnerUuid)) {
                    viewer.sendSystemMessage(Component.literal("◇ Писати в ПП можна лише якщо ви взаємно додали одне одного в друзі.").withColor(0xFF5555));
                    openDmChatDialog(viewer, partner, 0);
                    return;
                }
                openDmWriteDialog(viewer, partner);
            }
            case "dm_submit" -> {
                String partnerUuidStr = tag.getStringOr("partner", target.uuid);
                ProfileStorage.ProfileData partner = resolveByUuid(server, partnerUuidStr);
                if (partner == null) return;
                String msgText = sanitizeText(tag.getStringOr("message", ""), 180);
                if (!msgText.isEmpty()) {
                    sendAndNotifyDm(viewer, partner, msgText, false);
                }
                openDmChatDialog(viewer, partner, 0);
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

    /**
     * Renders and opens the main 2-column profile dialog for {@code data} (left column: avatar,
     * identity/role/region/coop, bio; right column: 5-slot advancement &amp; badge showcases,
     * 4-row wall preview) with owner or visitor action buttons.
     */
    public static void openProfile(ServerPlayer viewer, ProfileStorage.ProfileData data) {
        MinecraftServer server = viewer.level().getServer();
        UUID targetUuid = parseUuidOrNull(data.uuid);
        ServerPlayer targetOnline = (server != null && targetUuid != null) ? server.getPlayerList().getPlayer(targetUuid) : null;
        if (targetOnline != null) {
            ProfileStorage.updateSnapshot(targetOnline);
        }
        AvatarManager.ensureSkinAvatarAsync(data, targetOnline);

        ThemeSpec theme = themeOf(data);
        int rawAccent = primaryAccentRgb(data.accentColor);
        String accSpec = data.accentColor != null ? data.accentColor : "#EF7FAA";
        boolean isOwner = viewer.getUUID().toString().equals(data.uuid);
        boolean isStaff = LhtrkAccessMod.hasStaffAccess(viewer.createCommandSourceStack());

        // Collect 5 positional showcase slots (indices 0..4 -> slots #1..#5, preserving empty positions!)
        ProfileStorage.normalizeShowcaseSlots(data.showcaseAdvancements);
        ProfileStorage.normalizeShowcaseSlots(data.showcaseBadges);
        AdvancementHolder[] slotAdvs = new AdvancementHolder[MAX_SHOWCASE];
        int filledAdvs = 0;
        if (server != null) {
            for (int i = 0; i < MAX_SHOWCASE; i++) {
                String advIdStr = data.showcaseAdvancements.get(i);
                if (advIdStr == null || advIdStr.isBlank()) continue;
                Identifier id = Identifier.tryParse(advIdStr);
                if (id == null) continue;
                AdvancementHolder holder = server.getAdvancements().get(id);
                if (holder != null && holder.value().display().isPresent()) {
                    slotAdvs[i] = holder;
                    filledAdvs++;
                }
            }
        }
        ProfileStorage.BadgeDef[] slotBadges = collectPositionalBadges(data);
        int filledBadges = 0;
        for (ProfileStorage.BadgeDef b : slotBadges) {
            if (b != null) filledBadges++;
        }
        List<String> wrappedBio = (data.bio != null && !data.bio.isBlank()) ? wrapByPixels(data.bio, 138, 5) : List.of();

        List<Component> avatarLayers = AvatarManager.getOrBuildAvatarLayers(data, rawAccent);

        // Build exact 36-line 2-column grid (380px wide, both columns end flush at 321px!)
        MutableComponent[] rows = new MutableComponent[36];

        // Line 0: Left Info Card (X=0, 156x237 body) + Crisp 112x112 Avatar (X=22) + Right Ach Showcase Card (X=162, 218x84 with 5 slots!)
        rows[0] = buildTopAnchorLine(theme, avatarLayers);

        // Line 1: Right Card 1 Header ("шапка") -> Вітрина досягнень
        rows[1] = rightLeftLine(RIGHT_HDR_X,
                iconPrefix(ICON_HDR_TROPHY)
                        .append(headerText(" Вітрина досягнень ", theme, accSpec))
                        .append(styledText("(" + filledAdvs + "/" + MAX_SHOWCASE + ")", theme, theme.secondaryText(), false, false)));
        rows[2] = blankGridLine();

        // Lines 3..8: Right Card 1 Body (Empty slots stay visible in place; filled slots draw 32x32 icons at exact slot 1..5!)
        if (filledAdvs == 0) {
            String hint = isOwner ? "Обери ачівки кнопкою «Вітрини»" : "Немає виставлених досягнень";
            rows[3] = blankGridLine();
            rows[4] = blankGridLine();
            rows[5] = blankGridLine();
            rows[6] = blankGridLine();
            rows[7] = blankGridLine();
            rows[8] = rightCenteredLine(styledText(trimToPixels(hint, 204, false), theme, theme.mutedText(), false, true));
        } else {
            rows[3] = blankGridLine();
            rows[4] = blankGridLine();
            rows[5] = rightLeftLine(RIGHT_SLOT_START_X, buildPositionalAdvIcons(slotAdvs));
            rows[6] = blankGridLine();
            rows[7] = blankGridLine();
            rows[8] = blankGridLine();
        }
        rows[9] = blankGridLine(); // 6px gap between Right Card 1 and Right Card 2

        // Line 10: Right Card 2 (Вітрина бейджів, X=162, 218x84 with 5 slots!)
        rows[10] = rightCardAnchorLine(theme, theme.cardShEmpty());

        // Line 11: Right Card 2 Header ("шапка") -> Вітрина бейджів
        rows[11] = rightLeftLine(RIGHT_HDR_X,
                iconPrefix(ICON_HDR_MEDAL)
                        .append(headerText(" Вітрина бейджів ", theme, accSpec))
                        .append(styledText("(" + filledBadges + "/" + MAX_SHOWCASE + ")", theme, theme.secondaryText(), false, false)));
        rows[12] = blankGridLine();

        // Lines 13..15: Right Card 2 Body (rows[15] is 5 lines below rows[10] -> exact same Y-center as rows[5]!)
        rows[13] = blankGridLine();
        rows[14] = blankGridLine();
        if (filledBadges == 0) {
            rows[15] = blankGridLine();
        } else {
            rows[15] = rightLeftLine(RIGHT_SLOT_START_X, buildPositionalBadgeIcons(slotBadges));
        }

        // Line 16: Left Player Name (cleanly below avatar frame on ALL themes!)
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

        // Line 17: Clean vertical breathing room between Nickname and Player Info!
        rows[17] = blankGridLine();

        // Line 18: Left Online Status & World (dot centered at +5px, text starts at +15px!) + Right Card 2 bottom caption
        MutableComponent leftStatus = Component.empty();
        if (targetOnline != null) {
            if (LhtrkAfkMod.isAfk(targetOnline)) {
                leftStatus.append(noShadowShift(3))
                        .append(styledText("●", theme, theme.secondaryText(), false, false))
                        .append(noShadowShift(7))
                        .append(styledText("AFK ", theme, theme.secondaryText(), false, false));
            } else {
                leftStatus.append(noShadowShift(3))
                        .append(styledText("●", theme, theme.onlineColor(), false, false))
                        .append(noShadowShift(7))
                        .append(styledText("У грі ", theme, theme.onlineColor(), false, false));
            }
            String dimId = targetOnline.level().dimension().identifier().toString();
            String wLbl = worldLabel(dimId);
            leftStatus.append(iconPrefix(worldIcon(dimId)))
                    .append(styledText(" " + trimToPixels(wLbl, 66, false), theme, theme.secondaryText(), false, false));
        } else {
            String offline = "Офлайн";
            if (data.lastSeenMs > 0) {
                offline += " • " + DATE_TIME.format(Instant.ofEpochMilli(data.lastSeenMs));
            }
            leftStatus.append(noShadowShift(3))
                    .append(styledText("○", theme, theme.mutedText(), false, false))
                    .append(noShadowShift(7))
                    .append(styledText(trimToPixels(offline, 120, false), theme, theme.mutedText(), false, false));
        }
        MutableComponent rightLine18 = null;
        if (filledBadges == 0) {
            String bHint = (isOwner && !data.customBadges.isEmpty())
                    ? "Обери бейджі кнопкою «Вітрини»"
                    : "Особливі бейджі ще не отримано";
            rightLine18 = styledText(trimToPixels(bHint, 204, false), theme, theme.mutedText(), false, true);
        }
        rows[18] = twoColLineRightCentered(LEFT_PAD, leftStatus, rightLine18);

        // Line 19: Left Role Badge (green diamond \u2736 when player wrote custom biography, matching TAB)
        boolean hasCustomBio = data.rpBio != null && !data.rpBio.isBlank();
        MutableComponent leftRole = iconPrefix(roleIcon(data.stats.role, hasCustomBio))
                .append(styledText(" " + roleText(data.stats.role), theme, roleColor(data.stats.role, theme), false, false));
        rows[19] = twoColLine(LEFT_PAD, leftRole, RIGHT_HDR_X, null);

        // Line 20: Right Card 3 (Стіна профілю, X=162, 218x141 body, 4 rows!) overlay + Left Playtime
        MutableComponent leftTime = iconPrefix("\u231A")
                .append(styledText(" " + formatMinutes(data.stats.playTimeMinutes + data.stats.creativePlayTimeMinutes),
                        theme, theme.lightBg() ? 0x8F5E0A : 0xFEE440, false, false));
        rows[20] = rightCardOverlayWithLeft(theme, theme.cardWall(), LEFT_PAD, leftTime);

        // Line 21: Left Advancements (yellow star centered at +5px, text starts at +15px!) + Right Card 3 Header
        MutableComponent leftAdv = noShadowShift(1)
                .append(styledText("★", theme, theme.lightBg() ? 0xB47B00 : 0xFEE440, false, false))
                .append(noShadowShift(2))
                .append(styledText(" " + data.stats.advancements + " досягнень", theme, theme.lightBg() ? 0xB83B6A : 0xEF7FAA, false, false));
        MutableComponent wallHdr = iconPrefix(ICON_HDR_WALL)
                .append(headerText(" Стіна профілю ", theme, accSpec))
                .append(styledText("(" + data.wall.size() + ")", theme, theme.secondaryText(), false, false));
        rows[21] = twoColLine(LEFT_PAD, leftAdv, RIGHT_HDR_X, wallHdr);

        // Prepare up to 4 Wall Comments + their 64x64->20x20 GUI px mini-avatars
        MutableComponent[] wallTop = new MutableComponent[4];
        MutableComponent[] wallBot = new MutableComponent[4];
        @SuppressWarnings("unchecked")
        List<Component>[] wallAvatars = new List[4];
        if (data.wall.isEmpty()) {
            wallTop[0] = wallText("На стіні ще немає записів —", theme, theme.mutedText(), false, true);
            wallBot[0] = wallText("напиши першим!", theme, theme.mutedText(), false, true);
        } else {
            int cnt = Math.min(4, data.wall.size());
            for (int i = 0; i < cnt; i++) {
                ProfileStorage.WallComment c = data.wall.get(i);
                wallAvatars[i] = AvatarManager.getOrBuildWallMiniAvatarLayers(c, rawAccent);
                String auth = trimToPixels(c.authorName, 84, true);
                wallTop[i] = wallHeaderText(auth, theme, accSpec)
                        .append(wallText(" • " + DATE_TIME.format(Instant.ofEpochMilli(c.timestampMs)), theme, theme.mutedText(), false, false));
                wallBot[i] = wallText("«" + trimToPixels(c.text, 160, false) + "»", theme, theme.primaryText(), false, false);
            }
        }

        // Line 22: Left Region / Level info (unique 11px icon aligned with Role & Time!) + Right Wall Mini-Avatar #1
        ZonesBridge.RegionInfo regionInfo = ZonesBridge.getRegionInfo(targetUuid, data.name);
        MutableComponent leftRegion;
        if (regionInfo != null && regionInfo.zoneName() != null && !regionInfo.zoneName().isBlank()) {
            String shortReg = trimToPixels(regionInfo.zoneName(), 92, false);
            String lvlSuffix = " (Р." + Math.max(0, regionInfo.level()) + ")";
            int regColor = regionInfo.level() >= 3
                    ? (theme.lightBg() ? 0xB47B00 : 0xFEE440)
                    : (theme.lightBg() ? 0x0F766E : 0x00F5D4);
            MutableComponent hover = Component.literal("Регіон: " + regionInfo.zoneName()).withStyle(s -> s.withColor(0x00F5D4).withBold(true))
                    .append(Component.literal("\nРівень: " + Math.max(0, regionInfo.level()) + (regionInfo.permanent() ? " (Постійний)" : " (Тимчасовий)")).withColor(0xE2E8F0));
            if (regionInfo.purpose() != null && !regionInfo.purpose().isBlank()) {
                hover.append(Component.literal("\nПризначення: " + regionInfo.purpose()).withColor(0x94A3B8));
            }
            if (regionInfo.coopName() != null && !regionInfo.coopName().isBlank()) {
                hover.append(Component.literal("\nКооператив: " + regionInfo.coopName()).withColor(0xC77DFF));
            }
            leftRegion = noShadowShift(-1)
                    .append(iconPrefix(ICON_REGION))
                    .append(noShadowShift(1))
                    .append(styledText(" " + shortReg + lvlSuffix, theme, regColor, false, false)
                            .withStyle(st -> st.withHoverEvent(new HoverEvent.ShowText(hover))));
        } else if (regionInfo != null && regionInfo.coopName() != null && !regionInfo.coopName().isBlank()) {
            int coopColor = theme.lightBg() ? 0x7E22CE : 0xC77DFF;
            leftRegion = noShadowShift(-1)
                    .append(iconPrefix(ICON_REGION))
                    .append(noShadowShift(1))
                    .append(styledText(" Кооп: " + trimToPixels(regionInfo.coopName(), 96, false), theme, coopColor, false, false));
        } else {
            leftRegion = noShadowShift(-1)
                    .append(iconPrefix(ICON_REGION))
                    .append(noShadowShift(1))
                    .append(styledText(" Без регіону", theme, theme.mutedText(), false, false));
        }
        rows[22] = withWallMiniAvatar(twoColLine(LEFT_PAD, leftRegion, RIGHT_HDR_X, null), wallAvatars[0]);

        // Line 23: Left Coop sub-line (if player has BOTH zone & coop) or clean breathing room + Right Wall Comment #1 top
        MutableComponent leftLine23 = null;
        if (regionInfo != null && regionInfo.zoneName() != null && !regionInfo.zoneName().isBlank()
                && regionInfo.coopName() != null && !regionInfo.coopName().isBlank()) {
            int coopColor = theme.lightBg() ? 0x7E22CE : 0xC77DFF;
            leftLine23 = noShadowShift(3)
                    .append(styledText("◈", theme, coopColor, false, false))
                    .append(noShadowShift(7))
                    .append(styledText(trimToPixels(regionInfo.coopName(), 106, false), theme, coopColor, false, false));
        }
        rows[23] = twoColLine(LEFT_PAD, leftLine23, RIGHT_NOTE_X, wallTop[0]);

        // Line 24: Left First Joined Date (cleanly separated at bottom of 261px Left Info Card!) + Right Wall Comment #1 bottom
        MutableComponent leftJoined = data.firstJoinedMs > 0
                ? styledText("На Маяку з " + DATE_SHORT.format(Instant.ofEpochMilli(data.firstJoinedMs)), theme, theme.mutedText(), false, false)
                : null;
        rows[24] = twoColLine(LEFT_PAD, leftJoined, RIGHT_NOTE_X, wallBot[0]);

        // Line 25: Left bottom padding inside Info Card + Right Wall Mini-Avatar #2
        rows[25] = withWallMiniAvatar(twoColLine(LEFT_PAD, null, RIGHT_NOTE_X, null), wallAvatars[1]);

        // Line 26: Left 6px gap between Info Card and Bio Card + Right Wall Comment #2 top
        rows[26] = twoColLine(LEFT_PAD, null, RIGHT_NOTE_X, wallTop[1]);

        // Line 27: Left Card 2 (Про себе, X=0, 156x78 body -> flush bottom 321px with 4-row Wall!) + Right Wall Comment #2 bottom
        rows[27] = leftCardOverlayWithRight(theme, RIGHT_NOTE_X, wallBot[1]);

        // Line 28: Left Card 2 Header ("шапка": Про себе) + Right Wall Mini-Avatar #3
        MutableComponent bioHdr = iconPrefix(ICON_HDR_BIO)
                .append(headerText(" Про себе", theme, accSpec));
        rows[28] = withWallMiniAvatar(twoColLine(BIO_PAD, bioHdr, RIGHT_NOTE_X, null), wallAvatars[2]);

        // Lines 29..34: Left Wrapped Bio (up to 5 lines!) + Right Wall Comments #3 & #4
        MutableComponent[] bioComps = new MutableComponent[5];
        if (wrappedBio.isEmpty()) {
            bioComps[0] = styledText("Гравець ще не додав", theme, theme.mutedText(), false, true);
            bioComps[1] = styledText("опис профілю.", theme, theme.mutedText(), false, true);
        } else {
            for (int i = 0; i < Math.min(5, wrappedBio.size()); i++) {
                bioComps[i] = styledText(wrappedBio.get(i), theme, theme.primaryText(), false, false);
            }
        }

        rows[29] = twoColLine(BIO_PAD, null, RIGHT_NOTE_X, wallTop[2]);
        rows[30] = twoColLine(BIO_PAD, bioComps[0], RIGHT_NOTE_X, wallBot[2]);
        rows[31] = withWallMiniAvatar(twoColLine(BIO_PAD, bioComps[1], RIGHT_NOTE_X, null), wallAvatars[3]);
        rows[32] = twoColLine(BIO_PAD, bioComps[2], RIGHT_NOTE_X, wallTop[3]);
        rows[33] = twoColLine(BIO_PAD, bioComps[3], RIGHT_NOTE_X, wallBot[3]);
        rows[34] = twoColLine(BIO_PAD, bioComps[4], RIGHT_NOTE_X, null);
        rows[35] = blankGridLine();

        MutableComponent unified = Component.empty();
        for (int i = 0; i < rows.length; i++) {
            if (i > 0) unified.append(Component.literal("\n"));
            unified.append(rows[i]);
        }
        List<DialogBody> body = List.of(new PlainMessage(unified, UNIFIED_WIDGET_WIDTH));

        // Bottom Action Buttons (189 + 2 + 189 = 380px exact width! Owner: 8 btns = 4 exact rows of 2, always inside 512px window!)
        int bCol = theme.btnTextPrimary();
        List<ActionButton> actions = new ArrayList<>();
        actions.add(styledBtn189(theme, ICON_STATS, "Статистика", bCol, "stats", targetTag(data.uuid)));
        actions.add(styledBtn189(theme, ICON_RPBIO, "Біографія", bCol, "rp_bio", targetTag(data.uuid)));

        if (isOwner) {
            int mutualCnt = ProfileStorage.countMutualFriends(data);
            int unreadDms = ProfileStorage.getTotalUnreadDms(viewer.getUUID());
            int incomingReqs = ProfileStorage.countIncomingFriendRequests(data);
            String friendsLbl;
            int friendsCol = bCol;
            if (unreadDms > 0) {
                friendsLbl = "Друзі (" + mutualCnt + ") • Пошта: " + unreadDms;
                friendsCol = theme.onlineColor();
            } else if (incomingReqs > 0) {
                friendsLbl = "Друзі (" + mutualCnt + ") • Запити: +" + incomingReqs;
                friendsCol = headerAccentOf(data, theme);
            } else {
                friendsLbl = "Друзі (" + mutualCnt + ")";
            }
            actions.add(styledBtn189(theme, unreadDms > 0 ? ICON_DM : ICON_FRIENDS, friendsLbl, friendsCol, "friends", targetTag(data.uuid)));
            actions.add(styledBtn189(theme, ICON_TROPHY, "Вітрини (" + (filledAdvs + filledBadges) + "/10)", bCol, "showcases", targetTag(data.uuid)));
            actions.add(styledBtn189(theme, ICON_WALL, "Стіна (" + data.wall.size() + ")", bCol, "wall", targetTag(data.uuid)));
            actions.add(styledBtn189(theme, ICON_PEN, "Написати на стіні", bCol, "wall_write", targetTag(data.uuid)));
            actions.add(styledBtn189(theme, ICON_GEAR, "Редагувати профіль", bCol, "edit", targetTag(data.uuid)));
        } else {
            actions.add(styledBtn189(theme, ICON_WALL, "Стіна (" + data.wall.size() + ")", bCol, "wall", targetTag(data.uuid)));
            actions.add(styledBtn189(theme, ICON_PEN, "Написати на стіні", bCol, "wall_write", targetTag(data.uuid)));

            ProfileStorage.ProfileData viewerData = ProfileStorage.getOrCreate(viewer.getUUID(), viewer.getName().getString());
            boolean iAdded = ProfileStorage.hasFriend(viewerData, data.uuid);
            boolean theyAdded = ProfileStorage.hasFriend(data, viewerData.uuid);
            CompoundTag fTag = targetTag(data.uuid);
            fTag.putString("friend", data.uuid);
            fTag.putString("from", "profile");

            if (iAdded && theyAdded) {
                UUID dataUuid = parseUuidOrNull(data.uuid);
                int unreadFrom = dataUuid != null ? ProfileStorage.getUnreadDmCountFrom(viewer.getUUID(), dataUuid) : 0;
                CompoundTag dmTag = targetTag(data.uuid);
                dmTag.putString("partner", data.uuid);
                String dmLbl = unreadFrom > 0 ? ("Написати в ПП (" + unreadFrom + ")") : "Написати в ПП";
                actions.add(styledBtn189(theme, ICON_DM, dmLbl, theme.onlineColor(), "dm_chat", dmTag));
                int delCol = theme.lightBg() ? 0xB91C1C : 0xFF6B6B;
                actions.add(styledBtn189(theme, ICON_TRASH, "Прибрати з друзів", delCol, "friend_remove", fTag));
            } else if (theyAdded) {
                actions.add(styledBtn189(theme, ICON_ADD_FRIEND, "Прийняти в друзі", theme.onlineColor(), "friend_add", fTag));
            } else if (iAdded) {
                actions.add(styledBtn189(theme, ICON_TRASH, "Скасувати запит у друзі", theme.secondaryText(), "friend_remove", fTag));
            } else {
                actions.add(styledBtn189(theme, ICON_ADD_FRIEND, "Додати в друзі", bCol, "friend_add", fTag));
            }

            if (isStaff) {
                actions.add(styledBtn189(theme, ICON_TRASH, "Очистити біо", 0xFF5555, "mod_clearbio", targetTag(data.uuid)));
            }
        }

        String safeTitleName = trimToTitlePixels(data.name, 190, theme);
        MutableComponent cleanTitle = titleText("Профіль • " + safeTitleName, theme, accSpec);
        showDialog(viewer, withOuterWindow(cleanTitle, theme, WindowKind.MAIN), body, List.of(), actions, 2, styledCloseBtn189(theme));
    }

    // ==================== TYPOGRAPHY, 2-COLUMN LAYOUT & COMPONENT HELPERS ====================

    private static MutableComponent titleText(String text, ThemeSpec theme, String accentSpec) {
        return styledFontText(text, theme, accentSpec, theme.titleFont());
    }

    private static MutableComponent headerText(String text, ThemeSpec theme, String accentSpec) {
        return styledFontText(text, theme, accentSpec, theme.headerFont());
    }

    private static MutableComponent wallHeaderText(String text, ThemeSpec theme, String accentSpec) {
        return styledFontText(text, theme, accentSpec, theme.wallHeaderFont());
    }

    private static MutableComponent bubbleHeaderText(int slotIdx, String text, ThemeSpec theme, String accentSpec) {
        return slotIdx < 3 ? wallHeaderText(text, theme, accentSpec) : headerText(text, theme, accentSpec);
    }

    private static MutableComponent styledFontText(String text, ThemeSpec theme, String accentSpec, FontDescription font) {
        boolean regular = Boolean.TRUE.equals(USE_REGULAR_FONT.get());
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
                Style st = Style.EMPTY.withColor((r << 16) | (g << 8) | b);
                if (!regular) st = st.withFont(font);
                if (theme.lightBg()) st = st.withoutShadow();
                out.append(Component.literal(String.valueOf(text.charAt(i))).setStyle(st));
            }
            return out;
        }
        Style st = Style.EMPTY.withColor(adjustForThemeBg(primaryAccentRgb(accentSpec), theme));
        if (!regular) st = st.withFont(font);
        if (theme.lightBg()) st = st.withoutShadow();
        return Component.literal(text).setStyle(st);
    }

    private static MutableComponent headerText(String text, ThemeSpec theme, int color) {
        Style st = Style.EMPTY.withColor(color);
        if (!Boolean.TRUE.equals(USE_REGULAR_FONT.get())) {
            st = st.withFont(theme.headerFont());
        }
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

    private static MutableComponent wallText(String text, ThemeSpec theme, int color, boolean bold, boolean italic) {
        Style st = Style.EMPTY.withColor(color).withBold(bold).withItalic(italic).withFont(FONT_WALL_TEXT);
        if (theme.lightBg()) {
            st = st.withoutShadow();
        }
        return Component.literal(text).setStyle(st);
    }

    private static MutableComponent bubbleText(int slotIdx, String text, ThemeSpec theme, int color, boolean bold, boolean italic) {
        return slotIdx < 3 ? wallText(text, theme, color, bold, italic) : styledText(text, theme, color, bold, italic);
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

    // ==================== 2-COLUMN LINE BUILDERS (PAD = 12px PROTRUSION MARGIN, ZERO HACK PIXELS!) ====================

    private static MutableComponent buildTopAnchorLine(ThemeSpec theme, List<Component> avatarLayers) {
        MutableComponent line = Component.empty();
        // 1) Left Info Card (draw at X=-12, real advance = infoW + 1, rewind -(infoW + 1 - 12) to X=0!)
        int leftAdv = theme.infoW() + 1;
        line.append(Component.literal(pxShift(-CARD_PAD) + theme.cardInfo() + pxShift(-(leftAdv - CARD_PAD)))
                .setStyle(Style.EMPTY.withColor(0xFFFFFF).withoutShadow()));
        // 2) Right Showcase Card (draw at X=162-12=150, real advance = rightW + 1, rewind -(150 + rightAdv) to X=0!)
        int rightDrawX = RIGHT_COL_X - CARD_PAD; // 150
        int rightAdv = theme.rightW() + 1;
        line.append(Component.literal(pxShift(rightDrawX) + theme.cardShEmpty() + pxShift(-(rightDrawX + rightAdv)))
                .setStyle(Style.EMPTY.withColor(0xFFFFFF).withoutShadow()));
        // 3) Move to X=22 (avatar origin) and emit all cached 256x256 2x2-subpixel layers (each net width = 0px!)
        line.append(noShadowShift(AVATAR_LEFT_X));
        for (Component layer : avatarLayers) {
            line.append(layer);
        }
        // 4) Pad from X=22 to exact GRID_WIDTH (380px)
        line.append(noShadowShift(GRID_WIDTH - AVATAR_LEFT_X));
        return line;
    }

    private static MutableComponent rightCardAnchorLine(ThemeSpec theme, char rightCard) {
        int rightDrawX = RIGHT_COL_X - CARD_PAD; // 150
        int rightAdv = theme.rightW() + 1;
        return Component.empty()
                .append(Component.literal(pxShift(rightDrawX) + rightCard + pxShift(-(rightDrawX + rightAdv)))
                        .setStyle(Style.EMPTY.withColor(0xFFFFFF).withoutShadow()))
                .append(noShadowShift(GRID_WIDTH));
    }

    private static MutableComponent rightCardOverlayWithLeft(ThemeSpec theme, char rightCard, int leftX, MutableComponent leftContent) {
        int rightDrawX = RIGHT_COL_X - CARD_PAD; // 150
        int rightAdv = theme.rightW() + 1;
        MutableComponent line = Component.empty();
        line.append(Component.literal(pxShift(rightDrawX) + rightCard + pxShift(-(rightDrawX + rightAdv)))
                .setStyle(Style.EMPTY.withColor(0xFFFFFF).withoutShadow()));
        line.append(twoColLine(leftX, leftContent, RIGHT_HDR_X, null));
        return line;
    }

    private static MutableComponent leftCardOverlayWithRight(ThemeSpec theme, int rightX, MutableComponent rightContent) {
        int leftAdv = theme.bioW() + 1;
        MutableComponent line = Component.empty();
        line.append(Component.literal(pxShift(-CARD_PAD) + theme.cardBio() + pxShift(-(leftAdv - CARD_PAD)))
                .setStyle(Style.EMPTY.withColor(0xFFFFFF).withoutShadow()));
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

    private static MutableComponent buildPositionalAdvIcons(AdvancementHolder[] slots) {
        MutableComponent row = Component.empty();
        for (int i = 0; i < MAX_SHOWCASE; i++) {
            if (i > 0) {
                row.append(noShadowShift(7)); // 5 * 33 + 4 * 7 = 193px exact!
            }
            AdvancementHolder holder = (slots != null && i < slots.length) ? slots[i] : null;
            if (holder == null || holder.value().display().isEmpty()) {
                row.append(noShadowShift(33)); // Leaves empty slot frame on card_*_sh_empty.png completely visible!
                continue;
            }
            row.append(buildSingleAdvIcon(holder));
        }
        return row;
    }

    private static MutableComponent buildSingleAdvIcon(AdvancementHolder holder) {
        DisplayInfo disp = holder.value().display().get();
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
        return Component.literal(slotSeq.toString()).setStyle(slotStyle);
    }

    private static MutableComponent buildPositionalBadgeIcons(ProfileStorage.BadgeDef[] slots) {
        MutableComponent row = Component.empty();
        for (int i = 0; i < MAX_SHOWCASE; i++) {
            if (i > 0) {
                row.append(noShadowShift(7)); // 5 * 33 + 4 * 7 = 193px exact!
            }
            ProfileStorage.BadgeDef b = (slots != null && i < slots.length) ? slots[i] : null;
            if (b == null) {
                row.append(noShadowShift(33)); // Leaves empty slot frame on card_*_sh_empty.png completely visible!
                continue;
            }
            row.append(buildSingleBadgeIcon(b));
        }
        return row;
    }

    private static MutableComponent buildSingleBadgeIcon(ProfileStorage.BadgeDef b) {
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
        return Component.literal(slotSeq.toString()).setStyle(slotStyle);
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
        int halfW = theme.outerHalfW();
        int dx = (titleW + 30) / 2 - halfW;
        int pairAdv = halfW * 2 + 1;
        StringBuilder win = new StringBuilder();
        win.append(pxShift(dx));
        win.append(theme.winMainTl()).append('\uE130').append(theme.winMainTr()).append(pxShift(-pairAdv));
        win.append(theme.winMainBl()).append('\uE130').append(theme.winMainBr()).append(pxShift(-(dx + pairAdv)));
        return Component.literal(win.toString()).setStyle(Style.EMPTY.withColor(0xFFFFFF).withoutShadow())
                .append(cleanTitle);
    }

    /**
     * Emits a full-width 380px sub-page card with 12px protrusion padding (left half 202px -> adv 203,
     * right half real width rightHalfW -> adv rightHalfW + 1), joined with \uE130 (-1px) at X=190!
     */
    private static MutableComponent fullWidthCardAnchorLine(char leftHalf, char rightHalf, int rightHalfW) {
        int leftAdv = (GRID_WIDTH / 2) + CARD_PAD + 1; // 203
        int endX = -CARD_PAD + leftAdv - 1 + (rightHalfW + 1); // 190 + rightHalfW + 1
        return Component.empty()
                .append(Component.literal(pxShift(-CARD_PAD) + leftHalf + '\uE130' + rightHalf + pxShift(-endX))
                        .setStyle(Style.EMPTY.withColor(0xFFFFFF).withoutShadow()))
                .append(noShadowShift(GRID_WIDTH));
    }

    /**
     * Wraps a standalone header or {@link TextInput} label inside the themed 380px plaque bar
     * ({@code atlas_hdr_bar.png}, 2x190px halves), explicitly binding {@link #FONT_PROFILE_UI} so PUA glyphs
     * resolve inside Vanilla input labels and align flush on the exact same 380px vertical line as cards & buttons.
     */
    private static MutableComponent headerPlaque(Component labelContent, ThemeSpec theme) {
        int padX = "grimoire".equals(theme.id()) ? 16 : 12;
        String barSeq = "" + theme.hdrBarL() + '\uE130' + theme.hdrBarR() + pxShift(-381) + pxShift(padX);
        MutableComponent bg = Component.literal(barSeq)
                .setStyle(Style.EMPTY.withFont(FONT_PROFILE_UI).withColor(0xFFFFFF).withoutShadow());
        return bg.append(withProfileBaseFont(labelContent));
    }

    /**
     * Emits a 1-line standalone themed 380px header plaque flush with the 380px dialog grid.
     */
    private static PlainMessage headerPlaqueBody(ThemeSpec theme, MutableComponent content) {
        int padX = "grimoire".equals(theme.id()) ? 16 : 12;
        String barSeq = "" + theme.hdrBarL() + '\uE130' + theme.hdrBarR() + pxShift(-381) + pxShift(padX);
        MutableComponent row = Component.empty()
                .append(Component.literal(barSeq)
                        .setStyle(Style.EMPTY.withFont(FONT_PROFILE_UI).withColor(0xFFFFFF).withoutShadow()))
                .append(content);
        int rem = GRID_WIDTH - padX - exactPixelWidth(content);
        if (rem != 0) row.append(noShadowShift(rem));
        return new PlainMessage(row, UNIFIED_WIDGET_WIDTH);
    }

    /**
     * Wraps a multi-line guide/info text block inside the themed 380x74 compact guide card
     * ({@code atlas_card_guide.png}, padded to 7 content lines so text sits cleanly inside the frame).
     */
    private static PlainMessage guideCardBody(ThemeSpec theme, List<MutableComponent> contentLines) {
        List<MutableComponent> lines = new ArrayList<>();
        lines.add(fullWidthCardAnchorLine(theme.cardGuideL(), theme.cardGuideR(), 190));
        if (!contentLines.isEmpty()) {
            lines.add(contentLines.get(0));
            lines.add(blankGridLine());
            for (int i = 1; i < contentLines.size(); i++) {
                lines.add(contentLines.get(i));
            }
        }
        while (lines.size() < 8) {
            lines.add(blankGridLine());
        }
        MutableComponent combined = Component.empty();
        for (int i = 0; i < lines.size(); i++) {
            if (i > 0) combined.append(Component.literal("\n"));
            combined.append(lines.get(i));
        }
        return new PlainMessage(combined, UNIFIED_WIDGET_WIDTH);
    }

    private static int plaqueTextColor(ThemeSpec theme, int accentRgb) {
        return "book".equals(theme.id()) ? 0xFFF4DC : accentRgb;
    }

    private static MutableComponent plaqueHeaderText(String text, ThemeSpec theme, String accSpec, int fallbackRgb) {
        if ("book".equals(theme.id())) {
            Style st = Style.EMPTY.withColor(0xFFF4DC);
            if (!USE_REGULAR_FONT.get()) st = st.withFont(theme.headerFont());
            return Component.literal(text).setStyle(st);
        }
        return accSpec != null ? headerText(text, theme, accSpec) : headerText(text, theme, fallbackRgb);
    }

    // ==================== THEMED ACTION BUTTONS (EXACT EVEN 188px & 150px, ZERO JITTER!) ====================

    private static int liftLeatherBtnColor(ThemeSpec theme, int rgb) {
        if (!"book".equals(theme.id())) return rgb;
        return liftLeatherRgb(rgb);
    }

    private static int liftLeatherRgb(int rgb) {
        int r = (rgb >> 16) & 0xFF, g = (rgb >> 8) & 0xFF, b = rgb & 0xFF;
        double lum = (0.299 * r + 0.587 * g + 0.114 * b) / 255.0;
        if (lum >= 0.65) return rgb;
        r = (int) (r + (255 - r) * 0.60);
        g = (int) (g + (255 - g) * 0.60);
        b = (int) (b + (255 - b) * 0.60);
        return ((r & 0xFF) << 16) | ((g & 0xFF) << 8) | (b & 0xFF);
    }

    private static ActionButton styledBtn189(ThemeSpec theme, String iconGlyph, String text, int color, String actionPath, CompoundTag payload) {
        return styledBtn(188, 188, theme.btn189(), iconGlyph, text, liftLeatherBtnColor(theme, color), actionPath, payload, Optional.empty());
    }

    private static ActionButton styledBtn150(ThemeSpec theme, String iconGlyph, String text, int color, String actionPath, CompoundTag payload) {
        return styledBtn(150, 150, theme.btn150(), iconGlyph, text, liftLeatherBtnColor(theme, color), actionPath, payload, Optional.empty());
    }

    private static ActionButton styledBtn(int width, String skinGlyph, String iconGlyph, String text, int color,
                                          String actionPath, CompoundTag payload, Optional<Component> tooltip) {
        int evenW = (width >= 180) ? 188 : 150;
        int finalColor = (THEME_BOOK.btn189().equals(skinGlyph) || THEME_BOOK.btn150().equals(skinGlyph))
                ? liftLeatherRgb(color)
                : color;
        return styledBtn(evenW, evenW, skinGlyph, iconGlyph, text, finalColor, actionPath, payload, tooltip);
    }

    private static ActionButton styledBtn(int width, int skinPxW, String skinGlyph, String iconGlyph, String text, int color,
                                          String actionPath, CompoundTag payload, Optional<Component> tooltip) {
        MutableComponent content = Component.empty();
        if (iconGlyph != null && !iconGlyph.isEmpty()) {
            content.append(iconPrefix(iconGlyph)).append(Component.literal(" "));
        }
        content.append(Component.literal(text).withColor(color));

        int contentW = exactPixelWidth(content);
        if ((contentW & 1) != 0) {
            content.append(noShadowShift(1));
            contentW += 1;
        }
        int dx = -(skinPxW - contentW) / 2;
        int skinAdv = skinPxW + 1;
        MutableComponent skinned = Component.literal(pxShift(dx) + skinGlyph + pxShift(-(dx + skinAdv)))
                .setStyle(Style.EMPTY.withColor(0xFFFFFF).withoutShadow())
                .append(content);

        return new ActionButton(
                new CommonButtonData(skinned, tooltip, width),
                Optional.of(new CustomAll(Identifier.fromNamespaceAndPath(NS, actionPath), Optional.of(payload)))
        );
    }

    private static ActionButton styledUrlBtn189(ThemeSpec theme, String iconGlyph, String text, int color, String url, String hoverTip) {
        MutableComponent content = Component.empty();
        if (iconGlyph != null && !iconGlyph.isEmpty()) {
            content.append(iconPrefix(iconGlyph)).append(Component.literal(" "));
        }
        content.append(Component.literal(text).withColor(liftLeatherBtnColor(theme, color)));
        int contentW = exactPixelWidth(content);
        if ((contentW & 1) != 0) {
            content.append(noShadowShift(1));
            contentW += 1;
        }
        int skinPxW = 188;
        int dx = -(skinPxW - contentW) / 2;
        int skinAdv = skinPxW + 1;
        MutableComponent skinned = Component.literal(pxShift(dx) + theme.btn189() + pxShift(-(dx + skinAdv)))
                .setStyle(Style.EMPTY.withColor(0xFFFFFF).withoutShadow())
                .append(content);
        return new ActionButton(
                new CommonButtonData(skinned, Optional.of(Component.literal(hoverTip)), 188),
                Optional.of(new StaticAction(new ClickEvent.OpenUrl(URI.create(url))))
        );
    }

    private static ActionButton styledCloseBtn(ThemeSpec theme) {
        return styledCloseBtnWidth(150, 150, theme.btn150(), theme);
    }

    private static ActionButton styledCloseBtn189(ThemeSpec theme) {
        return styledCloseBtnWidth(188, 188, theme.btn189(), theme);
    }

    private static ActionButton styledCloseBtnWidth(int width, int skinPxW, String skinGlyph, ThemeSpec theme) {
        int closeCol = liftLeatherBtnColor(theme, theme.lightBg() ? 0xB91C1C : 0xFF6B6B);
        MutableComponent content = iconPrefix(ICON_CLOSE).append(Component.literal(" Закрити").withColor(closeCol));
        int contentW = exactPixelWidth(content);
        if ((contentW & 1) != 0) {
            content.append(noShadowShift(1));
            contentW += 1;
        }
        int dx = -(skinPxW - contentW) / 2;
        MutableComponent skinned = Component.literal(pxShift(dx) + skinGlyph + pxShift(-(dx + skinPxW + 1)))
                .setStyle(Style.EMPTY.withColor(0xFFFFFF).withoutShadow())
                .append(content);
        return new ActionButton(new CommonButtonData(skinned, width), Optional.empty());
    }

    // ==================== THEMED SUB-MENUS ====================

    private static void openRpBioDialog(ServerPlayer viewer, ProfileStorage.ProfileData data, int page) {
        ThemeSpec theme = themeOf(data);
        String accSpec = data.accentColor != null ? data.accentColor : "#EF7FAA";
        boolean isOwner = viewer.getUUID().toString().equals(data.uuid);
        boolean usingDefault = (data.rpBio == null || data.rpBio.isBlank());
        String text = usingDefault ? DEFAULT_RP_BIO : data.rpBio;

        // Full-page 380x234 Bio Card with pagination (21 lines per page -> fills the card cleanly with zero clipped lines!)
        final int linesPerPage = 21;
        List<String> wrapped = wrapByPixels(text, 344, 1500);
        int totalPages = Math.max(1, (wrapped.size() + linesPerPage - 1) / linesPerPage);
        int safePage = Math.min(Math.max(0, page), totalPages - 1);
        int startLine = safePage * linesPerPage;
        int endLine = Math.min(wrapped.size(), startLine + linesPerPage);

        MutableComponent[] rows = new MutableComponent[28];
        rows[0] = fullWidthCardAnchorLine(theme.cardRpBioL(), theme.cardRpBioR(), theme.rpbioRW());
        MutableComponent hdrComp = iconPrefix(ICON_HDR_RPBIO).append(headerText(" Історія мандрівника", theme, accSpec));
        if (totalPages > 1) {
            hdrComp.append(styledText("  (" + (safePage + 1) + "/" + totalPages + ")", theme, theme.secondaryText(), false, false));
        }
        rows[1] = subCardLine(10, hdrComp);
        rows[2] = blankGridLine();

        int lineIdx = 3;
        for (int i = startLine; i < endLine && lineIdx < 24; i++) {
            rows[lineIdx++] = subCardLine(14, styledText(wrapped.get(i), theme, theme.primaryText(), false, usingDefault));
        }
        if (usingDefault && safePage == totalPages - 1 && lineIdx < 24) {
            rows[lineIdx++] = blankGridLine();
            String hint = isOwner
                    ? "Це стандартна історія — ти можеш змінити її кнопкою внизу."
                    : "Гравець ще не розкрив власні спогади.";
            if (lineIdx < 25) {
                rows[lineIdx++] = subCardLine(14, styledText(hint, theme, theme.mutedText(), false, true));
            }
        }
        while (lineIdx < rows.length) {
            rows[lineIdx++] = blankGridLine();
        }

        MutableComponent unified = Component.empty();
        for (int i = 0; i < rows.length; i++) {
            if (i > 0) unified.append(Component.literal("\n"));
            unified.append(rows[i]);
        }

        List<ActionButton> actions = new ArrayList<>();
        if (safePage > 0) {
            CompoundTag prevTag = targetTag(data.uuid);
            prevTag.putInt("page", safePage - 1);
            actions.add(styledBtn189(theme, ICON_PREV, "Попередня (" + safePage + "/" + totalPages + ")", theme.btnTextPrimary(), "rp_bio", prevTag));
        }
        if (safePage < totalPages - 1) {
            CompoundTag nextTag = targetTag(data.uuid);
            nextTag.putInt("page", safePage + 1);
            actions.add(styledBtn189(theme, ICON_NEXT, "Наступна (" + (safePage + 2) + "/" + totalPages + ")", theme.btnTextPrimary(), "rp_bio", nextTag));
        }
        if (isOwner) {
            actions.add(styledBtn189(theme, ICON_PEN, "Редагувати біографію", theme.btnTextPrimary(), "rp_bio_edit", targetTag(data.uuid)));
        }

        ActionButton backFooter = styledBtn189(theme, ICON_BACK, "Назад до профілю", theme.btnTextPrimary(), "open", targetTag(data.uuid));
        MutableComponent title = iconPrefix(ICON_HDR_RPBIO).append(headerText(" Біографія • " + trimToTitlePixels(data.name, 160, theme), theme, accSpec));
        showDialogWithFooter(viewer, withOuterWindow(title, theme, WindowKind.MAIN), List.of(new PlainMessage(unified, UNIFIED_WIDGET_WIDTH)), List.of(), actions, 2, backFooter);
    }

    private static void openEditRpBioDialog(ServerPlayer viewer, ProfileStorage.ProfileData data) {
        ThemeSpec theme = themeOf(data);
        int hdrAccent = headerAccentOf(data, theme);
        String current = (data.rpBio != null && !data.rpBio.isBlank()) ? data.rpBio : DEFAULT_RP_BIO;
        if (current.length() > 3000) current = current.substring(0, 3000);

        List<MutableComponent> guide = new ArrayList<>();
        guide.add(subLeftLine(iconPrefix(ICON_RPBIO).append(plaqueHeaderText(" Редагування передісторії:", theme, data.accentColor, hdrAccent))));
        for (String ln : wrapByPixels("Напиши передісторію свого персонажа на Маяку (до 3000 символів). Якщо стерти текст — повернеться стандартна історія.", 344, 4)) {
            guide.add(subLeftLine(styledText(ln, theme, theme.secondaryText(), false, false)));
        }
        List<DialogBody> body = List.of(guideCardBody(theme, guide));
        List<Input> inputs = List.of(
                new Input("rp_bio", new TextInput(
                        380,
                        headerPlaque(plaqueHeaderText("Біографія", theme, null, hdrAccent), theme),
                        true,
                        current,
                        3000,
                        Optional.of(new TextInput.MultilineOptions(Optional.empty(), Optional.of(114)))
                ))
        );
        List<ActionButton> actions = List.of(
                styledBtn189(theme, ICON_SAVE, "Зберегти біографію", theme.onlineColor(), "rp_bio_save", targetTag(data.uuid)),
                styledBtn189(theme, ICON_TRASH, "Скинути до стандартної", theme.lightBg() ? 0xB91C1C : 0xFF6B6B, "rp_bio_reset", targetTag(data.uuid))
        );
        ActionButton backFooter = styledBtn189(theme, ICON_BACK, "Назад до біографії", theme.btnTextPrimary(), "rp_bio", targetTag(data.uuid));
        MutableComponent title = iconPrefix(ICON_HDR_RPBIO).append(headerText(" Редагування біографії", theme, data.accentColor));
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
        // Top Card: Закріплена статистика (380x74 guide card)
        lines.add(fullWidthCardAnchorLine(theme.cardGuideL(), theme.cardGuideR(), 190));
        lines.add(subLeftLine(iconPrefix(ICON_STAR).append(plaqueHeaderText(" Закріплена статистика", theme, accSpec, headerAccentOf(data, theme)))));
        lines.add(blankGridLine());
        for (String key : pinned) {
            lines.add(subLeftLine(
                    styledText("  ★ ", theme, headerAccentOf(data, theme), false, false)
                            .append(styledText(statLabel(key) + ": ", theme, theme.secondaryText(), false, false))
                            .append(styledText(statValue(data.stats, key), theme, theme.primaryText(), true, false))
            ));
        }
        while (lines.size() < 8) {
            lines.add(blankGridLine());
        }
        lines.add(blankGridLine());

        // Bottom Card: Уся інша статистика (380x146 2-column stats sheet card)
        lines.add(fullWidthCardAnchorLine(theme.cardStatsL(), theme.cardStatsR(), 190));
        lines.add(subLeftLine(iconPrefix(ICON_STATS).append(plaqueHeaderText(" Уся інша статистика", theme, accSpec, headerAccentOf(data, theme)))));
        lines.add(blankGridLine());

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
                int pad = Math.max(8, 182 - curW);
                row.append(noShadowShift(pad))
                        .append(styledText(statLabel(k2) + ": ", theme, theme.mutedText(), false, false))
                        .append(styledText(statValue(data.stats, k2), theme, theme.primaryText(), false, false));
            }
            lines.add(subLeftLine(row));
        }
        lines.add(blankGridLine());
        lines.add(blankGridLine());

        MutableComponent unified = Component.empty();
        for (int i = 0; i < lines.size(); i++) {
            if (i > 0) unified.append(Component.literal("\n"));
            unified.append(lines.get(i));
        }

        List<ActionButton> actions = new ArrayList<>();
        if (isOwner) {
            actions.add(styledBtn189(theme, ICON_PIN, "Закріпити (" + data.pinnedStats.size() + "/" + MAX_PINNED_STATS + ")", theme.btnTextPrimary(), "stats_pin", targetTag(data.uuid)));
        }

        ActionButton backFooter = styledBtn189(theme, ICON_BACK, "Назад до профілю", theme.btnTextPrimary(), "open", targetTag(data.uuid));
        MutableComponent title = iconPrefix(ICON_HDR_STATS).append(headerText(" Статистика • " + trimToTitlePixels(data.name, 150, theme), theme, accSpec));
        showDialogWithFooter(viewer, withOuterWindow(title, theme, WindowKind.MAIN), List.of(new PlainMessage(unified, UNIFIED_WIDGET_WIDTH)), List.of(), actions, 2, backFooter);
    }

    private static void openPinStatsDialog(ServerPlayer viewer, ProfileStorage.ProfileData data, int page) {
        ThemeSpec theme = themeOf(data);
        String accSpec = data.accentColor != null ? data.accentColor : "#EF7FAA";
        int perPage = 12;
        int totalPages = (ALL_STAT_DEFS.length + perPage - 1) / perPage;
        int safePage = Math.min(Math.max(0, page), totalPages - 1);

        List<DialogBody> body = List.of(
                headerPlaqueBody(theme, styledText("Обери до " + MAX_PINNED_STATS + " пунктів для закріплення зверху (" + data.pinnedStats.size() + "/" + MAX_PINNED_STATS + "):", theme, plaqueTextColor(theme, theme.primaryText()), false, false))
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
            actions.add(styledBtn189(theme, sel ? ICON_PIN : ICON_STATS, (sel ? "✔ " : "") + lbl, sel ? theme.onlineColor() : theme.btnTextPrimary(), "stats_pin_toggle", t));
        }
        int navCol = theme.secondaryText();
        if (safePage > 0) {
            CompoundTag prev = targetTag(data.uuid);
            prev.putInt("page", safePage - 1);
            actions.add(styledBtn189(theme, ICON_PREV, "Попередня (" + safePage + "/" + totalPages + ")", navCol, "stats_pin", prev));
        }
        if (safePage + 1 < totalPages) {
            CompoundTag next = targetTag(data.uuid);
            next.putInt("page", safePage + 1);
            actions.add(styledBtn189(theme, ICON_NEXT, "Наступна (" + (safePage + 2) + "/" + totalPages + ")", navCol, "stats_pin", next));
        }
        if (!data.pinnedStats.isEmpty()) {
            int delCol = theme.lightBg() ? 0xB91C1C : 0xFF6B6B;
            actions.add(styledBtn189(theme, ICON_TRASH, "Скинути закріплення", delCol, "stats_pin_reset", targetTag(data.uuid)));
        }

        ActionButton backFooter = styledBtn189(theme, ICON_BACK, "Назад до статистики", theme.btnTextPrimary(), "stats", targetTag(data.uuid));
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
            case "playtime" -> formatMinutes(s.playTimeMinutes + s.creativePlayTimeMinutes);
            case "playtime_survival" -> formatMinutes(s.playTimeMinutes);
            case "playtime_creative" -> formatMinutes(s.creativePlayTimeMinutes);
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
        return subCardLine(16, content);
    }

    private static MutableComponent subCardLine(int padX, MutableComponent content) {
        MutableComponent row = Component.empty();
        row.append(noShadowShift(padX));
        row.append(content);
        int rem = GRID_WIDTH - padX - exactPixelWidth(content);
        if (rem != 0) row.append(noShadowShift(rem));
        return row;
    }

    // ==================== UNIFIED POSITIONAL SHOWCASES EDITOR (SLOTS 1..5) ====================

    /** Opens the 5-slot advancement &amp; custom badge showcase editor for the profile owner. */
    public static void openShowcasesEditor(ServerPlayer viewer, ProfileStorage.ProfileData data) {
        MinecraftServer server = viewer.level().getServer();
        ThemeSpec theme = themeOf(data);
        String accSpec = data.accentColor != null ? data.accentColor : "#EF7FAA";
        ProfileStorage.normalizeShowcaseSlots(data.showcaseAdvancements);
        ProfileStorage.normalizeShowcaseSlots(data.showcaseBadges);

        AdvancementHolder[] slotAdvs = new AdvancementHolder[MAX_SHOWCASE];
        int filledAdvs = 0;
        if (server != null) {
            for (int i = 0; i < MAX_SHOWCASE; i++) {
                String advId = data.showcaseAdvancements.get(i);
                if (advId != null && !advId.isBlank()) {
                    Identifier id = Identifier.tryParse(advId);
                    if (id != null) {
                        AdvancementHolder h = server.getAdvancements().get(id);
                        if (h != null && h.value().display().isPresent()) {
                            slotAdvs[i] = h;
                            filledAdvs++;
                        }
                    }
                }
            }
        }
        ProfileStorage.BadgeDef[] slotBadges = collectPositionalBadges(data);
        int filledBadges = 0;
        for (ProfileStorage.BadgeDef b : slotBadges) {
            if (b != null) filledBadges++;
        }

        List<MutableComponent> lines = new ArrayList<>();
        lines.add(subLeftLine(noShadowShift(10)
                .append(iconPrefix(ICON_TROPHY))
                .append(headerText(" Редактор вітрин (1–5)", theme, plaqueTextColor(theme, headerAccentOf(data, theme))))));
        for (String ln : wrapByPixels("Обери позицію від 1 до 5 для ачівки або бейджа (пусті місця зберігаються):", 344, 2)) {
            lines.add(subLeftLine(noShadowShift(10).append(styledText(ln, theme, theme.secondaryText(), false, false))));
        }
        lines.add(subLeftLine(
                noShadowShift(10)
                        .append(iconPrefix(ICON_TROPHY)).append(headerText(" Ачівки (" + filledAdvs + "/5)", theme, accSpec))
                        .append(noShadowShift(88))
                        .append(iconPrefix(ICON_MEDAL)).append(headerText(" Бейджі (" + filledBadges + "/5)", theme, accSpec))
        ));

        List<ActionButton> actions = new ArrayList<>();
        for (int slot = 0; slot < MAX_SHOWCASE; slot++) {
            // Left Column: Advancement Slot #(slot+1)
            CompoundTag advTag = targetTag(data.uuid);
            advTag.putInt("slot", slot);
            advTag.putInt("page", 0);
            String advLbl;
            int advCol;
            Optional<Component> advTip;
            if (slotAdvs[slot] != null) {
                DisplayInfo disp = slotAdvs[slot].value().display().get();
                String ukT = resolveUkrainian(disp.title());
                advLbl = "#" + (slot + 1) + ": " + trimToPixels(ukT, 128, false);
                advCol = theme.onlineColor();
                advTip = Optional.of(Component.literal("Слот ачівки #" + (slot + 1) + ": " + ukT + "\nНатисни, щоб змінити або звільнити місце"));
            } else {
                advLbl = "#" + (slot + 1) + ": [Порожньо]";
                advCol = theme.mutedText();
                advTip = Optional.of(Component.literal("Слот ачівки #" + (slot + 1) + " вільний.\nНатисни, щоб обрати ачівку на це місце"));
            }
            actions.add(styledBtn(188, theme.btn189(), ICON_TROPHY, advLbl, advCol, "adv_slot_pick", advTag, advTip));

            // Right Column: Badge Slot #(slot+1)
            CompoundTag bTag = targetTag(data.uuid);
            bTag.putInt("slot", slot);
            String bLbl;
            int bCol;
            Optional<Component> bTip;
            if (slotBadges[slot] != null) {
                String cleanB = stripUnsupportedEmoji(slotBadges[slot].name);
                bLbl = "#" + (slot + 1) + ": " + trimToPixels(cleanB, 128, false);
                bCol = theme.onlineColor();
                bTip = Optional.of(Component.literal("Слот бейджа #" + (slot + 1) + ": " + cleanB + "\n" + slotBadges[slot].description));
            } else {
                bLbl = "#" + (slot + 1) + ": [Порожньо]";
                bCol = theme.mutedText();
                bTip = Optional.of(Component.literal("Слот бейджа #" + (slot + 1) + " вільний.\nНатисни, щоб поставити бейдж на це місце"));
            }
            actions.add(styledBtn(188, theme.btn189(), ICON_MEDAL, bLbl, bCol, "badge_slot_pick", bTag, bTip));
        }

        if (filledAdvs > 0 || filledBadges > 0) {
            int delCol = theme.lightBg() ? 0xB91C1C : 0xFF6B6B;
            actions.add(styledBtn189(theme, ICON_TRASH, "Очистити всі вітрини", delCol, "showcases_clear_all", targetTag(data.uuid)));
        }

        ActionButton backFooter = styledBtn189(theme, ICON_BACK, "Назад до профілю", theme.btnTextPrimary(), "open", targetTag(data.uuid));
        MutableComponent title = iconPrefix(ICON_HDR_TROPHY).append(headerText(" Редактор вітрин (1–5)", theme, accSpec));
        showDialogWithFooter(viewer, withOuterWindow(title, theme, WindowKind.MAIN), List.of(guideCardBody(theme, lines)), List.of(), actions, 2, backFooter);
    }

    private static void openBadgeSlotPicker(ServerPlayer viewer, ProfileStorage.ProfileData data, int slot) {
        ThemeSpec theme = themeOf(data);
        List<ProfileStorage.BadgeDef> granted = collectGrantedCustomBadges(data);
        ProfileStorage.normalizeShowcaseSlots(data.showcaseBadges);
        String currentId = data.showcaseBadges.get(slot);

        String msg = granted.isEmpty()
                ? "У тебе поки немає виданих особливих бейджів. Бейджі видаються за івенти й активність на Маяку."
                : "Обери бейдж для позиції #" + (slot + 1) + " у вітрині:";
        List<DialogBody> body = List.of(
                headerPlaqueBody(theme, styledText(msg, theme, plaqueTextColor(theme, granted.isEmpty() ? theme.secondaryText() : theme.primaryText()), false, false))
        );

        List<ActionButton> actions = new ArrayList<>();
        if (currentId != null && !currentId.isBlank()) {
            CompoundTag clr = targetTag(data.uuid);
            clr.putInt("slot", slot);
            int delCol = theme.lightBg() ? 0xB91C1C : 0xFF6B6B;
            actions.add(styledBtn189(theme, ICON_TRASH, "Звільнити слот #" + (slot + 1), delCol, "badge_slot_clear", clr));
        }
        for (ProfileStorage.BadgeDef b : granted) {
            boolean here = b.id.equals(currentId);
            int otherSlot = data.showcaseBadges.indexOf(b.id);
            CompoundTag t = targetTag(data.uuid);
            t.putInt("slot", slot);
            t.putString("badge", b.id);
            String cleanName = stripUnsupportedEmoji(b.name);
            String prefix = here ? "✔ " : (otherSlot >= 0 ? ("#" + (otherSlot + 1) + " ") : "");
            actions.add(styledBtn(188, theme.btn189(), ICON_MEDAL, prefix + trimToPixels(cleanName, 134, false),
                    here ? theme.onlineColor() : theme.btnTextPrimary(), "badge_slot_set", t, Optional.of(Component.literal(b.description))));
        }

        ActionButton backFooter = styledBtn189(theme, ICON_BACK, "Назад до вітрин", theme.btnTextPrimary(), "showcases", targetTag(data.uuid));
        MutableComponent title = iconPrefix(ICON_HDR_MEDAL).append(headerText(" Бейдж • Позиція #" + (slot + 1), theme, data.accentColor));
        showDialogWithFooter(viewer, withOuterWindow(title, theme, WindowKind.MAIN), body, List.of(), actions, 2, backFooter);
    }

    /** Opens the paginated guestbook wall dialog ({@value #WALL_PER_PAGE} comments per page). */
    private static void openWallDialog(ServerPlayer viewer, ProfileStorage.ProfileData data, int page) {
        ThemeSpec theme = themeOf(data);
        String accSpec = data.accentColor != null ? data.accentColor : "#EF7FAA";
        int rawAccent = primaryAccentRgb(accSpec);
        boolean isOwner = viewer.getUUID().toString().equals(data.uuid);
        boolean isStaff = LhtrkAccessMod.hasStaffAccess(viewer.createCommandSourceStack());

        int total = data.wall.size();
        int totalPages = Math.max(1, (total + WALL_PER_PAGE - 1) / WALL_PER_PAGE);
        int safePage = Math.min(Math.max(0, page), totalPages - 1);
        int start = safePage * WALL_PER_PAGE;
        int end = Math.min(total, start + WALL_PER_PAGE);

        // Full 380x166 5-row Wall Card (19 lines -> 2-column 188px buttons cleanly aligned below!)
        MutableComponent[] rows = new MutableComponent[19];
        rows[0] = fullWidthCardAnchorLine(theme.cardListL(), theme.cardListR(), theme.listRW());
        rows[1] = subCardLine(10, iconPrefix(ICON_HDR_WALL)
                .append(headerText(" Стіна профілю ", theme, accSpec))
                .append(styledText("(" + total + " записів)", theme, theme.secondaryText(), false, false)));

        List<ActionButton> actions = new ArrayList<>();
        actions.add(styledBtn189(theme, ICON_PEN, "Написати запис", theme.onlineColor(), "wall_write", targetTag(data.uuid)));

        for (int k = 0; k < WALL_PER_PAGE; k++) {
            int rBase = 2 + k * 3;
            int idx = start + k;
            if (idx < end) {
                ProfileStorage.WallComment c = data.wall.get(idx);
                List<Component> av = AvatarManager.getOrBuildWallMiniAvatarLayers(c, rawAccent);
                rows[rBase] = withSubMiniAvatar(blankGridLine(), av);
                rows[rBase + 1] = subTextColLine(
                        bubbleText(k, "#" + (idx + 1) + " ", theme, theme.mutedText(), false, false)
                                .append(bubbleHeaderText(k, trimToPixels(c.authorName, 140, true), theme, accSpec))
                                .append(bubbleText(k, "  •  " + DATE_TIME.format(Instant.ofEpochMilli(c.timestampMs)), theme, theme.secondaryText(), false, false))
                );
                rows[rBase + 2] = subTextColLine(bubbleText(k, "«" + trimToPixels(c.text, 316, false) + "»", theme, theme.primaryText(), false, false));

                if (isOwner || isStaff || viewer.getUUID().toString().equals(c.authorUuid)) {
                    CompoundTag delTag = targetTag(data.uuid);
                    delTag.putLong("ts", c.timestampMs);
                    delTag.putString("author", c.authorUuid != null ? c.authorUuid : "");
                    delTag.putInt("page", safePage);
                    int delCol = theme.lightBg() ? 0xB91C1C : 0xFF6B6B;
                    actions.add(styledBtn189(theme, ICON_TRASH, "Видалити запис #" + (idx + 1), delCol, "wall_delete", delTag));
                }
            } else if (k == 0 && total == 0) {
                rows[rBase] = blankGridLine();
                rows[rBase + 1] = subTextColLine(bubbleText(k, "На стіні " + data.name + " ще немає записів —", theme, theme.mutedText(), false, true));
                rows[rBase + 2] = subTextColLine(bubbleText(k, "напиши першим кнопкою внизу!", theme, theme.mutedText(), false, true));
            } else {
                rows[rBase] = blankGridLine();
                rows[rBase + 1] = blankGridLine();
                rows[rBase + 2] = blankGridLine();
            }
        }
        rows[17] = blankGridLine();
        rows[18] = blankGridLine();

        MutableComponent wallUnified = Component.empty();
        for (int i = 0; i < rows.length; i++) {
            if (i > 0) wallUnified.append(Component.literal("\n"));
            wallUnified.append(rows[i]);
        }

        if (safePage > 0) {
            CompoundTag prev = targetTag(data.uuid);
            prev.putInt("page", safePage - 1);
            actions.add(styledBtn189(theme, ICON_PREV, "Попередня (" + safePage + "/" + totalPages + ")", theme.secondaryText(), "wall", prev));
        }
        if (safePage + 1 < totalPages) {
            CompoundTag next = targetTag(data.uuid);
            next.putInt("page", safePage + 1);
            actions.add(styledBtn189(theme, ICON_NEXT, "Наступна (" + (safePage + 2) + "/" + totalPages + ")", theme.secondaryText(), "wall", next));
        }

        ActionButton backFooter = styledBtn189(theme, ICON_BACK, "Назад до профілю", theme.btnTextPrimary(), "open", targetTag(data.uuid));
        MutableComponent title = iconPrefix(ICON_HDR_WALL).append(headerText(" Стіна • " + trimToTitlePixels(data.name, 144, theme) + " (" + (safePage + 1) + "/" + totalPages + ")", theme, accSpec));
        showDialogWithFooter(viewer, withOuterWindow(title, theme, WindowKind.MAIN), List.of(new PlainMessage(wallUnified, UNIFIED_WIDGET_WIDTH)), List.of(), actions, 2, backFooter);
    }

    private static void openWriteWallDialog(ServerPlayer viewer, ProfileStorage.ProfileData data) {
        ThemeSpec theme = themeOf(data);
        int hdrAccent = headerAccentOf(data, theme);
        List<DialogBody> body = List.of(
                headerPlaqueBody(theme, styledText("Напиши коментар на стіну гравця " + trimToPixels(data.name, 110, false) + " (до 160 символів):", theme, plaqueTextColor(theme, theme.primaryText()), false, false))
        );
        List<Input> inputs = List.of(
                new Input("comment", new TextInput(
                        380,
                        headerPlaque(plaqueHeaderText("Коментар", theme, null, hdrAccent), theme),
                        true,
                        "",
                        160,
                        Optional.of(new TextInput.MultilineOptions(Optional.empty(), Optional.of(60)))
                ))
        );
        List<ActionButton> actions = List.of(
                styledBtn189(theme, ICON_SEND, "Надіслати запис", theme.onlineColor(), "wall_submit", targetTag(data.uuid))
        );
        ActionButton backFooter = styledBtn189(theme, ICON_BACK, "Назад до стіни", theme.btnTextPrimary(), "wall", targetTag(data.uuid));
        MutableComponent title = iconPrefix(ICON_HDR_PEN).append(headerText(" Коментар для " + trimToTitlePixels(data.name, 144, theme), theme, data.accentColor));
        showDialogWithFooter(viewer, withOuterWindow(title, theme, WindowKind.MAIN), body, inputs, actions, 2, backFooter);
    }

    private static void openEditProfileDialog(ServerPlayer viewer, ProfileStorage.ProfileData data) {
        ThemeSpec theme = themeOf(data);
        String accSpec = data.accentColor != null ? data.accentColor : "#EF7FAA";

        String currentBio = data.bio != null ? data.bio : "";
        if (currentBio.length() > 300) currentBio = currentBio.substring(0, 300);
        String currentAvatarUrl = data.avatarUrl != null ? data.avatarUrl : "";
        if (currentAvatarUrl.length() > 256) currentAvatarUrl = currentAvatarUrl.substring(0, 256);

        // Strictly left-aligned & wrapped within inner 380px guide card!
        List<MutableComponent> guideLines = new ArrayList<>();
        guideLines.add(subLeftLine(iconPrefix(ICON_UPLOAD).append(plaqueHeaderText(" Як поставити власну аватарку:", theme, accSpec, headerAccentOf(data, theme)))));
        for (String ln : wrapByPixels("1. Натисни «Завантажити фото (catbox.moe)» внизу та обери .png або .jpg файл.", 346, 2)) {
            guideLines.add(subLeftLine(styledText(ln, theme, theme.primaryText(), false, false)));
        }
        for (String ln : wrapByPixels("2. Скопіюй прямий лінк (files.catbox.moe/xxx.jpg) і встав у поле URL нижче.", 346, 2)) {
            guideLines.add(subLeftLine(styledText(ln, theme, theme.secondaryText(), false, false)));
        }
        for (String ln : wrapByPixels("(Залиш поле URL порожнім, щоб повернути голову свого скіна).", 346, 2)) {
            guideLines.add(subLeftLine(styledText(ln, theme, theme.mutedText(), false, true)));
        }

        int hdrCol = plaqueTextColor(theme, headerAccentOf(data, theme));
        List<Input> inputs = List.of(
                new Input("bio", new TextInput(
                        380,
                        headerPlaque(plaqueHeaderText("Біо / Про себе (до 300 символів)", theme, accSpec, hdrCol), theme),
                        true,
                        currentBio,
                        300,
                        Optional.of(new TextInput.MultilineOptions(Optional.empty(), Optional.of(84)))
                )),
                new Input("avatar_url", new TextInput(
                        380,
                        headerPlaque(plaqueHeaderText("URL аватарки 256×256 з catbox.moe (пусто = скін)", theme, accSpec, hdrCol), theme),
                        true,
                        currentAvatarUrl,
                        256,
                        Optional.empty()
                ))
        );

        String themeTitle = themeDisplayName(data.theme);
        String accentTitle = accentDisplayName(data.accentColor);
        String fontLabel = data.boldHeaders ? "Шрифт: Жирний" : "Шрифт: Звичайний";
        String extCmdLabel = data.extendedCommands ? "Команди: Розширені" : "Команди: Стандартні";
        int extCmdCol = data.extendedCommands ? theme.onlineColor() : theme.secondaryText();
        List<ActionButton> actions = List.of(
                styledBtn189(theme, themeIconFor(data.theme), "Тема: " + trimToPixels(themeTitle, 118, false), theme.btnTextPrimary(), "theme_picker", targetTag(data.uuid)),
                styledBtn189(theme, ICON_PALETTE, "Колір: " + trimToPixels(accentTitle, 114, false), headerAccentOf(data, theme), "accent_picker", targetTag(data.uuid)),
                styledBtn189(theme, ICON_BIO, fontLabel, theme.btnTextPrimary(), "toggle_font_bold", targetTag(data.uuid)),
                styledBtn189(theme, ICON_GEAR, extCmdLabel, extCmdCol, "toggle_ext_cmds", targetTag(data.uuid)),
                styledUrlBtn189(theme, ICON_UPLOAD, "Завантажити фото (catbox.moe)", theme.lightBg() ? 0x0E7490 : 0x38BDF8,
                        "https://catbox.moe/", "Відкрити https://catbox.moe/ у браузері, щоб завантажити PNG/JPG картинку й отримати прямий лінк"),
                styledBtn189(theme, ICON_SAVE, "Зберегти біо й аватар", theme.onlineColor(), "edit_save", targetTag(data.uuid))
        );
        ActionButton backFooter = styledBtn189(theme, ICON_BACK, "Назад до профілю", theme.btnTextPrimary(), "open", targetTag(data.uuid));
        MutableComponent title = iconPrefix(ICON_HDR_GEAR).append(headerText(" Редагування профілю", theme, accSpec));
        showDialogWithFooter(viewer, withOuterWindow(title, theme, WindowKind.MAIN), List.of(guideCardBody(theme, guideLines)), inputs, actions, 2, backFooter);
    }

    private static void openThemePicker(ServerPlayer viewer, ProfileStorage.ProfileData data) {
        ThemeSpec theme = themeOf(data);
        String accSpec = data.accentColor != null ? data.accentColor : "#EF7FAA";

        List<DialogBody> body = List.of(
                headerPlaqueBody(theme, styledText("Обери стиль оформлення свого профілю (змінюється миттєво):", theme, plaqueTextColor(theme, theme.primaryText()), false, false))
        );
        List<ActionButton> actions = new ArrayList<>();
        for (String[] pair : THEME_OPTIONS) {
            CompoundTag t = targetTag(data.uuid);
            t.putString("theme", pair[0]);
            if ("grimoire".equals(pair[0])) {
                actions.add(styledBtn(188, theme.btn189(), pair[2], pair[1],
                        theme.mutedText(), "theme_wip", t,
                        Optional.of(Component.literal("Тема «РП аметист» тимчасово неактивна — на опрацюванні."))));
            } else {
                boolean sel = pair[0].equalsIgnoreCase(data.theme);
                actions.add(styledBtn189(theme, pair[2], (sel ? "✔ " : "") + pair[1],
                        sel ? theme.onlineColor() : theme.btnTextPrimary(), "theme_set", t));
            }
        }

        ActionButton backFooter = styledBtn189(theme, ICON_BACK, "Назад до налаштувань", theme.btnTextPrimary(), "edit", targetTag(data.uuid));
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
                headerPlaqueBody(theme, styledText("Обери колір або градієнт для заголовків (" + (safePage + 1) + "/" + totalPages + "):", theme, plaqueTextColor(theme, theme.primaryText()), false, false))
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
            actions.add(styledBtn189(theme, ICON_PALETTE, (sel ? "✔ " : "") + trimToPixels(name, 146, false), swatchCol, "accent_set", t));
        }
        int navCol = theme.secondaryText();
        if (safePage > 0) {
            CompoundTag prev = targetTag(data.uuid);
            prev.putInt("page", safePage - 1);
            actions.add(styledBtn189(theme, ICON_PREV, "Попередня (" + safePage + "/" + totalPages + ")", navCol, "accent_picker", prev));
        }
        if (safePage + 1 < totalPages) {
            CompoundTag next = targetTag(data.uuid);
            next.putInt("page", safePage + 1);
            actions.add(styledBtn189(theme, ICON_NEXT, "Наступна (" + (safePage + 2) + "/" + totalPages + ")", navCol, "accent_picker", next));
        }

        ActionButton backFooter = styledBtn189(theme, ICON_BACK, "Назад до налаштувань", theme.btnTextPrimary(), "edit", targetTag(data.uuid));
        MutableComponent title = iconPrefix(ICON_STAR).append(headerText(" Колір заголовків (" + (safePage + 1) + "/" + totalPages + ")", theme, accSpec));
        showDialogWithFooter(viewer, withOuterWindow(title, theme, WindowKind.MAIN), body, List.of(), actions, 2, backFooter);
    }

    private static String themeDisplayName(String id) {
        if (id != null) {
            if (id.equalsIgnoreCase("light")) return "Світла";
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

    private static void openAdvSlotPicker(ServerPlayer viewer, ProfileStorage.ProfileData data, int slot, int page, String filter) {
        MinecraftServer server = viewer.level().getServer();
        ThemeSpec theme = themeOf(data);
        int hdrAccent = headerAccentOf(data, theme);
        String normFilter = filter == null ? "" : filter.trim().toLowerCase(Locale.ROOT);
        ProfileStorage.normalizeShowcaseSlots(data.showcaseAdvancements);
        String currentAdvId = data.showcaseAdvancements.get(slot);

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

        int perPage = 8; // Fits 4 rows of options + search/clear + pagination + footer cleanly inside 512px window!
        int total = matching.size();
        int totalPages = Math.max(1, (total + perPage - 1) / perPage);
        int safePage = Math.min(Math.max(0, page), totalPages - 1);

        List<DialogBody> body = new ArrayList<>();
        body.add(headerPlaqueBody(theme, styledText("Обери ачівку для позиції #" + (slot + 1) + "  •  Знайдено: " + total, theme, plaqueTextColor(theme, theme.primaryText()), false, false)));

        List<Input> inputs = List.of(
                new Input("filter", new TextInput(
                        380,
                        headerPlaque(styledText("Пошук по українській назві / ID ачівки", theme, plaqueTextColor(theme, hdrAccent), false, false), theme),
                        true,
                        filter != null ? filter : "",
                        48,
                        Optional.empty()
                ))
        );

        List<ActionButton> actions = new ArrayList<>();
        int start = safePage * perPage;
        int end = Math.min(total, start + perPage);
        for (int i = start; i < end; i++) {
            AdvancementHolder holder = matching.get(i);
            DisplayInfo disp = holder.value().display().get();
            String idStr = holder.id().toString();
            boolean selectedHere = idStr.equals(currentAdvId);
            int otherSlot = data.showcaseAdvancements.indexOf(idStr);

            String ukTitle = trimToPixels(resolveUkrainian(disp.title()), 136, false);
            String ukDesc = resolveUkrainian(disp.description());

            int btnColor = selectedHere ? theme.onlineColor() : theme.btnTextPrimary();
            String prefix = selectedHere ? "✔ " : (otherSlot >= 0 ? ("#" + (otherSlot + 1) + " ") : "");
            CompoundTag setTag = targetTag(data.uuid);
            setTag.putInt("slot", slot);
            setTag.putString("adv", idStr);
            actions.add(styledBtn(188, theme.btn189(), ICON_TROPHY, prefix + ukTitle,
                    btnColor, "adv_slot_set", setTag, Optional.of(Component.literal(ukDesc))));
        }

        CompoundTag searchTag = targetTag(data.uuid);
        searchTag.putInt("slot", slot);
        searchTag.putInt("page", 0);
        actions.add(styledBtn189(theme, ICON_SEARCH, "Шукати", theme.btnTextPrimary(), "adv_slot_pick", searchTag));
        if (currentAdvId != null && !currentAdvId.isBlank()) {
            CompoundTag clrTag = targetTag(data.uuid);
            clrTag.putInt("slot", slot);
            int delCol = theme.lightBg() ? 0xB91C1C : 0xFF6B6B;
            actions.add(styledBtn189(theme, ICON_TRASH, "Звільнити слот #" + (slot + 1), delCol, "adv_slot_clear", clrTag));
        }
        int navCol = theme.secondaryText();
        if (safePage > 0) {
            CompoundTag prev = targetTag(data.uuid);
            prev.putInt("slot", slot);
            prev.putInt("page", safePage - 1);
            prev.putString("filter", filter != null ? filter : "");
            actions.add(styledBtn189(theme, ICON_PREV, "Попередня (" + safePage + "/" + totalPages + ")", navCol, "adv_slot_pick", prev));
        }
        if (safePage + 1 < totalPages) {
            CompoundTag next = targetTag(data.uuid);
            next.putInt("slot", slot);
            next.putInt("page", safePage + 1);
            next.putString("filter", filter != null ? filter : "");
            actions.add(styledBtn189(theme, ICON_NEXT, "Наступна (" + (safePage + 2) + "/" + totalPages + ")", navCol, "adv_slot_pick", next));
        }

        ActionButton backFooter = styledBtn189(theme, ICON_BACK, "Назад до вітрин", theme.btnTextPrimary(), "showcases", targetTag(data.uuid));
        MutableComponent title = iconPrefix(ICON_HDR_TROPHY).append(headerText(" Ачівка • Позиція #" + (slot + 1) + " (" + (safePage + 1) + "/" + totalPages + ")", theme, data.accentColor));
        showDialogWithFooter(viewer, withOuterWindow(title, theme, WindowKind.MAIN), body, inputs, actions, 2, backFooter);
    }

    // ==================== FRIENDS DIRECTORY & MUTUAL PRIVATE MESSAGES (ПП) ====================

    /**
     * Opens the paginated friends &amp; server player directory ({@value #FRIENDS_PER_PAGE} rows/page),
     * sorted by incoming friend requests, mutual friends, outgoing requests, and online status.
     */
    public static void openFriendsDialog(ServerPlayer viewer, ProfileStorage.ProfileData me, int page, boolean onlyFriends) {
        MinecraftServer server = viewer.level().getServer();
        ThemeSpec theme = themeOf(me);
        String accSpec = me.accentColor != null ? me.accentColor : "#EF7FAA";
        int rawAccent = primaryAccentRgb(accSpec);
        UUID myUuid = viewer.getUUID();

        List<ProfileStorage.ProfileData> all = ProfileStorage.getAllDirectoryProfiles(server);
        List<ProfileStorage.ProfileData> onlineList = new ArrayList<>();
        List<ProfileStorage.ProfileData> offlineList = new ArrayList<>();

        for (ProfileStorage.ProfileData p : all) {
            if (p == null || p.uuid == null || p.uuid.equals(me.uuid) || p.name == null || p.name.isBlank()) continue;
            boolean iAdded = ProfileStorage.hasFriend(me, p.uuid);
            boolean theyAdded = ProfileStorage.hasFriend(p, me.uuid);
            if (onlyFriends && !iAdded && !theyAdded) continue;

            ServerPlayer sp = null;
            try {
                sp = server != null ? server.getPlayerList().getPlayer(UUID.fromString(p.uuid)) : null;
            } catch (IllegalArgumentException ignored) {
            }
            if (sp != null) {
                onlineList.add(p);
            } else {
                offlineList.add(p);
            }
        }

        onlineList.sort((a, b) -> {
            int prioA = friendSortPriority(me, a);
            int prioB = friendSortPriority(me, b);
            if (prioA != prioB) return Integer.compare(prioA, prioB);
            return a.name.compareToIgnoreCase(b.name);
        });

        offlineList.sort((a, b) -> {
            int cmp = Long.compare(b.lastSeenMs, a.lastSeenMs);
            if (cmp != 0) return cmp;
            return a.name.compareToIgnoreCase(b.name);
        });

        List<ProfileStorage.ProfileData> ordered = new ArrayList<>(onlineList.size() + offlineList.size());
        ordered.addAll(onlineList);
        ordered.addAll(offlineList);

        int total = ordered.size();
        int totalPages = Math.max(1, (total + FRIENDS_PER_PAGE - 1) / FRIENDS_PER_PAGE);
        int safePage = Math.min(Math.max(0, page), totalPages - 1);
        int start = safePage * FRIENDS_PER_PAGE;
        int end = Math.min(total, start + FRIENDS_PER_PAGE);

        Map<UUID, Integer> unreadMap = ProfileStorage.getUnreadDmCountsBySender(myUuid);
        int totalUnread = 0;
        for (int c : unreadMap.values()) totalUnread += c;

        // 5-Row Wall-style Backdrop Card (380x166, 19 lines -> 2-column 188px buttons cleanly aligned below!)
        MutableComponent[] rows = new MutableComponent[19];
        rows[0] = fullWidthCardAnchorLine(theme.cardListL(), theme.cardListR(), theme.listRW());
        rows[1] = subCardLine(10,
                iconPrefix(ICON_HDR_FRIENDS)
                        .append(headerText(" Друзі та гравці  ", theme, accSpec))
                        .append(styledText("● Онлайн: " + onlineList.size(), theme, theme.onlineColor(), true, false))
                        .append(styledText("  •  ○ Офлайн: " + offlineList.size(), theme, theme.secondaryText(), false, false))
                        .append(styledText("  •  ★ Друзі: " + ProfileStorage.countMutualFriends(me), theme, headerAccentOf(me, theme), false, false))
        );

        List<ActionButton> playerBtns = new ArrayList<>();
        long now = System.currentTimeMillis();

        for (int k = 0; k < FRIENDS_PER_PAGE; k++) {
            int rBase = 2 + k * 3;
            int idx = start + k;
            if (idx < end) {
                ProfileStorage.ProfileData p = ordered.get(idx);
                UUID pUuid = UUID.fromString(p.uuid);
                ServerPlayer spOnline = server != null ? server.getPlayerList().getPlayer(pUuid) : null;
                AvatarManager.ensureSkinAvatarAsync(p, spOnline);

                List<Component> miniAv = AvatarManager.getOrBuildProfileMiniAvatarLayers(p, rawAccent);
                boolean iAdded = ProfileStorage.hasFriend(me, p.uuid);
                boolean theyAdded = ProfileStorage.hasFriend(p, me.uuid);
                boolean mutual = iAdded && theyAdded;
                int unreadFrom = unreadMap.getOrDefault(pUuid, 0);

                rows[rBase] = withSubMiniAvatar(blankGridLine(), miniAv);

                MutableComponent nameRow = bubbleHeaderText(k, trimToPixels(p.name, 140, true), theme, accSpec);
                if (mutual) {
                    nameRow.append(bubbleText(k, "  ★ Друг", theme, theme.onlineColor(), false, false));
                } else if (theyAdded) {
                    nameRow.append(bubbleText(k, "  • Хоче в друзі!", theme, headerAccentOf(me, theme), true, false));
                } else if (iAdded) {
                    nameRow.append(bubbleText(k, "  • Запит надіслано", theme, theme.secondaryText(), false, true));
                }
                if (unreadFrom > 0) {
                    nameRow.append(bubbleText(k, "  [+" + unreadFrom + " ПП]", theme, theme.lightBg() ? 0xB45309 : 0xFEE440, true, false));
                }
                rows[rBase + 1] = subTextColLine(nameRow);

                MutableComponent subRow = Component.empty();
                if (spOnline != null) {
                    boolean afk = LhtrkAfkMod.isAfk(spOnline);
                    subRow.append(bubbleText(k, afk ? "● AFK  " : "● У грі  ", theme, afk ? theme.secondaryText() : theme.onlineColor(), false, false));
                    String dim = spOnline.level().dimension().identifier().toString();
                    subRow.append(iconPrefix(worldIcon(dim)))
                            .append(bubbleText(k, " " + worldLabel(dim), theme, theme.secondaryText(), false, false));
                } else {
                    subRow.append(bubbleText(k, "○ " + formatRelativeSeen(p.lastSeenMs, now), theme, theme.mutedText(), false, false));
                }
                rows[rBase + 2] = subTextColLine(subRow);

                // Clean 2-column action row per player: [Add Friend / DM] on the left (188px) + [Profile] on the right (188px)!
                String shortNick = trimToPixels(p.name, 88, false);
                if (mutual) {
                    CompoundTag dmT = targetTag(me.uuid);
                    dmT.putString("partner", p.uuid);
                    String lbl = unreadFrom > 0 ? ("ПП: " + shortNick + " (" + unreadFrom + ")") : ("ПП: " + shortNick);
                    playerBtns.add(styledBtn189(theme, ICON_DM, lbl, theme.onlineColor(), "dm_chat", dmT));
                } else if (theyAdded) {
                    CompoundTag addT = targetTag(me.uuid);
                    addT.putString("friend", p.uuid);
                    addT.putInt("page", safePage);
                    addT.putBoolean("only_friends", onlyFriends);
                    playerBtns.add(styledBtn189(theme, ICON_ADD_FRIEND, "Прийняти: " + shortNick, theme.onlineColor(), "friend_add", addT));
                } else if (iAdded) {
                    CompoundTag remT = targetTag(me.uuid);
                    remT.putString("friend", p.uuid);
                    remT.putInt("page", safePage);
                    remT.putBoolean("only_friends", onlyFriends);
                    playerBtns.add(styledBtn189(theme, ICON_TRASH, "Скасувати: " + shortNick, theme.secondaryText(), "friend_remove", remT));
                } else {
                    CompoundTag addT = targetTag(me.uuid);
                    addT.putString("friend", p.uuid);
                    addT.putInt("page", safePage);
                    addT.putBoolean("only_friends", onlyFriends);
                    playerBtns.add(styledBtn189(theme, ICON_ADD_FRIEND, "В друзі: " + shortNick, theme.btnTextPrimary(), "friend_add", addT));
                }
                playerBtns.add(styledBtn189(theme, ICON_PROFILE, "Профіль: " + shortNick, theme.secondaryText(), "open", targetTag(p.uuid)));
            } else if (k == 0 && total == 0) {
                rows[rBase] = blankGridLine();
                rows[rBase + 1] = subTextColLine(bubbleText(k, onlyFriends ? "У тебе поки немає друзів або запитів." : "Список гравців порожній.", theme, theme.mutedText(), false, true));
                rows[rBase + 2] = subTextColLine(bubbleText(k, "Натисни кнопку фільтра внизу, щоб переглянути всіх гравців!", theme, theme.mutedText(), false, true));
            } else {
                rows[rBase] = blankGridLine();
                rows[rBase + 1] = blankGridLine();
                rows[rBase + 2] = blankGridLine();
            }
        }
        rows[17] = blankGridLine();
        rows[18] = blankGridLine();

        List<ActionButton> actions = new ArrayList<>(playerBtns);
        // Bottom 2-column utility & pagination rows (188 + 4 + 188 = 380px exact!)
        String dmBtnLbl = totalUnread > 0 ? ("Пошта ПП (" + totalUnread + ")") : "Повідомлення (ПП)";
        actions.add(styledBtn189(theme, ICON_DM, dmBtnLbl, totalUnread > 0 ? theme.onlineColor() : theme.btnTextPrimary(), "dm_inbox", targetTag(me.uuid)));

        CompoundTag filterTag = targetTag(me.uuid);
        filterTag.putInt("page", 0);
        filterTag.putBoolean("only_friends", !onlyFriends);
        actions.add(styledBtn189(theme, ICON_FILTER, onlyFriends ? "Усі гравці" : "Тільки друзі", theme.secondaryText(), "friends", filterTag));

        if (safePage > 0) {
            CompoundTag prev = targetTag(me.uuid);
            prev.putInt("page", safePage - 1);
            prev.putBoolean("only_friends", onlyFriends);
            actions.add(styledBtn189(theme, ICON_PREV, "Попередня (" + safePage + "/" + totalPages + ")", theme.secondaryText(), "friends", prev));
        }
        if (safePage + 1 < totalPages) {
            CompoundTag next = targetTag(me.uuid);
            next.putInt("page", safePage + 1);
            next.putBoolean("only_friends", onlyFriends);
            actions.add(styledBtn189(theme, ICON_NEXT, "Наступна (" + (safePage + 2) + "/" + totalPages + ")", theme.secondaryText(), "friends", next));
        }

        MutableComponent unified = Component.empty();
        for (int i = 0; i < rows.length; i++) {
            if (i > 0) unified.append(Component.literal("\n"));
            unified.append(rows[i]);
        }

        ActionButton backFooter = styledBtn189(theme, ICON_BACK, "Назад до профілю", theme.btnTextPrimary(), "open", targetTag(me.uuid));
        MutableComponent title = iconPrefix(ICON_HDR_FRIENDS).append(headerText(" Друзі та гравці (" + (safePage + 1) + "/" + totalPages + ")", theme, accSpec));
        showDialogWithFooter(viewer, withOuterWindow(title, theme, WindowKind.MAIN), List.of(new PlainMessage(unified, UNIFIED_WIDGET_WIDTH)), List.of(), actions, 2, backFooter);
    }

    /**
     * Opens the Private Messages (ПП) inbox listing mutual friends and senders with unread messages,
     * sorted by unread count and most recent message timestamp.
     */
    public static void openDmInboxDialog(ServerPlayer viewer, ProfileStorage.ProfileData me, int page) {
        MinecraftServer server = viewer.level().getServer();
        ThemeSpec theme = themeOf(me);
        String accSpec = me.accentColor != null ? me.accentColor : "#EF7FAA";
        int rawAccent = primaryAccentRgb(accSpec);
        UUID myUuid = viewer.getUUID();

        Map<UUID, Integer> unreadMap = ProfileStorage.getUnreadDmCountsBySender(myUuid);
        List<ProfileStorage.ProfileData> contacts = new ArrayList<>();
        for (ProfileStorage.ProfileData p : ProfileStorage.getAllDirectoryProfiles(server)) {
            if (p == null || p.uuid == null || p.uuid.equals(me.uuid)) continue;
            try {
                UUID u = UUID.fromString(p.uuid);
                if (ProfileStorage.isMutualFriend(myUuid, u) || unreadMap.containsKey(u)) {
                    contacts.add(p);
                }
            } catch (IllegalArgumentException ignored) {
            }
        }

        contacts.sort((a, b) -> {
            UUID ua = UUID.fromString(a.uuid);
            UUID ub = UUID.fromString(b.uuid);
            int unA = unreadMap.getOrDefault(ua, 0);
            int unB = unreadMap.getOrDefault(ub, 0);
            if ((unA > 0) != (unB > 0)) return unA > 0 ? -1 : 1;
            long tsA = ProfileStorage.getLastDmTimestamp(myUuid, ua);
            long tsB = ProfileStorage.getLastDmTimestamp(myUuid, ub);
            if (tsA != tsB) return Long.compare(tsB, tsA);
            return a.name.compareToIgnoreCase(b.name);
        });

        int total = contacts.size();
        int totalPages = Math.max(1, (total + FRIENDS_PER_PAGE - 1) / FRIENDS_PER_PAGE);
        int safePage = Math.min(Math.max(0, page), totalPages - 1);
        int start = safePage * FRIENDS_PER_PAGE;
        int end = Math.min(total, start + FRIENDS_PER_PAGE);

        // 5-Row Wall-style Backdrop Card (380x166, 19 lines -> 2-column 188px buttons cleanly aligned below!)
        MutableComponent[] rows = new MutableComponent[19];
        rows[0] = fullWidthCardAnchorLine(theme.cardListL(), theme.cardListR(), theme.listRW());
        rows[1] = subCardLine(10, iconPrefix(ICON_HDR_DM)
                .append(headerText(" Особисті повідомлення ", theme, accSpec))
                .append(styledText("(" + total + " діалогів)", theme, theme.secondaryText(), false, false)));

        List<ActionButton> actions = new ArrayList<>();

        for (int k = 0; k < FRIENDS_PER_PAGE; k++) {
            int rBase = 2 + k * 3;
            int idx = start + k;
            if (idx < end) {
                ProfileStorage.ProfileData p = contacts.get(idx);
                UUID pUuid = UUID.fromString(p.uuid);
                ServerPlayer spOnline = server != null ? server.getPlayerList().getPlayer(pUuid) : null;
                AvatarManager.ensureSkinAvatarAsync(p, spOnline);
                List<Component> miniAv = AvatarManager.getOrBuildProfileMiniAvatarLayers(p, rawAccent);
                int unread = unreadMap.getOrDefault(pUuid, 0);
                ProfileStorage.DmThread thread = ProfileStorage.loadDmThread(myUuid, pUuid);

                rows[rBase] = withSubMiniAvatar(blankGridLine(), miniAv);

                MutableComponent top = bubbleHeaderText(k, trimToPixels(p.name, 140, true), theme, accSpec)
                        .append(bubbleText(k, spOnline != null ? "  ● онлайн" : "  ○ офлайн", theme, spOnline != null ? theme.onlineColor() : theme.mutedText(), false, false));
                if (unread > 0) {
                    top.append(bubbleText(k, "  •  +" + unread + " нових!", theme, theme.lightBg() ? 0xB45309 : 0xFEE440, true, false));
                }
                rows[rBase + 1] = subTextColLine(top);

                MutableComponent preview;
                if (thread.messages.isEmpty()) {
                    preview = bubbleText(k, "Діалог порожній — напиши перше повідомлення!", theme, theme.mutedText(), false, true);
                } else {
                    ProfileStorage.DmMessage last = thread.messages.get(thread.messages.size() - 1);
                    String who = myUuid.toString().equals(last.senderUuid) ? "Ти: " : "";
                    preview = bubbleText(k, DATE_TIME.format(Instant.ofEpochMilli(last.timestampMs)) + "  " + who + "«" + trimToPixels(last.text, 224, false) + "»",
                            theme, unread > 0 ? theme.primaryText() : theme.secondaryText(), unread > 0, false);
                }
                rows[rBase + 2] = subTextColLine(preview);

                CompoundTag dmT = targetTag(me.uuid);
                dmT.putString("partner", p.uuid);
                String shortNick = trimToPixels(p.name, 94, false);
                actions.add(styledBtn189(theme, ICON_DM, (unread > 0 ? ("(" + unread + ") ") : "ПП: ") + shortNick,
                        unread > 0 ? theme.onlineColor() : theme.btnTextPrimary(), "dm_chat", dmT));
                actions.add(styledBtn189(theme, ICON_PROFILE, "Профіль: " + shortNick, theme.secondaryText(), "open", targetTag(p.uuid)));
            } else if (k == 0 && total == 0) {
                rows[rBase] = blankGridLine();
                rows[rBase + 1] = subTextColLine(bubbleText(k, "У тебе поки немає діалогів у ПП.", theme, theme.mutedText(), false, true));
                rows[rBase + 2] = subTextColLine(bubbleText(k, "Додай гравця взаємно в «Друзі», щоб писати в ПП!", theme, theme.mutedText(), false, true));
                actions.add(styledBtn189(theme, ICON_FRIENDS, "Відкрити список гравців", theme.btnTextPrimary(), "friends", targetTag(me.uuid)));
            } else {
                rows[rBase] = blankGridLine();
                rows[rBase + 1] = blankGridLine();
                rows[rBase + 2] = blankGridLine();
            }
        }
        rows[17] = blankGridLine();
        rows[18] = blankGridLine();

        if (safePage > 0) {
            CompoundTag prev = targetTag(me.uuid);
            prev.putInt("page", safePage - 1);
            actions.add(styledBtn189(theme, ICON_PREV, "Попередня (" + safePage + "/" + totalPages + ")", theme.secondaryText(), "dm_inbox", prev));
        }
        if (safePage + 1 < totalPages) {
            CompoundTag next = targetTag(me.uuid);
            next.putInt("page", safePage + 1);
            actions.add(styledBtn189(theme, ICON_NEXT, "Наступна (" + (safePage + 2) + "/" + totalPages + ")", theme.secondaryText(), "dm_inbox", next));
        }

        MutableComponent unified = Component.empty();
        for (int i = 0; i < rows.length; i++) {
            if (i > 0) unified.append(Component.literal("\n"));
            unified.append(rows[i]);
        }

        ActionButton backFooter = styledBtn189(theme, ICON_BACK, "Назад до друзів", theme.btnTextPrimary(), "friends", targetTag(me.uuid));
        MutableComponent title = iconPrefix(ICON_HDR_DM).append(headerText(" Повідомлення (ПП)", theme, accSpec));
        showDialogWithFooter(viewer, withOuterWindow(title, theme, WindowKind.MAIN), List.of(new PlainMessage(unified, UNIFIED_WIDGET_WIDTH)), List.of(), actions, 2, backFooter);
    }

    /**
     * Opens a 1-on-1 DM chat dialog ({@value #DM_PER_PAGE} messages/page), marks incoming messages
     * as read (live-refreshing the partner's view if open), and registers {@link #ACTIVE_DM_VIEWERS}
     * so subsequent messages auto-refresh the window in real time.
     */
    public static void openDmChatDialog(ServerPlayer viewer, ProfileStorage.ProfileData partner, int page) {
        MinecraftServer server = viewer.level().getServer();
        ProfileStorage.ProfileData me = ProfileStorage.getOrCreate(viewer.getUUID(), viewer.getName().getString());
        ThemeSpec theme = themeOf(me);
        String accSpec = me.accentColor != null ? me.accentColor : "#EF7FAA";
        int rawAccent = primaryAccentRgb(accSpec);
        UUID myUuid = viewer.getUUID();
        UUID partnerUuid = parseUuidOrNull(partner.uuid);
        if (partnerUuid == null) return;
        boolean mutual = ProfileStorage.isMutualFriend(myUuid, partnerUuid);

        int marked = ProfileStorage.markDmsRead(myUuid, partnerUuid);
        if (marked > 0 && server != null) {
            ServerPlayer onlinePartner = server.getPlayerList().getPlayer(partnerUuid);
            ActiveDmView pv = ACTIVE_DM_VIEWERS.get(partnerUuid);
            if (onlinePartner != null && pv != null && pv.isStillViewingPartner(onlinePartner, myUuid)) {
                openDmChatDialog(onlinePartner, me, 0);
            }
        }

        ProfileStorage.DmThread thread = ProfileStorage.loadDmThread(myUuid, partnerUuid);
        int total = thread.messages.size();
        int totalPages = Math.max(1, (total + DM_PER_PAGE - 1) / DM_PER_PAGE);
        int safePage = Math.min(Math.max(0, page), totalPages - 1);

        // Page 0 shows the NEWEST 5 messages in chronological order inside the 5 Wall-style message slots!
        int endExclusive = total - safePage * DM_PER_PAGE;
        int startInclusive = Math.max(0, endExclusive - DM_PER_PAGE);
        int visibleCount = Math.max(0, endExclusive - startInclusive);

        ServerPlayer partnerOnline = server != null ? server.getPlayerList().getPlayer(partnerUuid) : null;
        AvatarManager.ensureSkinAvatarAsync(partner, partnerOnline);

        // Dedicated 4-Row DM Chat Backdrop Card (380x166 body, 4 x 36px message slots -> exact match for 2-line messages!)
        MutableComponent[] rows = new MutableComponent[20];
        rows[0] = fullWidthCardAnchorLine(theme.cardDmL(), theme.cardDmR(), theme.listRW());
        MutableComponent hdrLine = iconPrefix(ICON_HDR_DM)
                .append(headerText(" Чат із " + trimToPixels(partner.name, 110, true) + "  ", theme, accSpec))
                .append(styledText(partnerOnline != null ? "● Зараз у грі" : ("○ " + formatRelativeSeen(partner.lastSeenMs, System.currentTimeMillis())),
                        theme, partnerOnline != null ? theme.onlineColor() : theme.secondaryText(), false, false));
        rows[1] = subCardLine(10, hdrLine);

        for (int k = 0; k < DM_PER_PAGE; k++) {
            int rBase = 2 + k * 4;
            if (k < visibleCount) {
                ProfileStorage.DmMessage m = thread.messages.get(startInclusive + k);
                boolean fromMe = myUuid.toString().equals(m.senderUuid);
                boolean isLatest = (safePage == 0 && k == visibleCount - 1);
                int avBorder = isLatest ? theme.onlineColor() : rawAccent;
                List<Component> av = AvatarManager.getOrBuildMiniAvatarFromB64OrUuid(m.senderAvatar64, m.senderUuid, "dm_" + m.timestampMs + (isLatest ? "_new" : ""), avBorder);

                rows[rBase] = withSubMiniAvatar(blankGridLine(), av);

                MutableComponent hdr = Component.empty();
                if (isLatest) {
                    hdr.append(styledText("▸ ", theme, theme.onlineColor(), true, false));
                }
                hdr.append(fromMe
                        ? headerText(trimToPixels(me.name, 112, true), theme, accSpec)
                        : styledText(trimToPixels(m.senderName, 112, true), theme, theme.onlineColor(), true, false));
                hdr.append(styledText(" • " + DATE_TIME.format(Instant.ofEpochMilli(m.timestampMs)), theme, theme.mutedText(), false, false));
                if (fromMe) {
                    hdr.append(styledText(m.read ? "  ✔✔" : "  ✔", theme, m.read ? theme.onlineColor() : theme.mutedText(), false, false));
                }
                if (isLatest) {
                    hdr.append(styledText("  [НОВЕ]", theme, theme.lightBg() ? 0xB45309 : 0xFEE440, true, false));
                }
                rows[rBase + 1] = subTextColLine(hdr);

                List<String> wrapped = wrapByPixels(m.text != null ? m.text : "", 308, 2);
                String line1 = wrapped.isEmpty() ? "" : wrapped.get(0);
                String line2 = wrapped.size() > 1 ? wrapped.get(1) : "";
                int msgColor = isLatest
                        ? (theme.lightBg() ? 0x111827 : 0xFFFFFF)
                        : theme.primaryText();
                if (isLatest) {
                    rows[rBase + 2] = subTextColLine(styledText("▏ ", theme, theme.onlineColor(), false, false)
                            .append(styledText(line1, theme, msgColor, false, false)));
                    rows[rBase + 3] = line2.isEmpty()
                            ? blankGridLine()
                            : subTextColLine(styledText("▏ ", theme, theme.onlineColor(), false, false)
                                    .append(styledText(line2, theme, msgColor, false, false)));
                } else {
                    rows[rBase + 2] = subTextColLine(styledText(line1, theme, msgColor, false, false));
                    rows[rBase + 3] = line2.isEmpty()
                            ? blankGridLine()
                            : subTextColLine(styledText(line2, theme, msgColor, false, false));
                }
            } else if (k == 0 && total == 0) {
                rows[rBase] = blankGridLine();
                rows[rBase + 1] = subTextColLine(styledText("Історія повідомлень із " + partner.name + " порожня.", theme, theme.mutedText(), false, true));
                rows[rBase + 2] = subTextColLine(styledText(mutual ? "Натисни «Написати» внизу, щоб почати діалог!" : "Писати в ПП можна лише взаємним друзям.", theme, mutual ? theme.secondaryText() : 0xFF6B6B, false, true));
                rows[rBase + 3] = blankGridLine();
            } else {
                rows[rBase] = blankGridLine();
                rows[rBase + 1] = blankGridLine();
                rows[rBase + 2] = blankGridLine();
                rows[rBase + 3] = blankGridLine();
            }
        }
        rows[18] = blankGridLine();
        rows[19] = blankGridLine();

        MutableComponent unified = Component.empty();
        for (int i = 0; i < rows.length; i++) {
            if (i > 0) unified.append(Component.literal("\n"));
            unified.append(rows[i]);
        }

        List<ActionButton> actions = new ArrayList<>();
        CompoundTag pTag = targetTag(me.uuid);
        pTag.putString("partner", partner.uuid);
        if (mutual) {
            actions.add(styledBtn189(theme, ICON_SEND, "Написати повідомлення", theme.onlineColor(), "dm_write", pTag));
        } else {
            CompoundTag fTag = targetTag(me.uuid);
            fTag.putString("friend", partner.uuid);
            fTag.putString("from", "profile");
            boolean theyAdded = ProfileStorage.hasFriend(partner, me.uuid);
            actions.add(styledBtn189(theme, ICON_ADD_FRIEND, theyAdded ? "Прийняти в друзі" : "Додати в друзі", theme.onlineColor(), "friend_add", fTag));
        }

        CompoundTag refTag = targetTag(me.uuid);
        refTag.putString("partner", partner.uuid);
        refTag.putInt("page", safePage);
        actions.add(styledBtn189(theme, ICON_REFRESH, "Оновити чат", theme.btnTextPrimary(), "dm_chat", refTag));
        actions.add(styledBtn189(theme, ICON_PROFILE, "Профіль: " + trimToPixels(partner.name, 102, false), theme.btnTextPrimary(), "open", targetTag(partner.uuid)));

        if (safePage + 1 < totalPages) {
            CompoundTag older = targetTag(me.uuid);
            older.putString("partner", partner.uuid);
            older.putInt("page", safePage + 1);
            actions.add(styledBtn189(theme, ICON_PREV, "Старіші повідомлення", theme.secondaryText(), "dm_chat", older));
        }
        if (safePage > 0) {
            CompoundTag newer = targetTag(me.uuid);
            newer.putString("partner", partner.uuid);
            newer.putInt("page", safePage - 1);
            actions.add(styledBtn189(theme, ICON_NEXT, "Новіші повідомлення", theme.secondaryText(), "dm_chat", newer));
        }

        ActionButton backFooter = styledBtn189(theme, ICON_BACK, "До списку повідомлень", theme.btnTextPrimary(), "dm_inbox", targetTag(me.uuid));
        String safeName = trimToTitlePixels(partner.name, 160, theme);
        MutableComponent title = iconPrefix(ICON_HDR_DM).append(headerText(" ПП • " + safeName, theme, accSpec));
        showDialogWithFooter(viewer, withOuterWindow(title, theme, WindowKind.MAIN), List.of(new PlainMessage(unified, UNIFIED_WIDGET_WIDTH)), List.of(), actions, 2, backFooter);

        if (safePage == 0) {
            ACTIVE_DM_VIEWERS.put(myUuid, ActiveDmView.capture(viewer, partnerUuid));
        }
    }

    private static void openDmWriteDialog(ServerPlayer viewer, ProfileStorage.ProfileData partner) {
        ProfileStorage.ProfileData me = ProfileStorage.getOrCreate(viewer.getUUID(), viewer.getName().getString());
        ThemeSpec theme = themeOf(me);
        int hdrAccent = headerAccentOf(me, theme);

        List<DialogBody> body = List.of(
                headerPlaqueBody(theme, styledText("Напиши приватне повідомлення для " + trimToPixels(partner.name, 110, false) + " (до 180 символів):", theme, plaqueTextColor(theme, theme.primaryText()), false, false))
        );
        List<Input> inputs = List.of(
                new Input("message", new TextInput(
                        380,
                        headerPlaque(styledText("Повідомлення в ПП", theme, plaqueTextColor(theme, hdrAccent), false, false), theme),
                        true,
                        "",
                        180,
                        Optional.of(new TextInput.MultilineOptions(Optional.empty(), Optional.of(58)))
                ))
        );
        CompoundTag sendTag = targetTag(me.uuid);
        sendTag.putString("partner", partner.uuid);
        List<ActionButton> actions = List.of(
                styledBtn189(theme, ICON_SEND, "Надіслати в ПП", theme.onlineColor(), "dm_submit", sendTag)
        );
        CompoundTag backTag = targetTag(me.uuid);
        backTag.putString("partner", partner.uuid);
        ActionButton backFooter = styledBtn189(theme, ICON_BACK, "Назад до чату", theme.btnTextPrimary(), "dm_chat", backTag);
        MutableComponent title = iconPrefix(ICON_HDR_DM).append(headerText(" Написати • " + trimToTitlePixels(partner.name, 148, theme), theme, me.accentColor));
        showDialogWithFooter(viewer, withOuterWindow(title, theme, WindowKind.MAIN), body, inputs, actions, 2, backFooter);
    }

    /**
     * OP-only UI inspection helper: switches the viewer's theme (when {@code themeId} is not "-")
     * and opens any Profile dialog screen directly for automated live screenshot QA.
     */
    public static boolean openTourScreen(ServerPlayer viewer, String themeId, String screen) {
        ProfileStorage.updateSnapshot(viewer);
        ProfileStorage.ProfileData data = ProfileStorage.getOrCreate(viewer.getUUID(), viewer.getName().getString());
        if (themeId != null && !themeId.isBlank() && !themeId.equals("-")) {
            data.theme = themeId;
            ProfileStorage.save(data);
        }
        if (screen == null) return false;
        switch (screen.toLowerCase(Locale.ROOT)) {
            case "main" -> openProfile(viewer, data);
            case "stats" -> openStatsDialog(viewer, data);
            case "pin_stats" -> openPinStatsDialog(viewer, data, 0);
            case "rpbio" -> openRpBioDialog(viewer, data, 0);
            case "rpbio_edit" -> openEditRpBioDialog(viewer, data);
            case "friends" -> openFriendsDialog(viewer, data, 0, false);
            case "wall" -> openWallDialog(viewer, data, 0);
            case "wall_write" -> openWriteWallDialog(viewer, data);
            case "dm_inbox" -> openDmInboxDialog(viewer, data, 0);
            case "dm_chat" -> openDmChatDialog(viewer, data, 0);
            case "dm_write" -> openDmWriteDialog(viewer, data);
            case "showcase" -> openShowcasesEditor(viewer, data);
            case "badge_picker" -> openBadgeSlotPicker(viewer, data, 0);
            case "adv_picker" -> openAdvSlotPicker(viewer, data, 0, 0, "");
            case "edit" -> openEditProfileDialog(viewer, data);
            case "theme_picker" -> openThemePicker(viewer, data);
            case "accent_picker" -> openAccentPicker(viewer, data, 0);
            default -> {
                return false;
            }
        }
        return true;
    }

    /**
     * Sends a DM from sender to partner (requires mutual friendship), and either live-refreshes
     * the recipient's open DM chat window in real time OR sends a clickable chat notification!
     */
    public static boolean sendAndNotifyDm(ServerPlayer sender, ProfileStorage.ProfileData partner, String rawText, boolean echoToSenderChat) {
        MinecraftServer server = sender.level().getServer();
        if (server == null || partner == null || partner.uuid == null) return false;
        UUID senderUuid = sender.getUUID();
        UUID partnerUuid;
        try {
            partnerUuid = UUID.fromString(partner.uuid);
        } catch (IllegalArgumentException e) {
            return false;
        }
        if (!ProfileStorage.isMutualFriend(senderUuid, partnerUuid)) {
            sender.sendSystemMessage(Component.literal("◇ Писати в ПП гравцю " + partner.name + " можна лише якщо ви один в одного в друзях!").withColor(0xFF5555));
            return false;
        }
        String text = sanitizeText(rawText, 180);
        if (text.isEmpty()) return false;
        if (isOnCooldown(DM_SEND_COOLDOWNS, senderUuid, DM_SEND_COOLDOWN_MS)) {
            sender.sendSystemMessage(Component.literal("◇ Не пиши так швидко.").withColor(0xFF5555));
            return false;
        }

        ProfileStorage.DmMessage saved = ProfileStorage.sendDm(sender, partner, text);
        if (saved == null) return false;

        if (echoToSenderChat) {
            MutableComponent echo = Component.literal("✉ [ПП → " + partner.name + "] ").withColor(0xEF7FAA)
                    .append(Component.literal(text).withColor(0xE2E8F0))
                    .append(Component.literal("  [Чат]").withStyle(s -> s.withColor(0xFEE440)
                            .withClickEvent(dmChatClickEvent(partnerUuid))
                            .withHoverEvent(new HoverEvent.ShowText(Component.literal("Відкрити вікно ПП з " + partner.name)))));
            sender.sendSystemMessage(echo);
        }

        ServerPlayer onlineRecipient = server.getPlayerList().getPlayer(partnerUuid);
        if (onlineRecipient != null) {
            ProfileStorage.ProfileData senderProf = ProfileStorage.getOrCreate(senderUuid, sender.getName().getString());
            ActiveDmView activeView = ACTIVE_DM_VIEWERS.get(partnerUuid);
            playPrivateChime(onlineRecipient, 0.6f, 1.35f);
            if (activeView != null && activeView.isStillViewingPartner(onlineRecipient, senderUuid)) {
                // Live auto-refresh the open DM chat window immediately!
                openDmChatDialog(onlineRecipient, senderProf, 0);
            } else {
                MutableComponent notify = Component.literal("✉ Нове повідомлення в ПП від ").withColor(0x00F5D4)
                        .append(Component.literal(sender.getName().getString()).withStyle(s -> s.withColor(0xEF7FAA).withBold(true)))
                        .append(Component.literal(": «" + trimToPixels(text, 150, false) + "»  ").withColor(0xE2E8F0))
                        .append(Component.literal("[Відкрити ПП]").withStyle(s -> s.withColor(0xFEE440).withBold(true)
                                .withClickEvent(dmChatClickEvent(senderUuid))
                                .withHoverEvent(new HoverEvent.ShowText(Component.literal("Натисни, щоб відкрити чат ПП")))));
                onlineRecipient.sendSystemMessage(notify);
            }
        }
        return true;
    }

    /**
     * Mirrors a /msg chat whisper between mutual friends into Profile DM history and live-refreshes
     * the recipient's open DM dialog if they are currently viewing this conversation.
     */
    public static void mirrorChatMsgToDm(ServerPlayer sender, ServerPlayer recipient, String rawText) {
        if (sender == null || recipient == null) return;
        String text = sanitizeText(rawText, 180);
        if (text.isEmpty()) return;
        ProfileStorage.ProfileData targetProf = ProfileStorage.getOrCreate(recipient.getUUID(), recipient.getName().getString());
        ProfileStorage.DmMessage saved = ProfileStorage.sendDm(sender, targetProf, text);
        if (saved == null) return;
        ActiveDmView activeView = ACTIVE_DM_VIEWERS.get(recipient.getUUID());
        if (activeView != null && activeView.isStillViewingPartner(recipient, sender.getUUID())) {
            ProfileStorage.ProfileData senderProf = ProfileStorage.getOrCreate(sender.getUUID(), sender.getName().getString());
            openDmChatDialog(recipient, senderProf, 0);
        }
    }

    private static int friendSortPriority(ProfileStorage.ProfileData me, ProfileStorage.ProfileData other) {
        boolean iAdded = ProfileStorage.hasFriend(me, other.uuid);
        boolean theyAdded = ProfileStorage.hasFriend(other, me.uuid);
        if (theyAdded && !iAdded) return 0; // Incoming friend request first!
        if (iAdded && theyAdded) return 1;  // Mutual friends second!
        if (iAdded) return 2;               // Outgoing pending request third
        return 3;
    }

    private static String formatRelativeSeen(long lastSeenMs, long nowMs) {
        if (lastSeenMs <= 0L) return "ще не заходив(ла) на сервер";
        long diffMin = Math.max(1L, (nowMs - lastSeenMs) / 60_000L);
        if (diffMin < 2L) return "був(ла) щойно";
        if (diffMin < 60L) return "був(ла) " + diffMin + " хв тому";
        long hours = diffMin / 60L;
        if (hours < 24L) return "був(ла) " + hours + " год тому";
        long days = hours / 24L;
        if (days <= 14L) return "був(ла) " + days + " дн тому (" + DATE_SHORT.format(Instant.ofEpochMilli(lastSeenMs)) + ")";
        return "давно: " + DATE_SHORT.format(Instant.ofEpochMilli(lastSeenMs));
    }

    private static MutableComponent withSubMiniAvatar(MutableComponent baseLine, List<Component> miniLayers) {
        if (miniLayers == null || miniLayers.isEmpty()) return baseLine;
        MutableComponent out = Component.empty();
        out.append(noShadowShift(SUB_AV_X));
        for (Component layer : miniLayers) {
            out.append(layer);
        }
        out.append(noShadowShift(-SUB_AV_X));
        out.append(baseLine);
        return out;
    }

    private static MutableComponent subTextColLine(MutableComponent content) {
        MutableComponent row = Component.empty();
        row.append(noShadowShift(SUB_TEXT_X));
        row.append(content);
        int rem = GRID_WIDTH - SUB_TEXT_X - exactPixelWidth(content);
        if (rem != 0) row.append(noShadowShift(rem));
        return row;
    }

    private static String trimToTitlePixels(String s, int maxPx, ThemeSpec theme) {
        if (s == null) return "";
        String clean = stripUnsupportedEmoji(s.replace("\r", "").replace("\n", " ").trim());
        Map<Integer, Integer> wMap = TITLE_BOOK_WIDTHS.isEmpty() ? EXACT_CHAR_WIDTHS
                : (FONT_TITLE_BOOK.equals(theme.titleFont()) ? TITLE_BOOK_WIDTHS : TITLE_SANS_WIDTHS);
        int total = 0;
        for (int i = 0; i < clean.length(); i++) {
            total += wMap.getOrDefault((int) clean.charAt(i), 10);
        }
        if (total <= maxPx) return clean;
        int ellW = wMap.getOrDefault(0x2026, 10);
        StringBuilder sb = new StringBuilder();
        int cur = 0;
        for (int i = 0; i < clean.length(); i++) {
            int cw = wMap.getOrDefault((int) clean.charAt(i), 10);
            if (cur + cw + ellW > maxPx) break;
            sb.append(clean.charAt(i));
            cur += cw;
        }
        return sb.append('…').toString();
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

    private static ProfileStorage.BadgeDef[] collectPositionalBadges(ProfileStorage.ProfileData data) {
        ProfileStorage.BadgeDef[] slots = new ProfileStorage.BadgeDef[MAX_SHOWCASE];
        if (data.showcaseBadges != null) {
            ProfileStorage.normalizeShowcaseSlots(data.showcaseBadges);
            for (int i = 0; i < MAX_SHOWCASE; i++) {
                String id = data.showcaseBadges.get(i);
                if (id != null && !id.isBlank() && data.customBadges != null && data.customBadges.contains(id)) {
                    slots[i] = ProfileStorage.getBadge(id);
                }
            }
        }
        return slots;
    }

    private static int exactPixelWidth(Component comp) {
        final int[] total = {0};
        comp.visit((style, text) -> {
            boolean bold = style.isBold();
            FontDescription font = style.getFont();
            Map<Integer, Integer> customFontMap = null;
            if (FONT_HEADER_SANS.equals(font) || FONT_WALL_HEADER_SANS.equals(font)) {
                customFontMap = HEADER_SANS_WIDTHS;
            } else if (FONT_HEADER_BOOK.equals(font) || FONT_WALL_HEADER_BOOK.equals(font)) {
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
                // Ignore other PUA overlays except action/profile icons, adv/badge frames, badge icons & header icons (\uE140..\uE17C, \uE27F)
                if (cp >= 0xE000 && cp <= 0xF8FF && (cp < 0xE140 || cp > 0xE17C) && cp != 0xE27F) continue;

                boolean isIcon = (cp >= 0xE140 && cp <= 0xE17C) || cp == 0xE27F
                        || cp == 0x2600 || cp == 0x2618 || cp == 0x2668 || cp == 0x2727
                        || cp == 0x2756 || cp == 0x2726 || cp == 0x2736 || cp == 0x25B6 || cp == 0x25C9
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

    // ==================== PIXEL METRICS, DIALOG DISPATCH & SANITIZATION ====================

    /**
     * Opens a {@link MultiActionDialog} after applying {@link #PROFILE_UI_FONT} to all unset text
     * styles and clearing any active DM live-refresh state for the viewer.
     */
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
        fullActions = fullActions.stream().map(ProfileDialog::withProfileBaseFont).toList();
        title = withProfileBaseFont(title);
        body = withProfileBaseFont(body);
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
        ACTIVE_DM_VIEWERS.remove(player.getUUID());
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
                safeActions.add(styledCloseBtn(THEME_MONO_DARK));
            }
        }
        safeActions = safeActions.stream().map(ProfileDialog::withProfileBaseFont).toList();
        safeExit = safeExit.map(ProfileDialog::withProfileBaseFont);
        title = withProfileBaseFont(title);
        body = withProfileBaseFont(body);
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
        ACTIVE_DM_VIEWERS.remove(player.getUUID());
        player.openDialog(Holder.direct(dialog));
    }

    /**
     * Applies {@link #PROFILE_UI_FONT} ({@code mayak:profile_ui}) to any component still using
     * {@link FontDescription#DEFAULT} so PUA icons and spacing glyphs always resolve consistently.
     */
    static Component withProfileBaseFont(Component component) {
        if (component == null) return null;
        // Style.getFont() never returns null: unset font is FontDescription.DEFAULT.
        if (!FontDescription.DEFAULT.equals(component.getStyle().getFont())) return component;
        return component.copy().withStyle(style -> style.withFont(FONT_PROFILE_UI));
    }

    private static ActionButton withProfileBaseFont(ActionButton button) {
        if (button == null) return null;
        CommonButtonData data = button.button();
        CommonButtonData updated = new CommonButtonData(
                withProfileBaseFont(data.label()),
                data.tooltip().map(ProfileDialog::withProfileBaseFont),
                data.width());
        return new ActionButton(updated, button.action());
    }

    private static List<DialogBody> withProfileBaseFont(List<DialogBody> body) {
        if (body == null) return List.of();
        List<DialogBody> out = new ArrayList<>(body.size());
        for (DialogBody entry : body) {
            if (entry instanceof PlainMessage pm) {
                out.add(new PlainMessage(withProfileBaseFont(pm.contents()), pm.width()));
            } else {
                out.add(entry);
            }
        }
        return out;
    }

    private static CompoundTag targetTag(String uuid) {
        CompoundTag tag = new CompoundTag();
        tag.putString("target", uuid);
        return tag;
    }

    private static UUID parseUuidOrNull(String raw) {
        if (raw == null || raw.isBlank()) return null;
        try {
            return UUID.fromString(raw.trim());
        } catch (IllegalArgumentException e) {
            return null;
        }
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

    /**
     * Strips Unicode Private Use Area (PUA) characters and ISO control chars (preserving newlines)
     * from user input so players cannot spoof custom UI icons, frames, or pixel shifts.
     */
    public static String sanitizePua(String raw) {
        String withoutPua = LhtrkText.stripPua(raw);
        StringBuilder sb = new StringBuilder(withoutPua.length());
        for (int i = 0; i < withoutPua.length(); i++) {
            char c = withoutPua.charAt(i);
            if (c < 0x20 && c != '\n') continue;
            sb.append(c);
        }
        return sb.toString();
    }

    private static String sanitizeText(String raw, int maxLen) {
        if (raw == null) return "";
        String cleaned = sanitizePua(raw).replace("\r", "").replace("\n", " ").trim();
        return cleaned.length() > maxLen ? cleaned.substring(0, maxLen) : cleaned;
    }

    private static String sanitizeMultiline(String raw, int maxLen) {
        if (raw == null) return "";
        String cleaned = sanitizePua(raw).replace("\r", "").trim();
        return cleaned.length() > maxLen ? cleaned.substring(0, maxLen) : cleaned;
    }

    private static boolean isValidAccent(String val) {
        if (val == null) return false;
        if (val.matches("#[0-9A-Fa-f]{6}")) return true;
        return val.matches("grad:#[0-9A-Fa-f]{6}-#[0-9A-Fa-f]{6}");
    }

    private static String roleIcon(String role, boolean hasCustomBio) {
        return switch (role) {
            case "moder" -> "\u2756";
            case "media" -> "\u25B6";
            case "player" -> hasCustomBio ? "\u2736" : "\u2726";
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
