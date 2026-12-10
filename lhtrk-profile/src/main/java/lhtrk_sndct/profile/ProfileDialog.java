package lhtrk_sndct.profile;

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import lhtrk_sndct.access.LhtrkAccessMod;
import lhtrk_sndct.afk.LhtrkAfkMod;
import net.minecraft.advancements.AdvancementHolder;
import net.minecraft.advancements.DisplayInfo;
import net.minecraft.core.Holder;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentContents;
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
    private static final int MAX_SHOWCASE = 4;
    private static final int WALL_PER_PAGE = 4;
    private static final int PICKER_PER_PAGE = 6;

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

    private enum WindowKind { MAIN, VISITOR, SUB, SMALL }

    private record ThemeSpec(
            String id,
            char glyphBase,
            boolean lightBg,
            int primaryText,
            int secondaryText,
            int mutedText,
            int onlineColor,
            int btnTextPrimary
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
            0x2B231D, // warm espresso primary text
            0x6B5D50, // warm taupe secondary text
            0x8A7A6B, // warm muted hint text
            0x1F8A4C, // readable emerald on cream
            0x2B231D  // crisp dark button text on milk buttons
    );

    private static final ThemeSpec THEME_DARK = new ThemeSpec(
            "dark", '\uE1A0', false,
            0xE6E9EF, // crisp light grey text
            0x9AA1AE, // slate secondary
            0x6E7685, // muted grey
            0x4ADE80, // neon green
            0xE6E9EF  // crisp light button text
    );

    private static final ThemeSpec THEME_BOOK = new ThemeSpec(
            "book", '\uE1C0', true,
            0x362312, // deep medieval sepia ink
            0x694E32, // aged brown ink
            0x856647, // soft parchment muted ink
            0x237A3E, // forest ink green
            0xF5E6C8  // warm gold-ivory text on dark oak RPG buttons!
    );

    private static final DateTimeFormatter DATE_SHORT =
            DateTimeFormatter.ofPattern("dd.MM.yyyy").withZone(ZoneId.of("Europe/Kyiv"));
    private static final DateTimeFormatter DATE_TIME =
            DateTimeFormatter.ofPattern("dd.MM HH:mm").withZone(ZoneId.of("Europe/Kyiv"));

    private static final String[][] THEME_OPTIONS = {
            {"dark",  "■ Темна (Сіра • Смуга Маяка)"},
            {"light", "■ Світла (Молочна • Смуга Маяка)"},
            {"book",  "■ РП Книжка (Пергамент)"}
    };

    private static final String[][] ACCENT_PALETTE = {
            {"#EF7FAA", "Рожевий (Лого Маяка)"},
            {"#00F5D4", "Бірюзовий"},
            {"#FEE440", "Золотий"},
            {"#38BDF8", "Небесний"},
            {"#4ADE80", "Смарагдовий"},
            {"#C77DFF", "Фіолетовий"},
            {"#FF5555", "Кораловий"}
    };

    private static final Map<String, String> UK_LANG = new HashMap<>();
    private static final Map<Integer, Integer> EXACT_CHAR_WIDTHS = new HashMap<>();

    static {
        // Load merged vanilla + BACAP Ukrainian translations so advancement titles have 0.0px width error
        try (InputStream in = ProfileDialog.class.getClassLoader().getResourceAsStream("lhtrk_profile_uk_ua.json")) {
            if (in != null) {
                Map<String, String> loaded = new Gson().fromJson(
                        new InputStreamReader(in, StandardCharsets.UTF_8),
                        new TypeToken<Map<String, String>>() {}.getType()
                );
                if (loaded != null) {
                    UK_LANG.putAll(loaded);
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
                0xE155, 11, 0xE156, 11, 0xE157, 11, 0xE158, 11, 0xE159, 11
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
            case "book" -> THEME_BOOK;
            default -> THEME_DARK;
        };
    }

    /**
     * Ensures the player's chosen accent color applies to ALL block headers while remaining
     * crisp and legible on warm milk ('light') and parchment ('book') backgrounds.
     */
    private static int headerAccentOf(ProfileStorage.ProfileData data, ThemeSpec theme) {
        int raw = parseColor(data.accentColor, 0xEF7FAA);
        if (!theme.lightBg()) {
            return raw;
        }
        int r = (raw >> 16) & 0xFF;
        int g = (raw >> 8) & 0xFF;
        int b = raw & 0xFF;
        double lum = (0.299 * r + 0.587 * g + 0.114 * b) / 255.0;
        if (lum > 0.48) {
            double factor = 0.46 / lum;
            r = Math.max(0, Math.min(255, (int) (r * factor)));
            g = Math.max(0, Math.min(255, (int) (g * factor)));
            b = Math.max(0, Math.min(255, (int) (b * factor)));
        }
        return (r << 16) | (g << 8) | b;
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
                String accent = tag.getStringOr("accent", target.accentColor);
                String newTheme = tag.getStringOr("theme", target.theme);
                String newAvatarUrl = tag.getStringOr("avatar_url", "").trim();

                target.bio = bio;
                if (isValidHex(accent)) target.accentColor = accent;
                if (newTheme.equals("light") || newTheme.equals("dark") || newTheme.equals("book")) {
                    target.theme = newTheme;
                }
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
        int rawAccent = parseColor(data.accentColor, 0xEF7FAA);
        int hdrAccent = headerAccentOf(data, theme);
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

        // Line 0: Pure-space anchor for Left Info Card (X=0, 156x213) + 256x256 HD Avatar (X=14) + Right Ach Showcase Card (X=162, 218x87)
        char achCardChar = showcasedAdvs.isEmpty() ? theme.cardShEmpty() : theme.cardShFull();
        rows[0] = buildTopAnchorLine(theme.cardInfo(), achCardChar, avatarLayers);

        // Line 1: Right Card 1 Header ("шапка") -> Вітрина досягнень (in accent color!)
        rows[1] = rightLeftLine(RIGHT_HDR_X,
                iconPrefix(ICON_TROPHY)
                        .append(styledText(" Вітрина досягнень ", theme, hdrAccent, true, false))
                        .append(styledText("(" + showcasedAdvs.size() + "/" + MAX_SHOWCASE + ")", theme, theme.secondaryText(), false, false)));
        rows[2] = blankGridLine();

        // Lines 3..8: Right Card 1 Body (Left column occupied by 256x256 avatar)
        if (showcasedAdvs.isEmpty()) {
            String l1 = isOwner ? "Порожньо — обери ачівки" : "Немає виставлених досягнень";
            rows[3] = rightCenteredLine(styledText(l1, theme, theme.mutedText(), false, true));
            rows[4] = isOwner
                    ? rightCenteredLine(styledText("кнопкою «Вітрина ачівок»", theme, theme.mutedText(), false, true))
                    : blankGridLine();
            rows[5] = blankGridLine();
            rows[6] = blankGridLine();
            rows[7] = blankGridLine();
            rows[8] = blankGridLine();
        } else {
            rows[3] = blankGridLine();
            rows[4] = rightCenteredLine(buildShowcaseAdvRow(showcasedAdvs, 0, Math.min(2, showcasedAdvs.size()), theme));
            rows[5] = blankGridLine();
            rows[6] = showcasedAdvs.size() > 2
                    ? rightCenteredLine(buildShowcaseAdvRow(showcasedAdvs, 2, showcasedAdvs.size(), theme))
                    : blankGridLine();
            rows[7] = blankGridLine();
            rows[8] = blankGridLine();
        }
        rows[9] = blankGridLine(); // 6px gap between Right Card 1 and Right Card 2

        // Line 10: Pure-space anchor for Right Card 2 (Вітрина бейджів, X=162, 218x84)
        char badgeCardChar = showcasedBadges.isEmpty() ? theme.cardShEmpty() : theme.cardShFull();
        rows[10] = rightCardAnchorLine(badgeCardChar);

        // Line 11: Right Card 2 Header ("шапка") -> Вітрина бейджів (in accent color!)
        rows[11] = rightLeftLine(RIGHT_HDR_X,
                iconPrefix(ICON_MEDAL)
                        .append(styledText(" Вітрина бейджів ", theme, hdrAccent, true, false))
                        .append(styledText("(" + showcasedBadges.size() + "/" + MAX_SHOWCASE + ")", theme, theme.secondaryText(), false, false)));
        rows[12] = blankGridLine();

        // Lines 13..15: Right Card 2 upper body (Left column finishes avatar at Y=138 + 6px air)
        if (showcasedBadges.isEmpty()) {
            if (isOwner && !data.customBadges.isEmpty()) {
                rows[13] = rightCenteredLine(styledText("Обери видані бейджі", theme, theme.mutedText(), false, true));
                rows[14] = rightCenteredLine(styledText("кнопкою «Вітрина бейджів»", theme, theme.mutedText(), false, true));
            } else {
                rows[13] = rightCenteredLine(styledText("Особливі бейджі ще не отримано", theme, theme.mutedText(), false, true));
                rows[14] = blankGridLine();
            }
            rows[15] = blankGridLine();
        } else {
            rows[13] = blankGridLine();
            rows[14] = rightCenteredLine(buildShowcaseBadgeRow(showcasedBadges, 0, Math.min(2, showcasedBadges.size()), theme));
            rows[15] = blankGridLine();
        }

        // Line 16: Left Player Name (below 256x256 avatar!) + Right Card 2 lower row
        String displayName = trimToPixels(data.name, 134, true);
        MutableComponent leftName = styledText(displayName, theme, hdrAccent, true, false);
        if (data.title != null && !data.title.isEmpty()) {
            int remPx = 136 - exactPixelWidth(leftName) - 8;
            if (remPx >= 24) {
                leftName.append(styledText(" «" + trimToPixels(data.title, remPx, false) + "»",
                        theme, theme.lightBg() ? 0x9A6B16 : 0xFEE440, false, false));
            }
        }
        MutableComponent rightLine16 = (!showcasedBadges.isEmpty() && showcasedBadges.size() > 2)
                ? buildShowcaseBadgeRow(showcasedBadges, 2, showcasedBadges.size(), theme)
                : null;
        rows[16] = twoColLineRightCentered(LEFT_PAD, leftName, rightLine16);

        // Line 17: Left Online Status & World
        MutableComponent leftStatus = Component.empty();
        if (targetOnline != null) {
            if (LhtrkAfkMod.isAfk(targetOnline)) {
                leftStatus.append(styledText("● AFK", theme, theme.secondaryText(), false, false));
            } else {
                leftStatus.append(styledText("● У грі", theme, theme.onlineColor(), false, false));
            }
            String wLbl = worldLabel(targetOnline.level().dimension().identifier().toString());
            leftStatus.append(styledText(" • " + trimToPixels(wLbl, 84, false), theme, theme.secondaryText(), false, false));
        } else {
            leftStatus.append(styledText("○ Офлайн", theme, theme.mutedText(), false, false));
            if (data.lastSeenMs > 0) {
                leftStatus.append(styledText(" • " + DATE_TIME.format(Instant.ofEpochMilli(data.lastSeenMs)), theme, theme.mutedText(), false, false));
            }
        }
        rows[17] = twoColLine(LEFT_PAD, leftStatus, RIGHT_HDR_X, null);

        // Line 18: Left Role Badge
        MutableComponent leftRole = iconPrefix(roleIcon(data.stats.role))
                .append(styledText(" " + roleText(data.stats.role), theme, roleColor(data.stats.role, theme), false, false));
        rows[18] = twoColLine(LEFT_PAD, leftRole, RIGHT_HDR_X, null);

        // Line 19: Left Playtime
        MutableComponent leftTime = iconPrefix("\u231A")
                .append(styledText(" " + formatMinutes(data.stats.playTimeMinutes),
                        theme, theme.lightBg() ? 0x8F5E0A : 0xFEE440, false, false));
        rows[19] = twoColLine(LEFT_PAD, leftTime, RIGHT_HDR_X, null);

        // Line 20: Right Card 3 (Стіна профілю, X=162, 218x114) overlay + Left Advancements (clean text only, no bar!)
        MutableComponent leftAdv = iconPrefix(ICON_STAR)
                .append(styledText(" " + data.stats.advancements + " ачівок", theme, theme.lightBg() ? 0xB83B6A : 0xEF7FAA, false, false));
        rows[20] = rightCardOverlayWithLeft(theme.cardWall(), LEFT_PAD, leftAdv);

        // Line 21: Left First Joined Date + Right Card 3 Header ("шапка": Стіна профілю strictly aligned left!)
        MutableComponent leftJoined = data.firstJoinedMs > 0
                ? styledText("На Маяку з " + DATE_SHORT.format(Instant.ofEpochMilli(data.firstJoinedMs)), theme, theme.mutedText(), false, false)
                : null;
        MutableComponent wallHdr = iconPrefix(ICON_WALL)
                .append(styledText(" Стіна профілю ", theme, hdrAccent, true, false))
                .append(styledText("(" + data.wall.size() + ")", theme, theme.secondaryText(), false, false));
        rows[21] = twoColLine(LEFT_PAD, leftJoined, RIGHT_HDR_X, wallHdr);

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
                wallTop[i] = styledText(auth, theme, hdrAccent, true, false)
                        .append(styledText(" • " + DATE_TIME.format(Instant.ofEpochMilli(c.timestampMs)), theme, theme.mutedText(), false, false));
                wallBot[i] = styledText("«" + trimToPixels(c.text, 160, false) + "»", theme, theme.primaryText(), false, false);
            }
        }

        // Line 22: Bottom padding inside Left Card 1 + Right Wall Mini-Avatar #1 (drawn at Y=208..228 inside Box #1!)
        rows[22] = withWallMiniAvatar(blankGridLine(), wallAvatars[0]);

        // Line 23: Left 6px gap + Right Wall Comment #1 top
        rows[23] = twoColLine(LEFT_PAD, null, RIGHT_NOTE_X, wallTop[0]);

        // Line 24: Left Card 2 (Про себе, X=0, 156x78) overlay + Right Wall Comment #1 bottom
        rows[24] = leftCardOverlayWithRight(theme.cardBio(), RIGHT_NOTE_X, wallBot[0]);

        // Line 25: Left Card 2 Header ("шапка": Про себе) + Right Wall Mini-Avatar #2 (drawn at Y=235..255 inside Box #2!)
        MutableComponent bioHdr = iconPrefix(ICON_BIO)
                .append(styledText(" Про себе", theme, hdrAccent, true, false));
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

        // Bottom Action Buttons (189 + 2 + 189 = 380px exact width!)
        int bCol = theme.btnTextPrimary();
        List<ActionButton> actions = new ArrayList<>();
        actions.add(styledBtn189(theme, ICON_STATS, "Статистика", bCol, "stats", targetTag(data.uuid)));
        actions.add(styledBtn189(theme, ICON_WALL, "Стіна (" + data.wall.size() + ")", bCol, "wall", targetTag(data.uuid)));
        actions.add(styledBtn189(theme, ICON_PEN, "Написати на стіні", bCol, "wall_write", targetTag(data.uuid)));

        if (isOwner) {
            actions.add(styledBtn189(theme, ICON_TROPHY, "Вітрина ачівок", bCol, "showcase", targetTag(data.uuid)));
            actions.add(styledBtn189(theme, ICON_MEDAL, "Вітрина бейджів", bCol, "badges_picker", targetTag(data.uuid)));
            actions.add(styledBtn189(theme, ICON_GEAR, "Редагувати профіль", bCol, "edit", targetTag(data.uuid)));
        } else if (isStaff) {
            actions.add(styledBtn189(theme, ICON_GEAR, "Очистити біо", 0xFF5555, "mod_clearbio", targetTag(data.uuid)));
        }

        WindowKind mainKind = isOwner ? WindowKind.MAIN : WindowKind.VISITOR;
        MutableComponent cleanTitle = iconPrefix(ICON_PROFILE)
                .append(styledText(" Профіль • " + data.name, theme, hdrAccent, true, false));
        showDialog(viewer, withOuterWindow(cleanTitle, theme, mainKind), body, List.of(), actions, 2, styledCloseBtn189(theme));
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

    private static MutableComponent buildShowcaseAdvRow(List<AdvancementHolder> list, int from, int to, ThemeSpec theme) {
        MutableComponent row = Component.empty();
        int count = to - from;
        int maxPillTextPx = count >= 2 ? 78 : 178;
        for (int i = from; i < to; i++) {
            if (i > from) row.append(Component.literal("  "));
            DisplayInfo disp = list.get(i).value().display().get();
            int color = switch (disp.type()) {
                case CHALLENGE -> theme.lightBg() ? 0x7E22CE : 0xC77DFF;
                case GOAL -> theme.lightBg() ? 0x0369A1 : 0x38BDF8;
                case TASK -> theme.lightBg() ? 0x15803D : 0x4ADE80;
            };
            String mark = switch (disp.type()) {
                case CHALLENGE -> "★ ";
                case GOAL -> "◆ ";
                case TASK -> "▸ ";
            };
            String ukTitle = resolveUkrainian(disp.title());
            String ukDesc = resolveUkrainian(disp.description());
            String shown = trimToPixels(ukTitle, maxPillTextPx, true);
            Component hover = Component.literal(ukTitle).withStyle(s -> s.withColor(color).withBold(true))
                    .append(Component.literal("\n" + ukDesc).withColor(0xCBD5E1));
            Style pillStyle = Style.EMPTY.withColor(color).withBold(true).withHoverEvent(new HoverEvent.ShowText(hover));
            if (theme.lightBg()) pillStyle = pillStyle.withoutShadow();
            MutableComponent pill = Component.literal("[" + mark + shown + "]").setStyle(pillStyle);
            row.append(pill);
        }
        return row;
    }

    private static MutableComponent buildShowcaseBadgeRow(List<ProfileStorage.BadgeDef> list, int from, int to, ThemeSpec theme) {
        MutableComponent row = Component.empty();
        int count = to - from;
        int maxBadgePx = count >= 2 ? 86 : 186;
        for (int i = from; i < to; i++) {
            if (i > from) row.append(Component.literal("  "));
            ProfileStorage.BadgeDef b = list.get(i);
            int rawCol = parseColor(b.color, 0xFEE440);
            int color = theme.lightBg() ? clampForLightBg(rawCol) : rawCol;
            String cleanName = stripUnsupportedEmoji(b.name);
            String shown = trimToPixels(cleanName, maxBadgePx, true);
            Component hover = Component.literal(b.name).withStyle(s -> s.withColor(rawCol).withBold(true))
                    .append(Component.literal("\n" + b.description).withColor(0xCBD5E1));
            Style pillStyle = Style.EMPTY.withColor(color).withBold(true).withHoverEvent(new HoverEvent.ShowText(hover));
            if (theme.lightBg()) pillStyle = pillStyle.withoutShadow();
            MutableComponent pill = Component.literal("[" + shown + "]").setStyle(pillStyle);
            row.append(pill);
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
        int dx = (titleW + 30) / 2 - OUTER_WIN_HALF; // 404 / 2 = 202
        int pairAdv = 405; // 203 - 1 + 203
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

    private static void openStatsDialog(ServerPlayer viewer, ProfileStorage.ProfileData data) {
        ThemeSpec theme = themeOf(data);
        int hdrAccent = headerAccentOf(data, theme);
        ProfileStorage.StatsSnapshot s = data.stats;

        List<MutableComponent> lines = new ArrayList<>();
        lines.add(subLeftLine(iconPrefix("\u231A").append(Component.literal(" Награний час (без AFK)").withStyle(st -> st.withColor(hdrAccent).withBold(true)))));
        lines.add(subLeftLine(Component.literal("   " + formatMinutes(s.playTimeMinutes)).withColor(theme.primaryText())));
        lines.add(blankGridLine());

        lines.add(subLeftLine(iconPrefix(ICON_STAR).append(Component.literal(" Досягнення").withStyle(st -> st.withColor(hdrAccent).withBold(true)))));
        lines.add(subLeftLine(Component.literal("   Виконано: " + s.advancements + " / " + Math.max(s.advancements, s.totalAdvancements)).withColor(theme.primaryText())));
        lines.add(blankGridLine());

        lines.add(subLeftLine(iconPrefix(ICON_STATS).append(Component.literal(" Будівництво та видобуток").withStyle(st -> st.withColor(hdrAccent).withBold(true)))));
        lines.add(subLeftLine(Component.literal("   Зламано: " + formatNum(s.blocksBroken) + "  •  Поставлено: " + formatNum(s.blocksPlaced)).withColor(theme.primaryText())));
        lines.add(blankGridLine());

        lines.add(subLeftLine(iconPrefix("\u2600").append(Component.literal(" Подорожі світами").withStyle(st -> st.withColor(hdrAccent).withBold(true)))));
        lines.add(subLeftLine(Component.literal("   Пішки/біг: " + formatKm(s.walkMeters) + "  •  На елітрах: " + formatKm(s.elytraMeters)).withColor(theme.primaryText())));
        lines.add(blankGridLine());

        lines.add(subLeftLine(iconPrefix(ICON_TROPHY).append(Component.literal(" Бій та знахідки").withStyle(st -> st.withColor(hdrAccent).withBold(true)))));
        lines.add(subLeftLine(Component.literal("   Мобів: " + formatNum(s.mobKills) + "  •  Смертей: " + formatNum(s.deaths) + "  •  Алмази: " + formatNum(s.diamondsMined) + "  •  Уламки: " + formatNum(s.debrisMined)).withColor(theme.primaryText())));

        MutableComponent unified = Component.empty();
        for (int i = 0; i < lines.size(); i++) {
            if (i > 0) unified.append(Component.literal("\n"));
            unified.append(lines.get(i));
        }

        List<ActionButton> actions = new ArrayList<>();
        actions.add(styledBtn150(theme, "", "← Назад до профілю", theme.btnTextPrimary(), "open", targetTag(data.uuid)));

        MutableComponent title = iconPrefix(ICON_STATS).append(Component.literal(" Статистика • " + data.name).withStyle(st -> st.withColor(hdrAccent).withBold(true)));
        showDialog(viewer, withOuterWindow(title, theme, WindowKind.SUB), List.of(new PlainMessage(unified, UNIFIED_WIDGET_WIDTH)), List.of(), actions, 2, styledCloseBtn(theme));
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
        actions.add(styledBtn150(theme, "", "← Назад до профілю", theme.btnTextPrimary(), "open", targetTag(data.uuid)));

        MutableComponent title = iconPrefix(ICON_MEDAL).append(Component.literal(" Вітрина бейджів").withStyle(st -> st.withColor(hdrAccent).withBold(true)));
        showDialog(viewer, withOuterWindow(title, theme, granted.isEmpty() ? WindowKind.SMALL : WindowKind.SUB), body, List.of(), actions, 2, styledCloseBtn(theme));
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
        actions.add(styledBtn150(theme, "", "← Назад", theme.btnTextPrimary(), "open", targetTag(data.uuid)));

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
            actions.add(styledBtn150(theme, "", "◀ Попередня", theme.btnTextPrimary(), "wall", prev));
        }
        if (safePage + 1 < totalPages) {
            CompoundTag next = targetTag(data.uuid);
            next.putInt("page", safePage + 1);
            actions.add(styledBtn150(theme, "", "Наступна ▶", theme.btnTextPrimary(), "wall", next));
        }

        MutableComponent title = iconPrefix(ICON_WALL).append(Component.literal(" Стіна • " + data.name + " (" + (safePage + 1) + "/" + totalPages + ")")
                .withStyle(st -> st.withColor(hdrAccent).withBold(true)));
        showDialog(viewer, withOuterWindow(title, theme, total == 0 ? WindowKind.SMALL : WindowKind.SUB), body, List.of(), actions, 2, styledCloseBtn(theme));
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
                styledBtn150(theme, ICON_PEN, "Надіслати", theme.btnTextPrimary(), "wall_submit", targetTag(data.uuid)),
                styledBtn150(theme, "", "← Назад", theme.btnTextPrimary(), "wall", targetTag(data.uuid))
        );
        MutableComponent title = iconPrefix(ICON_PEN).append(Component.literal(" Коментар для " + data.name).withStyle(st -> st.withColor(hdrAccent).withBold(true)));
        showDialog(viewer, withOuterWindow(title, theme, WindowKind.SMALL), body, inputs, actions, 2, styledCloseBtn(theme));
    }

    private static void openEditProfileDialog(ServerPlayer viewer, ProfileStorage.ProfileData data) {
        ThemeSpec theme = themeOf(data);
        int hdrAccent = headerAccentOf(data, theme);

        String currentBio = data.bio != null ? data.bio : "";
        if (currentBio.length() > 200) currentBio = currentBio.substring(0, 200);
        String currentAvatarUrl = data.avatarUrl != null ? data.avatarUrl : "";
        if (currentAvatarUrl.length() > 256) currentAvatarUrl = currentAvatarUrl.substring(0, 256);

        List<SingleOptionInput.Entry> themeEntries = new ArrayList<>();
        String curThemeId = data.theme != null ? data.theme : "dark";
        for (String[] pair : THEME_OPTIONS) {
            boolean init = pair[0].equalsIgnoreCase(curThemeId);
            int optCol = switch (pair[0]) {
                case "light" -> 0xF5EEE4;
                case "book" -> 0xDFCBA5;
                default -> 0x9AA1AE;
            };
            themeEntries.add(new SingleOptionInput.Entry(pair[0], Optional.of(Component.literal(pair[1]).withColor(optCol)), init));
        }

        List<SingleOptionInput.Entry> colorEntries = new ArrayList<>();
        boolean matchedColor = false;
        for (String[] pair : ACCENT_PALETTE) {
            boolean init = pair[0].equalsIgnoreCase(data.accentColor);
            if (init) matchedColor = true;
            colorEntries.add(new SingleOptionInput.Entry(pair[0], Optional.of(Component.literal("■ " + pair[1]).withColor(parseColor(pair[0], 0xEF7FAA))), init));
        }
        if (!matchedColor && !colorEntries.isEmpty()) {
            SingleOptionInput.Entry first = colorEntries.get(0);
            colorEntries.set(0, new SingleOptionInput.Entry(first.id(), first.display(), true));
        }

        List<Input> inputs = List.of(
                new Input("bio", new TextInput(
                        310,
                        Component.literal("Біо / Про себе (до 200 символів)").withColor(hdrAccent),
                        true,
                        currentBio,
                        200,
                        Optional.of(new TextInput.MultilineOptions(Optional.of(3), Optional.of(52)))
                )),
                new Input("avatar_url", new TextInput(
                        310,
                        Component.literal("URL аватарки 256×256 (https://... .png/.jpg, пусто = скін)").withColor(hdrAccent),
                        true,
                        currentAvatarUrl,
                        256,
                        Optional.empty()
                )),
                new Input("theme", new SingleOptionInput(
                        310,
                        themeEntries,
                        Component.literal("Тема профілю").withColor(hdrAccent),
                        true
                )),
                new Input("accent", new SingleOptionInput(
                        310,
                        colorEntries,
                        Component.literal("Колір заголовків (акцент)").withColor(hdrAccent),
                        true
                ))
        );

        List<ActionButton> actions = List.of(
                styledBtn150(theme, ICON_GEAR, "Зберегти", theme.btnTextPrimary(), "edit_save", targetTag(data.uuid)),
                styledBtn150(theme, "", "← Назад", theme.btnTextPrimary(), "open", targetTag(data.uuid))
        );
        MutableComponent title = iconPrefix(ICON_GEAR).append(Component.literal(" Редагування профілю").withStyle(st -> st.withColor(hdrAccent).withBold(true)));
        showDialog(viewer, withOuterWindow(title, theme, WindowKind.SUB), List.of(), inputs, actions, 2, styledCloseBtn(theme));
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
        CompoundTag searchTag = targetTag(data.uuid);
        searchTag.putInt("page", 0);
        actions.add(styledBtn150(theme, ICON_TROPHY, "Шукати", theme.btnTextPrimary(), "showcase", searchTag));
        actions.add(styledBtn150(theme, "", "← Назад", theme.btnTextPrimary(), "open", targetTag(data.uuid)));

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

        if (safePage > 0) {
            CompoundTag prev = targetTag(data.uuid);
            prev.putInt("page", safePage - 1);
            prev.putString("filter", filter != null ? filter : "");
            actions.add(styledBtn150(theme, "", "◀ Попередня", theme.btnTextPrimary(), "showcase", prev));
        }
        if (safePage + 1 < totalPages) {
            CompoundTag next = targetTag(data.uuid);
            next.putInt("page", safePage + 1);
            next.putString("filter", filter != null ? filter : "");
            actions.add(styledBtn150(theme, "", "Наступна ▶", theme.btnTextPrimary(), "showcase", next));
        }
        if (!data.showcaseAdvancements.isEmpty()) {
            int delCol = (theme == THEME_LIGHT) ? 0xB91C1C : 0xFF6B6B;
            actions.add(styledBtn150(theme, ICON_CLOSE, "Очистити", delCol, "showcase_clear", targetTag(data.uuid)));
        }

        MutableComponent title = iconPrefix(ICON_TROPHY).append(Component.literal(" Вітрина ачівок (" + (safePage + 1) + "/" + totalPages + ")")
                .withStyle(st -> st.withColor(hdrAccent).withBold(true)));
        showDialog(viewer, withOuterWindow(title, theme, WindowKind.SUB), body, inputs, actions, 2, styledCloseBtn(theme));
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
        } else if (data.customBadges != null) {
            for (String id : data.customBadges) {
                if (list.size() >= MAX_SHOWCASE) break;
                ProfileStorage.BadgeDef def = ProfileStorage.getBadge(id);
                if (def != null) list.add(def);
            }
        }
        return list;
    }

    private static int exactPixelWidth(Component comp) {
        final int[] total = {0};
        comp.visit((style, text) -> {
            boolean bold = style.isBold();
            for (int i = 0; i < text.length(); i++) {
                int cp = text.charAt(i);
                if (cp == BAR_SEG) {
                    total[0] += 2;
                    continue;
                }
                if (cp == 0xE130) {
                    total[0] -= 1;
                    continue;
                }
                if (cp >= 0xE000 && cp <= 0xF8FF && (cp < 0xE150 || cp > 0xE159)) continue;
                int w = EXACT_CHAR_WIDTHS.getOrDefault(cp, 6);
                boolean isIcon = (cp >= 0xE150 && cp <= 0xE159)
                        || cp == 0x2600 || cp == 0x2618 || cp == 0x2668 || cp == 0x2727
                        || cp == 0x2756 || cp == 0x2726 || cp == 0x25B6 || cp == 0x25C9
                        || cp == 0x25C7 || cp == 0x263E || cp == 0x26A0 || cp == 0x231A;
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

    private static boolean isValidHex(String hex) {
        return hex != null && hex.matches("#[0-9A-Fa-f]{6}");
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
