package lhtrk_sndct.profile;

import lhtrk_sndct.access.LhtrkAccessMod;
import lhtrk_sndct.afk.LhtrkAfkMod;
import net.minecraft.advancements.AdvancementHolder;
import net.minecraft.advancements.DisplayInfo;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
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
import net.minecraft.server.dialog.body.DialogBody;
import net.minecraft.server.dialog.body.ItemBody;
import net.minecraft.server.dialog.body.PlainMessage;
import net.minecraft.server.dialog.input.SingleOptionInput;
import net.minecraft.server.dialog.input.TextInput;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStackTemplate;
import net.minecraft.world.item.Items;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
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

    private static final int TILE_WIDTH = 332;
    private static final int UNIFIED_WIDGET_WIDTH = 440; // > 333+8 so 333px tile pairs never wrap
    private static final int TEXT_LEFT_PAD = 10;
    private static final int HEADER_TEXT_X = 82; // 7px left + 64px HD avatar + 11px gap

    // Inner sharp square tiles (332px wide)
    private static final String TILE_HEADER = "\uE110\uE130\uE114";
    private static final String TILE_BIO = "\uE111\uE130\uE115";
    private static final String TILE_WALL = "\uE112\uE130\uE116";
    private static final String TILE_SHOWCASE = "\uE113\uE130\uE117";

    // Custom 16x16 pixel-art icons (height 9, ascent 8 -> advance 9px)
    private static final String ICON_BIO = "\uE150";
    private static final String ICON_TROPHY = "\uE151";
    private static final String ICON_MEDAL = "\uE152";
    private static final String ICON_WALL = "\uE153";
    private static final String ICON_STATS = "\uE154";
    private static final String ICON_PEN = "\uE155";
    private static final String ICON_GEAR = "\uE156";
    private static final String ICON_CLOSE = "\uE157";

    // Custom dark Steam button skins
    private static final String BTN_SKIN_165 = "\uE160";
    private static final String BTN_SKIN_150 = "\uE161";

    private enum WindowKind { MAIN, VISITOR, SUB, SMALL }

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

    private static final Map<Integer, Integer> EXACT_CHAR_WIDTHS = new HashMap<>();
    static {
        int[] pairs = {
                0x0020, 4, 0x0021, 2, 0x0022, 4, 0x0027, 2, 0x0028, 4, 0x0029, 4, 0x002A, 4,
                0x002C, 2, 0x002E, 2, 0x003A, 2, 0x003B, 2, 0x003C, 5, 0x003E, 5, 0x0040, 7,
                0x0049, 4, 0x005B, 4, 0x005D, 4, 0x0060, 3, 0x0066, 5, 0x0069, 2, 0x006B, 5,
                0x006C, 3, 0x0074, 4, 0x007B, 4, 0x007C, 2, 0x007D, 4, 0x007E, 7, 0x00AB, 7,
                0x00BB, 7, 0x0402, 8, 0x0406, 4, 0x0407, 4, 0x0409, 8, 0x040A, 7, 0x040B, 7,
                0x0414, 7, 0x0416, 8, 0x0424, 8, 0x0426, 7, 0x0428, 8, 0x0429, 9, 0x042A, 7,
                0x042B, 8, 0x042E, 8, 0x0433, 5, 0x0434, 7, 0x043A, 5, 0x0449, 7, 0x044A, 7,
                0x044B, 7, 0x044E, 8, 0x0452, 7, 0x0453, 5, 0x0456, 2, 0x0457, 4, 0x0459, 8,
                0x045A, 7, 0x045B, 7, 0x045C, 5, 0x2013, 7, 0x2014, 9, 0x2022, 3, 0x2026, 8,
                0x25CF, 5, 0x25CB, 5,
                // Mayak 10px icons
                0x2600, 11, 0x2618, 11, 0x2668, 11, 0x2727, 11, 0x2756, 11, 0x2726, 11,
                0x25B6, 11, 0x25C9, 11, 0x25C7, 10, 0x263E, 11, 0x26A0, 11, 0x231A, 11,
                // Profile 9px icons (\uE150..\uE157 -> exact 10px advance)
                0xE150, 10, 0xE151, 10, 0xE152, 10, 0xE153, 10, 0xE154, 10, 0xE155, 10, 0xE156, 10, 0xE157, 10,
                0x2605, 8, 0x25C6, 7, 0x25B8, 6, 0x2190, 7
        };
        for (int i = 0; i < pairs.length; i += 2) {
            EXACT_CHAR_WIDTHS.put(pairs[i], pairs[i + 1]);
        }
    }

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
                String newAvatarUrl = tag.getStringOr("avatar_url", "").trim();

                target.bio = bio;
                if (isValidHex(accent)) target.accentColor = accent;
                ProfileStorage.save(target);

                String oldUrl = target.avatarUrl != null ? target.avatarUrl : "";
                if (!newAvatarUrl.equals(oldUrl)) {
                    if (newAvatarUrl.isEmpty()) {
                        AvatarManager.setCustomAvatarFromUrlAsync(target, "clear", () -> {
                            AvatarManager.ensureSkinAvatarAsync(target, viewer);
                            server.execute(() -> {
                                viewer.sendSystemMessage(Component.literal("✦ Профіль оновлено (аватарку скинуто до скіна)!").withColor(0x00F5D4));
                                openProfile(viewer, target);
                            });
                        }, err -> server.execute(() -> viewer.sendSystemMessage(Component.literal("◇ " + err).withColor(0xFF5555))));
                        return;
                    } else {
                        viewer.sendSystemMessage(Component.literal("⏳ Завантажую картинку аватарки...").withColor(0x94A3B8));
                        AvatarManager.setCustomAvatarFromUrlAsync(target, newAvatarUrl,
                                () -> server.execute(() -> {
                                    viewer.sendSystemMessage(Component.literal("✦ Профіль та аватарку (64×64) оновлено!").withColor(0x00F5D4));
                                    openProfile(viewer, target);
                                }),
                                err -> server.execute(() -> {
                                    viewer.sendSystemMessage(Component.literal("◇ " + err).withColor(0xFF5555));
                                    openProfile(viewer, target);
                                }));
                        return;
                    }
                }

                viewer.sendSystemMessage(Component.literal("✦ Профіль оновлено!").withColor(0x00F5D4));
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
                viewer.sendSystemMessage(Component.literal("✦ Біо гравця " + target.name + " очищено.").withColor(0x00F5D4));
                openProfile(viewer, target);
            }
        }
    }

    // ==================== MAIN STEAM PROFILE ====================

    public static void openProfile(ServerPlayer viewer, ProfileStorage.ProfileData data) {
        MinecraftServer server = viewer.level().getServer();
        ServerPlayer targetOnline = server != null ? server.getPlayerList().getPlayer(UUID.fromString(data.uuid)) : null;
        if (targetOnline != null) {
            ProfileStorage.updateSnapshot(targetOnline);
        }
        AvatarManager.ensureSkinAvatarAsync(data, targetOnline);

        int accent = parseColor(data.accentColor, 0x00F5D4);
        boolean isOwner = viewer.getUUID().toString().equals(data.uuid);
        boolean isStaff = LhtrkAccessMod.hasStaffAccess(viewer.createCommandSourceStack());

        int[] avatarPixels = AvatarManager.getPixelsOrPlaceholder(data, accent);
        List<MutableComponent> allLines = new ArrayList<>();

        // --- 1. HEADER TILE (1 pure-space anchor line with 332x78 tile + full 64x64 HD avatar + 1 top pad + 5 text lines + 1 bottom pad + 1 gap = 9 lines = 81px stride -> 3px gap!) ---
        allLines.add(headerAnchorWithFullAvatar(avatarPixels));
        allLines.add(blankFixedLine()); // centers 5 text lines vertically alongside the 64x64 avatar!

        MutableComponent h0 = Component.literal(data.name).withStyle(s -> s.withColor(accent).withBold(true));
        if (data.title != null && !data.title.isEmpty()) {
            h0.append(Component.literal("  «" + data.title + "»").withColor(0xFEE440));
        }
        allLines.add(leftLineAt(HEADER_TEXT_X, h0));

        MutableComponent h1 = Component.empty();
        if (targetOnline != null) {
            if (LhtrkAfkMod.isAfk(targetOnline)) {
                h1.append(Component.literal("● AFK").withColor(0xAAAAAA));
            } else {
                h1.append(Component.literal("● У грі").withColor(0x4ADE80));
            }
            String worldName = worldLabel(targetOnline.level().dimension().identifier().toString());
            h1.append(Component.literal("  •  " + worldName).withColor(0x94A3B8));
        } else {
            h1.append(Component.literal("○ Офлайн").withColor(0x64748B));
            if (data.lastSeenMs > 0) {
                h1.append(Component.literal("  •  " + DATE_TIME.format(Instant.ofEpochMilli(data.lastSeenMs))).withColor(0x64748B));
            }
        }
        allLines.add(leftLineAt(HEADER_TEXT_X, h1));
        allLines.add(blankFixedLine());

        allLines.add(leftLineAt(HEADER_TEXT_X,
                Component.literal(roleLabel(data.stats.role)).withColor(roleColor(data.stats.role))
                        .append(Component.literal("   ").withColor(0x475569))
                        .append(Component.literal("⌚ " + formatMinutes(data.stats.playTimeMinutes)).withColor(0xFEE440))
                        .append(Component.literal("   ").withColor(0x475569))
                        .append(Component.literal("★ " + data.stats.advancements + " ачівок").withColor(0xFF70A6))));

        if (data.firstJoinedMs > 0) {
            allLines.add(leftLineAt(HEADER_TEXT_X,
                    Component.literal("На Маяку з " + DATE_SHORT.format(Instant.ofEpochMilli(data.firstJoinedMs))).withColor(0x64748B)));
        } else {
            allLines.add(blankFixedLine());
        }
        allLines.add(blankFixedLine()); // bottom inner padding inside 78px header card
        allLines.add(blankFixedLine()); // 3px gap!

        // --- 2. BIO TILE (1 anchor + 4 content lines + 1 gap = 6 lines = 54px stride, tile=51px -> 3px gap!) ---
        allLines.add(tileAnchorLine(TILE_BIO));
        allLines.add(leftLineAt(TEXT_LEFT_PAD,
                iconPrefix(ICON_BIO).append(Component.literal(" Про себе").withStyle(s -> s.withColor(accent).withBold(true)))));
        List<String> wrappedBio = (data.bio != null && !data.bio.isBlank()) ? wrapText(data.bio, 48, 3) : List.of();
        if (wrappedBio.isEmpty()) {
            allLines.add(blankFixedLine());
            allLines.add(leftLineAt(TEXT_LEFT_PAD,
                    Component.literal("Гравець ще не додав опис профілю.").withStyle(s -> s.withColor(0x64748B).withItalic(true))));
            allLines.add(blankFixedLine());
        } else {
            for (int i = 0; i < 3; i++) {
                if (i < wrappedBio.size()) {
                    allLines.add(leftLineAt(TEXT_LEFT_PAD, Component.literal(wrappedBio.get(i)).withColor(0xE2E8F0)));
                } else {
                    allLines.add(blankFixedLine());
                }
            }
        }
        allLines.add(blankFixedLine()); // 3px gap!

        // --- 3. ACHIEVEMENT SHOWCASE TILE (Left header + CENTERED achievements, 1 anchor + 3 lines + 1 gap = 45px, tile=42px -> 3px gap!) ---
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
        allLines.add(tileAnchorLine(TILE_SHOWCASE));
        allLines.add(leftLineAt(TEXT_LEFT_PAD,
                iconPrefix(ICON_TROPHY)
                        .append(Component.literal(" Вітрина досягнень ").withStyle(s -> s.withColor(0xFEE440).withBold(true)))
                        .append(Component.literal("(" + showcasedAdvs.size() + "/" + MAX_SHOWCASE + ")").withColor(0x94A3B8))));
        if (showcasedAdvs.isEmpty()) {
            String hint = isOwner ? "Порожньо — обери ачівки кнопкою «Вітрина ачівок»" : "Немає виставлених досягнень";
            allLines.add(Component.literal(hint).withStyle(s -> s.withColor(0x64748B).withItalic(true)));
            allLines.add(blankFixedLine());
        } else {
            allLines.add(buildCenteredAdvRow(showcasedAdvs, 0, Math.min(2, showcasedAdvs.size())));
            if (showcasedAdvs.size() > 2) {
                allLines.add(buildCenteredAdvRow(showcasedAdvs, 2, showcasedAdvs.size()));
            } else {
                allLines.add(blankFixedLine());
            }
        }
        allLines.add(blankFixedLine()); // 3px gap!

        // --- 4. BADGE SHOWCASE TILE (Left header + CENTERED separately-issued badges, 1 anchor + 3 lines + 1 gap = 45px, tile=42px -> 3px gap!) ---
        List<ProfileStorage.BadgeDef> showcasedBadges = collectShowcasedBadges(data);
        allLines.add(tileAnchorLine(TILE_SHOWCASE));
        allLines.add(leftLineAt(TEXT_LEFT_PAD,
                iconPrefix(ICON_MEDAL)
                        .append(Component.literal(" Вітрина бейджів ").withStyle(s -> s.withColor(0xC77DFF).withBold(true)))
                        .append(Component.literal("(" + showcasedBadges.size() + "/" + MAX_SHOWCASE + ")").withColor(0x94A3B8))));
        if (showcasedBadges.isEmpty()) {
            String bHint = (isOwner && !data.customBadges.isEmpty())
                    ? "Обери видані бейджі кнопкою «Вітрина бейджів»"
                    : "Особливі бейджі ще не отримано";
            allLines.add(Component.literal(bHint).withStyle(s -> s.withColor(0x64748B).withItalic(true)));
            allLines.add(blankFixedLine());
        } else {
            allLines.add(buildCenteredBadgeRow(showcasedBadges, 0, Math.min(2, showcasedBadges.size())));
            if (showcasedBadges.size() > 2) {
                allLines.add(buildCenteredBadgeRow(showcasedBadges, 2, showcasedBadges.size()));
            } else {
                allLines.add(blankFixedLine());
            }
        }
        allLines.add(blankFixedLine()); // 3px gap!

        // --- 5. LARGER WALL TILE (1 anchor + 10 content lines = 11 lines, tile=105px -> fits 3 full wall comments comfortably!) ---
        allLines.add(tileAnchorLine(TILE_WALL));
        allLines.add(leftLineAt(TEXT_LEFT_PAD,
                iconPrefix(ICON_WALL)
                        .append(Component.literal(" Стіна профілю ").withStyle(s -> s.withColor(0x00F5D4).withBold(true)))
                        .append(Component.literal("(" + data.wall.size() + ")").withColor(0x94A3B8))));
        int usedWallLines = 1;
        if (data.wall.isEmpty()) {
            allLines.add(blankFixedLine());
            allLines.add(leftLineAt(TEXT_LEFT_PAD,
                    Component.literal("На стіні ще немає записів — напиши першим!").withStyle(s -> s.withColor(0x64748B).withItalic(true))));
            usedWallLines += 2;
        } else {
            int previewCount = Math.min(3, data.wall.size());
            for (int i = 0; i < previewCount; i++) {
                allLines.add(blankFixedLine());
                ProfileStorage.WallComment c = data.wall.get(i);
                allLines.add(leftLineAt(TEXT_LEFT_PAD,
                        Component.literal(c.authorName).withStyle(s -> s.withColor(0x38BDF8).withBold(true))
                                .append(Component.literal("  •  " + DATE_TIME.format(Instant.ofEpochMilli(c.timestampMs))).withColor(0x64748B))));
                allLines.add(leftLineAt(TEXT_LEFT_PAD,
                        Component.literal("«" + trimPlain(c.text, 48) + "»").withColor(0xE2E8F0)));
                usedWallLines += 3;
            }
        }
        while (usedWallLines < 10) {
            allLines.add(blankFixedLine());
            usedWallLines++;
        }

        MutableComponent unified = Component.empty();
        for (int i = 0; i < allLines.size(); i++) {
            if (i > 0) unified.append(Component.literal("\n"));
            unified.append(allLines.get(i));
        }
        List<DialogBody> body = List.of(new PlainMessage(unified, UNIFIED_WIDGET_WIDTH));

        // 6. Redesigned Dark Steam Action Buttons (165 + 2 + 165 = 332px exact width!)
        List<ActionButton> actions = new ArrayList<>();
        actions.add(styledBtn165(ICON_STATS, "Статистика", 0x38BDF8, "stats", targetTag(data.uuid)));
        actions.add(styledBtn165(ICON_WALL, "Стіна (" + data.wall.size() + ")", 0x00F5D4, "wall", targetTag(data.uuid)));
        actions.add(styledBtn165(ICON_PEN, "Написати на стіні", 0x4ADE80, "wall_write", targetTag(data.uuid)));

        if (isOwner) {
            actions.add(styledBtn165(ICON_TROPHY, "Вітрина ачівок", 0xFEE440, "showcase", targetTag(data.uuid)));
            actions.add(styledBtn165(ICON_MEDAL, "Вітрина бейджів", 0xC77DFF, "badges_picker", targetTag(data.uuid)));
            actions.add(styledBtn165(ICON_GEAR, "Редагувати профіль", 0xE2E8F0, "edit", targetTag(data.uuid)));
        } else if (isStaff) {
            actions.add(styledBtn165(ICON_GEAR, "Очистити біо", 0xFF5555, "mod_clearbio", targetTag(data.uuid)));
        }

        WindowKind mainKind = isOwner ? WindowKind.MAIN : WindowKind.VISITOR;
        MutableComponent cleanTitle = Component.literal("✦ Профіль • " + data.name).withStyle(s -> s.withColor(accent).withBold(true));
        showDialog(viewer, withOuterWindow(cleanTitle, mainKind), body, List.of(), actions, 2, styledCloseBtn165());
    }

    private static MutableComponent buildCenteredAdvRow(List<AdvancementHolder> list, int from, int to) {
        MutableComponent row = Component.empty();
        for (int i = from; i < to; i++) {
            if (i > from) row.append(Component.literal("    "));
            DisplayInfo disp = list.get(i).value().display().get();
            int color = switch (disp.type()) {
                case CHALLENGE -> 0xC77DFF;
                case GOAL -> 0x38BDF8;
                case TASK -> 0x4ADE80;
            };
            String mark = switch (disp.type()) {
                case CHALLENGE -> "★ ";
                case GOAL -> "◆ ";
                case TASK -> "▸ ";
            };
            Component hover = disp.title().copy().withStyle(s -> s.withColor(color).withBold(true))
                    .append(Component.literal("\n").append(disp.description().copy().withColor(0xCBD5E1)));
            MutableComponent pill = Component.literal("[" + mark).withColor(color)
                    .append(disp.title().copy().withStyle(s -> s.withColor(color).withBold(true)))
                    .append(Component.literal("]").withColor(color))
                    .withStyle(s -> s.withHoverEvent(new HoverEvent.ShowText(hover)));
            row.append(pill);
        }
        return row;
    }

    private static MutableComponent buildCenteredBadgeRow(List<ProfileStorage.BadgeDef> list, int from, int to) {
        MutableComponent row = Component.empty();
        for (int i = from; i < to; i++) {
            if (i > from) row.append(Component.literal("    "));
            ProfileStorage.BadgeDef b = list.get(i);
            int color = parseColor(b.color, 0xFEE440);
            Component hover = Component.literal(b.name).withStyle(s -> s.withColor(color).withBold(true))
                    .append(Component.literal("\n" + b.description).withColor(0xCBD5E1));
            MutableComponent pill = Component.literal("[" + b.name + "]")
                    .withStyle(s -> s.withColor(color).withBold(true).withHoverEvent(new HoverEvent.ShowText(hover)));
            row.append(pill);
        }
        return row;
    }

    /**
     * Pure-space anchor line for Header: draws TILE_HEADER (332x78) AND all 4,096 pixels of the 64x64 HD avatar
     * grouped by palette color (<=256 Components total -> ~24 KB packet!) on ONE single zero-text line -> 0.000px shift!
     */
    private static MutableComponent headerAnchorWithFullAvatar(int[] pixels) {
        MutableComponent line = Component.empty();
        line.append(tileOverlay(TILE_HEADER));
        line.append(noShadowShift(7)); // x = 7 (inside 66x66 frame at x=6..71)

        // Group pixel positions by RGB color across all 64 columns
        Map<Integer, StringBuilder> byColor = new LinkedHashMap<>(256);
        Map<Integer, Integer> lastColByColor = new HashMap<>(256);

        for (int x = 0; x < AvatarManager.SIZE; x++) {
            for (int y = 0; y < AvatarManager.SIZE; y++) {
                int rgb = pixels[y * AvatarManager.SIZE + x] & 0xFFFFFF;
                StringBuilder sb = byColor.get(rgb);
                int prevX;
                if (sb == null) {
                    sb = new StringBuilder(64);
                    byColor.put(rgb, sb);
                    prevX = 0;
                } else {
                    prevX = lastColByColor.get(rgb);
                }
                int dx = x - prevX;
                if (dx != 0) {
                    sb.append(pxShift(dx));
                    lastColByColor.put(rgb, x);
                } else if (prevX == 0 && sb.length() == 0) {
                    lastColByColor.put(rgb, 0);
                }
                // \uE200 + y draws 1x1 pixel at row y (advance +2px), \uE131 shifts -2px -> net 0px!
                sb.append((char) (0xE200 + y)).append('\uE131');
            }
        }

        for (Map.Entry<Integer, StringBuilder> entry : byColor.entrySet()) {
            int rgb = entry.getKey();
            StringBuilder sb = entry.getValue();
            int endX = lastColByColor.getOrDefault(rgb, 0);
            if (endX != 0) {
                sb.append(pxShift(-endX)); // rewind back to avatar origin x=7 (net width of color layer = 0px!)
            }
            line.append(Component.literal(sb.toString()).setStyle(Style.EMPTY.withColor(rgb).withoutShadow()));
        }

        // Current X is still 7 -> pad remaining 325px to exact 332px!
        line.append(noShadowShift(TILE_WIDTH - 7));
        return line;
    }

    private static MutableComponent tileAnchorLine(String tilePair) {
        return Component.empty().append(tileOverlay(tilePair)).append(noShadowShift(TILE_WIDTH));
    }

    private static MutableComponent leftLineAt(int leftX, MutableComponent content) {
        MutableComponent row = Component.empty();
        row.append(noShadowShift(leftX));
        row.append(content);
        int rem = TILE_WIDTH - leftX - exactPixelWidth(content);
        if (rem > 0) row.append(noShadowShift(rem));
        return row;
    }

    private static MutableComponent iconPrefix(String iconGlyph) {
        return Component.literal(iconGlyph).setStyle(Style.EMPTY.withColor(0xFFFFFF).withoutShadow());
    }

    private static MutableComponent tileOverlay(String pair) {
        return Component.literal(pair + pxShift(-333)).setStyle(Style.EMPTY.withColor(0xFFFFFF).withoutShadow());
    }

    private static MutableComponent noShadowShift(int px) {
        return Component.literal(pxShift(px)).setStyle(Style.EMPTY.withoutShadow());
    }

    private static MutableComponent blankFixedLine() {
        return noShadowShift(TILE_WIDTH);
    }

    /**
     * Wraps dialog title with the full-menu outer dark Steam window frame (356px wide),
     * compensating for the 20px warning button + 10px gap (+15px offset) so it sits dead-center!
     */
    private static Component withOuterWindow(MutableComponent cleanTitle, WindowKind kind) {
        int titleW = exactPixelWidth(cleanTitle);
        int dx = (titleW + 30) / 2 - 178; // 356 / 2 = 178
        StringBuilder win = new StringBuilder();
        win.append(pxShift(dx));
        switch (kind) {
            case MAIN -> {
                win.append("\uE170\uE130\uE171").append(pxShift(-357));
                win.append("\uE172\uE130\uE173").append(pxShift(-(dx + 357)));
            }
            case VISITOR -> {
                win.append("\uE17A\uE130\uE17B").append(pxShift(-357));
                win.append("\uE17C\uE130\uE17D").append(pxShift(-(dx + 357)));
            }
            case SUB -> {
                win.append("\uE174\uE130\uE175").append(pxShift(-357));
                win.append("\uE176\uE130\uE177").append(pxShift(-(dx + 357)));
            }
            case SMALL -> {
                win.append("\uE178\uE130\uE179").append(pxShift(-(dx + 357)));
            }
        }
        return Component.literal(win.toString()).setStyle(Style.EMPTY.withColor(0xFFFFFF).withoutShadow())
                .append(cleanTitle);
    }

    // ==================== CUSTOM STYLED DARK STEAM BUTTONS ====================

    private static ActionButton styledBtn165(String iconGlyph, String text, int color, String actionPath, CompoundTag payload) {
        return styledBtn(165, BTN_SKIN_165, iconGlyph, text, color, actionPath, payload, Optional.empty());
    }

    private static ActionButton styledBtn150(String iconGlyph, String text, int color, String actionPath, CompoundTag payload) {
        return styledBtn(150, BTN_SKIN_150, iconGlyph, text, color, actionPath, payload, Optional.empty());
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

    private static ActionButton styledCloseBtn() {
        return styledCloseBtnWidth(150, BTN_SKIN_150);
    }

    private static ActionButton styledCloseBtn165() {
        return styledCloseBtnWidth(165, BTN_SKIN_165);
    }

    private static ActionButton styledCloseBtnWidth(int width, String skinGlyph) {
        MutableComponent content = iconPrefix(ICON_CLOSE).append(Component.literal(" Закрити").withColor(0xFF5555));
        int contentW = exactPixelWidth(content);
        int dx = -(width - contentW) / 2;
        MutableComponent skinned = Component.literal(pxShift(dx) + skinGlyph + pxShift(-(dx + width + 1)))
                .setStyle(Style.EMPTY.withColor(0xFFFFFF).withoutShadow())
                .append(content);
        return new ActionButton(new CommonButtonData(skinned, width), Optional.empty());
    }

    // ==================== SUB-MENUS (EACH WITH ITS OWN TAILORED OUTER BACKDROP!) ====================

    private static void openStatsDialog(ServerPlayer viewer, ProfileStorage.ProfileData data) {
        int accent = parseColor(data.accentColor, 0x00F5D4);
        ProfileStorage.StatsSnapshot s = data.stats;

        List<MutableComponent> lines = new ArrayList<>();
        lines.add(leftLineAt(TEXT_LEFT_PAD, iconPrefix(ICON_STATS).append(Component.literal(" Награний час (без AFK)").withStyle(st -> st.withColor(0xFEE440).withBold(true)))));
        lines.add(leftLineAt(TEXT_LEFT_PAD, Component.literal("   " + formatMinutes(s.playTimeMinutes)).withColor(0xE2E8F0)));
        lines.add(blankFixedLine());

        lines.add(leftLineAt(TEXT_LEFT_PAD, iconPrefix(ICON_TROPHY).append(Component.literal(" Досягнення").withStyle(st -> st.withColor(0xFF70A6).withBold(true)))));
        lines.add(leftLineAt(TEXT_LEFT_PAD, Component.literal("   Виконано: " + s.advancements).withColor(0xE2E8F0)));
        lines.add(blankFixedLine());

        lines.add(leftLineAt(TEXT_LEFT_PAD, Component.literal("❖ Будівництво та видобуток").withStyle(st -> st.withColor(0x00F5D4).withBold(true))));
        lines.add(leftLineAt(TEXT_LEFT_PAD, Component.literal("   Зламано: " + formatNum(s.blocksBroken) + "  •  Поставлено: " + formatNum(s.blocksPlaced)).withColor(0xE2E8F0)));
        lines.add(blankFixedLine());

        lines.add(leftLineAt(TEXT_LEFT_PAD, Component.literal("✦ Подорожі світами").withStyle(st -> st.withColor(0x38BDF8).withBold(true))));
        lines.add(leftLineAt(TEXT_LEFT_PAD, Component.literal("   Пішки/біг: " + formatKm(s.walkMeters) + "  •  На елітрах: " + formatKm(s.elytraMeters)).withColor(0xE2E8F0)));
        lines.add(blankFixedLine());

        lines.add(leftLineAt(TEXT_LEFT_PAD, Component.literal("★ Бій та виживання").withStyle(st -> st.withColor(0xFF5555).withBold(true))));
        lines.add(leftLineAt(TEXT_LEFT_PAD, Component.literal("   Убито мобів: " + formatNum(s.mobKills) + "  •  Смертей: " + formatNum(s.deaths)).withColor(0xE2E8F0)));
        lines.add(blankFixedLine());

        lines.add(leftLineAt(TEXT_LEFT_PAD, Component.literal("◆ Рідкісні знахідки").withStyle(st -> st.withColor(0x67E8F9).withBold(true))));
        lines.add(leftLineAt(TEXT_LEFT_PAD, Component.literal("   Алмази: " + formatNum(s.diamondsMined) + "  •  Древні уламки: " + formatNum(s.debrisMined)).withColor(0xE2E8F0)));

        MutableComponent unified = Component.empty();
        for (int i = 0; i < lines.size(); i++) {
            if (i > 0) unified.append(Component.literal("\n"));
            unified.append(lines.get(i));
        }

        List<ActionButton> actions = new ArrayList<>();
        actions.add(styledBtn150("", "← Назад до профілю", 0x00F5D4, "open", targetTag(data.uuid)));

        MutableComponent title = iconPrefix(ICON_STATS).append(Component.literal(" Статистика • " + data.name).withStyle(st -> st.withColor(accent).withBold(true)));
        showDialog(viewer, withOuterWindow(title, WindowKind.SUB), List.of(new PlainMessage(unified, UNIFIED_WIDGET_WIDTH)), List.of(), actions, 2, styledCloseBtn());
    }

    private static void openBadgeShowcasePicker(ServerPlayer viewer, ProfileStorage.ProfileData data) {
        int accent = parseColor(data.accentColor, 0x00F5D4);
        List<ProfileStorage.BadgeDef> granted = collectGrantedCustomBadges(data);

        List<DialogBody> body = new ArrayList<>();
        if (granted.isEmpty()) {
            body.add(new PlainMessage(Component.literal("У тебе поки немає виданих особливих бейджів.\nБейджі видаються окремо за івенти, будівництво та активність на Маяку.").withColor(0x94A3B8), 310));
        } else {
            body.add(new PlainMessage(Component.literal("Обери до " + MAX_SHOWCASE + " виданих бейджів для вітрини (" + data.showcaseBadges.size() + "/" + MAX_SHOWCASE + "):").withColor(0xCBD5E1), 310));
        }

        List<ActionButton> actions = new ArrayList<>();
        for (ProfileStorage.BadgeDef b : granted) {
            boolean sel = data.showcaseBadges.contains(b.id);
            CompoundTag t = targetTag(data.uuid);
            t.putString("badge", b.id);
            actions.add(styledBtn(150, BTN_SKIN_150, ICON_MEDAL, (sel ? "✔ " : "＋ ") + b.name,
                    sel ? 0x4ADE80 : parseColor(b.color, 0xFEE440), "badge_toggle", t, Optional.of(Component.literal(b.description))));
        }
        actions.add(styledBtn150("", "← Назад до профілю", 0x00F5D4, "open", targetTag(data.uuid)));

        MutableComponent title = iconPrefix(ICON_MEDAL).append(Component.literal(" Вітрина бейджів").withStyle(st -> st.withColor(accent).withBold(true)));
        showDialog(viewer, withOuterWindow(title, granted.isEmpty() ? WindowKind.SMALL : WindowKind.SUB), body, List.of(), actions, 2, styledCloseBtn());
    }

    private static void openWallDialog(ServerPlayer viewer, ProfileStorage.ProfileData data, int page) {
        int accent = parseColor(data.accentColor, 0x00F5D4);
        boolean isOwner = viewer.getUUID().toString().equals(data.uuid);
        boolean isStaff = LhtrkAccessMod.hasStaffAccess(viewer.createCommandSourceStack());

        int total = data.wall.size();
        int totalPages = Math.max(1, (total + WALL_PER_PAGE - 1) / WALL_PER_PAGE);
        int safePage = Math.min(Math.max(0, page), totalPages - 1);

        List<DialogBody> body = new ArrayList<>();
        List<ActionButton> actions = new ArrayList<>();

        actions.add(styledBtn150(ICON_PEN, "Написати", 0x4ADE80, "wall_write", targetTag(data.uuid)));
        actions.add(styledBtn150("", "← Назад", 0x94A3B8, "open", targetTag(data.uuid)));

        List<MutableComponent> wallLines = new ArrayList<>();
        if (total == 0) {
            wallLines.add(Component.literal("На стіні " + data.name + " ще немає записів.").withStyle(s -> s.withColor(0x94A3B8).withItalic(true)));
        } else {
            int start = safePage * WALL_PER_PAGE;
            int end = Math.min(total, start + WALL_PER_PAGE);
            for (int i = start; i < end; i++) {
                if (i > start) wallLines.add(blankFixedLine());
                ProfileStorage.WallComment c = data.wall.get(i);
                wallLines.add(leftLineAt(TEXT_LEFT_PAD,
                        Component.literal("#" + (i + 1) + " ").withColor(0x64748B)
                                .append(Component.literal(c.authorName).withStyle(s -> s.withColor(0x38BDF8).withBold(true)))
                                .append(Component.literal("  •  " + DATE_TIME.format(Instant.ofEpochMilli(c.timestampMs))).withColor(0x64748B))));
                wallLines.add(leftLineAt(TEXT_LEFT_PAD,
                        Component.literal("«" + trimPlain(c.text, 50) + "»").withColor(0xE2E8F0)));

                if (isOwner || isStaff || viewer.getUUID().toString().equals(c.authorUuid)) {
                    CompoundTag delTag = targetTag(data.uuid);
                    delTag.putInt("idx", i);
                    delTag.putInt("page", safePage);
                    actions.add(styledBtn150(ICON_CLOSE, "Видалити #" + (i + 1), 0xFF5555, "wall_delete", delTag));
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
            actions.add(styledBtn150("", "◀ Попередня", 0xCBD5E1, "wall", prev));
        }
        if (safePage + 1 < totalPages) {
            CompoundTag next = targetTag(data.uuid);
            next.putInt("page", safePage + 1);
            actions.add(styledBtn150("", "Наступна ▶", 0xCBD5E1, "wall", next));
        }

        MutableComponent title = iconPrefix(ICON_WALL).append(Component.literal(" Стіна • " + data.name + " (" + (safePage + 1) + "/" + totalPages + ")")
                .withStyle(st -> st.withColor(accent).withBold(true)));
        showDialog(viewer, withOuterWindow(title, total == 0 ? WindowKind.SMALL : WindowKind.SUB), body, List.of(), actions, 2, styledCloseBtn());
    }

    private static void openWriteWallDialog(ServerPlayer viewer, ProfileStorage.ProfileData data) {
        int accent = parseColor(data.accentColor, 0x00F5D4);
        List<DialogBody> body = List.of(
                new PlainMessage(Component.literal("Напиши коментар на стіну гравця " + data.name + " (до 160 символів):").withColor(0xCBD5E1), 310)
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
                styledBtn150(ICON_PEN, "Надіслати", 0x4ADE80, "wall_submit", targetTag(data.uuid)),
                styledBtn150("", "← Назад", 0x94A3B8, "wall", targetTag(data.uuid))
        );
        MutableComponent title = iconPrefix(ICON_PEN).append(Component.literal(" Коментар для " + data.name).withStyle(st -> st.withColor(accent).withBold(true)));
        showDialog(viewer, withOuterWindow(title, WindowKind.SMALL), body, inputs, actions, 2, styledCloseBtn());
    }

    private static void openEditProfileDialog(ServerPlayer viewer, ProfileStorage.ProfileData data) {
        int accent = parseColor(data.accentColor, 0x00F5D4);
        List<DialogBody> body = List.of(
                new PlainMessage(Component.literal("Налаштуй біо, власну картинку аватарки (64×64 або будь-який PNG/JPG) та акцентний колір:").withColor(0xCBD5E1), 310)
        );

        String currentBio = data.bio != null ? data.bio : "";
        if (currentBio.length() > 200) currentBio = currentBio.substring(0, 200);
        String currentAvatarUrl = data.avatarUrl != null ? data.avatarUrl : "";
        if (currentAvatarUrl.length() > 256) currentAvatarUrl = currentAvatarUrl.substring(0, 256);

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

        List<Input> inputs = List.of(
                new Input("bio", new TextInput(
                        280,
                        Component.literal("Біо / Про себе (до 200 символів)").withColor(0x00F5D4),
                        true,
                        currentBio,
                        200,
                        Optional.of(new TextInput.MultilineOptions(Optional.of(4), Optional.of(72)))
                )),
                new Input("avatar_url", new TextInput(
                        280,
                        Component.literal("URL аватарки (https://... .png/.jpg, пусто = твій скін)").withColor(0x38BDF8),
                        true,
                        currentAvatarUrl,
                        256,
                        Optional.empty()
                )),
                new Input("accent", new SingleOptionInput(
                        280,
                        colorEntries,
                        Component.literal("Акцентний колір").withColor(0xFEE440),
                        true
                ))
        );

        List<ActionButton> actions = List.of(
                styledBtn150(ICON_GEAR, "Зберегти", 0x4ADE80, "edit_save", targetTag(data.uuid)),
                styledBtn150("", "← Назад", 0x94A3B8, "open", targetTag(data.uuid))
        );
        MutableComponent title = iconPrefix(ICON_GEAR).append(Component.literal(" Редагування профілю").withStyle(st -> st.withColor(accent).withBold(true)));
        showDialog(viewer, withOuterWindow(title, WindowKind.SUB), body, inputs, actions, 2, styledCloseBtn());
    }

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
                .append(Component.literal("  •  Виконано: " + total).withColor(0x94A3B8));
        body.add(new PlainMessage(info, 310));

        List<Input> inputs = List.of(
                new Input("filter", new TextInput(
                        260,
                        Component.literal("Пошук по ID / назві ачівки").withColor(0x38BDF8),
                        true,
                        filter != null ? filter : "",
                        48,
                        Optional.empty()
                ))
        );

        List<ActionButton> actions = new ArrayList<>();
        CompoundTag searchTag = targetTag(data.uuid);
        searchTag.putInt("page", 0);
        actions.add(styledBtn150(ICON_TROPHY, "Шукати", 0x38BDF8, "showcase", searchTag));
        actions.add(styledBtn150("", "← Назад", 0x00F5D4, "open", targetTag(data.uuid)));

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
            actions.add(styledBtn150("", "◀ Попередня", 0xCBD5E1, "showcase", prev));
        }
        if (safePage + 1 < totalPages) {
            CompoundTag next = targetTag(data.uuid);
            next.putInt("page", safePage + 1);
            next.putString("filter", filter != null ? filter : "");
            actions.add(styledBtn150("", "Наступна ▶", 0xCBD5E1, "showcase", next));
        }
        if (!data.showcaseAdvancements.isEmpty()) {
            actions.add(styledBtn150(ICON_CLOSE, "Очистити", 0xFF5555, "showcase_clear", targetTag(data.uuid)));
        }

        MutableComponent title = iconPrefix(ICON_TROPHY).append(Component.literal(" Вітрина ачівок (" + (safePage + 1) + "/" + totalPages + ")")
                .withStyle(st -> st.withColor(accent).withBold(true)));
        showDialog(viewer, withOuterWindow(title, WindowKind.SUB), body, inputs, actions, 2, styledCloseBtn());
    }

    // ==================== HELPERS ====================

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
                if (cp >= 0xE000 && cp <= 0xF8FF && (cp < 0xE150 || cp > 0xE157)) continue;
                int w = EXACT_CHAR_WIDTHS.getOrDefault(cp, 6);
                total[0] += w + (bold && (cp < 0xE150 || cp > 0xE157) ? 1 : 0);
            }
            return Optional.empty();
        }, Style.EMPTY);
        return total[0];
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

    private static ItemBody statItem(Item icon, String title, int color, String value) {
        MutableComponent desc = Component.literal(title).withStyle(s -> s.withColor(color).withBold(true))
                .append(Component.literal("\n" + value).withColor(0xE2E8F0));
        return new ItemBody(new ItemStackTemplate(icon), Optional.of(new PlainMessage(desc, 265)), true, false, 16, 16);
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

    private static List<String> wrapText(String text, int maxCharsPerLine, int maxLines) {
        List<String> out = new ArrayList<>();
        for (String rawLine : text.split("\n")) {
            String[] words = rawLine.trim().split("\\s+");
            StringBuilder cur = new StringBuilder();
            for (String w : words) {
                if (w.isEmpty()) continue;
                if (cur.length() > 0 && cur.length() + 1 + w.length() > maxCharsPerLine) {
                    out.add(cur.toString());
                    if (out.size() >= maxLines) return out;
                    cur = new StringBuilder(w);
                } else {
                    if (cur.length() > 0) cur.append(' ');
                    cur.append(w);
                }
            }
            if (cur.length() > 0 && out.size() < maxLines) {
                out.add(cur.toString());
            }
            if (out.size() >= maxLines) break;
        }
        return out;
    }

    private static String trimPlain(String s, int max) {
        if (s == null) return "";
        String c = s.replace("\r", "").replace("\n", " ").trim();
        return c.length() <= max ? c : (c.substring(0, max - 1) + "…");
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
