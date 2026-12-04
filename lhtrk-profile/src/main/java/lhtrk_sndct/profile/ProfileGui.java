package lhtrk_sndct.profile;

import eu.pb4.sgui.api.elements.GuiElementBuilder;
import eu.pb4.sgui.api.gui.AnvilInputGui;
import eu.pb4.sgui.api.gui.SimpleGui;
import lhtrk_sndct.access.LhtrkAccessMod;
import lhtrk_sndct.afk.LhtrkAfkMod;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.ItemLore;
import net.minecraft.world.item.component.ResolvableProfile;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

public final class ProfileGui {
    private static final DateTimeFormatter DATE_FMT =
            DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm").withZone(ZoneId.of("Europe/Kyiv"));

    private static final String BG_TITLE_PREFIX = "\uE003\uE002\uE004";

    private ProfileGui() {
    }

    public static void openProfile(ServerPlayer viewer, ProfileStorage.ProfileData data) {
        MinecraftServer server = viewer.level().getServer();
        ServerPlayer targetOnline = server != null ? server.getPlayerList().getPlayer(UUID.fromString(data.uuid)) : null;
        if (targetOnline != null) {
            ProfileStorage.updateSnapshot(targetOnline);
        }

        int accent = parseColor(data.accentColor, 0x00F5D4);
        boolean isOwner = viewer.getUUID().toString().equals(data.uuid);
        boolean isStaff = LhtrkAccessMod.hasStaffAccess(viewer.createCommandSourceStack());

        SimpleGui gui = new SimpleGui(MenuType.GENERIC_9x6, viewer, false);
        gui.setTitle(Component.literal(BG_TITLE_PREFIX).withColor(0xFFFFFF)
                .append(Component.literal("✦ " + data.name).withColor(accent)));

        // Slot 2: Wall / Comments button
        List<Component> wallLore = new ArrayList<>();
        wallLore.add(line("Записів на стіні: ", String.valueOf(data.wall.size()), 0xAAAAAA, 0xFEE440));
        if (!data.wall.isEmpty()) {
            var latest = data.wall.get(0);
            wallLore.add(Component.empty());
            wallLore.add(Component.literal("Останній від ").withColor(0x888888)
                    .append(Component.literal(latest.authorName).withColor(0x00F5D4)));
            wallLore.add(Component.literal("«" + trim(latest.text, 34) + "»").withColor(0xE2E8F0));
        }
        wallLore.add(Component.empty());
        wallLore.add(Component.literal("▸ Натисни, щоб відкрити стіну").withColor(0x00F5D4));
        gui.setSlot(2, button(Items.WRITABLE_BOOK, Component.literal("💬 Стіна гравця").withColor(0x00F5D4), wallLore, false,
                () -> openWall(viewer, data)));

        // Slot 4: Player Avatar Head
        gui.setSlot(4, buildAvatarButton(data, targetOnline, accent));

        // Slot 6: Settings (for owner) or Moderation (for staff)
        if (isOwner) {
            List<Component> setLore = List.of(
                    Component.literal("Змінити біо/статус, колір акценту").withColor(0xAAAAAA),
                    Component.literal("та видимість карток статистики.").withColor(0xAAAAAA),
                    Component.empty(),
                    Component.literal("▸ Натисни, щоб налаштувати").withColor(0xFEE440)
            );
            gui.setSlot(6, button(Items.COMPARATOR, Component.literal("⚙ Налаштування").withColor(0xFEE440), setLore, false,
                    () -> openSettings(viewer, data)));
        } else if (isStaff) {
            List<Component> modLore = List.of(
                    Component.literal("Натисни, щоб очистити біо гравця,").withColor(0xAAAAAA),
                    Component.literal("або видали коментарі на стіні.").withColor(0xAAAAAA),
                    Component.empty(),
                    Component.literal("Команди: /badge give|take, /p title").withColor(0x888888)
            );
            gui.setSlot(6, button(Items.IRON_SWORD, Component.literal("🛡 Модерація").withColor(0xFF5555), modLore, false,
                    () -> {
                        data.bio = "";
                        ProfileStorage.save(data);
                        viewer.sendSystemMessage(Component.literal("✦ Біо гравця " + data.name + " очищено.").withColor(0x00F5D4));
                        openProfile(viewer, data);
                    }));
        }

        // Row 2 (slots 19..25): 7 Stat Cards
        ProfileStorage.StatsSnapshot s = data.stats;
        setStatSlot(gui, 19, "playtime", data, isOwner, Items.CLOCK, "⌚ Награний час", 0xFEE440, List.of(
                line("Усього (без AFK): ", formatMinutes(s.playTimeMinutes), 0xAAAAAA, 0xFEE440),
                line("Статус: ", targetOnline == null ? "Офлайн" : (LhtrkAfkMod.isAfk(targetOnline) ? "AFK" : "У грі"), 0xAAAAAA,
                        targetOnline == null ? 0x888888 : (LhtrkAfkMod.isAfk(targetOnline) ? 0xAAAAAA : 0x55FF55))
        ));
        setStatSlot(gui, 20, "advancements", data, isOwner, Items.NETHER_STAR, "★ Досягнення", 0xFF70A6, List.of(
                line("Виконано: ", String.valueOf(s.advancements), 0xAAAAAA, 0xFF70A6)
        ));
        setStatSlot(gui, 21, "blocks", data, isOwner, Items.IRON_PICKAXE, "⛏ Блоки", 0x00F5D4, List.of(
                line("Зламано: ", formatNum(s.blocksBroken), 0xAAAAAA, 0x00F5D4),
                line("Поставлено: ", formatNum(s.blocksPlaced), 0xAAAAAA, 0x55FF55)
        ));
        setStatSlot(gui, 22, "travel", data, isOwner, Items.ELYTRA, "🕊 Подорожі", 0x38BDF8, List.of(
                line("Пішки / біг: ", formatKm(s.walkMeters), 0xAAAAAA, 0x38BDF8),
                line("На елітрах: ", formatKm(s.elytraMeters), 0xAAAAAA, 0xC77DFF)
        ));
        setStatSlot(gui, 23, "combat", data, isOwner, Items.DIAMOND_SWORD, "⚔ Бій", 0xFF5555, List.of(
                line("Убито мобів: ", formatNum(s.mobKills), 0xAAAAAA, 0xFEE440),
                line("Смертей: ", formatNum(s.deaths), 0xAAAAAA, 0xFF5555)
        ));
        setStatSlot(gui, 24, "ores", data, isOwner, Items.DIAMOND, "💎 Знахідки", 0x67E8F9, List.of(
                line("Алмазні руди: ", formatNum(s.diamondsMined), 0xAAAAAA, 0x67E8F9),
                line("Древні уламки: ", formatNum(s.debrisMined), 0xAAAAAA, 0xF97316)
        ));
        setStatSlot(gui, 25, "dates", data, isOwner, Items.OAK_SIGN, "📅 Активність", 0xA5F3FC, List.of(
                line("Перший вхід: ", formatDate(data.firstJoinedMs), 0xAAAAAA, 0xE2E8F0),
                line("Останній раз: ", targetOnline != null ? "Зараз онлайн" : formatDate(data.lastSeenMs), 0xAAAAAA, 0x00F5D4)
        ));

        // Row 4 (slots 37..43): Badges Showcase
        List<ProfileStorage.BadgeDef> earned = collectEarnedBadges(data);
        for (int i = 0; i < 7; i++) {
            int slot = 37 + i;
            if (i < earned.size()) {
                ProfileStorage.BadgeDef b = earned.get(i);
                boolean pinned = b.id.equals(data.pinnedBadge);
                List<Component> bLore = new ArrayList<>();
                bLore.add(Component.literal(b.description).withColor(0xAAAAAA));
                if (pinned) {
                    bLore.add(Component.empty());
                    bLore.add(Component.literal("★ Закріплений бейдж").withColor(0xFEE440));
                } else if (isOwner) {
                    bLore.add(Component.empty());
                    bLore.add(Component.literal("▸ Натисни, щоб закріпити").withColor(0x00F5D4));
                }
                Item icon = resolveItem(b.iconItem, Items.GOLD_INGOT);
                gui.setSlot(slot, button(icon, Component.literal(b.name).withColor(parseColor(b.color, 0xFEE440)),
                        bLore, pinned, () -> {
                            if (isOwner) {
                                data.pinnedBadge = pinned ? "" : b.id;
                                ProfileStorage.save(data);
                                openProfile(viewer, data);
                            }
                        }));
            }
        }

        // Row 5 slot 49: Close
        gui.setSlot(49, button(Items.BARRIER, Component.literal("✕ Закрити").withColor(0xFF5555),
                List.of(Component.literal("Команди: /p [нік], /p bio <текст>").withColor(0x888888)),
                false, gui::close));

        gui.open();
    }

