package lhtrk_sndct.profile;

import lhtrk_sndct.access.LhtrkAccessMod;
import lhtrk_sndct.afk.LhtrkAfkMod;
import net.minecraft.advancements.AdvancementHolder;
import net.minecraft.advancements.AdvancementType;
import net.minecraft.advancements.DisplayInfo;
import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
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
import net.minecraft.server.dialog.body.ItemBody;
import net.minecraft.server.dialog.body.PlainMessage;
import net.minecraft.server.dialog.input.SingleOptionInput;
import net.minecraft.server.dialog.input.TextInput;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ItemStackTemplate;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.ItemLore;
import net.minecraft.world.item.component.ResolvableProfile;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

public final class ProfileDialog {
    private static final String NS = "lhtrk_profile";
    private static final int MAX_SHOWCASE = 4;
    private static final int WALL_PER_PAGE = 5;
    private static final int PICKER_PER_PAGE = 8;
    private static final int BODY_WIDTH = 310;

    private static final DateTimeFormatter DATE_SHORT =
            DateTimeFormatter.ofPattern("dd.MM.yyyy").withZone(ZoneId.of("Europe/Kyiv"));
    private static final DateTimeFormatter DATE_TIME =
            DateTimeFormatter.ofPattern("dd.MM HH:mm").withZone(ZoneId.of("Europe/Kyiv"));

    private static final String[][] ACCENT_PALETTE = {
            {"#00F5D4", "Бірюзовий (Маяк)"},
            {"#FEE440", "Золотий"},
            {"#FF70A6", "Неоново-рожевий"},
            {"#4ADE80", "Смарагдовий"},
            {"#38BDF8", "Небесний"},
            {"#C77DFF", "Фіолетовий"},
            {"#FF5555", "Кораловий"}
    };

