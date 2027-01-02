package lhtrk_sndct.admin;

import eu.pb4.sgui.api.elements.GuiElementBuilder;
import eu.pb4.sgui.api.gui.SimpleGui;
import lhtrk_sndct.access.LhtrkAccessMod;
import lhtrk_sndct.portals.LhtrkPortalsMod;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;

import java.util.List;
import java.util.Set;

/**
 * Pure-vanilla 9&times;6 SGUI chest menu for Test Mode ({@code /tm}, {@code /testmode}).
 *
 * <p>Deliberately uses ONLY vanilla Minecraft items and plain text (no custom textures or
 * resource-pack glyphs) so it always renders cleanly regardless of theme or pack state.
 */
public final class TestModeGui {
    private TestModeGui() {
    }

    /**
     * Opens the main Test Mode control panel for {@code player}.
     */
    public static void open(ServerPlayer player) {
        if (player == null) return;
        SimpleGui gui = new SimpleGui(MenuType.GENERIC_9x6, player, false);
        gui.setTitle(Component.literal("Тест-мод — панель керування").withColor(0x1E293B));

        Runnable render = new Runnable() {
            @Override
            public void run() {
                for (int i = 0; i < 54; i++) {
                    gui.setSlot(i, new GuiElementBuilder(Items.STAINED_GLASS_PANE.gray())
                            .setName(Component.empty())
                            .hideTooltip());
                }

                MinecraftServer server = player.level().getServer();
                boolean inTest = TestModeManager.isInTestMode(player);
                boolean isOp = LhtrkAccessMod.isConsoleOrOp(player.createCommandSourceStack());
                boolean sandboxOn = TestModeManager.isSandboxRollbackEnabled(player);
                boolean portalCheckOn = TestModeManager.isPortalLevelCheckEnabled(player);
                Integer fakeAdv = TestModeManager.getFakeAdvancements(player);
                int effectiveAdv = server != null ? LhtrkAccessMod.getEffectiveAdvancementsCount(server, player) : 0;
                String simRole = TestModeManager.getSimulatedRole(player);
                int flyStep = TestModeManager.getFlightSpeedLevel(player);
                int snapCount = TestModeManager.getSnapshottedContainerCount(player);
                List<ServerPlayer> activeTesters = TestModeManager.getOnlineTestModePlayers(server);

                // ==================== ROW 0: Сесія тест-моду ====================
                gui.setSlot(0, new GuiElementBuilder(inTest ? Items.CONCRETE.lime() : Items.CONCRETE.red())
                        .setName(Component.literal(inTest ? "Тест-мод: УВІМК (натисни — вийти)" : "Тест-мод: ВИМК (натисни — увімкнути)")
                                .withColor(inTest ? 0x4ADE80 : 0xFF5555))
                        .addLoreLine(Component.literal(inTest
                                ? "Вихід поверне інвентар, досягнення, позицію та відкотить скрині"
                                : "Збереже інвентар виживання, XP, досягнення і увімкне Креатив").withColor(0xAAAAAA))
                        .addLoreLine(Component.literal("Команда: /tm " + (inTest ? "off" : "on")).withColor(0x64748B))
                        .setCallback(() -> {
                            if (TestModeManager.isInTestMode(player)) {
                                TestModeManager.disable(player, LhtrkAdminMod.LOGGER, false);
                                if (!LhtrkAccessMod.isConsoleOrOp(player.createCommandSourceStack())) {
                                    gui.close();
                                    return;
                                }
                            } else {
                                TestModeManager.enable(player, LhtrkAdminMod.LOGGER);
                            }
                            this.run();
                        }));

                gui.setSlot(1, lockHint(new GuiElementBuilder(Items.ENDER_PEARL)
                        .setName(Component.literal("Вийти і лишитись тут").withColor(0x38BDF8))
                        .addLoreLine(Component.literal("Вимкне тест-мод БЕЗ телепорту назад").withColor(0xAAAAAA))
                        .addLoreLine(Component.literal("Команда: /tm off stay").withColor(0x64748B))
                        .setCallback(() -> {
                            if (!TestModeManager.isInTestMode(player)) {
                                warnNeedTestMode(player);
                                return;
                            }
                            TestModeManager.disable(player, LhtrkAdminMod.LOGGER, true);
                            if (!LhtrkAccessMod.isConsoleOrOp(player.createCommandSourceStack())) {
                                gui.close();
                                return;
                            }
                            this.run();
                        }), inTest));

                GuiElementBuilder sandboxBtn = lockHint(new GuiElementBuilder(Items.CHEST)
                        .setName(Component.literal("Відкат скринь: " + (sandboxOn ? "УВІМК" : "ВИМК"))
                                .withColor(sandboxOn ? 0x4ADE80 : 0xFEE440))
                        .addLoreLine(Component.literal("Збережено контейнерів у сесії: " + snapCount).withColor(0xAAAAAA))
                        .addLoreLine(Component.literal(sandboxOn
                                ? "Скрині повернуться до стану до входу"
                                : "Зміни у скринях збережуться після виходу").withColor(0xAAAAAA))
                        .addLoreLine(Component.literal("Команда: /tm keep").withColor(0x64748B))
                        .setCallback(() -> {
                            if (!TestModeManager.isInTestMode(player)) {
                                warnNeedTestMode(player);
                                return;
                            }
                            TestModeManager.toggleSandbox(player);
                            this.run();
                        }), inTest);
                if (sandboxOn && inTest) sandboxBtn.glow();
                gui.setSlot(2, sandboxBtn);

                gui.setSlot(3, lockHint(new GuiElementBuilder(Items.LAVA_BUCKET)
                        .setName(Component.literal("Очистити тест-інвентар").withColor(0xFF5555))
                        .addLoreLine(Component.literal("Видаляє збережений інвентар тест-моду").withColor(0xAAAAAA))
                        .addLoreLine(Component.literal("Команда: /tm clear").withColor(0x64748B))
                        .setCallback(() -> {
                            if (!TestModeManager.isInTestMode(player)) {
                                warnNeedTestMode(player);
                                return;
                            }
                            TestModeManager.clearTestInventory(player, LhtrkAdminMod.LOGGER);
                            this.run();
                        }), inTest));

                gui.setSlot(4, lockHint(new GuiElementBuilder(Items.MILK_BUCKET)
                        .setName(Component.literal("Скинути тест-налаштування").withColor(0xE2E8F0))
                        .addLoreLine(Component.literal("Портали: ВИМК · Досягнення: скинути").withColor(0xAAAAAA))
                        .addLoreLine(Component.literal("Роль: звичайна · Політ: 1x · Кулдауни: очистити").withColor(0xAAAAAA))
                        .addLoreLine(Component.literal("Команда: /tm reset").withColor(0x64748B))
                        .setCallback(() -> {
                            if (!TestModeManager.isInTestMode(player)) {
                                warnNeedTestMode(player);
                                return;
                            }
                            TestModeManager.resetTestSettings(player);
                            this.run();
                        }), inTest));

                if (isOp) {
                    gui.setSlot(6, new GuiElementBuilder(Items.PLAYER_HEAD)
                            .setName(Component.literal("Видати тест-мод іншим гравцям").withColor(0x00F5D4))
                            .addLoreLine(Component.literal("Відкриває список онлайн-гравців").withColor(0xAAAAAA))
                            .addLoreLine(Component.literal("Онлайн у тест-моді: " + activeTesters.size()).withColor(0x4ADE80))
                            .addLoreLine(Component.literal("Команда: /tm on|off <гравець>").withColor(0x64748B))
                            .setCallback(() -> openPlayerPicker(player)));
                }

                gui.setSlot(8, new GuiElementBuilder(Items.WRITABLE_BOOK)
                        .setName(Component.literal("Інформація про сесію").withColor(0xFEE440))
                        .addLoreLine(Component.literal("Тест-мод: " + (inTest ? "УВІМК" : "ВИМК")).withColor(inTest ? 0x4ADE80 : 0xFF5555))
                        .addLoreLine(Component.literal("Перевірка рівня порталів: " + (portalCheckOn ? "УВІМК" : "ВИМК (дефолт)")).withColor(portalCheckOn ? 0xFEE440 : 0x00F5D4))
                        .addLoreLine(Component.literal("Досягнення (ефективні): " + effectiveAdv + (fakeAdv != null ? " (віртуально)" : "")).withColor(0xE2E8F0))
                        .addLoreLine(Component.literal("Симуляція ролі: " + TestModeManager.roleLabelUa(simRole)).withColor(0xC77DFF))
                        .addLoreLine(Component.literal("XP рівень: " + player.experienceLevel + " · Політ: " + flyStep + "x").withColor(0x38BDF8))
                        .addLoreLine(Component.literal("Тестувальників онлайн: " + activeTesters.size()).withColor(0xAAAAAA)));

                // ==================== ROW 1: Портали та Рівень (Досягнення) ====================
                GuiElementBuilder portalBtn = lockHint(new GuiElementBuilder(Items.END_PORTAL_FRAME)
                        .setName(Component.literal("Перевірка рівня порталів: " + (portalCheckOn ? "УВІМК" : "ВИМК (дефолт)"))
                                .withColor(portalCheckOn ? 0xFEE440 : 0x4ADE80))
                        .addLoreLine(Component.literal(portalCheckOn
                                ? "Портали та Маяк/Креатив перевіряють поріг досягнень"
                                : "Портали пропускають без перевірки рівня (за замовчуванням)").withColor(0xAAAAAA))
                        .addLoreLine(Component.literal("Команда: /tm portalcheck <on|off>").withColor(0x64748B))
                        .setCallback(() -> {
                            if (!TestModeManager.isInTestMode(player)) {
                                warnNeedTestMode(player);
                                return;
                            }
                            TestModeManager.setPortalLevelCheck(player, !TestModeManager.isPortalLevelCheckEnabled(player));
                            this.run();
                        }), inTest);
                if (portalCheckOn && inTest) portalBtn.glow();
                gui.setSlot(9, portalBtn);

                gui.setSlot(10, advDeltaBtn(Items.REDSTONE, "Досягнення -50", -50, 0xFF5555, inTest, player, this));
                gui.setSlot(11, advDeltaBtn(Items.COAL, "Досягнення -10", -10, 0xFCA5A5, inTest, player, this));
                gui.setSlot(12, advPresetBtn(Items.PAPER, "Рівень: 0 досягнень", 0, 0xE2E8F0, fakeAdv, inTest, player, this));
                gui.setSlot(13, advPresetBtn(Items.IRON_INGOT, "Рівень: 100 (поріг Маяка)", 100, 0x38BDF8, fakeAdv, inTest, player, this));
                gui.setSlot(14, advPresetBtn(Items.GOLD_INGOT, "Рівень: 150 (поріг Креативу)", 150, 0xFEE440, fakeAdv, inTest, player, this));
                gui.setSlot(15, advPresetBtn(Items.DIAMOND, "Рівень: 500 досягнень", 500, 0x00F5D4, fakeAdv, inTest, player, this));
                gui.setSlot(16, advDeltaBtn(Items.EMERALD, "Досягнення +10", 10, 0x86EFAC, inTest, player, this));
                gui.setSlot(17, advDeltaBtn(Items.NETHER_STAR, "Досягнення +50", 50, 0x4ADE80, inTest, player, this));

                // ==================== ROW 2: Симуляція Ролей, XP та Кулдауни ====================
                gui.setSlot(18, roleBtn(Items.BEACON, "Роль: Звичайна (без симуляції)", "none", 0xE2E8F0, simRole, inTest, player, this));
                gui.setSlot(19, roleBtn(Items.BARRIER, "Роль: Гість (Guest)", "guest", 0xFF5555, simRole, inTest, player, this));
                gui.setSlot(20, roleBtn(Items.EMERALD, "Роль: Гравець (Sub)", "sub", 0x4ADE80, simRole, inTest, player, this));
                gui.setSlot(21, roleBtn(Items.AMETHYST_SHARD, "Роль: Медіа (Media)", "media", 0xC77DFF, simRole, inTest, player, this));
                gui.setSlot(22, roleBtn(Items.SHIELD, "Роль: Модер (Moder)", "moder", 0x38BDF8, simRole, inTest, player, this));

                gui.setSlot(24, lockHint(new GuiElementBuilder(Items.EXPERIENCE_BOTTLE)
                        .setName(Component.literal("XP рівень +10 (зараз: " + player.experienceLevel + ")").withColor(0xA3E635))
                        .addLoreLine(Component.literal("Додає +10 рівнів досвіду").withColor(0xAAAAAA))
                        .addLoreLine(Component.literal("Команда: /tm xp <рівень>").withColor(0x64748B))
                        .setCallback(() -> {
                            if (!TestModeManager.isInTestMode(player)) {
                                warnNeedTestMode(player);
                                return;
                            }
                            TestModeManager.setXpLevel(player, player.experienceLevel + 10);
                            this.run();
                        }), inTest));

                gui.setSlot(25, lockHint(new GuiElementBuilder(Items.GLASS_BOTTLE)
                        .setName(Component.literal("Скинути XP рівень (0)").withColor(0xCBD5E1))
                        .addLoreLine(Component.literal("Обнуляє поточний рівень XP").withColor(0xAAAAAA))
                        .setCallback(() -> {
                            if (!TestModeManager.isInTestMode(player)) {
                                warnNeedTestMode(player);
                                return;
                            }
                            TestModeManager.setXpLevel(player, 0);
                            this.run();
                        }), inTest));

                gui.setSlot(26, lockHint(new GuiElementBuilder(Items.CLOCK)
                        .setName(Component.literal("Очистити кулдауни порталів та бою").withColor(0xFEE440))
                        .addLoreLine(Component.literal("Скидає очікування порталів, /stuck та комбату").withColor(0xAAAAAA))
                        .setCallback(() -> {
                            if (!TestModeManager.isInTestMode(player)) {
                                warnNeedTestMode(player);
                                return;
                            }
                            LhtrkPortalsMod.clearCooldown(player.getUUID());
                            LhtrkAccessMod.clearCombatCooldown(player.getUUID());
                            player.sendSystemMessage(Component.literal("✦ Кулдауни порталів, бою та /stuck очищено.").withColor(0x00F5D4));
                            this.run();
                        }), inTest));

                // ==================== ROW 3: Швидкі Телепорти та Ігрові Режими ====================
                gui.setSlot(27, lockHint(new GuiElementBuilder(Items.LANTERN)
                        .setName(Component.literal("ТП: Маяк").withColor(0x00F5D4))
                        .addLoreLine(Component.literal("Телепорт на спавн Маяка").withColor(0xAAAAAA))
                        .setCallback(() -> {
                            if (!TestModeManager.isInTestMode(player)) {
                                warnNeedTestMode(player);
                                return;
                            }
                            gui.close();
                            LhtrkAdminMod.teleportToDimensionSpawn(player, LhtrkAccessMod.MAYAK_DIM, "Маяк", 0x00F5D4);
                        }), inTest));

                gui.setSlot(28, lockHint(new GuiElementBuilder(Items.GRASS_BLOCK)
                        .setName(Component.literal("ТП: Великі Землі (Overworld)").withColor(0x4ADE80))
                        .addLoreLine(Component.literal("Телепорт на спавн Overworld").withColor(0xAAAAAA))
                        .setCallback(() -> {
                            if (!TestModeManager.isInTestMode(player)) {
                                warnNeedTestMode(player);
                                return;
                            }
                            gui.close();
                            LhtrkAdminMod.teleportToDimensionSpawn(player, Level.OVERWORLD, "Великі Землі", 0x55FF55);
                        }), inTest));

                gui.setSlot(29, lockHint(new GuiElementBuilder(Items.NETHERRACK)
                        .setName(Component.literal("ТП: Незер").withColor(0xFF5555))
                        .addLoreLine(Component.literal("Телепорт у Незер (0, 128, 0)").withColor(0xAAAAAA))
                        .setCallback(() -> {
                            if (!TestModeManager.isInTestMode(player)) {
                                warnNeedTestMode(player);
                                return;
                            }
                            if (server == null) return;
                            ServerLevel nether = server.getLevel(Level.NETHER);
                            if (nether != null) {
                                gui.close();
                                player.teleportTo(nether, 0.5, 128.0, 0.5, Set.of(), player.getYRot(), player.getXRot(), true);
                                player.sendSystemMessage(Component.literal("✦ Телепортовано у Незер.").withColor(0xFF5555));
                            }
                        }), inTest));

                gui.setSlot(30, lockHint(new GuiElementBuilder(Items.END_STONE)
                        .setName(Component.literal("ТП: Енд").withColor(0xFEE440))
                        .addLoreLine(Component.literal("Телепорт в Енд (100, 50, 0)").withColor(0xAAAAAA))
                        .setCallback(() -> {
                            if (!TestModeManager.isInTestMode(player)) {
                                warnNeedTestMode(player);
                                return;
                            }
                            if (server == null) return;
                            ServerLevel end = server.getLevel(Level.END);
                            if (end != null) {
                                gui.close();
                                player.teleportTo(end, 100.5, 50.0, 0.5, Set.of(), player.getYRot(), player.getXRot(), true);
                                player.sendSystemMessage(Component.literal("✦ Телепортовано в Енд.").withColor(0xFEE440));
                            }
                        }), inTest));

                boolean onCreativeSrv = LhtrkAccessMod.isCreativeServerMode();
                gui.setSlot(31, lockHint(new GuiElementBuilder(Items.CRAFTING_TABLE)
                        .setName(Component.literal(onCreativeSrv ? "Сервер: на Основу (Маяк)" : "Сервер: на Креатив").withColor(0xFFD166))
                        .addLoreLine(Component.literal("Перехід між серверами через проксі").withColor(0xAAAAAA))
                        .setCallback(() -> {
                            if (!TestModeManager.isInTestMode(player)) {
                                warnNeedTestMode(player);
                                return;
                            }
                            gui.close();
                            LhtrkAccessMod.transferToProxyServer(player, onCreativeSrv ? "mayak" : "creative");
                        }), inTest));

                GameType curMode = player.gameMode.getGameModeForPlayer();
                gui.setSlot(33, gameModeBtn(Items.FEATHER, "Режим: Креатив", GameType.CREATIVE, curMode, 0x00F5D4, inTest, player, this));
                gui.setSlot(34, gameModeBtn(Items.IRON_SWORD, "Режим: Виживання", GameType.SURVIVAL, curMode, 0x4ADE80, inTest, player, this));
                gui.setSlot(35, gameModeBtn(Items.ENDER_EYE, "Режим: Спостерігач", GameType.SPECTATOR, curMode, 0xC77DFF, inTest, player, this));

                // ==================== ROW 4: Інструменти Тестування ====================
                boolean hasNv = player.hasEffect(MobEffects.NIGHT_VISION);
                GuiElementBuilder nvBtn = lockHint(new GuiElementBuilder(Items.GOLDEN_CARROT)
                        .setName(Component.literal("Нічне бачення: " + (hasNv ? "УВІМК" : "ВИМК"))
                                .withColor(hasNv ? 0xFEE440 : 0xCBD5E1))
                        .addLoreLine(Component.literal("Безкінечний ефект без частинок").withColor(0xAAAAAA))
                        .setCallback(() -> {
                            if (!TestModeManager.isInTestMode(player)) {
                                warnNeedTestMode(player);
                                return;
                            }
                            if (player.hasEffect(MobEffects.NIGHT_VISION)) {
                                player.removeEffect(MobEffects.NIGHT_VISION);
                            } else {
                                player.addEffect(new MobEffectInstance(MobEffects.NIGHT_VISION, -1, 0, true, false, false));
                            }
                            this.run();
                        }), inTest);
                if (hasNv && inTest) nvBtn.glow();
                gui.setSlot(36, nvBtn);

                gui.setSlot(37, lockHint(new GuiElementBuilder(Items.SUGAR)
                        .setName(Component.literal("Швидкість польоту: " + flyStep + "x").withColor(0x38BDF8))
                        .addLoreLine(Component.literal("Натисни, щоб перемкнути 1x → 2x → 3x").withColor(0xAAAAAA))
                        .setCallback(() -> {
                            if (!TestModeManager.isInTestMode(player)) {
                                warnNeedTestMode(player);
                                return;
                            }
                            TestModeManager.cycleFlightSpeed(player);
                            this.run();
                        }), inTest));

                gui.setSlot(38, lockHint(new GuiElementBuilder(Items.GOLDEN_APPLE)
                        .setName(Component.literal("Зцілити, нагодувати і зняти ефекти").withColor(0x4ADE80))
                        .addLoreLine(Component.literal("Повне HP, ситість, гасіння вогню та очистка ефектів").withColor(0xAAAAAA))
                        .setCallback(() -> {
                            if (!TestModeManager.isInTestMode(player)) {
                                warnNeedTestMode(player);
                                return;
                            }
                            player.setHealth(player.getMaxHealth());
                            player.getFoodData().setFoodLevel(20);
                            player.getFoodData().setSaturation(20.0F);
                            player.setRemainingFireTicks(0);
                            player.removeAllEffects();
                            player.sendSystemMessage(Component.literal("✦ Здоров'я, голод і ефекти відновлено.").withColor(0x4ADE80));
                            this.run();
                        }), inTest));

                boolean hasInvis = player.hasEffect(MobEffects.INVISIBILITY);
                GuiElementBuilder invisBtn = lockHint(new GuiElementBuilder(Items.SPYGLASS)
                        .setName(Component.literal("Невидимість: " + (hasInvis ? "УВІМК" : "ВИМК"))
                                .withColor(hasInvis ? 0xC77DFF : 0xCBD5E1))
                        .addLoreLine(Component.literal("Безкінечний ефект без частинок").withColor(0xAAAAAA))
                        .setCallback(() -> {
                            if (!TestModeManager.isInTestMode(player)) {
                                warnNeedTestMode(player);
                                return;
                            }
                            if (player.hasEffect(MobEffects.INVISIBILITY)) {
                                player.removeEffect(MobEffects.INVISIBILITY);
                            } else {
                                player.addEffect(new MobEffectInstance(MobEffects.INVISIBILITY, -1, 0, true, false, false));
                            }
                            this.run();
                        }), inTest);
                if (hasInvis && inTest) invisBtn.glow();
                gui.setSlot(39, invisBtn);

                gui.setSlot(40, lockHint(new GuiElementBuilder(Items.DIAMOND_SWORD)
                        .setName(Component.literal("Прибрати ворожих мобів (24 бл.)").withColor(0xFF5555))
                        .addLoreLine(Component.literal("Видаляє ворожих мобів у радіусі 24 блоків").withColor(0xAAAAAA))
                        .setCallback(() -> {
                            if (!TestModeManager.isInTestMode(player)) {
                                warnNeedTestMode(player);
                                return;
                            }
                            List<Entity> mobs = player.level().getEntities(player, player.getBoundingBox().inflate(24.0), e -> e instanceof Enemy);
                            for (Entity e : mobs) e.discard();
                            player.sendSystemMessage(Component.literal("✦ Прибрано ворожих мобів: " + mobs.size()).withColor(0x00F5D4));
                            this.run();
                        }), inTest));

                if (isOp) {
                    gui.setSlot(42, new GuiElementBuilder(Items.COMMAND_BLOCK)
                            .setName(Component.literal("Перезавантажити конфіги LHTRK").withColor(0xFEE440))
                            .addLoreLine(Component.literal("Аналог /lhtrkreload (лише OP)").withColor(0xAAAAAA))
                            .setCallback(() -> {
                                LhtrkAdminMod.reloadAllConfigs(player.createCommandSourceStack());
                                this.run();
                            }));
                }

                gui.setSlot(44, new GuiElementBuilder(Items.BARRIER)
                        .setName(Component.literal("Закрити меню").withColor(0xFF5555))
                        .setCallback(() -> gui.close()));

                // ==================== ROW 5: Активні гравці у тест-моді ====================
                if (isOp) {
                    gui.setSlot(45, new GuiElementBuilder(Items.PLAYER_HEAD)
                            .setName(Component.literal("Керування гравцями").withColor(0x00F5D4))
                            .addLoreLine(Component.literal("Видати/забрати тест-мод іншому гравцю").withColor(0xAAAAAA))
                            .setCallback(() -> openPlayerPicker(player)));
                }

                for (int i = 0; i < Math.min(7, activeTesters.size()); i++) {
                    ServerPlayer tp = activeTesters.get(i);
                    boolean tPortal = TestModeManager.isPortalLevelCheckEnabled(tp);
                    Integer tAdv = TestModeManager.getFakeAdvancements(tp);
                    String tRole = TestModeManager.getSimulatedRole(tp);
                    GuiElementBuilder pBtn = new GuiElementBuilder(Items.PLAYER_HEAD)
                            .setName(Component.literal(tp.getName().getString()).withColor(0xFEE440))
                            .addLoreLine(Component.literal("Портали: " + (tPortal ? "УВІМК" : "ВИМК")).withColor(tPortal ? 0xFEE440 : 0x4ADE80))
                            .addLoreLine(Component.literal("Вірт. досягнення: " + (tAdv != null ? tAdv : "немає")).withColor(0xE2E8F0))
                            .addLoreLine(Component.literal("Роль: " + TestModeManager.roleLabelUa(tRole)).withColor(0xC77DFF))
                            .glow();
                    if (isOp) {
                        pBtn.addLoreLine(Component.literal("Натисни, щоб вимкнути тест-мод").withColor(0xFF5555))
                                .setCallback(() -> {
                                    TestModeManager.disableFor(player.createCommandSourceStack(), tp, LhtrkAdminMod.LOGGER, false);
                                    this.run();
                                });
                    }
                    gui.setSlot(46 + i, pBtn);
                }

                gui.setSlot(53, new GuiElementBuilder(Items.COMPASS)
                        .setName(Component.literal("Оновити меню").withColor(0x38BDF8))
                        .setCallback(this));
            }
        };

        render.run();
        gui.open();
    }