    private static void openWall(ServerPlayer viewer, ProfileStorage.ProfileData data) {
        boolean isOwner = viewer.getUUID().toString().equals(data.uuid);
        boolean isStaff = LhtrkAccessMod.hasStaffAccess(viewer.createCommandSourceStack());

        SimpleGui wallGui = new SimpleGui(MenuType.GENERIC_9x6, viewer, false);
        wallGui.setTitle(Component.literal(BG_TITLE_PREFIX).withColor(0xFFFFFF)
                .append(Component.literal("💬 Стіна: " + data.name).withColor(0x00F5D4)));

        wallGui.setSlot(2, button(Items.ARROW, Component.literal("← Назад до профілю").withColor(0xAAAAAA),
                List.of(), false, () -> openProfile(viewer, data)));

        wallGui.setSlot(4, button(Items.FEATHER, Component.literal("✎ Написати на стіні").withColor(0x55FF55),
                List.of(
                        Component.literal("Залишити короткий коментар").withColor(0xAAAAAA),
                        Component.literal("або через /p wall " + data.name + " <текст>").withColor(0x888888)
                ), true, () -> openTextInput(viewer, "Коментар на стіну", "Привіт!", text -> {
                    if (!text.isBlank()) {
                        ProfileStorage.addWallComment(data, viewer, trim(text.trim(), 80));
                    }
                    openWall(viewer, data);
                })));

        // Display up to 21 comments across rows 1..3 (cols 1..7)
        int[] slots = {
                10, 11, 12, 13, 14, 15, 16,
                19, 20, 21, 22, 23, 24, 25,
                28, 29, 30, 31, 32, 33, 34
        };
        for (int i = 0; i < Math.min(slots.length, data.wall.size()); i++) {
            ProfileStorage.WallComment c = data.wall.get(i);
            int idx = i;
            List<Component> lore = new ArrayList<>();
            lore.add(Component.literal("«" + c.text + "»").withColor(0xFFFFFF));
            lore.add(Component.empty());
            lore.add(Component.literal(formatDate(c.timestampMs)).withColor(0x888888));
            boolean canDelete = isOwner || isStaff || viewer.getUUID().toString().equals(c.authorUuid);
            if (canDelete) {
                lore.add(Component.literal("▸ Натисни, щоб видалити").withColor(0xFF5555));
            }
            ItemStack head = new ItemStack(Items.PLAYER_HEAD);
            if (!c.authorName.isEmpty()) {
                head.set(DataComponents.PROFILE, ResolvableProfile.createUnresolved(c.authorName));
            }
            head.set(DataComponents.CUSTOM_NAME, Component.literal(c.authorName).withColor(0x00F5D4));
            head.set(DataComponents.LORE, new ItemLore(lore));
            wallGui.setSlot(slots[i], new GuiElementBuilder(head).setCallback((index, type, action, gui1) -> {
                if (canDelete && idx < data.wall.size()) {
                    data.wall.remove(idx);
                    ProfileStorage.save(data);
                    openWall(viewer, data);
                }
            }));
        }

        wallGui.setSlot(49, button(Items.BARRIER, Component.literal("✕ Закрити").withColor(0xFF5555),
                List.of(), false, wallGui::close));
        wallGui.open();
    }

