package lhtrk_sndct.zones;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import lhtrk_sndct.core.LhtrkText;
import net.minecraft.core.Holder;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.FontDescription;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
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
import net.minecraft.server.dialog.action.StaticAction;
import net.minecraft.server.dialog.body.DialogBody;
import net.minecraft.server.dialog.body.PlainMessage;
import net.minecraft.server.dialog.input.TextInput;
import net.minecraft.server.level.ServerPlayer;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Native Minecraft 26.3 Dialog UI for Cooperatives ({@code /coop}, {@code /кооп}).
 * Supports all 4 active themes: {@code mono_dark}, {@code mayak_light}, {@code book}, {@code grimoire}.
 */
public final class CoopDialog {
    private static final String NS = "lhtrk_coop";
    private static final int GRID_WIDTH = 380;
    private static final int CARD_PAD = 12;
    private static final int UNIFIED_WIDGET_WIDTH = 430;

    private static final String ICON_BACK = "\uE140";
    private static final String ICON_NEXT = "\uE142";
    private static final String ICON_SAVE = "\uE143";
    private static final String ICON_TRASH = "\uE14A";
    private static final String ICON_ADD_FRIEND = "\uE14B";
    private static final String ICON_REGION = "\uE14E";
    private static final String ICON_GEAR = "\uE156";
    private static final String ICON_CLOSE = "\uE157";
    private static final String ICON_STAR = "\uE158";
    private static final String ICON_FRIENDS = "\uE179";