    /**
     * Opens an OP-only player picker allowing admins to grant or revoke Test Mode for online players.
     */
    public static void openPlayerPicker(ServerPlayer admin) {
        if (admin == null || !LhtrkAccessMod.isConsoleOrOp(admin.createCommandSourceStack())) return;
        MinecraftServer server = admin.level().getServer();
        if (server == null) return;

        SimpleGui gui = new SimpleGui(MenuType.GENERIC_9x6, admin, false);
        gui.setTitle(Component.literal("Тест-мод — вибір гравця").withColor(0x1E293B));

        Runnable render = new Runnable() {
            @Override
            public void run() {
                for (int i = 0; i < 54; i++) {
                    gui.setSlot(i, new GuiElementBuilder(Items.STAINED_GLASS_PANE.gray())
                            .setName(Component.empty())
                            .hideTooltip());
                }

                List<ServerPlayer> online = server.getPlayerList().getPlayers();
                int activeCount = 0;
                for (int i = 0; i < online.size() && i < 45; i++) {
                    ServerPlayer target = online.get(i);
                    boolean active = TestModeManager.isInTestMode(target);
                    if (active) activeCount++;
                    GuiElementBuilder btn = new GuiElementBuilder(Items.PLAYER_HEAD)
                            .setName(Component.literal(target.getName().getString() + (active ? " [ТЕСТ]" : ""))
                                    .withColor(active ? 0x4ADE80 : 0xE2E8F0))
                            .addLoreLine(Component.literal(active ? "У тест-моді — натисни щоб вимкнути" : "Звичайний режим — натисни щоб видати")
                                    .withColor(active ? 0xFF5555 : 0x4ADE80))
                            .setCallback(() -> {
                                if (TestModeManager.isInTestMode(target)) {
                                    TestModeManager.disableFor(admin.createCommandSourceStack(), target, LhtrkAdminMod.LOGGER, false);
                                } else {
                                    TestModeManager.enableFor(admin.createCommandSourceStack(), target, LhtrkAdminMod.LOGGER);
                                }
                                this.run();
                            });
                    if (active) btn.glow();
                    gui.setSlot(i, btn);
                }

                gui.setSlot(45, new GuiElementBuilder(Items.ARROW)
                        .setName(Component.literal("Назад до тест-моду").withColor(0x38BDF8))
                        .setCallback(() -> open(admin)));

                gui.setSlot(49, new GuiElementBuilder(Items.BOOK)
                        .setName(Component.literal("Активних у тест-моді: " + activeCount).withColor(0xFEE440))
                        .addLoreLine(Component.literal("Онлайн гравців: " + online.size()).withColor(0xAAAAAA)));

                gui.setSlot(53, new GuiElementBuilder(Items.BARRIER)
                        .setName(Component.literal("Закрити").withColor(0xFF5555))
                        .setCallback(() -> gui.close()));
            }
        };

        render.run();
        gui.open();
    }