    private static void openSettings(ServerPlayer viewer, ProfileStorage.ProfileData data) {
        SimpleGui cfgGui = new SimpleGui(MenuType.GENERIC_9x6, viewer, false);
        cfgGui.setTitle(Component.literal(BG_TITLE_PREFIX).withColor(0xFFFFFF)
                .append(Component.literal("⚙ Налаштування профілю").withColor(0xFEE440)));

        cfgGui.setSlot(2, button(Items.ARROW, Component.literal("← Назад до профілю").withColor(0xAAAAAA),
                List.of(), false, () -> openProfile(viewer, data)));

        cfgGui.setSlot(4, button(Items.NAME_TAG, Component.literal("✎ Змінити біо / статус").withColor(0x00F5D4),
                List.of(
                        line("Поточне: ", data.bio.isEmpty() ? "—" : data.bio, 0xAAAAAA, 0xE2E8F0),
                        Component.empty(),
                        Component.literal("▸ Натисни, щоб ввести текст").withColor(0xFEE440)
                ), false, () -> openTextInput(viewer, "Твоє біо (статус)",
                        data.bio.isEmpty() ? "Граю на Маяку" : data.bio, text -> {
                            data.bio = trim(text.trim(), 80);
                            ProfileStorage.save(data);
                            openSettings(viewer, data);
                        })));

        String[] palette = {"#00F5D4", "#FF2A85", "#FEE440", "#C77DFF", "#55FF55", "#FF5555"};
        String[] paletteNames = {"Бірюзовий", "Рожевий", "Золотий", "Фіолетовий", "Смарагдовий", "Червоний"};
        int colorIdx = 0;
        for (int i = 0; i < palette.length; i++) {
            if (palette[i].equalsIgnoreCase(data.accentColor)) {
                colorIdx = i;
                break;
            }
        }
        int nextIdx = (colorIdx + 1) % palette.length;
        cfgGui.setSlot(6, button(Items.PAINTING, Component.literal("🎨 Колір акценту: " + paletteNames[colorIdx])
                .withColor(parseColor(palette[colorIdx], 0x00F5D4)),
                List.of(Component.literal("▸ Натисни, щоб змінити").withColor(0xAAAAAA)), false, () -> {
                    data.accentColor = palette[nextIdx];
                    ProfileStorage.save(data);
                    openSettings(viewer, data);
                }));

        // Toggle visibility of the 7 stat cards
        String[] statKeys = {"playtime", "advancements", "blocks", "travel", "combat", "ores", "dates"};
        String[] statNames = {"Награний час", "Досягнення", "Блоки", "Подорожі", "Бій", "Знахідки", "Активність"};
        for (int i = 0; i < statKeys.length; i++) {
            String key = statKeys[i];
            boolean hidden = data.hiddenStats.contains(key);
            Item item = hidden ? Items.COAL : Items.EMERALD;
            cfgGui.setSlot(19 + i, button(item,
                    Component.literal((hidden ? "✕ Приховано: " : "✔ Показано: ") + statNames[i])
                            .withColor(hidden ? 0x888888 : 0x55FF55),
                    List.of(Component.literal("▸ Натисни, щоб перемкнути").withColor(0xAAAAAA)),
                    false, () -> {
                        if (hidden) {
                            data.hiddenStats.remove(key);
                        } else {
                            data.hiddenStats.add(key);
                        }
                        ProfileStorage.save(data);
                        openSettings(viewer, data);
                    }));
        }

        cfgGui.setSlot(49, button(Items.BARRIER, Component.literal("✕ Закрити").withColor(0xFF5555),
                List.of(), false, cfgGui::close));
        cfgGui.open();
    }

