package lhtrk_sndct.zones;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import lhtrk_sndct.access.LhtrkAccessMod;
import lhtrk_sndct.core.LhtrkText;
import net.minecraft.core.Holder;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.FontDescription;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.resources.Identifier;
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
import net.minecraft.server.dialog.input.TextInput;
import net.minecraft.server.level.ServerPlayer;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Native Minecraft 26.3 Dialog UI for Regions v3 ({@code /region}, {@code /регіон}, {@code /reg}).
 *
 * <p>Reads the viewer's chosen Profile theme ({@code dark}, {@code mayak_light}, {@code light},
 * {@code midnight}, {@code book}, {@code grimoire}), accent color, and {@code boldHeaders} setting
 * directly from {@code config/lhtrk_profiles/<uuid>.json} so the Region UI visually matches the
 * player's Profile theme without creating a circular module dependency.
 *
 * <p>Provides:
 * <ul>
 *   <li>Main Region Hub with live 2D {@code 32×32} cell mini-map and quick actions.</li>
 *   <li>3-step Region Creation Wizard: Name &rarr; 10 Core Styles (combinable 1&ndash;3 or custom style + description) &rarr; Access Type (Open / Closed / Private Base).</li>
 *   <li>Dedicated Cell Expansion Map ({@code 13×7} grid) with Claim / Unclaim / 3D Particle Preview.</li>
 *   <li>Style editor, Settings (rename, access type, purpose), Members manager (up to 5), and Delete confirmation.</li>
 * </ul>
 */
public final class RegionDialog {
    private static final String NS = "lhtrk_zones";
    private static final int GRID_WIDTH = 380;
    private static final int CARD_PAD = 12;
    private static final int UNIFIED_WIDGET_WIDTH = 430;
    private static final int SUB_AV_X = 7;
    private static final int SUB_TEXT_X = 38;

    // PUA icons from mayak:profile_ui resource pack
    private static final String ICON_BACK = "\uE140";
    private static final String ICON_NEXT = "\uE142";
    private static final String ICON_SAVE = "\uE143";
    private static final String ICON_REFRESH = "\uE148";
    private static final String ICON_TRASH = "\uE14A";
    private static final String ICON_ADD_FRIEND = "\uE14B";
    private static final String ICON_REGION = "\uE14E";
    private static final String ICON_PEN = "\uE155";
    private static final String ICON_GEAR = "\uE156";
    private static final String ICON_CLOSE = "\uE157";
    private static final String ICON_STAR = "\uE158";
    private static final String ICON_FRIENDS = "\uE179";

    // Monospace 16x16 -> 8x8 GUI px (exact 9px pitch!) map cell squares (atlas_map_cells.png).
    // Easily swappable for custom Nano Banana icons without changing any Java layout code!
    private static final String MAP_CELL_FREE   = "\uE240";
    private static final String MAP_CELL_OWN    = "\uE241";
    private static final String MAP_CELL_SLOT   = "\uE242";
    private static final String MAP_CELL_OTHER  = "\uE243";
    private static final String MAP_CELL_BUFFER = "\uE244";
    private static final String MAP_CELL_PLAYER = "\uE245";
    private static final String MAP_CELL_CURSOR = "\uE246";

    private static final int MAP_CARD_W = 228;
    private static final int LEGEND_CARD_X = 236; // 228 + 8px gap
    private static final int LEGEND_CARD_W = 144; // 236 + 144 = 380px exact!

    private static final FontDescription FONT_PROFILE_UI =
            new FontDescription.Resource(Identifier.fromNamespaceAndPath("mayak", "profile_ui"));
    private static final FontDescription FONT_HEADER_SANS =
            new FontDescription.Resource(Identifier.fromNamespaceAndPath("mayak", "header"));
    private static final FontDescription FONT_HEADER_BOOK =
            new FontDescription.Resource(Identifier.fromNamespaceAndPath("mayak", "book_header"));