    private static GuiElementBuilder lockHint(GuiElementBuilder builder, boolean inTest) {
        if (!inTest) {
            builder.addLoreLine(Component.literal("⚠ Спочатку увімкни тест-мод (слот 1)").withColor(0xFF5555));
        }
        return builder;
    }

    private static GuiElementBuilder advDeltaBtn(Item item, String name, int delta, int color, boolean inTest, ServerPlayer player, Runnable refresh) {
        return lockHint(new GuiElementBuilder(item)
                .setName(Component.literal(name).withColor(color))
                .addLoreLine(Component.literal("Змінити віртуальну кількість досягнень").withColor(0xAAAAAA))
                .setCallback(() -> {
                    if (!TestModeManager.isInTestMode(player)) {
                        warnNeedTestMode(player);
                        return;
                    }
                    TestModeManager.adjustFakeAdvancements(player, delta);
                    refresh.run();
                }), inTest);
    }

    private static GuiElementBuilder advPresetBtn(Item item, String name, int value, int color, Integer current, boolean inTest, ServerPlayer player, Runnable refresh) {
        boolean sel = inTest && current != null && current == value;
        GuiElementBuilder btn = lockHint(new GuiElementBuilder(item)
                .setName(Component.literal(name).withColor(color))
                .addLoreLine(Component.literal(sel ? "Обрано зараз" : "Натисни, щоб встановити").withColor(sel ? 0x4ADE80 : 0xAAAAAA))
                .setCallback(() -> {
                    if (!TestModeManager.isInTestMode(player)) {
                        warnNeedTestMode(player);
                        return;
                    }
                    TestModeManager.setFakeAdvancements(player, value);
                    refresh.run();
                }), inTest);
        if (sel) btn.glow();
        return btn;
    }