    private static void openTextInput(ServerPlayer player, String title, String initial, java.util.function.Consumer<String> onConfirm) {
        AnvilInputGui anvil = new AnvilInputGui(player, false);
        anvil.setTitle(Component.literal(title).withColor(0x00F5D4));
        anvil.setDefaultInputValue(initial);
        anvil.setSlot(2, button(Items.EMERALD, Component.literal("✔ Зберегти").withColor(0x55FF55),
                List.of(Component.literal("Натисни, щоб підтвердити").withColor(0xAAAAAA)), false,
                () -> onConfirm.accept(anvil.getInput())));
        anvil.open();
    }

    private static GuiElementBuilder buildAvatarButton(ProfileStorage.ProfileData data, ServerPlayer online, int accent) {
        ItemStack head = new ItemStack(Items.PLAYER_HEAD);
        if (online != null) {
            head.set(DataComponents.PROFILE, ResolvableProfile.createResolved(online.getGameProfile()));
        } else if (!data.name.isEmpty()) {
            head.set(DataComponents.PROFILE, ResolvableProfile.createUnresolved(data.name));
        }

        head.set(DataComponents.CUSTOM_NAME, Component.literal("✦ " + data.name).withColor(accent));
        List<Component> lore = new ArrayList<>();
        if (data.title != null && !data.title.isEmpty()) {
            lore.add(Component.literal("«" + data.title + "»").withColor(0xFEE440));
        }
        lore.add(line("Роль: ", roleLabel(data.stats.role), 0xAAAAAA, roleColor(data.stats.role)));
        if (online != null) {
            String worldName = worldLabel(online.level().dimension().identifier().toString());
            lore.add(line("Світ: ", worldName, 0xAAAAAA, 0x55FF55));
        }
        if (data.bio != null && !data.bio.isEmpty()) {
            lore.add(Component.empty());
            lore.add(Component.literal(data.bio).withColor(0xE2E8F0));
        }
        if (data.pinnedBadge != null && !data.pinnedBadge.isEmpty()) {
            ProfileStorage.BadgeDef pinned = findEarnedBadge(data, data.pinnedBadge);
            if (pinned != null) {
                lore.add(Component.empty());
                lore.add(line("Бейдж: ", pinned.name, 0xAAAAAA, parseColor(pinned.color, 0xFEE440)));
            }
        }
        head.set(DataComponents.LORE, new ItemLore(lore));
        return new GuiElementBuilder(head);
    }