    private static final DateTimeFormatter DATE_SHORT =
            DateTimeFormatter.ofPattern("dd.MM.yyyy").withZone(ZoneId.of("Europe/Kyiv"));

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
            int rpbioRW,
            FontDescription headerFont
    ) {
        char winMainTl()  { return (char) (glyphBase + 0); }
        char winMainTr()  { return (char) (glyphBase + 1); }
        char winMainBl()  { return (char) (glyphBase + 2); }
        char winMainBr()  { return (char) (glyphBase + 3); }
        char cardRpBioL() { return (char) (glyphBase + 4); }
        char cardRpBioR() { return (char) (glyphBase + 5); }
        char cardListL()  { return (char) (glyphBase + 6); }
        char cardListR()  { return (char) (glyphBase + 7); }
        char cardGuideL() { return (char) (glyphBase + 10); }
        char cardGuideR() { return (char) (glyphBase + 11); }
        char hdrBarL()    { return (char) (glyphBase + 12); }
        char hdrBarR()    { return (char) (glyphBase + 13); }
        String btn189()      { return String.valueOf((char) (glyphBase + 19)); }
        String btn150()      { return String.valueOf((char) (glyphBase + 20)); }
        char cardRegMap()    { return (char) (glyphBase + 24); }
        char cardRegLegend() { return (char) (glyphBase + 25); }
        char cardRegDescL()  { return (char) (glyphBase + 26); }
        char cardRegDescR()  { return (char) (glyphBase + 27); }
    }

    private static final ThemeSpec THEME_MAYAK_LIGHT = new ThemeSpec(
            "mayak_light", '\uE220', true,
            0x181A1F, 0x555B66, 0x7A8290, 0x15803D, 0x181A1F,
            202, 191, FONT_HEADER_SANS
    );
    private static final ThemeSpec THEME_MONO_DARK = new ThemeSpec(
            "mono_dark", '\uE260', false,
            0xEAECEF, 0xA0A6B2, 0x6E7582, 0x4ADE80, 0xEAECEF,
            202, 191, FONT_HEADER_SANS
    );
    private static final ThemeSpec THEME_BOOK = new ThemeSpec(
            "book", '\uE1C0', true,
            0x362312, 0x694E32, 0x856647, 0x237A3E, 0xF5E6C8,
            240, 197, FONT_HEADER_BOOK
    );
    private static final ThemeSpec THEME_GRIMOIRE = new ThemeSpec(
            "grimoire", '\uE200', false,
            0xF2E7D3, 0xC4A8E0, 0x8A72A8, 0x5EEAD4, 0xF5E6C8,
            232, 198, FONT_HEADER_BOOK
    );

    private record ViewerStyle(ThemeSpec theme, int accentRgb, boolean boldHeaders) {}

    private static final class WizardDraft {
        String name = "";
        final List<String> selectedStyles = new ArrayList<>();
        String customStyleName = "";
        String customStyleDesc = "";
        boolean editingExisting = false;
    }

    private static final Map<UUID, WizardDraft> DRAFTS = new ConcurrentHashMap<>();
    private static final Map<UUID, RegionGrid.GridCell> MAP_CURSORS = new ConcurrentHashMap<>();
    private static final Map<UUID, Boolean> EXPAND_MODE = new ConcurrentHashMap<>();

    private RegionDialog() {
    }

    // ==================== PUBLIC ENTRY POINTS ====================

    public static void openMain(ServerPlayer viewer) {
        EXPAND_MODE.remove(viewer.getUUID());
        openMain(viewer, null, false);
    }

    /**
     * OP-only UI inspection helper: opens any Region dialog screen directly for automated live screenshot QA.
     */
    public static boolean openTourScreen(ServerPlayer viewer, String screen) {
        if (screen == null) return false;
        switch (screen.toLowerCase(Locale.ROOT)) {
            case "main" -> {
                EXPAND_MODE.remove(viewer.getUUID());
                openMain(viewer, null, false);
            }
            case "main_empty" -> {
                EXPAND_MODE.remove(viewer.getUUID());
                openNoRegionMain(viewer, null, false);
            }
            case "expand" -> {
                EXPAND_MODE.put(viewer.getUUID(), true);
                openMain(viewer, null, false);
            }
            case "step1" -> openCreateStep1(viewer, null);
            case "step2" -> {
                WizardDraft d = DRAFTS.computeIfAbsent(viewer.getUUID(), k -> new WizardDraft());
                if (d.name == null || d.name.isBlank()) d.name = "Тестовий Регіон";
                openStylePicker(viewer, null);
            }
            case "step3" -> {
                WizardDraft d = DRAFTS.computeIfAbsent(viewer.getUUID(), k -> new WizardDraft());
                if (d.name == null || d.name.isBlank()) d.name = "Тестовий Регіон";
                openCreateStep3(viewer, 0, null);
            }
            case "settings" -> openSettings(viewer, null, false);
            case "purpose_picker" -> openPurposePicker(viewer, 0, null);
            case "members" -> openMembers(viewer, null, false);
            case "delete_confirm" -> openDeleteConfirm(viewer);
            default -> {
                return false;
            }
        }
        return true;
    }

    public static void openCreateWithPrefilledName(ServerPlayer viewer, String rawName) {
        WizardDraft draft = new WizardDraft();
        draft.name = sanitizeLine(rawName, 32);
        draft.editingExisting = false;
        DRAFTS.put(viewer.getUUID(), draft);
        if (draft.name.length() >= 2) {
            openStylePicker(viewer, null);
        } else {
            openCreateStep1(viewer, null);
        }
    }

    public static void handleAction(ServerPlayer viewer, String path, CompoundTag tag) {
        if (viewer == null || path == null) return;
        switch (path) {
            case "main" -> {
                MAP_CURSORS.remove(viewer.getUUID());
                EXPAND_MODE.remove(viewer.getUUID());
                openMain(viewer, null, false);
            }
            case "expand_toggle" -> {
                boolean nowOn = !Boolean.TRUE.equals(EXPAND_MODE.get(viewer.getUUID()));
                EXPAND_MODE.put(viewer.getUUID(), nowOn);
                if (!nowOn) MAP_CURSORS.remove(viewer.getUUID());
                openMain(viewer, null, false);
            }
            case "restore_expired" -> {
                String err = LhtrkZonesMod.restoreExpiredZone(viewer);
                openMain(viewer, err != null ? err : "✦ Регіон відновлено на попередньому місці!", err != null);
            }
            case "cell_map" -> {
                EXPAND_MODE.put(viewer.getUUID(), true);
                openMain(viewer, null, false);
            }
            case "cursor_move" -> {
                LhtrkZonesMod.ZoneEntry zone = LhtrkZonesMod.findPrimaryOwnZone(viewer.getUUID());
                List<RegionGrid.GridCell> slots = getValidClaimableSlots(zone);
                if (slots.isEmpty()) {
                    openMain(viewer, "Немає доступних вільних слотів для розширення.", true);
                    return;
                }
                RegionGrid.GridCell cur = resolveCursor(viewer, zone);
                int dx = tag.getIntOr("dx", 0);
                int dz = tag.getIntOr("dz", 0);
                RegionGrid.GridCell next = findSlotInDirection(cur, slots, dx, dz);
                if (next != null) {
                    MAP_CURSORS.put(viewer.getUUID(), next);
                }
                EXPAND_MODE.put(viewer.getUUID(), true);
                openMain(viewer, null, false);
            }
            case "preview", "preview_15s" -> {
                LhtrkZonesMod.startRegionPreview(viewer, 15);
                openBorderMenu(viewer, "✦ Межі регіону підсвічено на 15 сек!", false);
            }
            case "preview_perm_toggle" -> {
                boolean on = LhtrkZonesMod.toggleOwnBorderPermanent(viewer);
                openBorderMenu(viewer, on ? "✦ Постійні променеві межі УВІМКНЕНО!" : "◇ Постійні межі вимкнено.", false);
            }
            case "preview_map" -> {
                LhtrkZonesMod.startRegionPreview(viewer, 15);
                openMain(viewer, "✦ Межі регіону підсвічено на 15 сек!", false);
            }
            case "claim_cell" -> {
                LhtrkZonesMod.ZoneEntry zone = LhtrkZonesMod.findPrimaryOwnZone(viewer.getUUID());
                RegionGrid.GridCell target = resolveCursor(viewer, zone);
                if (target == null) {
                    openMain(viewer, "Немає доступних вільних слотів для захоплення.", true);
                    return;
                }
                String err = LhtrkZonesMod.claimCellAt(viewer, target);
                if (err != null) {
                    openMain(viewer, err, true);
                } else {
                    LhtrkZonesMod.ZoneEntry updated = LhtrkZonesMod.findPrimaryOwnZone(viewer.getUUID());
                    List<RegionGrid.GridCell> nextSlots = getValidClaimableSlots(updated);
                    if (!nextSlots.isEmpty()) {
                        RegionGrid.GridCell nearest = nextSlots.get(0);
                        int bestD = Integer.MAX_VALUE;
                        for (RegionGrid.GridCell s : nextSlots) {
                            int d = Math.abs(s.gx - target.gx) + Math.abs(s.gz - target.gz);
                            if (d < bestD) { bestD = d; nearest = s; }
                        }
                        MAP_CURSORS.put(viewer.getUUID(), nearest);
                    } else {
                        MAP_CURSORS.remove(viewer.getUUID());
                    }
                    EXPAND_MODE.put(viewer.getUUID(), true);
                    openMain(viewer, "✦ Клітинку [" + target.gx + ", " + target.gz + "] додано!", false);
                }
            }
            case "unclaim_cell" -> {
                String err = LhtrkZonesMod.unclaimCellAtPlayer(viewer);
                if (err != null) {
                    openMain(viewer, err, true);
                } else {
                    MAP_CURSORS.remove(viewer.getUUID());
                    openMain(viewer, "◇ Поточну клітинку прибрано з регіону.", false);
                }
            }
            case "create_step1" -> {
                WizardDraft d = DRAFTS.computeIfAbsent(viewer.getUUID(), k -> new WizardDraft());
                d.editingExisting = false;
                openCreateStep1(viewer, null);
            }
            case "create_step1_next" -> {
                WizardDraft d = DRAFTS.computeIfAbsent(viewer.getUUID(), k -> new WizardDraft());
                d.editingExisting = false;
                String inputName = sanitizeLine(tag.getStringOr("region_name", d.name), 32);
                d.name = inputName;
                if (inputName.length() < 2) {
                    openCreateStep1(viewer, "Назва регіону має містити щонайменше 2 символи.");
                    return;
                }
                openStylePicker(viewer, null);
            }
            case "create_step2" -> openStylePicker(viewer, null);
            case "edit_style" -> {
                LhtrkZonesMod.ZoneEntry z = LhtrkZonesMod.findPrimaryOwnZone(viewer.getUUID());
                if (z == null) {
                    openMain(viewer, "У тебе ще немає регіону.", true);
                    return;
                }
                WizardDraft d = new WizardDraft();
                d.editingExisting = true;
                d.name = z.name != null ? z.name : "";
                if (z.styles != null && !z.styles.isEmpty()) {
                    for (String s : z.styles) if (d.selectedStyles.size() < 2) d.selectedStyles.add(s);
                } else if (z.style != null && !ZoneStyle.OTHER.id.equals(z.style)) {
                    d.selectedStyles.add(z.style);
                }
                d.customStyleName = z.customStyleName != null ? z.customStyleName : "";
                d.customStyleDesc = z.customStyleDescription != null ? z.customStyleDescription : "";
                DRAFTS.put(viewer.getUUID(), d);
                openStylePicker(viewer, null);
            }
            case "toggle_style" -> {
                WizardDraft d = DRAFTS.computeIfAbsent(viewer.getUUID(), k -> new WizardDraft());
                captureCustomStyleInputs(d, tag);
                String sid = tag.getStringOr("style_id", "");
                if (!sid.isBlank()) {
                    if (d.selectedStyles.contains(sid)) {
                        d.selectedStyles.remove(sid);
                    } else if (d.selectedStyles.size() < 2) {
                        d.selectedStyles.add(sid);
                    } else {
                        openStylePicker(viewer, "Можна обрати максимум 2 стилі зі списку.");
                        return;
                    }
                }
                openStylePicker(viewer, null);
            }
            case "create_step2_next" -> {
                WizardDraft d = DRAFTS.computeIfAbsent(viewer.getUUID(), k -> new WizardDraft());
                captureCustomStyleInputs(d, tag);
                if (d.selectedStyles.isEmpty() && d.customStyleName.trim().length() < 2) {
                    openStylePicker(viewer, "Обери 1–2 стилі або обов'язково впиши назву свого стилю (мін. 2 симв.).");
                    return;
                }
                if (d.customStyleDesc.trim().length() < 4) {
                    openStylePicker(viewer, "Коротко опиши, про що цей район (хоча б у кількох словах).");
                    return;
                }
                openCreateStep3(viewer, 0, null);
            }
            case "create_step3_page" -> openCreateStep3(viewer, tag.getIntOr("page", 0), null);
            case "save_style" -> {
                WizardDraft d = DRAFTS.computeIfAbsent(viewer.getUUID(), k -> new WizardDraft());
                captureCustomStyleInputs(d, tag);
                if (d.selectedStyles.isEmpty() && d.customStyleName.trim().length() < 2) {
                    openStylePicker(viewer, "Обери 1–2 стилі або обов'язково впиши назву свого стилю.");
                    return;
                }
                if (d.customStyleDesc.trim().length() < 4) {
                    openStylePicker(viewer, "Коротко опиши, про що цей район (хоча б у кількох словах).");
                    return;
                }
                String err = LhtrkZonesMod.updateRegionStyleAndDesc(viewer, d.selectedStyles, d.customStyleName, d.customStyleDesc);
                DRAFTS.remove(viewer.getUUID());
                openSettings(viewer, err != null ? err : "✦ Стиль та опис регіону оновлено!", err != null);
            }
            case "create_finish" -> {
                WizardDraft d = DRAFTS.get(viewer.getUUID());
                if (d == null || d.name.length() < 2) {
                    openCreateStep1(viewer, "Сесія створення скинулась — введи назву регіону ще раз.");
                    return;
                }
                String purpose = tag.getStringOr("purpose", "Власна база");
                String baseType = "Власна база".equalsIgnoreCase(purpose) ? "private" : "open";
                String err = LhtrkZonesMod.createGridRegion(
                        viewer, d.name, d.selectedStyles, d.customStyleName, d.customStyleDesc, baseType, purpose);
                if (err != null) {
                    openCreateStep3(viewer, 0, err);
                } else {
                    DRAFTS.remove(viewer.getUUID());
                    EXPAND_MODE.remove(viewer.getUUID());
                    openMain(viewer, "✦ Регіон створено! Натисни «Розширити», щоб захопити сусідні клітинки.", false);
                }
            }
            case "settings" -> openSettings(viewer, null, false);
            case "access_picker" -> openAccessTypePicker(viewer, null, false);
            case "border_menu" -> openBorderMenu(viewer, null, false);
            case "settings_save_name" -> {
                String newName = sanitizeLine(tag.getStringOr("region_name", ""), 32);
                String err = LhtrkZonesMod.updateRegionSettings(viewer, newName, null, null);
                openSettings(viewer, err != null ? err : "✦ Назву регіону оновлено!", err != null);
            }
            case "settings_type" -> {
                String bt = tag.getStringOr("base_type", "open");
                String err = LhtrkZonesMod.updateRegionSettings(viewer, null, bt, null);
                openAccessTypePicker(viewer, err != null ? err : ("✦ Тип доступу: " + accessLabel(bt)), err != null);
            }
            case "purpose_picker" -> openPurposePicker(viewer, tag.getIntOr("page", 0), null);
            case "settings_purpose_set" -> {
                String p = tag.getStringOr("purpose", "");
                String err = LhtrkZonesMod.updateRegionSettings(viewer, null, null, p);
                openSettings(viewer, err != null ? err : "✦ Спеціалізацію оновлено: " + p, err != null);
            }
            case "members" -> openMembers(viewer, null, false);
            case "open_profile" -> {
                String targetName = sanitizeLine(tag.getStringOr("name", ""), 20);
                if (!targetName.isEmpty()) {
                    ZoneAvatarHelper.openPlayerProfile(viewer, targetName);
                } else {
                    openMembers(viewer, "Не вдалося відкрити профіль.", true);
                }
            }
            case "member_spec_picker" -> openMemberSpecPicker(viewer, null, false);
            case "member_spec_set" -> {
                String spec = sanitizeLine(tag.getStringOr("spec", ""), 24);
                String err = LhtrkZonesMod.setRegionMemberSpec(viewer, spec);
                openMembers(viewer, err != null ? err : (spec.isBlank() ? "◇ Спеціалізацію знято." : ("✦ Твоя роль: " + spec)), err != null);
            }
            case "member_add" -> {
                String targetName = sanitizeLine(tag.getStringOr("member_name", ""), 20);
                if (targetName.isBlank()) {
                    openMembers(viewer, "Введи нік гравця, якого хочеш додати.", true);
                    return;
                }
                int res = LhtrkZonesMod.modifyMemberDirect(viewer, targetName, true);
                openMembers(viewer, res > 0 ? ("✦ Учасника " + targetName + " додано!") : "Не вдалося додати (перевір чат).", res <= 0);
            }
            case "member_kick" -> {
                String targetName = tag.getStringOr("name", "");
                int res = LhtrkZonesMod.modifyMemberDirect(viewer, targetName, false);
                openMembers(viewer, res > 0 ? ("◇ Учасника " + targetName + " прибрано.") : "Не вдалося прибрати.", res <= 0);
            }
            case "renew" -> {
                int res = LhtrkZonesMod.renewOwnZoneDirect(viewer);
                openMain(viewer, res > 0 ? "✦ Регіон успішно продовжено!" : "Продовження зараз недоступне (перевір чат).", res <= 0);
            }
            case "delete_confirm" -> openDeleteConfirm(viewer);
            case "delete_exec" -> {
                int res = LhtrkZonesMod.deleteOwnZoneDirect(viewer);
                openMain(viewer, res > 0 ? "◇ Регіон видалено." : "Не вдалося видалити регіон.", res <= 0);
            }
            default -> openMain(viewer, null, false);
        }
    }

    private static void captureCustomStyleInputs(WizardDraft d, CompoundTag tag) {
        if (tag.contains("custom_style_name")) {
            d.customStyleName = sanitizeLine(tag.getStringOr("custom_style_name", ""), 40);
        }
        if (tag.contains("custom_style_desc")) {
            d.customStyleDesc = sanitizeMultiline(tag.getStringOr("custom_style_desc", ""), 200);
        }
    }

    // ==================== SCREENS ====================

    private static void openMain(ServerPlayer viewer, String notice, boolean isError) {
        LhtrkZonesMod.ZoneEntry zone = LhtrkZonesMod.findPrimaryOwnOrMemberZone(viewer);
        if (zone == null) {
            openNoRegionMain(viewer, notice, isError);
            return;
        }
        boolean isOwner = viewer.getUUID().toString().equals(zone.ownerUuid);
        ViewerStyle vs = loadViewerStyle(viewer);
        ThemeSpec theme = vs.theme();
        boolean expand = isOwner && Boolean.TRUE.equals(EXPAND_MODE.get(viewer.getUUID()));
        RegionGrid.GridCell cursor = expand ? resolveCursor(viewer, zone) : null;
        RegionGrid.GridCell playerCell = RegionGrid.cellAtBlock(viewer.getBlockX(), viewer.getBlockZ());
        RegionGrid.GridCell mapCenter = regionCentroid(zone, playerCell);
        if (cursor != null && (Math.abs(cursor.gx - mapCenter.gx) > 6 || Math.abs(cursor.gz - mapCenter.gz) > 6)) {
            mapCenter = cursor;
        }

        List<MutableComponent> lines = new ArrayList<>();
        // Tiles 1 & 2: Top 2-column 15x15 Map + Legend (with cursor when in inline expand mode)
        addMapAndLegendTiles(lines, viewer, zone, cursor, mapCenter, theme, vs);
        lines.add(blankGridLine());

        int level = zone.resolvedLevel();
        int cellCount = zone.hasCells() ? zone.cells.size() : 1;
        int maxCells = LhtrkZonesMod.maxCellsForLevel(level);
        int availCount = getValidClaimableSlots(zone).size();
        ZoneStyle primaryStyle = ZoneStyle.fromId(zone.style);
        int styleCol = theme.lightBg() ? clampForLightBg(primaryStyle.colorRgb) : primaryStyle.colorRgb;
        int memberCount = zone.members != null ? zone.members.size() : 0;

        if (expand) {
            boolean canClaim = false;
            String cellInfo;
            boolean okStatus = false;
            if (!viewer.level().dimension().equals(LhtrkAccessMod.MAYAK_DIM)) {
                cellInfo = "✖ Ти не у світі Маяк — розширення доступне лише на Маяку.";
            } else if (cellCount >= maxCells) {
                cellInfo = "✦ Ліміт клітинок (" + cellCount + "/" + maxCells + ") для Рівня " + level + ".";
                okStatus = true;
            } else if (cursor != null) {
                cellInfo = "✔ Слот [" + cursor.gx + ", " + cursor.gz + "] (вільних: " + availCount + ") — натисни «Захопити»!";
                canClaim = true;
                okStatus = true;
            } else {
                cellInfo = "✖ Поруч немає вільних слотів (сусіди або спавн).";
            }
            int statusCol = "book".equals(theme.id())
                    ? (okStatus ? 0x6EE7B7 : 0xFCA5A5)
                    : (okStatus ? theme.onlineColor() : errorCol(theme));
            lines.add(statusBarLine(plain(cellInfo, statusCol), theme));
            lines.add(blankGridLine());

            List<MutableComponent> descLines = new ArrayList<>();
            descLines.add(cardLine(iconPrefix(ICON_REGION)
                    .append(plaqueHeaderText(" Розширення «" + trimText(zone.name, 22) + "»", theme, vs.accentRgb(), vs.boldHeaders()))
                    .append(plain("  (" + cellCount + "/" + maxCells + ")", plaqueColor(theme, theme.secondaryText())))));
            descLines.add(cardLine(plain("Обирай сусідній вільний слот стрілками прямо на цій мапі.", theme.primaryText())));
            if (notice != null && !notice.isBlank()) {
                descLines.add(cardLine(plain(trimText(notice, 58), isError ? errorCol(theme) : theme.onlineColor())));
            } else {
                descLines.add(cardLine(plain("Натисни «Готово», щоб повернутись до компактного меню.", theme.mutedText())));
            }
            appendGuideCardLines(lines, theme, descLines);

            CompoundTag mN = new CompoundTag(); mN.putInt("dx", 0);  mN.putInt("dz", -1);
            CompoundTag mS = new CompoundTag(); mS.putInt("dx", 0);  mS.putInt("dz", 1);
            CompoundTag mW = new CompoundTag(); mW.putInt("dx", -1); mW.putInt("dz", 0);
            CompoundTag mE = new CompoundTag(); mE.putInt("dx", 1);  mE.putInt("dz", 0);

            List<ActionButton> actions = new ArrayList<>();
            if (availCount > 0) {
                actions.add(styledBtn189(theme, null, "↑ Вверх (ПН)", theme.btnTextPrimary(), "cursor_move", mN));
                actions.add(styledBtn189(theme, null, "↓ Вниз (ПД)", theme.btnTextPrimary(), "cursor_move", mS));
                actions.add(styledBtn189(theme, null, "← Вліво (ЗХ)", theme.btnTextPrimary(), "cursor_move", mW));
                actions.add(styledBtn189(theme, null, "→ Вправо (СХ)", theme.btnTextPrimary(), "cursor_move", mE));
            }
            if (canClaim) {
                actions.add(styledBtn189(theme, ICON_STAR, "Захопити [" + cursor.gx + ", " + cursor.gz + "]", theme.onlineColor(), "claim_cell", new CompoundTag()));
            }
            if (zone.cells != null && zone.cells.size() > 1) {
                actions.add(styledBtn189(theme, ICON_TRASH, "Прибрати поточну клітинку", errorCol(theme), "unclaim_cell", new CompoundTag()));
            }
            actions.add(styledBtn189(theme, ICON_BACK, "Готово", theme.onlineColor(), "expand_toggle", new CompoundTag()));

            MutableComponent title = iconPrefix(ICON_REGION).append(headerText(" Регіон • " + zone.name, theme, vs.accentRgb(), vs.boldHeaders()));
            showDialogWithFooter(viewer, withOuterWindow(title, theme), bodyFromLines(lines), List.of(), actions, 2, styledCloseBtn189(theme));
            return;
        }

        // Minimalist owned-region hub: clean status bar + info card + only essential buttons!
        String purposePart = (zone.purpose != null && !zone.purpose.isBlank()) ? zone.purpose : "Не задано";
        String expiryPart = (!zone.permanent && zone.expiresAtMs > 0)
                ? ("  •  до " + DATE_SHORT.format(Instant.ofEpochMilli(zone.expiresAtMs))) : "  •  Постійний";
        lines.add(statusBarLine(plain("★ Рівень " + level + "  •  " + cellCount + "/" + maxCells + " кліт. 32×32" + expiryPart, "book".equals(theme.id()) ? 0x86EFAC : theme.onlineColor()), theme));
        lines.add(blankGridLine());

        List<MutableComponent> descLines = new ArrayList<>();
        descLines.add(cardLine(iconPrefix(ICON_REGION)
                .append(plaqueHeaderText(" " + zone.name, theme, vs.accentRgb(), vs.boldHeaders()))
                .append(plain("  •  " + accessLabel(zone.resolvedBaseType()), plaqueColor(theme, theme.secondaryText())))));
        descLines.add(cardLine(plain("Стиль: ", theme.mutedText())
                .append(plain(trimText(zone.displayStyleLabel(), 48), styleCol))));
        descLines.add(cardLine(plain("Призначення: ", theme.mutedText())
                .append(plain(purposePart, theme.primaryText()))
                .append(plain("  •  Учасники: " + memberCount + "/" + LhtrkZonesMod.getMaxMembersPerZone(), theme.secondaryText()))));

        if (notice != null && !notice.isBlank()) {
            descLines.add(cardLine(plain(trimText(notice, 58), isError ? errorCol(theme) : theme.onlineColor())));
        } else if (zone.customStyleDescription != null && !zone.customStyleDescription.isBlank()) {
            descLines.add(cardLine(plain("Опис: ", theme.mutedText())
                    .append(plain(trimText(zone.customStyleDescription, 52), theme.secondaryText()))));
        } else {
            descLines.add(cardLine(plain("Натисни «Розширити», щоб додати сусідній слот прямо на мапі.", theme.mutedText())));
        }
        appendGuideCardLines(lines, theme, descLines);

        List<ActionButton> actions = new ArrayList<>();
        if (isOwner) {
            actions.add(styledBtn189(theme, ICON_GEAR, "Налаштування", theme.btnTextPrimary(), "settings", new CompoundTag()));
            actions.add(styledBtn189(theme, ICON_FRIENDS, "Учасники (" + memberCount + "/" + LhtrkZonesMod.getMaxMembersPerZone() + ")", theme.btnTextPrimary(), "members", new CompoundTag()));
            actions.add(styledBtn189(theme, ICON_STAR, "Розширити (" + cellCount + "/" + maxCells + ")", theme.onlineColor(), "expand_toggle", new CompoundTag()));
        } else {
            actions.add(styledBtn189(theme, ICON_FRIENDS, "Учасники (" + memberCount + "/" + LhtrkZonesMod.getMaxMembersPerZone() + ")", theme.btnTextPrimary(), "members", new CompoundTag()));
            actions.add(styledBtn189(theme, ICON_STAR, "Моя спеціалізація", theme.onlineColor(), "member_spec_picker", new CompoundTag()));
        }
        actions.add(styledUrlBtn189(theme, ICON_NEXT, "Онлайн-мапа", theme.lightBg() ? 0x0E7490 : 0x38BDF8,
                LhtrkZonesMod.getWebMapUrl(), "Відкрити інтерактивну онлайн-мапу Маяка (BlueMap) у браузері"));

        MutableComponent title = iconPrefix(ICON_REGION).append(headerText(" Регіон • " + zone.name, theme, vs.accentRgb(), vs.boldHeaders()));
        showDialogWithFooter(viewer, withOuterWindow(title, theme), bodyFromLines(lines), List.of(), actions, 2, styledCloseBtn189(theme));
    }

    private static void openNoRegionMain(ServerPlayer viewer, String notice, boolean isError) {
        ViewerStyle vs = loadViewerStyle(viewer);
        ThemeSpec theme = vs.theme();
        LhtrkZonesMod.ZoneEntry expired = LhtrkZonesMod.findExpiredByOwner(viewer.getUUID());

        List<MutableComponent> lines = new ArrayList<>();
        addMapAndLegendTiles(lines, viewer, null, theme, vs);
        lines.add(blankGridLine());

        RegionGrid.GridCell cur = RegionGrid.cellAtBlock(viewer.getBlockX(), viewer.getBlockZ());
        String statusText;
        boolean canCreateHere = false;
        if (!viewer.level().dimension().equals(LhtrkAccessMod.MAYAK_DIM)) {
            statusText = "✖ Ти не у світі Маяк — створення регіону доступне лише на Маяку.";
        } else if (LhtrkZonesMod.isCellSpawnProtected(cur)) {
            statusText = "✖ Охоронна зона спавну Маяка — відійди далі від спавну.";
        } else {
            LhtrkZonesMod.ZoneEntry occ = LhtrkZonesMod.findZoneAtCell(cur);
            LhtrkZonesMod.ZoneEntry nearBuf = (occ == null) ? LhtrkZonesMod.findConflictingOtherRegion(cur, null) : null;
            if (occ != null) {
                statusText = "✖ Клітинка зайнята регіоном «" + trimText(occ.name, 28) + "».";
            } else if (nearBuf != null) {
                statusText = "✖ Буфер «" + trimText(nearBuf.name, 26) + "» (потрібен проміжок 1 клітинка).";
            } else {
                statusText = "✔ Вільна клітинка [" + cur.gx + ", " + cur.gz + "] — можна створити регіон тут!";
                canCreateHere = true;
            }
        }
        int statusCol = "book".equals(theme.id())
                ? (canCreateHere ? 0x6EE7B7 : 0xFCA5A5)
                : (canCreateHere ? theme.onlineColor() : errorCol(theme));
        lines.add(statusBarLine(plain(statusText, statusCol), theme));
        lines.add(blankGridLine());

        List<MutableComponent> descLines = new ArrayList<>();
        descLines.add(cardLine(iconPrefix(ICON_REGION)
                .append(plaqueHeaderText(" Як створити регіон", theme, vs.accentRgb(), vs.boldHeaders()))));
        descLines.add(cardLine(plain("• Стань на вільну клітинку 32×32 (2×2 чанки)", theme.primaryText())));
        descLines.add(cardLine(plain("  і натисни «Створити регіон».", theme.primaryText())));
        descLines.add(cardLine(plain("• Розширюй територію по сторонах у будь-якій формі.", theme.primaryText())));
        descLines.add(cardLine(plain("• Між різними регіонами діє буфер в 1 клітинку", theme.primaryText())));
        descLines.add(cardLine(plain("  (по 1 чанку з кожного боку).", theme.primaryText())));
        if (notice != null && !notice.isBlank()) {
            descLines.add(cardLine(plain(trimText(notice, 58), isError ? errorCol(theme) : theme.onlineColor())));
        } else {
            descLines.add(cardLine(plain("• Додавай до 5 учасників і переглядай регіони на онлайн-мапі.", theme.primaryText())));
        }
        appendDescCardLines(lines, theme, descLines);

        List<ActionButton> actions = new ArrayList<>();
        actions.add(styledBtn189(theme, ICON_STAR, "Створити регіон", theme.onlineColor(), "create_step1", new CompoundTag()));
        if (expired != null) {
            actions.add(styledBtn189(theme, ICON_REFRESH, "Відновити: " + trimText(expired.name, 12), theme.onlineColor(), "restore_expired", new CompoundTag()));
        }
        actions.add(styledUrlBtn189(theme, ICON_NEXT, "Онлайн-мапа", theme.lightBg() ? 0x0E7490 : 0x38BDF8,
                LhtrkZonesMod.getWebMapUrl(), "Відкрити інтерактивну онлайн-мапу Маяка (BlueMap) у браузері"));
        actions.add(styledBtn189(theme, ICON_REFRESH, "Оновити карту", theme.btnTextPrimary(), "main", new CompoundTag()));
        actions.add(styledCloseBtn189(theme));

        MutableComponent title = iconPrefix(ICON_REGION).append(headerText(" Регіони Маяка", theme, vs.accentRgb(), vs.boldHeaders()));
        showDialog(viewer, withOuterWindow(title, theme), bodyFromLines(lines), List.of(), actions, 2);
    }

    private static void openCreateStep1(ServerPlayer viewer, String errorMsg) {
        ViewerStyle vs = loadViewerStyle(viewer);
        ThemeSpec theme = vs.theme();
        WizardDraft d = DRAFTS.computeIfAbsent(viewer.getUUID(), k -> new WizardDraft());

        RegionGrid.GridCell cur = RegionGrid.cellAtBlock(viewer.getBlockX(), viewer.getBlockZ());
        boolean inMayak = viewer.level().dimension().equals(LhtrkAccessMod.MAYAK_DIM);
        LhtrkZonesMod.ZoneEntry occ = inMayak ? LhtrkZonesMod.findZoneAtCell(cur) : null;
        LhtrkZonesMod.ZoneEntry nearBuf = (inMayak && occ == null) ? LhtrkZonesMod.findConflictingOtherRegion(cur, null) : null;
        boolean spawnProt = inMayak && LhtrkZonesMod.isCellSpawnProtected(cur);

        List<MutableComponent> lines = new ArrayList<>();
        lines.add(cardLine(headerText("Крок 1 з 3  •  Назва регіону", theme, vs.accentRgb(), vs.boldHeaders())));
        lines.add(cardLine(plain("Придумай назву свого регіону (від 2 до 32 символів).", theme.secondaryText())));
        lines.add(cardLine(plain("Стартова клітинка 32×32: ", theme.mutedText())
                .append(plain("[" + cur.minBlockX() + ".." + (cur.maxBlockX() - 1) + ", " + cur.minBlockZ() + ".." + (cur.maxBlockZ() - 1) + "]", theme.primaryText()))));
        if (!inMayak) {
            lines.add(cardLine(plain("⚠ Перейди у світ Маяк, щоб створити регіон!", errorCol(theme))));
        } else if (spawnProt) {
            lines.add(cardLine(plain("⚠ Ця клітинка надто близько до спавну Маяка.", errorCol(theme))));
        } else if (occ != null) {
            lines.add(cardLine(plain("⚠ Клітинка зайнята регіоном «" + occ.name + "».", errorCol(theme))));
        } else if (nearBuf != null) {
            lines.add(cardLine(plain("⚠ Буфер регіону «" + nearBuf.name + "» (потрібен проміжок 1 клітинка 32×32).", errorCol(theme))));
        } else {
            lines.add(cardLine(plain("✔ Поточна клітинка 32×32 вільна для старту!", theme.onlineColor())));
        }
        if (errorMsg != null && !errorMsg.isBlank()) {
            lines.add(cardLine(plain("✖ " + errorMsg, errorCol(theme))));
        }

        List<Input> inputs = List.of(
                new Input("region_name", new TextInput(
                        380,
                        headerPlaque(headerText("Назва регіону", theme, plaqueColor(theme, vs.accentRgb()), vs.boldHeaders()), theme),
                        true,
                        d.name,
                        32,
                        Optional.empty()
                ))
        );

        List<ActionButton> actions = List.of(
                styledBtn189(theme, ICON_NEXT, "Далі: обрати стиль", theme.onlineColor(), "create_step1_next", new CompoundTag())
        );
        ActionButton back = styledBtn189(theme, ICON_BACK, "Назад", theme.btnTextPrimary(), "main", new CompoundTag());
        MutableComponent title = iconPrefix(ICON_REGION).append(headerText(" Створення регіону (1/3)", theme, vs.accentRgb(), vs.boldHeaders()));
        showDialogWithFooter(viewer, withOuterWindow(title, theme), List.of(guideCardBody(theme, lines)), inputs, actions, 1, back);
    }

    private static void openStylePicker(ServerPlayer viewer, String errorMsg) {
        ViewerStyle vs = loadViewerStyle(viewer);
        ThemeSpec theme = vs.theme();
        WizardDraft d = DRAFTS.computeIfAbsent(viewer.getUUID(), k -> new WizardDraft());

        List<MutableComponent> lines = new ArrayList<>();
        String stepTitle = d.editingExisting
                ? "Редагування стилю та опису"
                : ("Крок 2 з 3  •  Стиль району («" + d.name + "»)");
        lines.add(cardLine(headerText(stepTitle, theme, vs.accentRgb(), vs.boldHeaders())));
        lines.add(cardLine(plain("Обери до 2 стилів нижче АБО впиши власний стиль.", theme.secondaryText())));
        lines.add(cardLine(plain("Якщо нічого не обрано — власний стиль обов'язковий.", theme.secondaryText())));
        lines.add(cardLine(plain("Обов'язково коротко опиши, про що цей район.", theme.secondaryText())));

        String selectedPreview = d.selectedStyles.isEmpty()
                ? "власний стиль"
                : String.join(" + ", d.selectedStyles.stream().map(id -> ZoneStyle.fromId(id).displayName).toList());
        lines.add(cardLine(plain("Обрано (" + d.selectedStyles.size() + "/2): ", theme.mutedText())
                .append(plain(selectedPreview, theme.onlineColor()))));
        if (errorMsg != null && !errorMsg.isBlank()) {
            lines.add(cardLine(plain("✖ " + errorMsg, errorCol(theme))));
        }

        List<Input> inputs = List.of(
                new Input("custom_style_name", new TextInput(
                        380,
                        headerPlaque(plain("Власний стиль (обов'язково, якщо не обрано зі списку)", plaqueColor(theme, theme.primaryText())), theme),
                        true,
                        d.customStyleName,
                        40,
                        Optional.empty()
                )),
                new Input("custom_style_desc", new TextInput(
                        380,
                        headerPlaque(plain("Про що район (обов'язково, коротко, до 200 симв.)", plaqueColor(theme, theme.primaryText())), theme),
                        true,
                        d.customStyleDesc,
                        200,
                        Optional.of(new TextInput.MultilineOptions(Optional.empty(), Optional.of(42)))
                ))
        );

        List<ActionButton> actions = new ArrayList<>();
        for (ZoneStyle st : ZoneStyle.CORE_7) {
            boolean picked = d.selectedStyles.contains(st.id);
            CompoundTag p = new CompoundTag();
            p.putString("style_id", st.id);
            int col = picked ? theme.onlineColor() : theme.btnTextPrimary();
            String label = (picked ? "✔ " : "") + st.displayName;
            actions.add(styledBtn189(theme, null, label, col, "toggle_style", p));
        }

        if (d.editingExisting) {
            actions.add(styledBtn189(theme, ICON_SAVE, "Зберегти стиль", theme.onlineColor(), "save_style", new CompoundTag()));
        } else {
            actions.add(styledBtn189(theme, ICON_NEXT, "Далі: призначення", theme.onlineColor(), "create_step2_next", new CompoundTag()));
        }

        ActionButton back = styledBtn189(theme, ICON_BACK,
                d.editingExisting ? "Назад до налаштувань" : "Назад до назви",
                theme.btnTextPrimary(),
                d.editingExisting ? "settings" : "create_step1",
                new CompoundTag());
        String winTitle = d.editingExisting ? " Стиль регіону" : " Створення регіону (2/3)";
        MutableComponent title = iconPrefix(ICON_PEN).append(headerText(winTitle, theme, vs.accentRgb(), vs.boldHeaders()));
        showDialogWithFooter(viewer, withOuterWindow(title, theme), List.of(guideCardBody(theme, lines)), inputs, actions, 2, back);
    }

    private static void openCreateStep3(ServerPlayer viewer, int page, String errorMsg) {
        ViewerStyle vs = loadViewerStyle(viewer);
        ThemeSpec theme = vs.theme();
        WizardDraft d = DRAFTS.computeIfAbsent(viewer.getUUID(), k -> new WizardDraft());
        List<String> purposes = LhtrkZonesMod.getConfiguredPurposes();
        int perPage = 10;
        int totalPages = Math.max(1, (purposes.size() + perPage - 1) / perPage);
        int safePage = Math.max(0, Math.min(totalPages - 1, page));

        List<MutableComponent> lines = new ArrayList<>();
        lines.add(cardLine(headerText("Крок 3 з 3  •  Призначення («" + d.name + "»)", theme, vs.accentRgb(), vs.boldHeaders())));
        lines.add(cardLine(plain("Обери призначення свого району (стор. " + (safePage + 1) + "/" + totalPages + "):", theme.secondaryText())));
        if (errorMsg != null && !errorMsg.isBlank()) {
            lines.add(cardLine(plain("✖ " + trimText(errorMsg, 56), errorCol(theme))));
        }

        List<ActionButton> actions = new ArrayList<>();
        int start = safePage * perPage;
        int end = Math.min(purposes.size(), start + perPage);
        for (int i = start; i < end; i++) {
            String p = purposes.get(i);
            CompoundTag pt = new CompoundTag();
            pt.putString("purpose", p);
            actions.add(styledBtn189(theme, null, p, theme.btnTextPrimary(), "create_finish", pt));
        }
        if (safePage > 0) {
            CompoundTag prev = new CompoundTag(); prev.putInt("page", safePage - 1);
            actions.add(styledBtn189(theme, ICON_BACK, "Попередні (" + safePage + "/" + totalPages + ")", theme.onlineColor(), "create_step3_page", prev));
        }
        if (safePage + 1 < totalPages) {
            CompoundTag next = new CompoundTag(); next.putInt("page", safePage + 1);
            actions.add(styledBtn189(theme, ICON_NEXT, "Наступні (" + (safePage + 2) + "/" + totalPages + ")", theme.onlineColor(), "create_step3_page", next));
        }

        ActionButton back = styledBtn189(theme, ICON_BACK, "Назад до стилю", theme.btnTextPrimary(), "create_step2", new CompoundTag());
        MutableComponent title = iconPrefix(ICON_REGION).append(headerText(" Створення регіону (3/3)", theme, vs.accentRgb(), vs.boldHeaders()));
        showDialogWithFooter(viewer, withOuterWindow(title, theme), List.of(guideCardBody(theme, lines)), List.of(), actions, 2, back);
    }

    private static void openPurposePicker(ServerPlayer viewer, int page, String errorMsg) {
        ViewerStyle vs = loadViewerStyle(viewer);
        ThemeSpec theme = vs.theme();
        LhtrkZonesMod.ZoneEntry zone = LhtrkZonesMod.findPrimaryOwnZone(viewer.getUUID());
        if (zone == null) {
            openMain(viewer, "У тебе немає власного регіону.", true);
            return;
        }
        List<String> purposes = LhtrkZonesMod.getConfiguredPurposes();
        int perPage = 10;
        int totalPages = Math.max(1, (purposes.size() + perPage - 1) / perPage);
        int safePage = Math.max(0, Math.min(totalPages - 1, page));

        List<MutableComponent> lines = new ArrayList<>();
        lines.add(cardLine(headerText("Призначення регіону («" + zone.name + "»)", theme, vs.accentRgb(), vs.boldHeaders())));
        lines.add(cardLine(plain("Поточне: " + (zone.purpose != null && !zone.purpose.isBlank() ? zone.purpose : "не задано") + "  •  Стор. " + (safePage + 1) + "/" + totalPages, theme.secondaryText())));
        if (errorMsg != null && !errorMsg.isBlank()) {
            lines.add(cardLine(plain("✖ " + errorMsg, errorCol(theme))));
        }

        List<ActionButton> actions = new ArrayList<>();
        int start = safePage * perPage;
        int end = Math.min(purposes.size(), start + perPage);
        for (int i = start; i < end; i++) {
            String p = purposes.get(i);
            boolean active = p.equalsIgnoreCase(zone.purpose);
            CompoundTag pt = new CompoundTag();
            pt.putString("purpose", p);
            actions.add(styledBtn189(theme, null, (active ? "✔ " : "") + p, active ? theme.onlineColor() : theme.btnTextPrimary(), "settings_purpose_set", pt));
        }
        if (safePage > 0) {
            CompoundTag prev = new CompoundTag(); prev.putInt("page", safePage - 1);
            actions.add(styledBtn189(theme, ICON_BACK, "Попередні (" + safePage + "/" + totalPages + ")", theme.onlineColor(), "purpose_picker", prev));
        }
        if (safePage + 1 < totalPages) {
            CompoundTag next = new CompoundTag(); next.putInt("page", safePage + 1);
            actions.add(styledBtn189(theme, ICON_NEXT, "Наступні (" + (safePage + 2) + "/" + totalPages + ")", theme.onlineColor(), "purpose_picker", next));
        }

        ActionButton back = styledBtn189(theme, ICON_BACK, "Назад до налаштувань", theme.btnTextPrimary(), "settings", new CompoundTag());
        MutableComponent title = iconPrefix(ICON_GEAR).append(headerText(" Призначення регіону", theme, vs.accentRgb(), vs.boldHeaders()));
        showDialogWithFooter(viewer, withOuterWindow(title, theme), List.of(guideCardBody(theme, lines)), List.of(), actions, 2, back);
    }

    private static RegionGrid.GridCell resolveCursor(ServerPlayer viewer, LhtrkZonesMod.ZoneEntry zone) {
        List<RegionGrid.GridCell> slots = getValidClaimableSlots(zone);
        if (slots.isEmpty()) {
            MAP_CURSORS.remove(viewer.getUUID());
            return null;
        }
        RegionGrid.GridCell existing = MAP_CURSORS.get(viewer.getUUID());
        if (existing != null && slots.contains(existing)) {
            return existing;
        }
        RegionGrid.GridCell initial = slots.get(0);
        MAP_CURSORS.put(viewer.getUUID(), initial);
        return initial;
    }

    /**
     * Picks the best valid free slot strictly in the pressed cardinal direction (dx, dz),
     * preferring aligned slots on the same row/column first, then nearest diagonal slots.
     * Never moves off the set of valid claimable slots.
     */
    private static RegionGrid.GridCell findSlotInDirection(
            RegionGrid.GridCell cur, List<RegionGrid.GridCell> slots, int dx, int dz) {
        if (cur == null || slots.isEmpty()) return null;
        RegionGrid.GridCell best = null;
        int bestScore = Integer.MAX_VALUE;
        for (RegionGrid.GridCell s : slots) {
            if (s.equals(cur)) continue;
            int rx = s.gx - cur.gx;
            int rz = s.gz - cur.gz;
            int primary = rx * dx + rz * dz;
            if (primary <= 0) continue; // must be strictly in the requested direction
            int perp = (dx != 0) ? Math.abs(rz) : Math.abs(rx);
            int score = primary * 10 + perp * 22;
            if (score < bestScore) {
                bestScore = score;
                best = s;
            }
        }
        return best;
    }

    private static RegionGrid.GridCell regionCentroid(LhtrkZonesMod.ZoneEntry zone, RegionGrid.GridCell fallback) {
        if (zone == null || !zone.hasCells() || zone.cells.isEmpty()) return fallback;
        long sx = 0, sz = 0;
        for (RegionGrid.GridCell c : zone.cells) {
            sx += c.gx;
            sz += c.gz;
        }
        int n = zone.cells.size();
        return new RegionGrid.GridCell((int) Math.round((double) sx / n), (int) Math.round((double) sz / n));
    }

    private static List<RegionGrid.GridCell> getValidClaimableSlots(LhtrkZonesMod.ZoneEntry zone) {
        if (zone == null || !zone.hasCells()) return List.of();
        int maxCells = LhtrkZonesMod.maxCellsForLevel(zone.resolvedLevel());
        if (zone.cells.size() >= maxCells) return List.of();
        List<RegionGrid.GridCell> valid = new ArrayList<>();
        for (RegionGrid.GridCell c : RegionGrid.getAdjacentExpansionCells(zone.cells)) {
            if (zone.cells.contains(c)) continue;
            if (LhtrkZonesMod.isCellSpawnProtected(c)) continue;
            if (LhtrkZonesMod.findZoneAtCell(c) != null) continue;
            if (LhtrkZonesMod.findConflictingOtherRegion(c, zone) != null) continue;
            valid.add(c);
        }
        return valid;
    }

    private static void openCellMap(ServerPlayer viewer, String notice, boolean isError) {
        ViewerStyle vs = loadViewerStyle(viewer);
        ThemeSpec theme = vs.theme();
        LhtrkZonesMod.ZoneEntry zone = LhtrkZonesMod.findPrimaryOwnZone(viewer.getUUID());
        RegionGrid.GridCell cursor = resolveCursor(viewer, zone);
        RegionGrid.GridCell playerCell = RegionGrid.cellAtBlock(viewer.getBlockX(), viewer.getBlockZ());
        // Keep the 15x15 map steady around the region center (unless cursor is >6 cells away)
        RegionGrid.GridCell mapCenter = regionCentroid(zone, playerCell);
        if (cursor != null && (Math.abs(cursor.gx - mapCenter.gx) > 6 || Math.abs(cursor.gz - mapCenter.gz) > 6)) {
            mapCenter = cursor;
        }

        List<MutableComponent> lines = new ArrayList<>();
        // Tiles 1 & 2: Steady 15x15 Map + Legend with Cursor icon
        addMapAndLegendTiles(lines, viewer, zone, cursor, mapCenter, theme, vs);

        int count = (zone != null && zone.hasCells()) ? zone.cells.size() : 0;
        int maxCells = zone != null ? LhtrkZonesMod.maxCellsForLevel(zone.resolvedLevel()) : LhtrkZonesMod.maxCellsForLevel(0);
        int availCount = getValidClaimableSlots(zone).size();

        boolean canClaim = false;
        String cellInfo;
        boolean okStatus = false;
        if (!viewer.level().dimension().equals(LhtrkAccessMod.MAYAK_DIM)) {
            cellInfo = "✖ Ти не у світі Маяк — редагування клітинок доступне лише на Маяку.";
        } else if (zone != null && zone.hasCells() && count >= maxCells) {
            cellInfo = "✦ Досягнуто ліміт клітинок (" + count + "/" + maxCells + ") для Рівня " + zone.resolvedLevel() + ".";
            okStatus = true;
        } else if (cursor != null) {
            cellInfo = "✔ Обрано вільний слот [" + cursor.gx + ", " + cursor.gz + "] (доступно " + availCount + ") — натисни «Захопити»!";
            canClaim = true;
            okStatus = true;
        } else if (zone != null) {
            cellInfo = "✖ Поруч із регіоном немає вільних слотів (заважають сусіди або спавн).";
        } else {
            cellInfo = "✖ У тебе ще немає власного регіону.";
        }

        int statusCol = "book".equals(theme.id())
                ? (okStatus ? 0x6EE7B7 : 0xFCA5A5)
                : (okStatus ? theme.onlineColor() : errorCol(theme));
        lines.add(statusBarLine(plain(cellInfo, statusCol), theme));
        lines.add(blankGridLine());

        RegionGrid.GridCell shownCell = (cursor != null) ? cursor : playerCell;
        List<MutableComponent> statusLines = new ArrayList<>();
        statusLines.add(cardLine(iconPrefix(ICON_REGION)
                .append(plaqueHeaderText(" Обраний слот [" + shownCell.gx + ", " + shownCell.gz + "]", theme, vs.accentRgb(), vs.boldHeaders()))
                .append(plain(zone != null ? ("  (" + count + "/" + maxCells + ")") : "", plaqueColor(theme, theme.secondaryText())))));
        statusLines.add(cardLine(plain("Координати блоків: X [" + shownCell.minBlockX() + ".." + (shownCell.maxBlockX() - 1) + "], Z [" + shownCell.minBlockZ() + ".." + (shownCell.maxBlockZ() - 1) + "]", theme.primaryText())));
        statusLines.add(cardLine(plain("Перемикай вільні слоти стрілками Вверх / Вниз / Вліво / Вправо.", theme.primaryText())));
        if (notice != null && !notice.isBlank()) {
            statusLines.add(cardLine(plain(trimText(notice, 58), isError ? errorCol(theme) : theme.onlineColor())));
        }
        appendGuideCardLines(lines, theme, statusLines);

        CompoundTag mN = new CompoundTag(); mN.putInt("dx", 0);  mN.putInt("dz", -1);
        CompoundTag mS = new CompoundTag(); mS.putInt("dx", 0);  mS.putInt("dz", 1);
        CompoundTag mW = new CompoundTag(); mW.putInt("dx", -1); mW.putInt("dz", 0);
        CompoundTag mE = new CompoundTag(); mE.putInt("dx", 1);  mE.putInt("dz", 0);

        List<ActionButton> actions = new ArrayList<>();
        if (zone != null && zone.hasCells()) {
            if (availCount > 0) {
                actions.add(styledBtn189(theme, null, "▲ Вверх (ПН)", theme.btnTextPrimary(), "cursor_move", mN));
                actions.add(styledBtn189(theme, null, "▼ Вниз (ПД)", theme.btnTextPrimary(), "cursor_move", mS));
                actions.add(styledBtn189(theme, null, "◀ Вліво (ЗХ)", theme.btnTextPrimary(), "cursor_move", mW));
                actions.add(styledBtn189(theme, null, "▶ Вправо (СХ)", theme.btnTextPrimary(), "cursor_move", mE));
            }
            if (canClaim) {
                actions.add(styledBtn189(theme, ICON_STAR, "Захопити [" + cursor.gx + ", " + cursor.gz + "]", theme.onlineColor(), "claim_cell", new CompoundTag()));
            }
            actions.add(styledBtn189(theme, ICON_REGION, "3D-межі (20с)", theme.btnTextPrimary(), "preview_map", new CompoundTag()));
            if (zone.cells.size() > 1) {
                actions.add(styledBtn189(theme, ICON_TRASH, "Прибрати поточну клітинку", errorCol(theme), "unclaim_cell", new CompoundTag()));
            }
        } else {
            actions.add(styledBtn189(theme, ICON_STAR, "Створити регіон тут", theme.onlineColor(), "create_step1", new CompoundTag()));
        }

        ActionButton back = styledBtn189(theme, ICON_BACK, "Назад до регіону", theme.btnTextPrimary(), "main", new CompoundTag());
        MutableComponent title = iconPrefix(ICON_REGION).append(headerText(" Карта клітинок", theme, vs.accentRgb(), vs.boldHeaders()));
        showDialogWithFooter(viewer, withOuterWindow(title, theme), bodyFromLines(lines), List.of(), actions, 2, back);
    }

    private static void openSettings(ServerPlayer viewer, String notice, boolean isError) {
        ViewerStyle vs = loadViewerStyle(viewer);
        ThemeSpec theme = vs.theme();
        LhtrkZonesMod.ZoneEntry zone = LhtrkZonesMod.findPrimaryOwnZone(viewer.getUUID());
        if (zone == null) {
            openMain(viewer, "Налаштування доступні лише власнику регіону.", true);
            return;
        }

        String curPurpose = (zone.purpose != null && !zone.purpose.isBlank()) ? zone.purpose : "не задано";
        boolean permOn = LhtrkZonesMod.isBorderPermanentActive(viewer.getUUID());
        List<MutableComponent> lines = new ArrayList<>();
        lines.add(cardLine(headerText("Налаштування  •  " + trimText(zone.name, 22), theme, vs.accentRgb(), vs.boldHeaders())));
        lines.add(cardLine(plain("Зміни назву нижче або відкрий потрібну підвкладку.", theme.primaryText())));
        lines.add(cardLine(plain("Спеціалізація: " + curPurpose + "  •  Доступ: " + accessLabel(zone.resolvedBaseType()), theme.secondaryText())));
        if (notice != null && !notice.isBlank()) {
            lines.add(cardLine(plain(trimText(notice, 58), isError ? errorCol(theme) : theme.onlineColor())));
        }

        List<Input> inputs = List.of(
                new Input("region_name", new TextInput(
                        380,
                        headerPlaque(plain("Нова назва регіону (2–32 символи)", plaqueColor(theme, theme.primaryText())), theme),
                        true,
                        zone.name != null ? zone.name : "",
                        32,
                        Optional.empty()
                ))
        );

        List<ActionButton> actions = new ArrayList<>();
        actions.add(styledBtn189(theme, ICON_SAVE, "Зберегти назву", theme.onlineColor(), "settings_save_name", new CompoundTag()));
        actions.add(styledBtn189(theme, ICON_PEN, "Стиль та опис", theme.btnTextPrimary(), "edit_style", new CompoundTag()));
        actions.add(styledBtn189(theme, ICON_REFRESH, "Спеціалізація регіону", theme.btnTextPrimary(), "purpose_picker", new CompoundTag()));
        actions.add(styledBtn189(theme, ICON_GEAR, "Тип доступу (База)", theme.btnTextPrimary(), "access_picker", new CompoundTag()));
        actions.add(styledBtn189(theme, ICON_REGION, permOn ? "Променеві межі (УВІМК)" : "Променеві межі", permOn ? theme.onlineColor() : theme.btnTextPrimary(), "border_menu", new CompoundTag()));
        if (!zone.permanent) {
            actions.add(styledBtn189(theme, ICON_REFRESH, "Продовжити термін", theme.onlineColor(), "renew", new CompoundTag()));
        }
        actions.add(styledBtn189(theme, ICON_TRASH, "Видалити регіон", errorCol(theme), "delete_confirm", new CompoundTag()));

        ActionButton back = styledBtn189(theme, ICON_BACK, "Назад до регіону", theme.btnTextPrimary(), "main", new CompoundTag());
        MutableComponent title = iconPrefix(ICON_GEAR).append(headerText(" Налаштування регіону", theme, vs.accentRgb(), vs.boldHeaders()));
        showDialogWithFooter(viewer, withOuterWindow(title, theme), List.of(guideCardBody(theme, lines)), inputs, actions, 2, back);
    }

    private static void openAccessTypePicker(ServerPlayer viewer, String notice, boolean isError) {
        ViewerStyle vs = loadViewerStyle(viewer);
        ThemeSpec theme = vs.theme();
        LhtrkZonesMod.ZoneEntry zone = LhtrkZonesMod.findPrimaryOwnZone(viewer.getUUID());
        if (zone == null) {
            openMain(viewer, "У тебе немає власного регіону.", true);
            return;
        }
        String bt = zone.resolvedBaseType();
        List<MutableComponent> lines = new ArrayList<>();
        lines.add(cardLine(headerText("Тип доступу до «" + trimText(zone.name, 20) + "»", theme, vs.accentRgb(), vs.boldHeaders())));
        lines.add(cardLine(plain("Поточний режим: " + accessLabel(bt), theme.onlineColor())));
        lines.add(cardLine(plain("Обери, хто може заходити та будувати поруч:", theme.secondaryText())));
        if (notice != null && !notice.isBlank()) {
            lines.add(cardLine(plain(trimText(notice, 58), isError ? errorCol(theme) : theme.onlineColor())));
        }

        CompoundTag tOpen = new CompoundTag(); tOpen.putString("base_type", "open");
        CompoundTag tClosed = new CompoundTag(); tClosed.putString("base_type", "closed");
        CompoundTag tPriv = new CompoundTag(); tPriv.putString("base_type", "private");

        List<ActionButton> actions = List.of(
                styledBtn189(theme, null, ("open".equals(bt) ? "✔ " : "") + "Відкритий регіон", "open".equals(bt) ? theme.onlineColor() : theme.btnTextPrimary(), "settings_type", tOpen),
                styledBtn189(theme, null, ("closed".equals(bt) ? "✔ " : "") + "Закритий регіон", "closed".equals(bt) ? theme.onlineColor() : theme.btnTextPrimary(), "settings_type", tClosed),
                styledBtn189(theme, null, ("private".equals(bt) ? "✔ " : "") + "Особиста база", "private".equals(bt) ? theme.onlineColor() : theme.btnTextPrimary(), "settings_type", tPriv)
        );
        ActionButton back = styledBtn189(theme, ICON_BACK, "Назад до налаштувань", theme.btnTextPrimary(), "settings", new CompoundTag());
        MutableComponent title = iconPrefix(ICON_GEAR).append(headerText(" Тип доступу", theme, vs.accentRgb(), vs.boldHeaders()));
        showDialogWithFooter(viewer, withOuterWindow(title, theme), List.of(guideCardBody(theme, lines)), List.of(), actions, 2, back);
    }

    private static void openBorderMenu(ServerPlayer viewer, String notice, boolean isError) {
        ViewerStyle vs = loadViewerStyle(viewer);
        ThemeSpec theme = vs.theme();
        LhtrkZonesMod.ZoneEntry zone = LhtrkZonesMod.findPrimaryOwnZone(viewer.getUUID());
        if (zone == null) {
            openMain(viewer, "У тебе немає власного регіону.", true);
            return;
        }
        boolean permOn = LhtrkZonesMod.isBorderPermanentActive(viewer.getUUID());
        List<MutableComponent> lines = new ArrayList<>();
        lines.add(cardLine(headerText("Променеві межі регіону", theme, vs.accentRgb(), vs.boldHeaders())));
        lines.add(cardLine(plain("Постійні межі: " + (permOn ? "УВІМКНЕНО" : "Вимкнено"), permOn ? theme.onlineColor() : theme.secondaryText())));
        lines.add(cardLine(plain("Підсвітка показує межі червоними світловими променями.", theme.mutedText())));
        if (notice != null && !notice.isBlank()) {
            lines.add(cardLine(plain(trimText(notice, 58), isError ? errorCol(theme) : theme.onlineColor())));
        }

        List<ActionButton> actions = List.of(
                styledBtn189(theme, ICON_REGION, "Підсвітити на 15 сек", theme.btnTextPrimary(), "preview_15s", new CompoundTag()),
                styledBtn189(theme, ICON_STAR, permOn ? "✔ Вимкнути постійні" : "Увімкнути постійні", permOn ? theme.onlineColor() : theme.btnTextPrimary(), "preview_perm_toggle", new CompoundTag())
        );
        ActionButton back = styledBtn189(theme, ICON_BACK, "Назад до налаштувань", theme.btnTextPrimary(), "settings", new CompoundTag());
        MutableComponent title = iconPrefix(ICON_REGION).append(headerText(" Променеві межі", theme, vs.accentRgb(), vs.boldHeaders()));
        showDialogWithFooter(viewer, withOuterWindow(title, theme), List.of(guideCardBody(theme, lines)), List.of(), actions, 2, back);
    }

    private static void openMembers(ServerPlayer viewer, String notice, boolean isError) {
        ViewerStyle vs = loadViewerStyle(viewer);
        ThemeSpec theme = vs.theme();
        LhtrkZonesMod.ZoneEntry zone = LhtrkZonesMod.findPrimaryOwnOrMemberZone(viewer);
        if (zone == null) {
            openMain(viewer, "У тебе немає регіону.", true);
            return;
        }
        boolean isOwner = viewer.getUUID().toString().equals(zone.ownerUuid);
        List<String> members = zone.members != null ? zone.members : List.of();
        int maxM = LhtrkZonesMod.getMaxMembersPerZone();
        Path serverDir = LhtrkZonesMod.getServerDir();

        // 5-slot avatar skeleton card (atlas_card_list.png): slot 0 = owner, slots 1..4 = invited members (up to 5 total)
        List<MutableComponent> lines = new ArrayList<>();
        lines.add(fullWidthCardAnchorLine(theme.cardListL(), theme.cardListR(), theme.rpbioRW()));
        lines.add(cardLine(iconPrefix(ICON_FRIENDS)
                .append(plaqueHeaderText(" Учасники «" + trimText(zone.name, 18) + "» (" + members.size() + "/" + maxM + ")", theme, vs.accentRgb(), vs.boldHeaders()))));

        List<String> displayNames = new ArrayList<>();
        String ownerName = zone.ownerName != null ? zone.ownerName : "Власник";
        displayNames.add(ownerName);
        for (String m : members) {
            if (displayNames.size() < 5 && !m.equalsIgnoreCase(ownerName)) {
                displayNames.add(m);
            }
        }

        for (int k = 0; k < 5; k++) {
            if (k < displayNames.size()) {
                String pName = displayNames.get(k);
                boolean rowOwner = (k == 0);
                String uuidHint = rowOwner ? zone.ownerUuid : null;
                CoopManager.CoopEntry pc = LhtrkZonesMod.findCoopByPlayerName(pName);
                String coopLabel = pc != null ? ("Кооп «" + trimText(pc.name, 12) + "»") : "Без коопу";
                String spec = (zone.memberSpecs != null) ? zone.memberSpecs.getOrDefault(pName.toLowerCase(Locale.ROOT), "") : "";
                long addedMs = rowOwner
                        ? zone.createdAtMs
                        : (zone.memberAddedAtMs != null ? zone.memberAddedAtMs.getOrDefault(pName.toLowerCase(Locale.ROOT), zone.createdAtMs) : zone.createdAtMs);
                String dateStr = addedMs > 0 ? DATE_SHORT.format(Instant.ofEpochMilli(addedMs)) : "—";

                List<Component> avLayers = ZoneAvatarHelper.getMiniAvatar(serverDir, uuidHint, pName, vs.accentRgb());
                MutableComponent l1 = plain((rowOwner ? "★ " : "") + pName, rowOwner ? (theme.lightBg() ? 0xB45309 : 0xFEE440) : theme.primaryText());
                if (spec != null && !spec.isBlank()) {
                    l1.append(plain("  •  " + trimText(spec, 16), theme.secondaryText()));
                }
                MutableComponent l2 = plain(coopLabel, pc != null ? theme.onlineColor() : theme.mutedText())
                        .append(plain("  •  з " + dateStr, theme.mutedText()));
                lines.add(withSubMiniAvatar(blankGridLine(), avLayers));
                lines.add(subTextColLine(l1));
                lines.add(subTextColLine(l2));
            } else {
                lines.add(blankGridLine());
                lines.add(subTextColLine(plain("Вільний слот #" + (k + 1), theme.mutedText())));
                lines.add(blankGridLine());
            }
        }
        lines.add(blankGridLine());
        lines.add(blankGridLine());
        if (notice != null && !notice.isBlank()) {
            lines.add(statusBarLine(plain(trimText(notice, 58), isError ? errorCol(theme) : theme.onlineColor()), theme));
        }

        List<Input> inputs = new ArrayList<>();
        if (isOwner && members.size() < maxM) {
            inputs.add(new Input("member_name", new TextInput(
                    380,
                    headerPlaque(plain("Нік гравця для запрошення (до " + maxM + ")", plaqueColor(theme, theme.primaryText())), theme),
                    true,
                    "",
                    20,
                    Optional.empty()
            )));
        }

        List<ActionButton> actions = new ArrayList<>();
        if (isOwner && members.size() < maxM) {
            actions.add(styledBtn189(theme, ICON_ADD_FRIEND, "Додати учасника", theme.onlineColor(), "member_add", new CompoundTag()));
        }
        actions.add(styledBtn189(theme, ICON_STAR, "Моя спеціалізація", theme.btnTextPrimary(), "member_spec_picker", new CompoundTag()));
        for (String pName : displayNames) {
            CompoundTag pt = new CompoundTag();
            pt.putString("name", pName);
            actions.add(styledBtn189(theme, ICON_FRIENDS, "Профіль: " + trimText(pName, 12), theme.btnTextPrimary(), "open_profile", pt));
            if (isOwner && !pName.equalsIgnoreCase(ownerName)) {
                CompoundTag kickTag = new CompoundTag();
                kickTag.putString("name", pName);
                actions.add(styledBtn189(theme, ICON_TRASH, "Прибрати: " + trimText(pName, 12), errorCol(theme), "member_kick", kickTag));
            }
        }
        ActionButton back = styledBtn189(theme, ICON_BACK, "Назад до регіону", theme.btnTextPrimary(), "main", new CompoundTag());
        MutableComponent title = iconPrefix(ICON_FRIENDS).append(headerText(" Учасники • " + trimText(zone.name, 18), theme, vs.accentRgb(), vs.boldHeaders()));
        showDialogWithFooter(viewer, withOuterWindow(title, theme), bodyFromLines(lines), inputs, actions, 2, back);
    }

    private static void openMemberSpecPicker(ServerPlayer viewer, String notice, boolean isError) {
        ViewerStyle vs = loadViewerStyle(viewer);
        ThemeSpec theme = vs.theme();
        LhtrkZonesMod.ZoneEntry zone = LhtrkZonesMod.findPrimaryOwnOrMemberZone(viewer);
        if (zone == null) {
            openMain(viewer, "У тебе немає регіону.", true);
            return;
        }
        String key = viewer.getName().getString().toLowerCase(Locale.ROOT);
        String current = (zone.memberSpecs != null) ? zone.memberSpecs.getOrDefault(key, "") : "";
        List<MutableComponent> lines = new ArrayList<>();
        lines.add(cardLine(iconPrefix(ICON_STAR).append(plaqueHeaderText(" Спеціалізація в регіоні", theme, vs.accentRgb(), vs.boldHeaders()))));
        lines.add(cardLine(plain("Обери свою роль у «" + trimText(zone.name, 20) + "»:", theme.primaryText())));
        lines.add(cardLine(plain("Поточна: " + (current.isBlank() ? "Не обрано" : current), current.isBlank() ? theme.mutedText() : theme.onlineColor())));
        if (notice != null && !notice.isBlank()) {
            lines.add(cardLine(plain(trimText(notice, 58), isError ? errorCol(theme) : theme.onlineColor())));
        }

        List<ActionButton> actions = new ArrayList<>();
        for (String spec : ZoneAvatarHelper.SPECIALIZATIONS) {
            boolean active = spec.equalsIgnoreCase(current);
            CompoundTag t = new CompoundTag();
            t.putString("spec", spec);
            actions.add(styledBtn189(theme, ICON_STAR, (active ? "✔ " : "") + spec,
                    active ? theme.onlineColor() : theme.btnTextPrimary(), "member_spec_set", t));
        }
        if (!current.isBlank()) {
            CompoundTag clr = new CompoundTag();
            clr.putString("spec", "");
            actions.add(styledBtn189(theme, ICON_TRASH, "Зняти спеціалізацію", errorCol(theme), "member_spec_set", clr));
        }
        ActionButton back = styledBtn189(theme, ICON_BACK, "Назад до учасників", theme.btnTextPrimary(), "members", new CompoundTag());
        MutableComponent title = iconPrefix(ICON_STAR).append(headerText(" Моя спеціалізація", theme, vs.accentRgb(), vs.boldHeaders()));
        showDialogWithFooter(viewer, withOuterWindow(title, theme), List.of(guideCardBody(theme, lines)), List.of(), actions, 2, back);
    }

    private static void openDeleteConfirm(ServerPlayer viewer) {
        ViewerStyle vs = loadViewerStyle(viewer);
        ThemeSpec theme = vs.theme();
        LhtrkZonesMod.ZoneEntry zone = LhtrkZonesMod.findPrimaryOwnZone(viewer.getUUID());
        if (zone == null) {
            openMain(viewer, null, false);
            return;
        }
        List<MutableComponent> lines = new ArrayList<>();
        lines.add(fullWidthCardAnchorLine(theme.cardRpBioL(), theme.cardRpBioR(), theme.rpbioRW()));
        lines.add(cardLine(headerText("Видалення регіону «" + zone.name + "»", theme, errorCol(theme), vs.boldHeaders())));
        lines.add(blankGridLine());
        lines.add(cardLine(plain("Ти впевнений? Усі клітинки регіону зникнуть із карти BlueMap.", theme.primaryText())));
        lines.add(cardLine(plain("Будівлі у світі залишаться, але територія стане вільною.", theme.secondaryText())));
        padCardLines(lines, 14);

        List<ActionButton> actions = List.of(
                styledBtn189(theme, ICON_TRASH, "Так, видалити регіон", errorCol(theme), "delete_exec", new CompoundTag()),
                styledBtn189(theme, ICON_BACK, "Скасувати", theme.btnTextPrimary(), "main", new CompoundTag())
        );
        MutableComponent title = iconPrefix(ICON_TRASH).append(headerText(" Підтвердження", theme, errorCol(theme), vs.boldHeaders()));
        showDialog(viewer, withOuterWindow(title, theme), bodyFromLines(lines), List.of(), actions, 2);
    }

    // ==================== 3-TILE MAP + LEGEND + DESCRIPTION ====================

    /**
     * Emits the top 2-column row: Tile 1 («Карта», 228x146 with 13x9 monospace square cells + N/S/W/E compass)
     * and Tile 2 («Легенда», 144x146 with matching 6 square cell definitions).
     */
    private static void addMapAndLegendTiles(
            List<MutableComponent> lines,
            ServerPlayer viewer,
            LhtrkZonesMod.ZoneEntry ownZone,
            ThemeSpec theme,
            ViewerStyle vs
    ) {
        addMapAndLegendTiles(lines, viewer, ownZone, null, null, theme, vs);
    }

    private static void addMapAndLegendTiles(
            List<MutableComponent> lines,
            ServerPlayer viewer,
            LhtrkZonesMod.ZoneEntry ownZone,
            RegionGrid.GridCell cursor,
            RegionGrid.GridCell viewCenter,
            ThemeSpec theme,
            ViewerStyle vs
    ) {
        RegionGrid.GridCell playerCell = RegionGrid.cellAtBlock(viewer.getBlockX(), viewer.getBlockZ());
        RegionGrid.GridCell center = (viewCenter != null) ? viewCenter : ((cursor != null) ? cursor : playerCell);
        Set<RegionGrid.GridCell> ownCells = (ownZone != null && ownZone.hasCells())
                ? new LinkedHashSet<>(ownZone.cells) : Set.of();
        Set<RegionGrid.GridCell> adjCells = (!ownCells.isEmpty()
                && ownCells.size() < LhtrkZonesMod.maxCellsForLevel(ownZone.resolvedLevel()))
                ? new LinkedHashSet<>(RegionGrid.getAdjacentExpansionCells(ownCells)) : Set.of();

        // Row 0: Anchor both 200px-tall cards side by side (Map at X=0..228, Legend at X=236..380)
        int mapAdv = "grimoire".equals(theme.id()) ? 247 : (MAP_CARD_W + CARD_PAD + 1);
        int legDrawX = LEGEND_CARD_X - CARD_PAD;      // 224
        int legAdv = "grimoire".equals(theme.id()) ? 163 : (LEGEND_CARD_W + CARD_PAD + 1);
        MutableComponent anchor = Component.empty()
                .append(Component.literal(
                        pxShift(-CARD_PAD) + theme.cardRegMap() + pxShift(-(mapAdv - CARD_PAD))
                                + pxShift(legDrawX) + theme.cardRegLegend() + pxShift(-(legDrawX + legAdv))
                ).setStyle(Style.EMPTY.withColor(0xFFFFFF).withoutShadow()))
                .append(noShadowShift(GRID_WIDTH));
        lines.add(anchor);

        // Row 1: Card headers inside the 18px top strips
        MutableComponent mapHdr = iconPrefix(ICON_REGION)
                .append(plaqueHeaderText(" Карта", theme, vs.accentRgb(), vs.boldHeaders()))
                .append(plain(" [" + center.gx + ", " + center.gz + "]", plaqueColor(theme, theme.secondaryText())));
        MutableComponent legHdr = plaqueHeaderText("Легенда", theme, vs.accentRgb(), vs.boldHeaders());
        lines.add(twoColRow(12, mapHdr, LEGEND_CARD_X + 12, legHdr));

        // Rows 2..3: Clean breathing room below header divider (shifts map 1 row lower for balanced centering)
        lines.add(blankGridLine());
        lines.add(blankGridLine());

        // 15 columns x 15 rows of exact 9x9 GUI px square icons (15 * 9 = 135px wide)
        final int cols = 15;
        final int rows = 15;
        final int halfC = cols / 2;
        final int halfR = rows / 2;
        final int gridStartX = (MAP_CARD_W - cols * 9) / 2; // 46px
        final int centerColMidX = gridStartX + halfC * 9 + 4; // 113px (exact center of middle cell)

        // Legend rows mapped onto indices 0, 3, 6, 9, 12, 15 across the 17 vertical rows (0..16)
        MutableComponent[] legendItems = new MutableComponent[rows + 2];
        legendItems[0]  = (cursor != null)
                ? legendEntry(MAP_CELL_CURSOR, "Обраний слот", theme)
                : legendEntry(MAP_CELL_PLAYER, "Ти тут", theme);
        legendItems[3]  = legendEntry(MAP_CELL_OWN,    "Твій регіон", theme);
        legendItems[6]  = legendEntry(MAP_CELL_SLOT,   "Вільний слот", theme);
        legendItems[9]  = legendEntry(MAP_CELL_OTHER,  "Чужа зона", theme);
        legendItems[12] = legendEntry(MAP_CELL_BUFFER, "Буфер (1 чанк)", theme);
        legendItems[15] = legendEntry(MAP_CELL_FREE,   "Вільна земля", theme);

        // Row 4 (index 0): Compass ПН centered directly above center column + Legend item 1
        MutableComponent northLbl = plain("ПН", theme.secondaryText());
        int northX = centerColMidX - estimatePixelWidth(northLbl) / 2;
        lines.add(twoColRow(northX, northLbl, LEGEND_CARD_X + 10, legendItems[0]));

        // Rows 5..19 (indices 1..15): 15 map rows with ЗХ / СХ on the center row (dr == 0)
        for (int rIdx = 0; rIdx < rows; rIdx++) {
            int dr = rIdx - halfR;
            MutableComponent mapRow = Component.empty();
            int rowStartX = gridStartX;
            if (dr == 0) {
                MutableComponent west = plain("ЗХ ", theme.secondaryText());
                rowStartX = Math.max(10, gridStartX - estimatePixelWidth(west));
                mapRow.append(west);
            }
            StringBuilder squares = new StringBuilder(cols);
            for (int dc = -halfC; dc <= halfC; dc++) {
                RegionGrid.GridCell c = new RegionGrid.GridCell(center.gx + dc, center.gz + dr);
                boolean isCursor = (cursor != null && c.equals(cursor));
                boolean isPlayer = c.equals(playerCell);
                boolean isOwn = ownCells.contains(c);
                LhtrkZonesMod.ZoneEntry other = isOwn ? null : LhtrkZonesMod.findZoneAtCell(c);
                LhtrkZonesMod.ZoneEntry otherBuf = (isOwn || other != null) ? null : LhtrkZonesMod.findConflictingOtherRegion(c, ownZone);
                boolean isSpawn = LhtrkZonesMod.isCellSpawnProtected(c);
                boolean isAdj = !isOwn && other == null && otherBuf == null && !isSpawn && adjCells.contains(c);

                if (isCursor) squares.append(MAP_CELL_CURSOR);
                else if (isPlayer) squares.append(MAP_CELL_PLAYER);
                else if (isOwn) squares.append(MAP_CELL_OWN);
                else if (isAdj) squares.append(MAP_CELL_SLOT);
                else if (other != null || isSpawn) squares.append(MAP_CELL_OTHER);
                else if (otherBuf != null) squares.append(MAP_CELL_BUFFER);
                else squares.append(MAP_CELL_FREE);
            }
            mapRow.append(Component.literal(squares.toString()).setStyle(Style.EMPTY.withColor(0xFFFFFF).withoutShadow()));
            if (dr == 0) {
                mapRow.append(plain(" СХ", theme.secondaryText()));
            }
            lines.add(twoColRow(rowStartX, mapRow, LEGEND_CARD_X + 10, legendItems[rIdx + 1]));
        }

        // Row 20 (index 16): Compass ПД centered directly below center column
        MutableComponent southLbl = plain("ПД", theme.secondaryText());
        int southX = centerColMidX - estimatePixelWidth(southLbl) / 2;
        lines.add(twoColRow(southX, southLbl, LEGEND_CARD_X + 10, legendItems[rows + 1]));

        // Row 21: Bottom breathing room inside 200px cards
        lines.add(blankGridLine());
    }

    private static MutableComponent legendEntry(String cellGlyph, String label, ThemeSpec theme) {
        return Component.literal(cellGlyph).setStyle(Style.EMPTY.withColor(0xFFFFFF).withoutShadow())
                .append(plain(" " + label, theme.primaryText()));
    }

    private static MutableComponent twoColRow(int leftX, MutableComponent left, int rightX, MutableComponent right) {
        MutableComponent row = Component.empty();
        int cur = 0;
        if (left != null) {
            if (leftX > cur) {
                row.append(noShadowShift(leftX - cur));
                cur = leftX;
            }
            row.append(left);
            cur += estimatePixelWidth(left);
        }
        if (right != null) {
            int dx = rightX - cur;
            if (dx != 0) row.append(noShadowShift(dx));
            row.append(right);
            cur = rightX + estimatePixelWidth(right);
        }
        int rem = GRID_WIDTH - cur;
        if (rem != 0) row.append(noShadowShift(rem));
        return row;
    }

    private static void appendGuideCardLines(List<MutableComponent> out, ThemeSpec theme, List<MutableComponent> contentLines) {
        int startSize = out.size();
        out.add(fullWidthCardAnchorLine(theme.cardGuideL(), theme.cardGuideR(), 190));
        if (!contentLines.isEmpty()) {
            out.add(contentLines.get(0));
            out.add(blankGridLine());
            for (int i = 1; i < contentLines.size(); i++) {
                out.add(contentLines.get(i));
            }
        }
        while (out.size() - startSize < 8) {
            out.add(blankGridLine());
        }
    }

    private static void appendDescCardLines(List<MutableComponent> out, ThemeSpec theme, List<MutableComponent> contentLines) {
        int startSize = out.size();
        out.add(fullWidthCardAnchorLine(theme.cardRegDescL(), theme.cardRegDescR(), 190));
        if (!contentLines.isEmpty()) {
            out.add(contentLines.get(0));
            out.add(blankGridLine());
            for (int i = 1; i < contentLines.size(); i++) {
                out.add(contentLines.get(i));
            }
        }
        while (out.size() - startSize < 10) {
            out.add(blankGridLine());
        }
    }

    private static MutableComponent plaqueHeaderText(String text, ThemeSpec theme, int color, boolean boldHeaders) {
        if ("book".equals(theme.id())) {
            Style st = Style.EMPTY.withColor(0xFFF4DC);
            if (boldHeaders) st = st.withFont(theme.headerFont());
            return Component.literal(text).setStyle(st);
        }
        return headerText(text, theme, color, boldHeaders);
    }

    // ==================== THEME LOADING (FROM PROFILE JSON) ====================

    private static ViewerStyle loadViewerStyle(ServerPlayer viewer) {
        String themeId = "dark";
        int accent = 0xEF7FAA;
        boolean boldHeaders = true;
        try {
            Path serverDir = LhtrkZonesMod.getServerDir();
            if (serverDir != null && viewer != null) {
                Path file = serverDir.resolve("config").resolve("lhtrk_profiles").resolve(viewer.getUUID() + ".json");
                if (Files.exists(file)) {
                    String raw = Files.readString(file, StandardCharsets.UTF_8);
                    JsonObject obj = JsonParser.parseString(raw).getAsJsonObject();
                    if (obj.has("theme") && !obj.get("theme").isJsonNull()) {
                        themeId = obj.get("theme").getAsString();
                    }
                    if (obj.has("accentColor") && !obj.get("accentColor").isJsonNull()) {
                        accent = parseAccent(obj.get("accentColor").getAsString(), accent);
                    }
                    if (obj.has("boldHeaders") && !obj.get("boldHeaders").isJsonNull()) {
                        boldHeaders = obj.get("boldHeaders").getAsBoolean();
                    }
                }
            }
        } catch (Exception ignored) {
        }
        ThemeSpec spec = switch (themeId) {
            case "mayak_light", "light" -> THEME_MAYAK_LIGHT;
            case "book" -> THEME_BOOK;
            case "grimoire" -> THEME_GRIMOIRE;
            default -> THEME_MONO_DARK;
        };
        if (spec.lightBg()) {
            accent = clampForLightBg(accent);
        }
        return new ViewerStyle(spec, accent, boldHeaders);
    }

    private static int parseAccent(String spec, int fallback) {
        if (spec == null || spec.isBlank()) return fallback;
        String clean = spec.trim();
        if (clean.startsWith("grad:") && clean.length() >= 12) {
            clean = clean.substring(5, 12);
        }
        if (clean.startsWith("#")) clean = clean.substring(1);
        try {
            return Integer.parseInt(clean, 16) & 0xFFFFFF;
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    // ==================== DIALOG & GLYPH HELPERS ====================

    private static String accessLabel(String bt) {
        return switch (bt) {
            case "open" -> "Відкритий регіон";
            case "closed" -> "Закритий регіон";
            default -> "Особиста база";
        };
    }

    private static int errorCol(ThemeSpec theme) {
        return theme.lightBg() ? 0xB91C1C : 0xFF6B6B;
    }

    private static int liftLeatherBtnColor(ThemeSpec theme, int rgb) {
        if (!"book".equals(theme.id())) return rgb;
        int r = (rgb >> 16) & 0xFF, g = (rgb >> 8) & 0xFF, b = rgb & 0xFF;
        double lum = (0.299 * r + 0.587 * g + 0.114 * b) / 255.0;
        if (lum >= 0.65) return rgb;
        r = (int) (r + (255 - r) * 0.60);
        g = (int) (g + (255 - g) * 0.60);
        b = (int) (b + (255 - b) * 0.60);
        return ((r & 0xFF) << 16) | ((g & 0xFF) << 8) | (b & 0xFF);
    }

    private static MutableComponent plain(String text, int color) {
        return Component.literal(text).setStyle(Style.EMPTY.withColor(color).withoutShadow());
    }

    private static MutableComponent headerText(String text, ThemeSpec theme, int color, boolean boldHeaders) {
        Style st = Style.EMPTY.withColor(color).withoutShadow();
        if (boldHeaders) {
            st = st.withFont(theme.headerFont());
        }
        return Component.literal(text).setStyle(st);
    }

    private static MutableComponent iconPrefix(String iconGlyph) {
        return Component.literal(iconGlyph).setStyle(Style.EMPTY.withColor(0xFFFFFF).withoutShadow());
    }

    private static MutableComponent noShadowShift(int px) {
        return Component.literal(pxShift(px)).setStyle(Style.EMPTY.withoutShadow());
    }

    private static MutableComponent subTextColLine(MutableComponent text) {
        int tw = estimatePixelWidth(text);
        MutableComponent row = Component.empty()
                .append(noShadowShift(SUB_TEXT_X))
                .append(text);
        int rem = GRID_WIDTH - SUB_TEXT_X - tw;
        if (rem != 0) row.append(noShadowShift(rem));
        return row;
    }

    private static MutableComponent withSubMiniAvatar(MutableComponent baseRow, List<Component> avatarLayers) {
        if (avatarLayers == null || avatarLayers.isEmpty()) return baseRow;
        MutableComponent prefix = Component.empty();
        prefix.append(noShadowShift(SUB_AV_X));
        for (Component layer : avatarLayers) {
            prefix.append(layer);
        }
        prefix.append(noShadowShift(-SUB_AV_X));
        return prefix.append(baseRow);
    }

    private static MutableComponent blankGridLine() {
        return noShadowShift(GRID_WIDTH);
    }

    private static MutableComponent cardLine(MutableComponent content) {
        int padX = 12;
        int cw = estimatePixelWidth(content);
        MutableComponent row = Component.empty()
                .append(noShadowShift(padX))
                .append(content);
        int rem = GRID_WIDTH - padX - cw;
        if (rem != 0) row.append(noShadowShift(rem));
        return row;
    }

    private static void padCardLines(List<MutableComponent> lines, int target) {
        while (lines.size() < target) {
            lines.add(blankGridLine());
        }
    }

    private static List<DialogBody> bodyFromLines(List<MutableComponent> lines) {
        MutableComponent combined = Component.empty();
        for (int i = 0; i < lines.size(); i++) {
            if (i > 0) combined.append(Component.literal("\n"));
            combined.append(lines.get(i));
        }
        return List.of(new PlainMessage(combined, UNIFIED_WIDGET_WIDTH));
    }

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

    private static MutableComponent statusBarLine(MutableComponent content, ThemeSpec theme) {
        int padX = "grimoire".equals(theme.id()) ? 14 : 10;
        int cw = estimatePixelWidth(content);
        String barSeq = "" + theme.hdrBarL() + '\uE130' + theme.hdrBarR() + pxShift(-381) + pxShift(padX);
        MutableComponent row = Component.empty()
                .append(Component.literal(barSeq).setStyle(Style.EMPTY.withColor(0xFFFFFF).withoutShadow()))
                .append(content);
        int rem = GRID_WIDTH - padX - cw;
        if (rem != 0) row.append(noShadowShift(rem));
        return row;
    }

    private static MutableComponent headerPlaque(Component labelContent, ThemeSpec theme) {
        int padX = "grimoire".equals(theme.id()) ? 16 : 12;
        String barSeq = "" + theme.hdrBarL() + '\uE130' + theme.hdrBarR() + pxShift(-381) + pxShift(padX);
        MutableComponent bg = Component.literal(barSeq)
                .setStyle(Style.EMPTY.withFont(FONT_PROFILE_UI).withColor(0xFFFFFF).withoutShadow());
        return bg.append(withProfileBaseFont(labelContent));
    }

    private static int plaqueColor(ThemeSpec theme, int color) {
        return "book".equals(theme.id()) ? 0xFFF4DC : color;
    }

    private static MutableComponent fullWidthCardAnchorLine(char leftHalf, char rightHalf, int rightHalfW) {
        int leftAdv = (GRID_WIDTH / 2) + CARD_PAD + 1;
        int endX = -CARD_PAD + leftAdv - 1 + (rightHalfW + 1);
        return Component.empty()
                .append(Component.literal(pxShift(-CARD_PAD) + leftHalf + '\uE130' + rightHalf + pxShift(-endX))
                        .setStyle(Style.EMPTY.withColor(0xFFFFFF).withoutShadow()))
                .append(noShadowShift(GRID_WIDTH));
    }

    private static Component withOuterWindow(MutableComponent cleanTitle, ThemeSpec theme) {
        int titleW = estimatePixelWidth(cleanTitle);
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

    private static ActionButton styledBtn189(ThemeSpec theme, String iconGlyph, String text, int color,
                                             String actionPath, CompoundTag payload) {
        int col = liftLeatherBtnColor(theme, color);
        MutableComponent content = Component.empty();
        if (iconGlyph != null && !iconGlyph.isEmpty()) {
            content.append(iconPrefix(iconGlyph)).append(Component.literal(" "));
        }
        content.append(Component.literal(text).withColor(col));

        int contentW = estimatePixelWidth(content);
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
                new CommonButtonData(skinned, Optional.empty(), 188),
                Optional.of(new CustomAll(Identifier.fromNamespaceAndPath(NS, actionPath), Optional.of(payload)))
        );
    }

    private static ActionButton styledUrlBtn189(ThemeSpec theme, String iconGlyph, String text, int color,
                                                String url, String hoverTip) {
        int col = liftLeatherBtnColor(theme, color);
        MutableComponent content = Component.empty();
        if (iconGlyph != null && !iconGlyph.isEmpty()) {
            content.append(iconPrefix(iconGlyph)).append(Component.literal(" "));
        }
        content.append(Component.literal(text).withColor(col));

        int contentW = estimatePixelWidth(content);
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

    private static ActionButton styledCloseBtn189(ThemeSpec theme) {
        int closeCol = liftLeatherBtnColor(theme, errorCol(theme));
        MutableComponent content = iconPrefix(ICON_CLOSE).append(Component.literal(" Закрити").withColor(closeCol));
        int contentW = estimatePixelWidth(content);
        if ((contentW & 1) != 0) {
            content.append(noShadowShift(1));
            contentW += 1;
        }
        int skinPxW = 188;
        int dx = -(skinPxW - contentW) / 2;
        MutableComponent skinned = Component.literal(pxShift(dx) + theme.btn189() + pxShift(-(dx + skinPxW + 1)))
                .setStyle(Style.EMPTY.withColor(0xFFFFFF).withoutShadow())
                .append(content);
        return new ActionButton(new CommonButtonData(skinned, 188), Optional.empty());
    }

    private static void showDialog(
            ServerPlayer player,
            Component title,
            List<DialogBody> body,
            List<Input> inputs,
            List<ActionButton> actions,
            int columns
    ) {
        List<ActionButton> safeActions = actions.stream().map(RegionDialog::withProfileBaseFont).toList();
        CommonDialogData common = new CommonDialogData(
                withProfileBaseFont(title),
                Optional.empty(),
                true,
                false,
                DialogAction.CLOSE,
                withProfileBaseFont(body),
                inputs
        );
        Dialog dialog = new MultiActionDialog(common, safeActions, Optional.empty(), columns);
        player.openDialog(Holder.direct(dialog));
    }

    private static void showDialogWithFooter(
            ServerPlayer player,
            Component title,
            List<DialogBody> body,
            List<Input> inputs,
            List<ActionButton> actions,
            int columns,
            ActionButton footerButton
    ) {
        List<ActionButton> safeActions = new ArrayList<>(actions);
        Optional<ActionButton> safeExit = Optional.ofNullable(footerButton);
        if (safeActions.isEmpty() && footerButton != null) {
            safeActions.add(footerButton);
            safeExit = Optional.empty();
        }
        safeActions = safeActions.stream().map(RegionDialog::withProfileBaseFont).toList();
        safeExit = safeExit.map(RegionDialog::withProfileBaseFont);
        CommonDialogData common = new CommonDialogData(
                withProfileBaseFont(title),
                Optional.empty(),
                true,
                false,
                DialogAction.CLOSE,
                withProfileBaseFont(body),
                inputs
        );
        Dialog dialog = new MultiActionDialog(common, safeActions, safeExit, columns);
        player.openDialog(Holder.direct(dialog));
    }

    private static Component withProfileBaseFont(Component component) {
        if (component == null) return null;
        if (!FontDescription.DEFAULT.equals(component.getStyle().getFont())) return component;
        return component.copy().withStyle(style -> style.withFont(FONT_PROFILE_UI));
    }

    private static ActionButton withProfileBaseFont(ActionButton button) {
        if (button == null) return null;
        CommonButtonData data = button.button();
        CommonButtonData updated = new CommonButtonData(
                withProfileBaseFont(data.label()),
                data.tooltip().map(RegionDialog::withProfileBaseFont),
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

    private static int estimatePixelWidth(Component comp) {
        int[] total = {0};
        comp.visit((style, text) -> {
            boolean isHeader = FONT_HEADER_SANS.equals(style.getFont()) || FONT_HEADER_BOOK.equals(style.getFont());
            for (int i = 0; i < text.length(); i++) {
                int cp = text.charAt(i);
                if (cp >= 0xE120 && cp <= 0xE127) {
                    total[0] += (1 << (cp - 0xE120));
                    continue;
                }
                if (cp >= 0xE130 && cp <= 0xE138) {
                    total[0] -= (1 << (cp - 0xE130));
                    continue;
                }
                if (cp >= 0xE140 && cp <= 0xE17C) {
                    total[0] += (cp >= 0xE170 ? 14 : 11);
                    continue;
                }
                if (cp >= 0xE240 && cp <= 0xE246) {
                    total[0] += 9;
                    continue;
                }
                if (cp >= 0xE000 && cp <= 0xF8FF) continue;
                int w = charPxWidth(cp);
                total[0] += w + (isHeader ? 1 : 0);
            }
            return Optional.empty();
        }, Style.EMPTY);
        return total[0];
    }

    private static final Map<Integer, Integer> EXACT_CHAR_WIDTHS = new HashMap<>();

    static {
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
                0x25C6, 7, 0x25A0, 6, 0x25CB, 6, 0x25CF, 5, 0x2605, 8, 0x2714, 7, 0x2718, 7, 0x274C, 7, 0x2764, 8
        };
        for (int i = 0; i < pairs.length; i += 2) {
            EXACT_CHAR_WIDTHS.put(pairs[i], pairs[i + 1]);
        }
    }

    private static int charPxWidth(int cp) {
        return EXACT_CHAR_WIDTHS.getOrDefault(cp, 6);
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

    private static int clampForLightBg(int rgb) {
        int r = (rgb >> 16) & 0xFF, g = (rgb >> 8) & 0xFF, b = rgb & 0xFF;
        double lum = (0.299 * r + 0.587 * g + 0.114 * b) / 255.0;
        if (lum > 0.48) {
            double f = 0.45 / lum;
            r = (int) (r * f);
            g = (int) (g * f);
            b = (int) (b * f);
        }
        return ((r & 0xFF) << 16) | ((g & 0xFF) << 8) | (b & 0xFF);
    }

    private static String sanitizeLine(String raw, int maxLen) {
        if (raw == null) return "";
        String clean = LhtrkText.stripPua(raw).replaceAll("[\\p{Cc}\\p{Cf}]", " ").trim();
        return clean.length() > maxLen ? clean.substring(0, maxLen) : clean;
    }

    private static String sanitizeMultiline(String raw, int maxLen) {
        if (raw == null) return "";
        String clean = LhtrkText.stripPua(raw).replace("\r", "").trim();
        return clean.length() > maxLen ? clean.substring(0, maxLen) : clean;
    }

    private static String trimText(String s, int maxChars) {
        if (s == null) return "";
        return s.length() > maxChars ? (s.substring(0, maxChars - 1) + "…") : s;
    }
}