    private static GuiElementBuilder roleBtn(Item item, String name, String roleKey, int color, String currentRole, boolean inTest, ServerPlayer player, Runnable refresh) {
        boolean sel = inTest && roleKey.equalsIgnoreCase(currentRole);
        GuiElementBuilder btn = lockHint(new GuiElementBuilder(item)
                .setName(Component.literal(name).withColor(color))
                .addLoreLine(Component.literal(sel ? "Активна роль" : "Натисни для симуляції ролі").withColor(sel ? 0x4ADE80 : 0xAAAAAA))
                .addLoreLine(Component.literal("Команда: /tm role " + roleKey).withColor(0x64748B))
                .setCallback(() -> {
                    if (!TestModeManager.isInTestMode(player)) {
                        warnNeedTestMode(player);
                        return;
                    }
                    TestModeManager.setSimulatedRole(player, roleKey);
                    refresh.run();
                }), inTest);
        if (sel) btn.glow();
        return btn;
    }

    private static GuiElementBuilder gameModeBtn(Item item, String name, GameType target, GameType current, int color, boolean inTest, ServerPlayer player, Runnable refresh) {
        boolean sel = inTest && target == current;
        GuiElementBuilder btn = lockHint(new GuiElementBuilder(item)
                .setName(Component.literal(name).withColor(color))
                .addLoreLine(Component.literal(sel ? "Поточний режим" : "Натисни, щоб змінити").withColor(sel ? 0x4ADE80 : 0xAAAAAA))
                .setCallback(() -> {
                    if (!TestModeManager.isInTestMode(player)) {
                        warnNeedTestMode(player);
                        return;
                    }
                    player.setGameMode(target);
                    refresh.run();
                }), inTest);
        if (sel) btn.glow();
        return btn;
    }

    private static void warnNeedTestMode(ServerPlayer player) {
        player.sendSystemMessage(Component.literal("◇ Спочатку увімкни тест-мод (слот 1 у меню або /tm on).").withColor(0xFF2A85));
    }
}