    private static void setStatSlot(SimpleGui gui, int slot, String key, ProfileStorage.ProfileData data,
                                    boolean isOwner, Item item, String title, int color, List<Component> lines) {
        if (data.hiddenStats.contains(key)) {
            if (isOwner) {
                List<Component> hiddenLore = List.of(
                        Component.literal("Приховано від інших гравців").withColor(0x888888),
                        Component.literal("Увімкнути можна в ⚙ Налаштуваннях").withColor(0x666666)
                );
                gui.setSlot(slot, button(Items.GLASS_PANE,
                        Component.literal(title + " (приховано)").withColor(0x666666), hiddenLore, false, () -> {}));
            }
            return;
        }
        gui.setSlot(slot, button(item, Component.literal(title).withColor(color), lines, false, () -> {}));
    }

    private static List<ProfileStorage.BadgeDef> collectEarnedBadges(ProfileStorage.ProfileData data) {
        List<ProfileStorage.BadgeDef> list = new ArrayList<>();
        // Auto role badge
        switch (data.stats.role) {
            case "moder" -> list.add(new ProfileStorage.BadgeDef("role_moder", "🗡 Модератор", "Команда модерації Маяка", "minecraft:iron_sword", "#55FF55"));
            case "media" -> list.add(new ProfileStorage.BadgeDef("role_media", "▶ Медіа", "Контент-мейкер сервера", "minecraft:redstone", "#C77DFF"));
            case "player" -> list.add(new ProfileStorage.BadgeDef("role_player", "💎 Гравець Маяка", "Повноправний учасник сервера", "minecraft:diamond", "#00F5D4"));
            default -> list.add(new ProfileStorage.BadgeDef("role_guest", "◇ Гість", "Гість на Маяку", "minecraft:glass", "#AAAAAA"));
        }
        // Auto milestone badges
        if (data.stats.playTimeMinutes >= 3000) {
            list.add(new ProfileStorage.BadgeDef("time_50h", "⌚ Ветеран (50+ год)", "Награно понад 50 годин без AFK", "minecraft:clock", "#FEE440"));
        }
        if (data.stats.advancements >= 250) {
            list.add(new ProfileStorage.BadgeDef("adv_250", "★ Легенда ачівок (250+)", "Виконано понад 250 досягнень", "minecraft:nether_star", "#FF70A6"));
        } else if (data.stats.advancements >= 100) {
            list.add(new ProfileStorage.BadgeDef("adv_100", "★ Дослідник (100+)", "Виконано понад 100 досягнень", "minecraft:emerald", "#55FF55"));
        }
        // Custom staff badges
        for (String id : data.customBadges) {
            ProfileStorage.BadgeDef def = ProfileStorage.getBadge(id);
            if (def != null) {
                list.add(def);
            }
        }
        return list;
    }