    private ProfileDialog() {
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
            case "wall_write" -> openWriteWallDialog(viewer, target);
            case "wall_submit" -> {
                String text = sanitizeText(tag.getStringOr("comment", ""), 160);
                if (!text.isEmpty()) {
                    ProfileStorage.addWallComment(target, viewer, text);
                    viewer.sendSystemMessage(Component.literal("✦ Коментар додано на стіну " + target.name + "!").withColor(0x00F5D4));
                }
                openWallDialog(viewer, target, 0);
            }
            case "wall_delete" -> {
                int idx = tag.getIntOr("idx", -1);
                int page = Math.max(0, tag.getIntOr("page", 0));
                if (idx >= 0 && idx < target.wall.size()) {
                    ProfileStorage.WallComment c = target.wall.get(idx);
                    if (isOwner || isStaff || viewer.getUUID().toString().equals(c.authorUuid)) {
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
                String badge = tag.getStringOr("badge", target.pinnedBadge);
                target.bio = bio;
                if (isValidHex(accent)) target.accentColor = accent;
                target.pinnedBadge = "none".equals(badge) ? "" : badge;
                ProfileStorage.save(target);
                viewer.sendSystemMessage(Component.literal("✦ Профіль оновлено!").withColor(0x00F5D4));
                openProfile(viewer, target);
            }
            case "showcase" -> {
                if (!isOwner) return;
                ProfileStorage.updateSnapshot(viewer);
                int page = Math.max(0, tag.getIntOr("page", 0));
                String filter = tag.getStringOr("filter", "").trim();
                openShowcasePicker(viewer, target, page, filter);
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
                        viewer.sendSystemMessage(Component.literal("◇ На вітрині вже максимум " + MAX_SHOWCASE + "/" + MAX_SHOWCASE + " досягнень. Спочатку прибери одне.").withColor(0xFEE440));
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
            case "mod_clearbio" -> {
                if (!isStaff) return;
                target.bio = "";
                ProfileStorage.save(target);
                viewer.sendSystemMessage(Component.literal("✦ Біо гравця " + target.name + " очищено.").withColor(0x00F5D4));
                openProfile(viewer, target);
            }
        }
    }

    // ==================== MAIN STEAM-STYLE PROFILE ====================

    public static void openProfile(ServerPlayer viewer, ProfileStorage.ProfileData data) {
        MinecraftServer server = viewer.level().getServer();
        ServerPlayer targetOnline = server != null ? server.getPlayerList().getPlayer(UUID.fromString(data.uuid)) : null;
        if (targetOnline != null) {
            ProfileStorage.updateSnapshot(targetOnline);
        }

        int accent = parseColor(data.accentColor, 0x00F5D4);
        boolean isOwner = viewer.getUUID().toString().equals(data.uuid);
        boolean isStaff = LhtrkAccessMod.hasStaffAccess(viewer.createCommandSourceStack());

        List<DialogBody> body = new ArrayList<>();

        // 1. Steam Header Card: 32x32 Player Head + Nickname, Title, Status, Role, Key Stats
        ItemStackTemplate headTemplate = buildPlayerHeadTemplate(data, targetOnline, accent);
        MutableComponent headerText = Component.literal(data.name).withStyle(s -> s.withColor(accent).withBold(true));
        if (data.title != null && !data.title.isEmpty()) {
            headerText.append(Component.literal("  «" + data.title + "»").withColor(0xFEE440));
        }
        headerText.append(Component.literal("\n"));

        if (targetOnline != null) {
            if (LhtrkAfkMod.isAfk(targetOnline)) {
                headerText.append(Component.literal("● AFK").withColor(0xAAAAAA));
            } else {
                headerText.append(Component.literal("● У грі").withColor(0x4ADE80));
            }
            String worldName = worldLabel(targetOnline.level().dimension().identifier().toString());
            headerText.append(Component.literal(" • " + worldName).withColor(0x94A3B8));
        } else {
            headerText.append(Component.literal("○ Офлайн").withColor(0x64748B));
            if (data.lastSeenMs > 0) {
                headerText.append(Component.literal(" • був(ла) " + DATE_TIME.format(Instant.ofEpochMilli(data.lastSeenMs))).withColor(0x64748B));
            }
        }

        headerText.append(Component.literal("\n"))
                .append(Component.literal(roleLabel(data.stats.role)).withColor(roleColor(data.stats.role)))
                .append(Component.literal("  •  ").withColor(0x475569))
                .append(Component.literal("⌚ " + formatMinutes(data.stats.playTimeMinutes)).withColor(0xFEE440))
                .append(Component.literal("  •  ").withColor(0x475569))
                .append(Component.literal("★ " + data.stats.advancements + " ачівок").withColor(0xFF70A6));

        ProfileStorage.BadgeDef pinned = findEarnedBadge(data, data.pinnedBadge);
        if (pinned != null) {
            headerText.append(Component.literal("\n"))
                    .append(Component.literal("Бейдж: ").withColor(0x94A3B8))
                    .append(Component.literal(pinned.name).withColor(parseColor(pinned.color, 0xFEE440)));
        }
        if (data.firstJoinedMs > 0) {
            headerText.append(Component.literal("\n"))
                    .append(Component.literal("На Маяку з " + DATE_SHORT.format(Instant.ofEpochMilli(data.firstJoinedMs))).withColor(0x64748B));
        }

        body.add(new ItemBody(headTemplate, Optional.of(new PlainMessage(headerText, 255)), true, true, 32, 32));

        // 2. Bio ("Про себе")
        MutableComponent bioBlock = sectionHeader("Про себе", accent).append(Component.literal("\n"));
        if (data.bio != null && !data.bio.isBlank()) {
            bioBlock.append(Component.literal(data.bio).withColor(0xE2E8F0));
        } else {
            bioBlock.append(Component.literal("Гравець ще не додав опис профілю.").withStyle(s -> s.withColor(0x64748B).withItalic(true)));
        }
        body.add(new PlainMessage(bioBlock, BODY_WIDTH));

        // 3. Achievement Showcase ("Вітрина досягнень")
        int showcaseCount = data.showcaseAdvancements != null ? data.showcaseAdvancements.size() : 0;
        body.add(new PlainMessage(sectionHeader("🏆 Вітрина досягнень (" + showcaseCount + "/" + MAX_SHOWCASE + ")", 0xFEE440), BODY_WIDTH));

        int renderedShowcase = 0;
        if (server != null && data.showcaseAdvancements != null) {
            for (String advIdStr : data.showcaseAdvancements) {
                if (renderedShowcase >= MAX_SHOWCASE) break;
                Identifier id = Identifier.tryParse(advIdStr);
                if (id == null) continue;
                AdvancementHolder holder = server.getAdvancements().get(id);
                if (holder == null || holder.value().display().isEmpty()) continue;
                DisplayInfo disp = holder.value().display().get();

                int frameColor = switch (disp.type()) {
                    case CHALLENGE -> 0xC77DFF;
                    case GOAL -> 0x38BDF8;
                    case TASK -> 0x4ADE80;
                };
                String frameMark = switch (disp.type()) {
                    case CHALLENGE -> "✦ ";
                    case GOAL -> "◆ ";
                    case TASK -> "▸ ";
                };

                MutableComponent advDesc = Component.literal(frameMark).withColor(frameColor)
                        .append(disp.title().copy().withStyle(s -> s.withColor(frameColor).withBold(true)))
                        .append(Component.literal("\n"))
                        .append(disp.description().copy().withColor(0xCBD5E1));

                body.add(new ItemBody(disp.icon(), Optional.of(new PlainMessage(advDesc, 265)), true, true, 18, 18));
                renderedShowcase++;
            }
        }
        if (renderedShowcase == 0) {
            String hint = isOwner
                    ? "Вітрина порожня — натисни «🏆 Вітрина ачівок», щоб виставити до 4 улюблених досягнень."
                    : "Гравець ще не обрав досягнення для вітрини.";
            body.add(new PlainMessage(Component.literal(hint).withStyle(s -> s.withColor(0x64748B).withItalic(true)), BODY_WIDTH));
        }

        // 4. Wall Preview ("Стіна")
        MutableComponent wallBlock = sectionHeader("💬 Стіна (" + data.wall.size() + ")", 0x00F5D4);
        if (data.wall.isEmpty()) {
            wallBlock.append(Component.literal("\n"))
                    .append(Component.literal("На стіні ще немає коментарів — будь першим!").withStyle(s -> s.withColor(0x64748B).withItalic(true)));
        } else {
            int previewCount = Math.min(3, data.wall.size());
            for (int i = 0; i < previewCount; i++) {
                ProfileStorage.WallComment c = data.wall.get(i);
                wallBlock.append(Component.literal("\n"))
                        .append(Component.literal(c.authorName).withStyle(s -> s.withColor(0x38BDF8).withBold(true)))
                        .append(Component.literal(" • " + DATE_TIME.format(Instant.ofEpochMilli(c.timestampMs)) + "\n").withColor(0x64748B))
                        .append(Component.literal("«" + c.text + "»").withColor(0xE2E8F0));
            }
        }
        body.add(new PlainMessage(wallBlock, BODY_WIDTH));

        // 5. Steam Action Buttons (2 columns)
        List<ActionButton> actions = new ArrayList<>();
        actions.add(actionBtn("📊 Статистика і бейджі", 0x38BDF8, 150, "stats", targetTag(data.uuid)));
        actions.add(actionBtn("💬 Стіна (" + data.wall.size() + ")", 0x00F5D4, 150, "wall", targetTag(data.uuid)));
        actions.add(actionBtn("✎ Написати на стіні", 0x4ADE80, 150, "wall_write", targetTag(data.uuid)));

        if (isOwner) {
            actions.add(actionBtn("🏆 Вітрина ачівок", 0xFEE440, 150, "showcase", targetTag(data.uuid)));
            actions.add(actionBtn("⚙ Редагувати профіль", 0xC77DFF, 150, "edit", targetTag(data.uuid)));
        } else if (isStaff) {
            actions.add(actionBtn("🛡 Очистити біо", 0xFF5555, 150, "mod_clearbio", targetTag(data.uuid)));
        }

        Component title = Component.literal("✦ Профіль • " + data.name).withStyle(s -> s.withColor(accent).withBold(true));
        showDialog(viewer, title, body, List.of(), actions, 2, closeButton());
    }

    // ==================== STATS & BADGES DIALOG ====================

    private static void openStatsDialog(ServerPlayer viewer, ProfileStorage.ProfileData data) {
        int accent = parseColor(data.accentColor, 0x00F5D4);
        ProfileStorage.StatsSnapshot s = data.stats;

        List<DialogBody> body = new ArrayList<>();
        body.add(statItem(Items.CLOCK, "⌚ Награний час", 0xFEE440,
                "Усього (без AFK): " + formatMinutes(s.playTimeMinutes)));
        body.add(statItem(Items.NETHER_STAR, "★ Досягнення", 0xFF70A6,
                "Виконано: " + s.advancements));
        body.add(statItem(Items.IRON_PICKAXE, "⛏ Блоки", 0x00F5D4,
                "Зламано: " + formatNum(s.blocksBroken) + "  •  Поставлено: " + formatNum(s.blocksPlaced)));
        body.add(statItem(Items.ELYTRA, "🕊 Подорожі", 0x38BDF8,
                "Пішки/біг: " + formatKm(s.walkMeters) + "  •  На елітрах: " + formatKm(s.elytraMeters)));
        body.add(statItem(Items.DIAMOND_SWORD, "⚔ Бій", 0xFF5555,
                "Убито мобів: " + formatNum(s.mobKills) + "  •  Смертей: " + formatNum(s.deaths)));
        body.add(statItem(Items.DIAMOND, "💎 Знахідки", 0x67E8F9,
                "Алмази: " + formatNum(s.diamondsMined) + "  •  Древні уламки: " + formatNum(s.debrisMined)));

        List<ProfileStorage.BadgeDef> earned = collectEarnedBadges(data);
        body.add(new PlainMessage(sectionHeader("🎖 Бейджі (" + earned.size() + ")", 0xFEE440), BODY_WIDTH));
        for (ProfileStorage.BadgeDef b : earned) {
            Item icon = resolveItem(b.iconItem, Items.GOLD_INGOT);
            boolean isPinned = b.id.equals(data.pinnedBadge);
            MutableComponent bText = Component.literal(b.name + (isPinned ? " ★" : ""))
                    .withStyle(st -> st.withColor(parseColor(b.color, 0xFEE440)).withBold(true))
                    .append(Component.literal("\n" + b.description).withColor(0x94A3B8));
            body.add(new ItemBody(new ItemStackTemplate(icon), Optional.of(new PlainMessage(bText, 265)), true, false, 16, 16));
        }

        List<ActionButton> actions = List.of(
                actionBtn("← Назад до профілю", 0x00F5D4, 200, "open", targetTag(data.uuid))
        );
        Component title = Component.literal("📊 Статистика • " + data.name).withStyle(st -> st.withColor(accent).withBold(true));
        showDialog(viewer, title, body, List.of(), actions, 1, closeButton());
    }

    // ==================== WALL DIALOG ====================

    private static void openWallDialog(ServerPlayer viewer, ProfileStorage.ProfileData data, int page) {
        int accent = parseColor(data.accentColor, 0x00F5D4);
        boolean isOwner = viewer.getUUID().toString().equals(data.uuid);
        boolean isStaff = LhtrkAccessMod.hasStaffAccess(viewer.createCommandSourceStack());

        int total = data.wall.size();
        int totalPages = Math.max(1, (total + WALL_PER_PAGE - 1) / WALL_PER_PAGE);
        int safePage = Math.min(Math.max(0, page), totalPages - 1);

        List<DialogBody> body = new ArrayList<>();
        List<ActionButton> actions = new ArrayList<>();

        actions.add(actionBtn("✎ Написати на стіні", 0x4ADE80, 150, "wall_write", targetTag(data.uuid)));
        actions.add(actionBtn("← Назад до профілю", 0x94A3B8, 150, "open", targetTag(data.uuid)));

        if (total == 0) {
            body.add(new PlainMessage(Component.literal("На стіні " + data.name + " ще немає записів.").withStyle(s -> s.withColor(0x94A3B8).withItalic(true)), BODY_WIDTH));
        } else {
            int start = safePage * WALL_PER_PAGE;
            int end = Math.min(total, start + WALL_PER_PAGE);
            for (int i = start; i < end; i++) {
                ProfileStorage.WallComment c = data.wall.get(i);
                MutableComponent entry = Component.literal("#" + (i + 1) + " ").withColor(0x64748B)
                        .append(Component.literal(c.authorName).withStyle(s -> s.withColor(0x38BDF8).withBold(true)))
                        .append(Component.literal(" • " + DATE_TIME.format(Instant.ofEpochMilli(c.timestampMs)) + "\n").withColor(0x64748B))
                        .append(Component.literal("«" + c.text + "»").withColor(0xE2E8F0));
                body.add(new PlainMessage(entry, BODY_WIDTH));

                if (isOwner || isStaff || viewer.getUUID().toString().equals(c.authorUuid)) {
                    CompoundTag delTag = targetTag(data.uuid);
                    delTag.putInt("idx", i);
                    delTag.putInt("page", safePage);
                    actions.add(actionBtn("🗑 Видалити #" + (i + 1), 0xFF5555, 150, "wall_delete", delTag));
                }
            }
        }

        if (safePage > 0) {
            CompoundTag prev = targetTag(data.uuid);
            prev.putInt("page", safePage - 1);
            actions.add(actionBtn("◀ Попередня", 0xCBD5E1, 150, "wall", prev));
        }
        if (safePage + 1 < totalPages) {
            CompoundTag next = targetTag(data.uuid);
            next.putInt("page", safePage + 1);
            actions.add(actionBtn("Наступна ▶", 0xCBD5E1, 150, "wall", next));
        }

        Component title = Component.literal("💬 Стіна • " + data.name + " (" + (safePage + 1) + "/" + totalPages + ")")
                .withStyle(st -> st.withColor(accent).withBold(true));
        showDialog(viewer, title, body, List.of(), actions, 2, closeButton());
    }

    private static void openWriteWallDialog(ServerPlayer viewer, ProfileStorage.ProfileData data) {
        int accent = parseColor(data.accentColor, 0x00F5D4);
        List<DialogBody> body = List.of(
                new PlainMessage(Component.literal("Напиши коментар на стіну гравця " + data.name + " (до 160 символів):").withColor(0xCBD5E1), BODY_WIDTH)
        );
        List<Input> inputs = List.of(
                new Input("comment", new TextInput(
                        280,
                        Component.literal("Коментар").withColor(0x00F5D4),
                        true,
                        "",
                        160,
                        Optional.of(new TextInput.MultilineOptions(Optional.of(3), Optional.of(64)))
                ))
        );
        List<ActionButton> actions = List.of(
                actionBtn("✔ Надіслати", 0x4ADE80, 140, "wall_submit", targetTag(data.uuid)),
                actionBtn("← Назад", 0x94A3B8, 140, "wall", targetTag(data.uuid))
        );
        Component title = Component.literal("✎ Коментар для " + data.name).withStyle(st -> st.withColor(accent).withBold(true));
        showDialog(viewer, title, body, inputs, actions, 2, closeButton());
    }

    // ==================== EDIT PROFILE DIALOG ====================

    private static void openEditProfileDialog(ServerPlayer viewer, ProfileStorage.ProfileData data) {
        int accent = parseColor(data.accentColor, 0x00F5D4);
        List<DialogBody> body = List.of(
                new PlainMessage(Component.literal("Налаштуй своє біо, акцентний колір профілю та закріплений бейдж:").withColor(0xCBD5E1), BODY_WIDTH)
        );

        String currentBio = data.bio != null ? data.bio : "";
        if (currentBio.length() > 200) currentBio = currentBio.substring(0, 200);

        List<SingleOptionInput.Entry> colorEntries = new ArrayList<>();
        boolean matchedColor = false;
        for (String[] pair : ACCENT_PALETTE) {
            boolean init = pair[0].equalsIgnoreCase(data.accentColor);
            if (init) matchedColor = true;
            colorEntries.add(new SingleOptionInput.Entry(pair[0], Optional.of(Component.literal("■ " + pair[1]).withColor(parseColor(pair[0], 0x00F5D4))), init));
        }
        if (!matchedColor && !colorEntries.isEmpty()) {
            SingleOptionInput.Entry first = colorEntries.get(0);
            colorEntries.set(0, new SingleOptionInput.Entry(first.id(), first.display(), true));
        }

        List<SingleOptionInput.Entry> badgeEntries = new ArrayList<>();
        List<ProfileStorage.BadgeDef> earned = collectEarnedBadges(data);
        boolean hasPinned = data.pinnedBadge != null && !data.pinnedBadge.isEmpty()
                && earned.stream().anyMatch(b -> b.id.equals(data.pinnedBadge));
        badgeEntries.add(new SingleOptionInput.Entry("none", Optional.of(Component.literal("Без бейджа").withColor(0x94A3B8)), !hasPinned));
        for (ProfileStorage.BadgeDef b : earned) {
            boolean init = hasPinned && b.id.equals(data.pinnedBadge);
            badgeEntries.add(new SingleOptionInput.Entry(b.id, Optional.of(Component.literal(b.name).withColor(parseColor(b.color, 0xFEE440))), init));
        }

        List<Input> inputs = List.of(
                new Input("bio", new TextInput(
                        280,
                        Component.literal("Біо / Про себе (до 200 символів)").withColor(0x00F5D4),
                        true,
                        currentBio,
                        200,
                        Optional.of(new TextInput.MultilineOptions(Optional.of(4), Optional.of(78)))
                )),
                new Input("accent", new SingleOptionInput(
                        280,
                        colorEntries,
                        Component.literal("Акцентний колір").withColor(0xFEE440),
                        true
                )),
                new Input("badge", new SingleOptionInput(
                        280,
                        badgeEntries,
                        Component.literal("Закріплений бейдж").withColor(0xC77DFF),
                        true
                ))
        );

        List<ActionButton> actions = List.of(
                actionBtn("✔ Зберегти", 0x4ADE80, 140, "edit_save", targetTag(data.uuid)),
                actionBtn("← Назад", 0x94A3B8, 140, "open", targetTag(data.uuid))
        );
        Component title = Component.literal("⚙ Редагування профілю").withStyle(st -> st.withColor(accent).withBold(true));
        showDialog(viewer, title, body, inputs, actions, 2, closeButton());
    }

    // ==================== ACHIEVEMENT SHOWCASE PICKER ====================

    private static void openShowcasePicker(ServerPlayer viewer, ProfileStorage.ProfileData data, int page, String filter) {
        MinecraftServer server = viewer.level().getServer();
        int accent = parseColor(data.accentColor, 0x00F5D4);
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
                    String titleStr = disp.title().getString().toLowerCase(Locale.ROOT);
                    if (!titleStr.contains(normFilter) && !idStr.toLowerCase(Locale.ROOT).contains(normFilter)) {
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
        MutableComponent info = Component.literal("Обрано для вітрини: ").withColor(0xCBD5E1)
                .append(Component.literal(data.showcaseAdvancements.size() + "/" + MAX_SHOWCASE).withStyle(s -> s.withColor(0xFEE440).withBold(true)))
                .append(Component.literal("  •  Знайдено виконаних: " + total).withColor(0x94A3B8));
        body.add(new PlainMessage(info, BODY_WIDTH));

        List<Input> inputs = List.of(
                new Input("filter", new TextInput(
                        260,
                        Component.literal("Пошук по назві / ID ачівки").withColor(0x38BDF8),
                        true,
                        filter != null ? filter : "",
                        48,
                        Optional.empty()
                ))
        );

        List<ActionButton> actions = new ArrayList<>();
        CompoundTag searchTag = targetTag(data.uuid);
        searchTag.putInt("page", 0);
        actions.add(actionBtn("🔍 Шукати", 0x38BDF8, 150, "showcase", searchTag));
        actions.add(actionBtn("← Назад до профілю", 0x00F5D4, 150, "open", targetTag(data.uuid)));

        int start = safePage * PICKER_PER_PAGE;
        int end = Math.min(total, start + PICKER_PER_PAGE);
        for (int i = start; i < end; i++) {
            AdvancementHolder holder = matching.get(i);
            DisplayInfo disp = holder.value().display().get();
            String idStr = holder.id().toString();
            boolean selected = data.showcaseAdvancements.contains(idStr);

            int btnColor = selected ? 0x4ADE80 : switch (disp.type()) {
                case CHALLENGE -> 0xC77DFF;
                case GOAL -> 0x38BDF8;
                case TASK -> 0xE2E8F0;
            };

            Component label = Component.literal(selected ? "✔ " : "＋ ").withColor(selected ? 0x4ADE80 : 0x94A3B8)
                    .append(disp.title().copy().withColor(btnColor));

            CompoundTag tog = targetTag(data.uuid);
            tog.putString("adv", idStr);
            tog.putInt("page", safePage);
            tog.putString("filter", filter != null ? filter : "");
            actions.add(new ActionButton(
                    new CommonButtonData(label, Optional.of(disp.description()), 150),
                    Optional.of(new CustomAll(Identifier.fromNamespaceAndPath(NS, "showcase_toggle"), Optional.of(tog)))
            ));
        }

        if (safePage > 0) {
            CompoundTag prev = targetTag(data.uuid);
            prev.putInt("page", safePage - 1);
            prev.putString("filter", filter != null ? filter : "");
            actions.add(actionBtn("◀ Попередня", 0xCBD5E1, 150, "showcase", prev));
        }
        if (safePage + 1 < totalPages) {
            CompoundTag next = targetTag(data.uuid);
            next.putInt("page", safePage + 1);
            next.putString("filter", filter != null ? filter : "");
            actions.add(actionBtn("Наступна ▶", 0xCBD5E1, 150, "showcase", next));
        }
        if (!data.showcaseAdvancements.isEmpty()) {
            actions.add(actionBtn("🗑 Очистити вітрину", 0xFF5555, 150, "showcase_clear", targetTag(data.uuid)));
        }

        Component title = Component.literal("🏆 Вітрина ачівок (" + (safePage + 1) + "/" + totalPages + ")")
                .withStyle(st -> st.withColor(accent).withBold(true));
        showDialog(viewer, title, body, inputs, actions, 2, closeButton());
    }

    // ==================== HELPERS ====================

    private static void showDialog(
            ServerPlayer player,
            Component title,
            List<DialogBody> body,
            List<Input> inputs,
            List<ActionButton> actions,
            int columns,
            ActionButton exitButton
    ) {
        CommonDialogData common = new CommonDialogData(
                title,
                Optional.empty(),
                true,
                false,
                DialogAction.CLOSE,
                body,
                inputs
        );
        Dialog dialog = new MultiActionDialog(common, actions, Optional.of(exitButton), columns);
        player.openDialog(Holder.direct(dialog));
    }

    private static ActionButton actionBtn(String label, int color, int width, String actionPath, CompoundTag payload) {
        return new ActionButton(
                new CommonButtonData(Component.literal(label).withColor(color), width),
                Optional.of(new CustomAll(Identifier.fromNamespaceAndPath(NS, actionPath), Optional.of(payload)))
        );
    }

    private static ActionButton closeButton() {
        return new ActionButton(
                new CommonButtonData(Component.literal("✕ Закрити").withColor(0xFF5555), 150),
                Optional.empty()
        );
    }

    private static CompoundTag targetTag(String uuid) {
        CompoundTag tag = new CompoundTag();
        tag.putString("target", uuid);
        return tag;
    }

    private static ItemBody statItem(Item icon, String title, int color, String value) {
        MutableComponent desc = Component.literal(title).withStyle(s -> s.withColor(color).withBold(true))
                .append(Component.literal("\n" + value).withColor(0xE2E8F0));
        return new ItemBody(new ItemStackTemplate(icon), Optional.of(new PlainMessage(desc, 265)), true, false, 16, 16);
    }

    private static ItemStackTemplate buildPlayerHeadTemplate(ProfileStorage.ProfileData data, ServerPlayer online, int accent) {
        ItemStack head = new ItemStack(Items.PLAYER_HEAD);
        if (online != null) {
            head.set(DataComponents.PROFILE, ResolvableProfile.createResolved(online.getGameProfile()));
        } else if (data.name != null && !data.name.isEmpty()) {
            head.set(DataComponents.PROFILE, ResolvableProfile.createUnresolved(data.name));
        }
        head.set(DataComponents.CUSTOM_NAME, Component.literal("✦ " + data.name).withColor(accent));
        List<Component> lore = new ArrayList<>();
        lore.add(Component.literal(roleLabel(data.stats.role)).withColor(roleColor(data.stats.role)));
        if (data.title != null && !data.title.isEmpty()) {
            lore.add(Component.literal("«" + data.title + "»").withColor(0xFEE440));
        }
        head.set(DataComponents.LORE, new ItemLore(lore));
        return ItemStackTemplate.fromNonEmptyStack(head);
    }

    private static MutableComponent sectionHeader(String title, int color) {
        return Component.literal("━━ ").withColor(0x334155)
                .append(Component.literal(title).withStyle(s -> s.withColor(color).withBold(true)))
                .append(Component.literal(" ━━").withColor(0x334155));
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

    private static List<ProfileStorage.BadgeDef> collectEarnedBadges(ProfileStorage.ProfileData data) {
        List<ProfileStorage.BadgeDef> list = new ArrayList<>();
        switch (data.stats.role) {
            case "moder" -> list.add(new ProfileStorage.BadgeDef("role_moder", "❖ Модератор", "Команда модерації Маяка", "minecraft:iron_sword", "#55FF55"));
            case "media" -> list.add(new ProfileStorage.BadgeDef("role_media", "▶ Медіа", "Контент-мейкер сервера", "minecraft:redstone", "#C77DFF"));
            case "player" -> list.add(new ProfileStorage.BadgeDef("role_player", "✦ Гравець Маяка", "Повноправний учасник сервера", "minecraft:diamond", "#00F5D4"));
            default -> list.add(new ProfileStorage.BadgeDef("role_guest", "◇ Гість", "Гість на Маяку", "minecraft:glass", "#AAAAAA"));
        }
        if (data.stats.playTimeMinutes >= 3000) {
            list.add(new ProfileStorage.BadgeDef("time_50h", "⌚ Ветеран (50+ год)", "Награно понад 50 годин без AFK", "minecraft:clock", "#FEE440"));
        }
        if (data.stats.advancements >= 250) {
            list.add(new ProfileStorage.BadgeDef("adv_250", "★ Легенда ачівок (250+)", "Виконано понад 250 досягнень", "minecraft:nether_star", "#FF70A6"));
        } else if (data.stats.advancements >= 100) {
            list.add(new ProfileStorage.BadgeDef("adv_100", "★ Дослідник (100+)", "Виконано понад 100 досягнень", "minecraft:experience_bottle", "#38BDF8"));
        }
        if (data.stats.blocksBroken >= 100_000) {
            list.add(new ProfileStorage.BadgeDef("miner_100k", "⛏ Шахтар (100к+ блоків)", "Зламано понад 100 000 блоків", "minecraft:netherite_pickaxe", "#00F5D4"));
        }
        if (data.customBadges != null) {
            for (String id : data.customBadges) {
                ProfileStorage.BadgeDef def = ProfileStorage.getBadge(id);
                if (def != null) list.add(def);
            }
        }
        return list;
    }

    private static ProfileStorage.BadgeDef findEarnedBadge(ProfileStorage.ProfileData data, String id) {
        if (id == null || id.isEmpty()) return null;
        for (ProfileStorage.BadgeDef b : collectEarnedBadges(data)) {
            if (b.id.equals(id)) return b;
        }
        return null;
    }

    private static Item resolveItem(String id, Item fallback) {
        if (id == null || id.isEmpty()) return fallback;
        Identifier rl = Identifier.tryParse(id);
        if (rl == null) return fallback;
        Item item = BuiltInRegistries.ITEM.getValue(rl);
        return item == Items.AIR ? fallback : item;
    }

    private static String roleLabel(String role) {
        return switch (role) {
            case "moder" -> "❖ Модер";
            case "media" -> "▶ Медіа";
            case "player" -> "✦ Гравець";
            default -> "◇ Гість";
        };
    }

    private static int roleColor(String role) {
        return switch (role) {
            case "moder" -> 0x55FF55;
            case "media" -> 0xC77DFF;
            case "player" -> 0x00F5D4;
            default -> 0xAAAAAA;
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