    private static final FontDescription FONT_PROFILE_UI =
            new FontDescription.Resource(Identifier.fromNamespaceAndPath("mayak", "profile_ui"));
    private static final FontDescription FONT_HEADER_SANS =
            new FontDescription.Resource(Identifier.fromNamespaceAndPath("mayak", "header"));
    private static final FontDescription FONT_HEADER_BOOK =
            new FontDescription.Resource(Identifier.fromNamespaceAndPath("mayak", "book_header"));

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
        char cardGuideL() { return (char) (glyphBase + 10); }
        char cardGuideR() { return (char) (glyphBase + 11); }
        char hdrBarL()    { return (char) (glyphBase + 12); }
        char hdrBarR()    { return (char) (glyphBase + 13); }
        String btn189()   { return String.valueOf((char) (glyphBase + 19)); }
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
            232, 202, FONT_HEADER_BOOK
    );

    private record ViewerStyle(ThemeSpec theme, int accentRgb, boolean boldHeaders) {}

    private CoopDialog() {
    }

    public static void openMain(ServerPlayer viewer) {
        openMain(viewer, null, false);
    }

    /** OP-only UI inspection helper for live 1:1 screenshot QA: /cooptour <player> <screen> */
    public static boolean openTourScreen(ServerPlayer viewer, String screen) {
        if (screen == null) return false;
        switch (screen.toLowerCase(Locale.ROOT)) {
            case "main" -> openMain(viewer, null, false);
            case "main_empty" -> openNoCoopMain(viewer, null, false);
            case "members" -> openMembers(viewer, null, false);
            case "settings" -> openSettings(viewer, null, false);
            case "leave_confirm" -> openLeaveConfirm(viewer);
            default -> {
                return false;
            }
        }
        return true;
    }

    public static void handleAction(ServerPlayer viewer, String path, CompoundTag tag) {
        if (viewer == null || path == null) return;
        CoopManager cm = LhtrkZonesMod.getCoopManager();
        MinecraftServer server = viewer.level().getServer();
        long now = System.currentTimeMillis();

        switch (path) {
            case "main" -> openMain(viewer, null, false);
            case "create" -> {
                String name = sanitizeLine(tag.getStringOr("coop_name", ""), 32);
                CoopManager.ActionResult res = cm.createCoop(viewer.getUUID(), viewer.getName().getString(), name, now);
                openMain(viewer, res.message(), !res.ok());
            }
            case "accept" -> {
                CoopManager.PendingInvite inv = cm.getPendingInvite(viewer.getUUID(), now);
                int maxLvl = -1;
                if (inv != null && inv.coopId != null) {
                    maxLvl = coopHighestZoneLevel(cm.findById(inv.coopId));
                }
                CoopManager.ActionResult res = cm.acceptInvite(
                        viewer.getUUID(), viewer.getName().getString(),
                        LhtrkZonesMod.getCoopMaxMembers(), LhtrkZonesMod.getCoopNewbieMinDays(), maxLvl, now
                );
                if (res.ok()) LhtrkZonesMod.syncBlueMap();
                openMain(viewer, res.message(), !res.ok());
            }
            case "members" -> openMembers(viewer, null, false);
            case "invite" -> {
                String targetName = sanitizeLine(tag.getStringOr("invite_nick", ""), 20);
                if (targetName.isEmpty()) {
                    openMembers(viewer, "Введи нік гравця, якого хочеш запросити.", true);
                    return;
                }
                ServerPlayer target = server.getPlayerList().getPlayerByName(targetName);
                if (target == null) {
                    openMembers(viewer, "Гравець «" + targetName + "» має бути онлайн.", true);
                    return;
                }
                int maxLvl = coopHighestZoneLevel(cm.findByMember(viewer.getUUID()));
                CoopManager.ActionResult res = cm.invite(
                        viewer.getUUID(), viewer.getName().getString(),
                        target.getUUID(), target.getName().getString(),
                        null, LhtrkZonesMod.getCoopMaxMembers(), LhtrkZonesMod.getCoopVoteHours(),
                        LhtrkZonesMod.getCoopNewbieMinDays(), maxLvl, now
                );
                if (res.ok() && res.invite() != null) {
                    target.sendSystemMessage(Component.literal("✦ " + viewer.getName().getString()
                            + " запрошує тебе в кооператив «" + res.invite().coopName + "»! Відкрий /coop").withColor(0xC77DFF));
                }
                openMembers(viewer, res.message(), !res.ok());
            }
            case "kick_vote" -> {
                String targetName = tag.getStringOr("name", "");
                CoopManager.ActionResult res = cm.startKickVote(
                        viewer.getUUID(), targetName, LhtrkZonesMod.getCoopVoteHours(), now
                );
                openMembers(viewer, res.message(), !res.ok());
            }
            case "vote_yes", "vote_no" -> {
                boolean approve = "vote_yes".equals(path);
                CoopManager.ActionResult res = cm.castVote(
                        viewer.getUUID(), approve,
                        LhtrkZonesMod.getCoopMaxMembers(),
                        LhtrkZonesMod.getCoopLeaveCooldownDays(),
                        LhtrkZonesMod.getCoopVoteHours(),
                        now,
                        LhtrkZonesMod::getOwnMaxZoneLevel,
                        u -> LhtrkZonesMod.computeActivityScore(server, u)
                );
                if (res.ok() && res.coop() != null) LhtrkZonesMod.syncBlueMap();
                String ret = tag.getStringOr("ret", "main");
                if ("members".equals(ret)) {
                    openMembers(viewer, res.message(), !res.ok());
                } else {
                    openMain(viewer, res.message(), !res.ok());
                }
            }
            case "settings" -> openSettings(viewer, null, false);
            case "rename" -> {
                String newName = sanitizeLine(tag.getStringOr("coop_rename", ""), 32);
                CoopManager.ActionResult res = cm.renameCoop(viewer.getUUID(), newName, now);
                openSettings(viewer, res.message(), !res.ok());
            }
            case "transfer" -> {
                String targetName = tag.getStringOr("name", "");
                CoopManager.ActionResult res = cm.transferLeadership(viewer.getUUID(), targetName);
                if (res.ok()) {
                    openMain(viewer, res.message(), false);
                } else {
                    openSettings(viewer, res.message(), true);
                }
            }
            case "leave_confirm" -> openLeaveConfirm(viewer);
            case "leave_exec" -> {
                CoopManager.ActionResult res = cm.leave(
                        viewer.getUUID(), LhtrkZonesMod.getCoopLeaveCooldownDays(), now,
                        LhtrkZonesMod::getOwnMaxZoneLevel,
                        u -> LhtrkZonesMod.computeActivityScore(server, u)
                );
                LhtrkZonesMod.syncBlueMap();
                openMain(viewer, res.message(), !res.ok());
            }
            default -> openMain(viewer, null, false);
        }
    }

    // ==================== SCREENS ====================

    private static void openMain(ServerPlayer viewer, String notice, boolean isError) {
        CoopManager cm = LhtrkZonesMod.getCoopManager();
        cm.cleanupExpired(System.currentTimeMillis());
        CoopManager.CoopEntry coop = cm.findByMember(viewer.getUUID());
        if (coop == null) {
            openNoCoopMain(viewer, notice, isError);
            return;
        }
        ViewerStyle vs = loadViewerStyle(viewer);
        ThemeSpec theme = vs.theme();
        int maxM = LhtrkZonesMod.getCoopMaxMembers();
        boolean isLeader = coop.isLeader(viewer.getUUID());

        // Find highest region level across all coop members
        int bestLvl = -1;
        String bestRegionName = null;
        for (String uStr : coop.memberUuids) {
            try {
                LhtrkZonesMod.ZoneEntry z = LhtrkZonesMod.findPrimaryOwnZone(UUID.fromString(uStr));
                if (z != null && z.resolvedLevel() > bestLvl) {
                    bestLvl = z.resolvedLevel();
                    bestRegionName = z.name;
                }
            } catch (IllegalArgumentException ignored) {}
        }

        String lvlBanner = bestLvl >= 0
                ? ("★ Рівень кооперативу: Рівень " + bestLvl + " («" + trimText(bestRegionName, 22) + "»)  •  " + coop.memberUuids.size() + "/" + maxM)
                : ("◇ Рівень кооперативу: 0 (регіонів ще немає)  •  " + coop.memberUuids.size() + "/" + maxM);

        List<MutableComponent> lines = new ArrayList<>();
        lines.add(statusBarLine(plain(lvlBanner, bestLvl >= 0 ? theme.onlineColor() : theme.secondaryText()), theme));
        lines.add(blankGridLine());

        lines.add(fullWidthCardAnchorLine(theme.cardRpBioL(), theme.cardRpBioR(), theme.rpbioRW()));
        lines.add(cardLine(iconPrefix(ICON_FRIENDS)
                .append(plaqueHeaderText(" Кооператив «" + trimText(coop.name, 26) + "»", theme, vs.accentRgb(), vs.boldHeaders()))));
        lines.add(blankGridLine());
        lines.add(cardLine(plain("Учасники (" + coop.memberUuids.size() + "/" + maxM + "):", theme.mutedText())));

        for (String uStr : coop.memberUuids) {
            boolean memLeader = uStr.equals(coop.leaderUuid);
            String mName = coop.displayNameOf(uStr);
            LhtrkZonesMod.ZoneEntry z = null;
            try {
                z = LhtrkZonesMod.findPrimaryOwnZone(UUID.fromString(uStr));
            } catch (IllegalArgumentException ignored) {}
            String regInfo = (z != null)
                    ? ("Регіон «" + trimText(z.name, 18) + "» (Р." + z.resolvedLevel() + ")")
                    : "Без регіону";
            MutableComponent row = plain(memLeader ? "★ " : "• ", memLeader ? 0xFEE440 : theme.mutedText())
                    .append(plain(mName, memLeader ? theme.primaryText() : theme.secondaryText()))
                    .append(plain("  —  " + regInfo, z != null ? theme.onlineColor() : theme.mutedText()));
            lines.add(cardLine(row));
        }

        // Active vote status (if any)
        CoopManager.CoopVote activeVote = firstEligibleVote(coop, viewer.getUUID());
        if (coop.activeVotes != null && !coop.activeVotes.isEmpty()) {
            CoopManager.CoopVote v = coop.activeVotes.get(0);
            int req = "KICK".equals(v.type) ? (coop.memberUuids.size() - 1) : coop.memberUuids.size();
            String vLabel = "KICK".equals(v.type) ? ("кік " + v.targetName) : ("запрошення " + v.targetName);
            lines.add(blankGridLine());
            lines.add(cardLine(plain("Голосування: " + vLabel + " (" + v.yesVotes.size() + "/" + req + " ЗА; 1 ПРОТИ скасовує)", 0xFEE440)));
        }

        // Reserved empty space inside the card for future cooperative features
        lines.add(blankGridLine());
        lines.add(blankGridLine());
        lines.add(blankGridLine());

        if (notice != null && !notice.isBlank()) {
            lines.add(cardLine(plain(trimText(notice, 58), isError ? errorCol(theme) : theme.onlineColor())));
        } else {
            lines.add(cardLine(plain("Якщо учасник заважає коопу — подай скаргу у відповідних каналах Discord.", theme.mutedText())));
        }
        padCardLines(lines, 20);

        List<ActionButton> actions = new ArrayList<>();
        if (activeVote != null) {
            CompoundTag vt = new CompoundTag(); vt.putString("ret", "main");
            actions.add(styledBtn189(theme, ICON_STAR, "Голосувати: ЗА", theme.onlineColor(), "vote_yes", vt));
            actions.add(styledBtn189(theme, ICON_CLOSE, "Голосувати: ПРОТИ", errorCol(theme), "vote_no", vt));
        }
        actions.add(styledBtn189(theme, ICON_FRIENDS, "Учасники та кік (" + coop.memberUuids.size() + "/" + maxM + ")", theme.btnTextPrimary(), "members", new CompoundTag()));
        if (isLeader) {
            actions.add(styledBtn189(theme, ICON_GEAR, "Налаштування коопу", theme.btnTextPrimary(), "settings", new CompoundTag()));
        }
        actions.add(styledUrlBtn189(theme, ICON_NEXT, "Скарга в Discord", theme.lightBg() ? 0x0E7490 : 0x38BDF8,
                LhtrkZonesMod.getDiscordUrl(), "Відкрити Discord для подачі скарги або заявки"));
        actions.add(styledBtn189(theme, ICON_TRASH, "Вийти з коопу", errorCol(theme), "leave_confirm", new CompoundTag()));

        MutableComponent title = iconPrefix(ICON_FRIENDS).append(headerText(" Кооператив • " + trimText(coop.name, 20), theme, vs.accentRgb(), vs.boldHeaders()));
        showDialogWithFooter(viewer, withOuterWindow(title, theme), bodyFromLines(lines), List.of(), actions, 2, styledCloseBtn189(theme));
    }

    private static void openNoCoopMain(ServerPlayer viewer, String notice, boolean isError) {
        ViewerStyle vs = loadViewerStyle(viewer);
        ThemeSpec theme = vs.theme();
        CoopManager cm = LhtrkZonesMod.getCoopManager();
        CoopManager.PendingInvite inv = cm.getPendingInvite(viewer.getUUID(), System.currentTimeMillis());

        List<MutableComponent> lines = new ArrayList<>();
        lines.add(statusBarLine(plain("◇ Кооператив ще не створено — створи власний або прийми запрошення.", theme.secondaryText()), theme));
        lines.add(blankGridLine());
        lines.add(fullWidthCardAnchorLine(theme.cardGuideL(), theme.cardGuideR(), theme.rpbioRW()));
        lines.add(cardLine(iconPrefix(ICON_FRIENDS).append(plaqueHeaderText(" Що таке Кооператив?", theme, vs.accentRgb(), vs.boldHeaders()))));
        lines.add(cardLine(plain("• До " + LhtrkZonesMod.getCoopMaxMembers() + " гравців разом з організатором.", theme.primaryText())));
        lines.add(cardLine(plain("• Рівень коопу = найвищий рівень регіону серед учасників.", theme.primaryText())));
        lines.add(cardLine(plain("• Виключення гравця — лише 100% голосів ЗА (1 ПРОТИ скасовує).", theme.primaryText())));
        if (inv != null) {
            lines.add(cardLine(plain("✦ Запрошення до «" + inv.coopName + "» від " + inv.inviterName + "!", theme.onlineColor())));
        }
        if (notice != null && !notice.isBlank()) {
            lines.add(cardLine(plain(trimText(notice, 58), isError ? errorCol(theme) : theme.onlineColor())));
        }
        padCardLines(lines, 10);

        List<Input> inputs = List.of(
                new Input("coop_name", new TextInput(
                        380,
                        headerPlaque(plain("Назва нового кооперативу (2–32 символи)", plaqueColor(theme, theme.primaryText())), theme),
                        true,
                        "",
                        32,
                        Optional.empty()
                ))
        );

        List<ActionButton> actions = new ArrayList<>();
        actions.add(styledBtn189(theme, ICON_STAR, "Створити кооператив", theme.onlineColor(), "create", new CompoundTag()));
        if (inv != null) {
            actions.add(styledBtn189(theme, ICON_ADD_FRIEND, "Прийняти: " + trimText(inv.coopName, 14), theme.onlineColor(), "accept", new CompoundTag()));
        }

        MutableComponent title = iconPrefix(ICON_FRIENDS).append(headerText(" Кооперативи Маяка", theme, vs.accentRgb(), vs.boldHeaders()));
        showDialogWithFooter(viewer, withOuterWindow(title, theme), bodyFromLines(lines), inputs, actions, 2, styledCloseBtn189(theme));
    }

    private static void openMembers(ServerPlayer viewer, String notice, boolean isError) {
        CoopManager cm = LhtrkZonesMod.getCoopManager();
        CoopManager.CoopEntry coop = cm.findByMember(viewer.getUUID());
        if (coop == null) {
            openNoCoopMain(viewer, "Ти не перебуваєш у кооперативі.", true);
            return;
        }
        ViewerStyle vs = loadViewerStyle(viewer);
        ThemeSpec theme = vs.theme();
        int maxM = LhtrkZonesMod.getCoopMaxMembers();

        List<MutableComponent> lines = new ArrayList<>();
        lines.add(cardLine(iconPrefix(ICON_FRIENDS)
                .append(plaqueHeaderText(" Учасники «" + trimText(coop.name, 22) + "» (" + coop.memberUuids.size() + "/" + maxM + ")", theme, vs.accentRgb(), vs.boldHeaders()))));
        for (String uStr : coop.memberUuids) {
            boolean memLeader = uStr.equals(coop.leaderUuid);
            String mName = coop.displayNameOf(uStr);
            LhtrkZonesMod.ZoneEntry z = null;
            try {
                z = LhtrkZonesMod.findPrimaryOwnZone(UUID.fromString(uStr));
            } catch (IllegalArgumentException ignored) {}
            String regInfo = (z != null) ? ("«" + trimText(z.name, 16) + "» Р." + z.resolvedLevel()) : "Без регіону";
            lines.add(cardLine(plain((memLeader ? "★ " : "• ") + mName, memLeader ? 0xFEE440 : theme.primaryText())
                    .append(plain(" — " + regInfo, z != null ? theme.onlineColor() : theme.mutedText()))));
        }
        lines.add(cardLine(plain("Кік можливий лише при 100% голосів ЗА (раз на добу за гравця).", theme.mutedText())));
        if (notice != null && !notice.isBlank()) {
            lines.add(cardLine(plain(trimText(notice, 58), isError ? errorCol(theme) : theme.onlineColor())));
        }

        List<Input> inputs = new ArrayList<>();
        if (coop.memberUuids.size() < maxM) {
            inputs.add(new Input("invite_nick", new TextInput(
                    380,
                    headerPlaque(plain("Нік онлайн-гравця для запрошення", plaqueColor(theme, theme.primaryText())), theme),
                    true,
                    "",
                    20,
                    Optional.empty()
            )));
        }

        List<ActionButton> actions = new ArrayList<>();
        if (coop.memberUuids.size() < maxM) {
            actions.add(styledBtn189(theme, ICON_ADD_FRIEND, "Запросити гравця", theme.onlineColor(), "invite", new CompoundTag()));
        }
        CoopManager.CoopVote activeVote = firstEligibleVote(coop, viewer.getUUID());
        if (activeVote != null) {
            CompoundTag vt = new CompoundTag(); vt.putString("ret", "members");
            actions.add(styledBtn189(theme, ICON_STAR, "Голосувати: ЗА", theme.onlineColor(), "vote_yes", vt));
            actions.add(styledBtn189(theme, ICON_CLOSE, "Голосувати: ПРОТИ", errorCol(theme), "vote_no", vt));
        }
        String myUuid = viewer.getUUID().toString();
        for (String uStr : coop.memberUuids) {
            if (uStr.equals(myUuid)) continue;
            String mName = coop.displayNameOf(uStr);
            CompoundTag kt = new CompoundTag();
            kt.putString("name", mName);
            actions.add(styledBtn189(theme, ICON_TRASH, "Кік: " + trimText(mName, 14), errorCol(theme), "kick_vote", kt));
        }

        ActionButton back = styledBtn189(theme, ICON_BACK, "Назад до коопу", theme.btnTextPrimary(), "main", new CompoundTag());
        MutableComponent title = iconPrefix(ICON_FRIENDS).append(headerText(" Учасники коопу", theme, vs.accentRgb(), vs.boldHeaders()));
        showDialogWithFooter(viewer, withOuterWindow(title, theme), List.of(guideCardBody(theme, lines)), inputs, actions, 2, back);
    }

    private static void openSettings(ServerPlayer viewer, String notice, boolean isError) {
        CoopManager cm = LhtrkZonesMod.getCoopManager();
        CoopManager.CoopEntry coop = cm.findByMember(viewer.getUUID());
        if (coop == null) {
            openNoCoopMain(viewer, "Ти не перебуваєш у кооперативі.", true);
            return;
        }
        if (!coop.isLeader(viewer.getUUID())) {
            openMain(viewer, "Налаштування доступні лише організатору коопу.", true);
            return;
        }
        ViewerStyle vs = loadViewerStyle(viewer);
        ThemeSpec theme = vs.theme();

        List<MutableComponent> lines = new ArrayList<>();
        lines.add(cardLine(iconPrefix(ICON_GEAR)
                .append(plaqueHeaderText(" Налаштування організатора", theme, vs.accentRgb(), vs.boldHeaders()))));
        lines.add(cardLine(plain("Перейменуй кооператив або передай лідерство іншому учаснику.", theme.primaryText())));
        lines.add(cardLine(plain("Якщо ти вийдеш — лідерство перейде до найвищого рівня/активного.", theme.secondaryText())));
        if (notice != null && !notice.isBlank()) {
            lines.add(cardLine(plain(trimText(notice, 58), isError ? errorCol(theme) : theme.onlineColor())));
        }

        List<Input> inputs = List.of(
                new Input("coop_rename", new TextInput(
                        380,
                        headerPlaque(plain("Нова назва кооперативу (2–32 символи)", plaqueColor(theme, theme.primaryText())), theme),
                        true,
                        coop.name != null ? coop.name : "",
                        32,
                        Optional.empty()
                ))
        );

        List<ActionButton> actions = new ArrayList<>();
        actions.add(styledBtn189(theme, ICON_SAVE, "Зберегти назву", theme.onlineColor(), "rename", new CompoundTag()));
        String myUuid = viewer.getUUID().toString();
        for (String uStr : coop.memberUuids) {
            if (uStr.equals(myUuid)) continue;
            String mName = coop.displayNameOf(uStr);
            CompoundTag tt = new CompoundTag();
            tt.putString("name", mName);
            actions.add(styledBtn189(theme, ICON_STAR, "Лідер → " + trimText(mName, 12), theme.btnTextPrimary(), "transfer", tt));
        }

        ActionButton back = styledBtn189(theme, ICON_BACK, "Назад до коопу", theme.btnTextPrimary(), "main", new CompoundTag());
        MutableComponent title = iconPrefix(ICON_GEAR).append(headerText(" Налаштування коопу", theme, vs.accentRgb(), vs.boldHeaders()));
        showDialogWithFooter(viewer, withOuterWindow(title, theme), List.of(guideCardBody(theme, lines)), inputs, actions, 2, back);
    }

    private static void openLeaveConfirm(ServerPlayer viewer) {
        CoopManager cm = LhtrkZonesMod.getCoopManager();
        CoopManager.CoopEntry coop = cm.findByMember(viewer.getUUID());
        if (coop == null) {
            openNoCoopMain(viewer, null, false);
            return;
        }
        ViewerStyle vs = loadViewerStyle(viewer);
        ThemeSpec theme = vs.theme();

        List<MutableComponent> lines = new ArrayList<>();
        lines.add(fullWidthCardAnchorLine(theme.cardRpBioL(), theme.cardRpBioR(), theme.rpbioRW()));
        lines.add(cardLine(headerText("Вихід з кооперативу «" + coop.name + "»", theme, errorCol(theme), vs.boldHeaders())));
        lines.add(blankGridLine());
        lines.add(cardLine(plain("Після виходу діятиме кулдаун на вступ у новий кооп (" + LhtrkZonesMod.getCoopLeaveCooldownDays() + " дн.).", theme.primaryText())));
        if (coop.isLeader(viewer.getUUID()) && coop.memberUuids.size() > 1) {
            lines.add(cardLine(plain("Лідерство автоматично перейде до гравця з найбільшим рівнем регіону.", theme.secondaryText())));
        } else if (coop.memberUuids.size() <= 1) {
            lines.add(cardLine(plain("Ти єдиний учасник — кооператив буде розпущено.", theme.secondaryText())));
        }
        padCardLines(lines, 14);

        List<ActionButton> actions = List.of(
                styledBtn189(theme, ICON_TRASH, "Так, вийти з коопу", errorCol(theme), "leave_exec", new CompoundTag()),
                styledBtn189(theme, ICON_BACK, "Скасувати", theme.btnTextPrimary(), "main", new CompoundTag())
        );
        MutableComponent title = iconPrefix(ICON_TRASH).append(headerText(" Підтвердження", theme, errorCol(theme), vs.boldHeaders()));
        showDialog(viewer, withOuterWindow(title, theme), bodyFromLines(lines), List.of(), actions, 2);
    }

    // ==================== HELPERS ====================

    private static int coopHighestZoneLevel(CoopManager.CoopEntry coop) {
        if (coop == null) return -1;
        int best = -1;
        for (String uStr : coop.memberUuids) {
            try {
                LhtrkZonesMod.ZoneEntry z = LhtrkZonesMod.findPrimaryOwnZone(UUID.fromString(uStr));
                if (z != null && z.resolvedLevel() > best) best = z.resolvedLevel();
            } catch (IllegalArgumentException ignored) {}
        }
        return best;
    }

    private static CoopManager.CoopVote firstEligibleVote(CoopManager.CoopEntry coop, UUID viewerUuid) {
        if (coop == null || coop.activeVotes == null) return null;
        String u = viewerUuid.toString();
        for (CoopManager.CoopVote v : coop.activeVotes) {
            if ("KICK".equals(v.type) && u.equals(v.targetUuid)) continue;
            return v;
        }
        return null;
    }

    private static ViewerStyle loadViewerStyle(ServerPlayer viewer) {
        ThemeSpec theme = THEME_MONO_DARK;
        int accent = 0xEF7FAA;
        boolean bold = true;
        try {
            Path dir = LhtrkZonesMod.getServerDir();
            if (dir != null) {
                Path p = dir.resolve("config").resolve("lhtrk_profiles").resolve(viewer.getUUID() + ".json");
                if (Files.exists(p)) {
                    JsonObject obj = JsonParser.parseString(Files.readString(p, StandardCharsets.UTF_8)).getAsJsonObject();
                    if (obj.has("theme") && !obj.get("theme").isJsonNull()) {
                        theme = switch (obj.get("theme").getAsString()) {
                            case "mayak_light", "light" -> THEME_MAYAK_LIGHT;
                            case "book" -> THEME_BOOK;
                            case "grimoire" -> THEME_GRIMOIRE;
                            default -> THEME_MONO_DARK;
                        };
                    }
                    if (obj.has("accentColor") && !obj.get("accentColor").isJsonNull()) {
                        accent = parseColor(obj.get("accentColor").getAsString(), accent);
                    }
                    if (obj.has("boldHeaders") && !obj.get("boldHeaders").isJsonNull()) {
                        bold = obj.get("boldHeaders").getAsBoolean();
                    }
                }
            }
        } catch (Exception ignored) {}
        return new ViewerStyle(theme, accent, bold);
    }

    private static int parseColor(String spec, int fallback) {
        try {
            String s = spec.trim();
            if (s.startsWith("grad:") && s.contains("-")) s = s.substring(5, s.indexOf('-'));
            if (s.startsWith("#")) s = s.substring(1);
            return Integer.parseInt(s, 16) & 0xFFFFFF;
        } catch (Exception e) {
            return fallback;
        }
    }

    private static int errorCol(ThemeSpec theme) {
        return theme.lightBg() ? 0xB91C1C : 0xF87171;
    }

    private static int plaqueColor(ThemeSpec theme, int color) {
        return "book".equals(theme.id()) ? 0xF5E6C8 : color;
    }

    private static MutableComponent plain(String s, int rgb) {
        return Component.literal(s).withStyle(st -> st.withColor(rgb).withItalic(false).withBold(false));
    }

    private static MutableComponent iconPrefix(String glyph) {
        return Component.literal(glyph).withStyle(st -> st.withFont(FONT_PROFILE_UI).withColor(0xFFFFFF).withItalic(false).withBold(false));
    }

    private static MutableComponent headerText(String s, ThemeSpec theme, int rgb, boolean bold) {
        int col = theme.lightBg() ? clampForLightBg(rgb) : rgb;
        return Component.literal(s).withStyle(st -> st.withFont(theme.headerFont()).withColor(col).withBold(bold).withItalic(false));
    }

    private static MutableComponent plaqueHeaderText(String s, ThemeSpec theme, int rgb, boolean bold) {
        int col = "book".equals(theme.id()) ? 0xFDE68A : (theme.lightBg() ? clampForLightBg(rgb) : rgb);
        return Component.literal(s).withStyle(st -> st.withFont(theme.headerFont()).withColor(col).withBold(bold).withItalic(false));
    }

    private static MutableComponent blankGridLine() {
        return Component.literal(pxShift(GRID_WIDTH)).withStyle(st -> st.withFont(FONT_PROFILE_UI));
    }

    private static MutableComponent cardLine(MutableComponent content) {
        int w = exactPixelWidth(content);
        int right = Math.max(0, GRID_WIDTH - (CARD_PAD + w));
        return Component.empty()
                .append(Component.literal(pxShift(CARD_PAD)).withStyle(st -> st.withFont(FONT_PROFILE_UI)))
                .append(content)
                .append(Component.literal(pxShift(right)).withStyle(st -> st.withFont(FONT_PROFILE_UI)));
    }

    private static MutableComponent fullWidthCardAnchorLine(char left, char right, int rightW) {
        return Component.literal(String.valueOf(left) + pxShift(-1) + right + pxShift(GRID_WIDTH - (190 + rightW)))
                .withStyle(st -> st.withFont(FONT_PROFILE_UI).withColor(0xFFFFFF).withItalic(false));
    }

    private static MutableComponent statusBarLine(MutableComponent content, ThemeSpec theme) {
        MutableComponent bg = Component.literal(String.valueOf(theme.hdrBarL()) + pxShift(-1) + theme.hdrBarR())
                .withStyle(st -> st.withFont(FONT_PROFILE_UI).withColor(0xFFFFFF).withItalic(false));
        int tw = exactPixelWidth(content);
        int startX = Math.max(8, (GRID_WIDTH - tw) / 2);
        return Component.empty()
                .append(bg)
                .append(Component.literal(pxShift(-GRID_WIDTH + startX)).withStyle(st -> st.withFont(FONT_PROFILE_UI)))
                .append(content)
                .append(Component.literal(pxShift(Math.max(0, GRID_WIDTH - startX - tw))).withStyle(st -> st.withFont(FONT_PROFILE_UI)));
    }

    private static MutableComponent headerPlaque(MutableComponent label, ThemeSpec theme) {
        int tw = exactPixelWidth(label);
        int pad = Math.max(6, (GRID_WIDTH - tw) / 2);
        return Component.empty()
                .append(Component.literal(String.valueOf(theme.hdrBarL()) + pxShift(-1) + theme.hdrBarR())
                        .withStyle(st -> st.withFont(FONT_PROFILE_UI).withColor(0xFFFFFF).withItalic(false)))
                .append(Component.literal(pxShift(-GRID_WIDTH + pad)).withStyle(st -> st.withFont(FONT_PROFILE_UI)))
                .append(label)
                .append(Component.literal(pxShift(Math.max(0, GRID_WIDTH - pad - tw))).withStyle(st -> st.withFont(FONT_PROFILE_UI)));
    }

    private static DialogBody guideCardBody(ThemeSpec theme, List<MutableComponent> lines) {
        List<MutableComponent> out = new ArrayList<>();
        out.add(fullWidthCardAnchorLine(theme.cardGuideL(), theme.cardGuideR(), theme.rpbioRW()));
        out.addAll(lines);
        padCardLines(out, 9);
        return new PlainMessage(joinLines(out), UNIFIED_WIDGET_WIDTH);
    }

    private static void padCardLines(List<MutableComponent> lines, int target) {
        while (lines.size() < target) lines.add(blankGridLine());
    }

    private static List<DialogBody> bodyFromLines(List<MutableComponent> lines) {
        return List.of(new PlainMessage(joinLines(lines), UNIFIED_WIDGET_WIDTH));
    }

    private static MutableComponent joinLines(List<MutableComponent> lines) {
        MutableComponent out = Component.empty();
        for (int i = 0; i < lines.size(); i++) {
            if (i > 0) out.append(Component.literal("\n"));
            out.append(lines.get(i));
        }
        return out;
    }

    private static MutableComponent withOuterWindow(MutableComponent title, ThemeSpec theme) {
        int tw = exactPixelWidth(title);
        int half = theme.outerHalfW();
        int leftEdge = -202;
        int start = leftEdge + Math.max(0, (404 - tw) / 2);
        return Component.empty()
                .append(Component.literal(pxShift(leftEdge) + theme.winMainTl() + pxShift(-1) + theme.winMainTr()
                        + pxShift(-half * 2) + theme.winMainBl() + pxShift(-1) + theme.winMainBr())
                        .withStyle(st -> st.withFont(FONT_PROFILE_UI).withColor(0xFFFFFF).withItalic(false)))
                .append(Component.literal(pxShift(start - (leftEdge + half * 2))).withStyle(st -> st.withFont(FONT_PROFILE_UI)))
                .append(title);
    }

    private static ActionButton styledBtn189(ThemeSpec theme, String iconGlyph, String label, int colorRgb, String actionPath, CompoundTag payload) {
        MutableComponent text = Component.empty();
        if (iconGlyph != null && !iconGlyph.isEmpty()) {
            text.append(iconPrefix(iconGlyph)).append(plain(" ", colorRgb));
        }
        text.append(plain(label, colorRgb));
        int tw = exactPixelWidth(text);
        int off = Math.max(4, (188 - tw) / 2);
        MutableComponent comp = Component.empty()
                .append(Component.literal(theme.btn189()).withStyle(st -> st.withFont(FONT_PROFILE_UI).withColor(0xFFFFFF).withItalic(false)))
                .append(Component.literal(pxShift(-188 + off)).withStyle(st -> st.withFont(FONT_PROFILE_UI)))
                .append(text)
                .append(Component.literal(pxShift(Math.max(0, 188 - off - tw))).withStyle(st -> st.withFont(FONT_PROFILE_UI)));
        return new ActionButton(
                new CommonButtonData(comp, 189),
                Optional.of(new CustomAll(Identifier.fromNamespaceAndPath(NS, actionPath), Optional.of(payload)))
        );
    }

    private static ActionButton styledUrlBtn189(ThemeSpec theme, String iconGlyph, String label, int colorRgb, String url, String hover) {
        MutableComponent text = Component.empty();
        if (iconGlyph != null && !iconGlyph.isEmpty()) {
            text.append(iconPrefix(iconGlyph)).append(plain(" ", colorRgb));
        }
        text.append(plain(label, colorRgb));
        int tw = exactPixelWidth(text);
        int off = Math.max(4, (188 - tw) / 2);
        MutableComponent comp = Component.empty()
                .append(Component.literal(theme.btn189()).withStyle(st -> st.withFont(FONT_PROFILE_UI).withColor(0xFFFFFF).withItalic(false)))
                .append(Component.literal(pxShift(-188 + off)).withStyle(st -> st.withFont(FONT_PROFILE_UI)))
                .append(text)
                .append(Component.literal(pxShift(Math.max(0, 188 - off - tw))).withStyle(st -> st.withFont(FONT_PROFILE_UI)));
        return new ActionButton(
                new CommonButtonData(comp, Optional.of(Component.literal(hover)), 189),
                Optional.of(new StaticAction(new ClickEvent.OpenUrl(URI.create(url))))
        );
    }

    private static ActionButton styledCloseBtn189(ThemeSpec theme) {
        MutableComponent text = Component.empty()
                .append(iconPrefix(ICON_CLOSE))
                .append(plain(" Закрити", errorCol(theme)));
        int tw = exactPixelWidth(text);
        int off = Math.max(4, (188 - tw) / 2);
        MutableComponent comp = Component.empty()
                .append(Component.literal(theme.btn189()).withStyle(st -> st.withFont(FONT_PROFILE_UI).withColor(0xFFFFFF).withItalic(false)))
                .append(Component.literal(pxShift(-188 + off)).withStyle(st -> st.withFont(FONT_PROFILE_UI)))
                .append(text)
                .append(Component.literal(pxShift(Math.max(0, 188 - off - tw))).withStyle(st -> st.withFont(FONT_PROFILE_UI)));
        return new ActionButton(new CommonButtonData(comp, 189), Optional.empty());
    }

    private static void showDialog(ServerPlayer viewer, MutableComponent title, List<DialogBody> body,
                                   List<Input> inputs, List<ActionButton> actions, int cols) {
        CommonDialogData data = new CommonDialogData(title, Optional.empty(), true, false, DialogAction.CLOSE, body, inputs);
        Dialog dialog = new MultiActionDialog(data, actions, Optional.empty(), cols);
        viewer.openDialog(Holder.direct(dialog));
    }

    private static void showDialogWithFooter(ServerPlayer viewer, MutableComponent title, List<DialogBody> body,
                                             List<Input> inputs, List<ActionButton> actions, int cols, ActionButton footer) {
        CommonDialogData data = new CommonDialogData(title, Optional.empty(), true, false, DialogAction.CLOSE, body, inputs);
        Dialog dialog = new MultiActionDialog(data, actions, Optional.of(footer), cols);
        viewer.openDialog(Holder.direct(dialog));
    }

    private static int exactPixelWidth(Component comp) {
        int[] total = {0};
        comp.visit((style, str) -> {
            FontDescription f = style.getFont();
            boolean isHdr = FONT_HEADER_SANS.equals(f) || FONT_HEADER_BOOK.equals(f);
            for (int i = 0; i < str.length(); ) {
                int cp = str.codePointAt(i);
                i += Character.charCount(cp);
                if (cp >= 0xE120 && cp <= 0xE138) {
                    int[] pos = {1, 2, 4, 8, 16, 32, 64, 128};
                    int[] neg = {-1, -2, -4, -8, -16, -32, -64, -128, -256};
                    if (cp <= 0xE127) total[0] += pos[cp - 0xE120];
                    else if (cp >= 0xE130) total[0] += neg[cp - 0xE130];
                    continue;
                }
                if (cp >= 0xE140 && cp <= 0xE17C) {
                    total[0] += (cp >= 0xE170 ? 14 : 11);
                    continue;
                }
                if (cp >= 0xE000 && cp <= 0xF8FF) continue;
                total[0] += charPxWidth(cp) + (isHdr ? 1 : 0);
            }
            return Optional.empty();
        }, Style.EMPTY);
        return total[0];
    }

    private static final Map<Integer, Integer> EXACT_CHAR_WIDTHS = new HashMap<>();

    static {
        int[] pairs = {
                0x0020, 4, 0x0021, 2, 0x0022, 4, 0x0027, 2, 0x0028, 4, 0x0029, 4, 0x002C, 2, 0x002E, 2,
                0x003A, 2, 0x003B, 2, 0x0049, 4, 0x005B, 4, 0x005D, 4, 0x0066, 5, 0x0069, 2, 0x006B, 5,
                0x006C, 3, 0x0074, 4, 0x00AB, 7, 0x00BB, 7, 0x0406, 4, 0x0407, 4, 0x0414, 7, 0x0416, 8,
                0x0424, 8, 0x0426, 7, 0x0428, 8, 0x0429, 9, 0x042B, 8, 0x042E, 8, 0x0433, 5, 0x0434, 7,
                0x043A, 5, 0x0449, 7, 0x044B, 7, 0x044E, 8, 0x0456, 2, 0x0457, 4, 0x2013, 7, 0x2014, 9,
                0x2022, 3, 0x2026, 8, 0x2192, 8, 0x25C6, 7, 0x2605, 8, 0x2714, 7, 0x2718, 7, 0x2716, 7
        };
        for (int i = 0; i < pairs.length; i += 2) EXACT_CHAR_WIDTHS.put(pairs[i], pairs[i + 1]);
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
            for (int i = 0; i < vals.length; i++) while (rem >= vals[i]) { sb.append(chs[i]); rem -= vals[i]; }
        } else {
            int rem = -px;
            int[] vals = {256, 128, 64, 32, 16, 8, 4, 2, 1};
            char[] chs = {'\uE138', '\uE137', '\uE136', '\uE135', '\uE134', '\uE133', '\uE132', '\uE131', '\uE130'};
            for (int i = 0; i < vals.length; i++) while (rem >= vals[i]) { sb.append(chs[i]); rem -= vals[i]; }
        }
        return sb.toString();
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

    private static String sanitizeLine(String raw, int maxLen) {
        if (raw == null) return "";
        String clean = LhtrkText.stripPua(raw).replaceAll("[\\p{Cc}\\p{Cf}]", " ").trim();
        return clean.length() > maxLen ? clean.substring(0, maxLen) : clean;
    }

    private static String trimText(String s, int maxChars) {
        if (s == null) return "";
        return s.length() > maxChars ? (s.substring(0, maxChars - 1) + "…") : s;
    }
}