    private static ProfileStorage.BadgeDef findEarnedBadge(ProfileStorage.ProfileData data, String id) {
        for (ProfileStorage.BadgeDef b : collectEarnedBadges(data)) {
            if (b.id.equals(id)) return b;
        }
        return null;
    }

    private static GuiElementBuilder button(Item item, Component name, List<Component> lore, boolean glint, Runnable onClick) {
        ItemStack stack = new ItemStack(item);
        stack.set(DataComponents.CUSTOM_NAME, name);
        if (!lore.isEmpty()) {
            stack.set(DataComponents.LORE, new ItemLore(lore));
        }
        if (glint) {
            stack.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, true);
        }
        return new GuiElementBuilder(stack).setCallback((index, type, action, gui) -> onClick.run());
    }

    private static Component line(String label, String val, int labelColor, int valColor) {
        return Component.literal(label).withColor(labelColor).append(Component.literal(val).withColor(valColor));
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
            case "moder" -> 0xFF5555;
            case "media" -> 0xC77DFF;
            case "player" -> 0x00F5D4;
            default -> 0xAAAAAA;
        };
    }

    private static String worldLabel(String dim) {
        return switch (dim) {
            case "mayak:mayak" -> "☀ Маяк";
            case "minecraft:overworld" -> "☘ Великі Землі";
            case "minecraft:the_nether" -> "♨ Незер";
            case "minecraft:the_end" -> "✧ Енд";
            default -> dim;
        };
    }

    private static Item resolveItem(String idStr, Item fallback) {
        Identifier id = Identifier.tryParse(idStr);
        if (id == null) return fallback;
        Item item = BuiltInRegistries.ITEM.getValue(id);
        return item == Items.AIR ? fallback : item;
    }

    private static int parseColor(String hex, int fallback) {
        if (hex == null) return fallback;
        try {
            return Integer.parseInt(hex.replace("#", ""), 16);
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static String formatMinutes(long totalMinutes) {
        long h = totalMinutes / 60L;
        long m = totalMinutes % 60L;
        return h > 0 ? (h + " год " + m + " хв") : (m + " хв");
    }

    private static String formatKm(long meters) {
        return String.format(java.util.Locale.US, "%.1f км", meters / 1000.0);
    }

    private static String formatNum(long n) {
        return String.format(java.util.Locale.US, "%,d", n).replace(',', ' ');
    }

    private static String formatDate(long ms) {
        return ms <= 0L ? "—" : DATE_FMT.format(Instant.ofEpochMilli(ms));
    }

    private static String trim(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max - 1) + "…";
    }
}
