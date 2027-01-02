package lhtrk_sndct.admin;

import lhtrk_sndct.access.LhtrkAccessMod;
import lhtrk_sndct.portals.LhtrkPortalsMod;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundSetExperiencePacket;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.ServerScoreboard;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.Container;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.ItemStackWithSlot;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.ChestType;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.level.storage.TagValueOutput;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.scores.Objective;
import net.minecraft.world.scores.PlayerTeam;
import net.minecraft.world.scores.ScoreAccess;
import net.minecraft.world.scores.TeamColor;
import org.slf4j.Logger;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Isolated Creative test-mode sandbox for OP administrators ({@code /testmode}, {@code /tm}).
 *
 * <p><b>Purpose:</b> Lets an OP switch into Creative mode to test mechanics, inspect builds, or
 * debug issues without contaminating their real Survival inventory, ender chest, XP, health,
 * status effects, advancements, BlazeandCave ({@code bac_advancements}) scoreboard score, position,
 * or any Survival containers they open while testing.
 *
 * <p><b>Owned data files (under {@code config/lhtrk_testmode/}):</b>
 * <ul>
 *   <li>{@code <uuid>.nbt} — compressed Survival state backup (existence marks active test mode
 *       across server restarts).</li>
 *   <li>{@code <uuid>_adv.json} — verbatim copy of the player's world advancement JSON.</li>
 *   <li>{@code <uuid>_testinv.nbt} — persistent Creative test inventory restored on future
 *       {@code /tm on} sessions.</li>
 *   <li>{@code <uuid>_containers.nbt} — pre-interaction snapshots of every container opened during
 *       the current test session.</li>
 *   <li>{@code <uuid>_keep.flag} — persisted opt-out flag set by {@code /tm keep} / {@code /tm sandbox off}.</li>
 * </ul>
 *
 * <p><b>Cross-module callers/dependencies:</b>
 * <ul>
 *   <li>Initialized and commanded by {@link LhtrkAdminMod}; registered with
 *       {@link LhtrkAccessMod#setTestModeCheck} so access-control bypasses know when a staff member
 *       is in test mode.</li>
 *   <li>Queried by {@code PlayerAdvancementsMixin} to block advancement awards during test mode,
 *       and by {@link LhtrkAdminMod}'s {@code ALLOW_DAMAGE} listener for post-exit invulnerability.</li>
 * </ul>
 *
 * <p><b>Key invariants:</b>
 * <ul>
 *   <li><b>Container sandbox:</b> By default, every {@link Container} (including both halves of a
 *       double chest) interacted with during test mode is snapshotted once on first right-click
 *       (full block entity NBT + {@link BlockState}) and rolled back verbatim on {@code /tm off}
 *       unless {@code /tm keep} is enabled.</li>
 *   <li><b>8-second post-exit invulnerability:</b> Exiting test mode resets fall distance and
 *       grants {@link #POST_EXIT_INVULN_MS} (8,000 ms) of damage immunity so returning to a
 *       hazardous Survival spot cannot kill the admin mid-transition.</li>
 *   <li><b>Zero-spam advancement backup/restore:</b> Advancements are copied at the raw JSON file
 *       level and reloaded silently via {@code PlayerAdvancements#reload} so neither entering nor
 *       exiting triggers chat announcements or datapack rewards.</li>
 *   <li><b>Visual indicator:</b> Active test-mode admins are placed on the red scoreboard team
 *       {@code lhtrk_testmode} so other players can clearly see they are in test mode.</li>
 * </ul>
 */
public final class TestModeManager {
    /** Duration of damage immunity granted immediately after exiting test mode (8 seconds). */
    private static final long POST_EXIT_INVULN_MS = 8000L;
    private static final Map<UUID, Long> INVULNERABLE_UNTIL = new ConcurrentHashMap<>();
    // Players who opted out of container rollback for the current test session (/tm keep).
    private static final Set<UUID> KEEP_CONTAINERS = ConcurrentHashMap.newKeySet();
    // Active test-mode UUIDs, hydrated from disk on startup so state survives server restarts.
    private static final Set<UUID> ACTIVE_TEST_MODE = ConcurrentHashMap.newKeySet();
    // Deduplication index of "dim:x,y,z" container keys already snapshotted this session.
    private static final Map<UUID, Set<String>> SNAPSHOTTED_CONTAINERS = new ConcurrentHashMap<>();
    // Per-player test-session settings (cleared on enter/exit & server restart).
    // Portal/advancement level check is OFF by default in test mode!
    private static final Map<UUID, Boolean> PORTAL_LEVEL_CHECK = new ConcurrentHashMap<>();
    private static final Map<UUID, Integer> FAKE_ADVANCEMENTS = new ConcurrentHashMap<>();
    private static final Map<UUID, String> SIMULATED_ROLE = new ConcurrentHashMap<>();
    private static final Map<UUID, Integer> FLIGHT_SPEED_LEVEL = new ConcurrentHashMap<>();
    private static final Set<String> VALID_ROLES = Set.of("none", "guest", "sub", "media", "moder");
    private static final List<EquipmentSlot> EXTRA_SLOTS = List.of(
            EquipmentSlot.HEAD,
            EquipmentSlot.CHEST,
            EquipmentSlot.LEGS,
            EquipmentSlot.FEET,
            EquipmentSlot.OFFHAND
    );

    private static Path storeDir;
    private static boolean eventsRegistered;

    private TestModeManager() {
    }

    /**
     * Rehydrates active test-mode sessions and {@code keep} flags from {@code config/lhtrk_testmode/}
     * and registers the container-snapshot and disconnect listeners once per JVM.
     */
    public static void init(MinecraftServer server) {
        storeDir = server.getServerDirectory().resolve("config").resolve("lhtrk_testmode");
        ACTIVE_TEST_MODE.clear();
        KEEP_CONTAINERS.clear();
        SNAPSHOTTED_CONTAINERS.clear();
        PORTAL_LEVEL_CHECK.clear();
        FAKE_ADVANCEMENTS.clear();
        SIMULATED_ROLE.clear();
        FLIGHT_SPEED_LEVEL.clear();
        if (Files.isDirectory(storeDir)) {
            try (var stream = Files.list(storeDir)) {
                for (Path p : stream.toList()) {
                    String fn = p.getFileName().toString();
                    if (fn.endsWith("_keep.flag")) {
                        try {
                            KEEP_CONTAINERS.add(UUID.fromString(fn.substring(0, fn.length() - "_keep.flag".length())));
                        } catch (IllegalArgumentException ignored) {
                        }
                        continue;
                    }
                    if (!fn.endsWith(".nbt") || fn.endsWith("_testinv.nbt") || fn.endsWith("_containers.nbt")) {
                        continue;
                    }
                    try {
                        UUID uuid = UUID.fromString(fn.substring(0, fn.length() - 4));
                        ACTIVE_TEST_MODE.add(uuid);
                        if (Files.exists(keepFlagPath(uuid))) {
                            KEEP_CONTAINERS.add(uuid);
                        }
                    } catch (IllegalArgumentException ignored) {
                    }
                }
            } catch (Exception e) {
                LhtrkAdminMod.LOGGER.error("Помилка читання сховища тест-моду", e);
            }
        }
        if (!eventsRegistered) {
            eventsRegistered = true;
            UseBlockCallback.EVENT.register((player, world, hand, hitResult) -> {
                if (world.isClientSide() || !(player instanceof ServerPlayer sp)) {
                    return InteractionResult.PASS;
                }
                if (isInTestMode(sp) && !KEEP_CONTAINERS.contains(sp.getUUID()) && world instanceof ServerLevel level) {
                    snapshotContainerAt(sp, level, hitResult.getBlockPos());
                }
                return InteractionResult.PASS;
            });
            ServerPlayConnectionEvents.DISCONNECT.register((handler, srv) ->
                    INVULNERABLE_UNTIL.remove(handler.getPlayer().getUUID()));
        }
    }

    public static boolean isInTestMode(ServerPlayer player) {
        return player != null && ACTIVE_TEST_MODE.contains(player.getUUID());
    }

    public static boolean isSandboxRollbackEnabled(ServerPlayer player) {
        return player != null && !KEEP_CONTAINERS.contains(player.getUUID());
    }

    public static int getSnapshottedContainerCount(ServerPlayer player) {
        if (player == null) return 0;
        Set<String> seen = SNAPSHOTTED_CONTAINERS.get(player.getUUID());
        return seen != null ? seen.size() : 0;
    }

    /** Returns whether portal/advancement level checks are enforced for {@code player} in test mode (default {@code false}). */
    public static boolean isPortalLevelCheckEnabled(ServerPlayer player) {
        return player != null && PORTAL_LEVEL_CHECK.getOrDefault(player.getUUID(), false);
    }

    public static void setPortalLevelCheck(ServerPlayer player, boolean enabled) {
        if (player == null) return;
        if (!isInTestMode(player)) {
            player.sendSystemMessage(Component.literal("◇ Спочатку увімкни тест-мод (/tm on).").withColor(0xFF2A85));
            return;
        }
        PORTAL_LEVEL_CHECK.put(player.getUUID(), enabled);
        LhtrkPortalsMod.clearCooldown(player.getUUID());
        if (enabled) {
            player.sendSystemMessage(Component.literal("✦ Перевірка рівня для порталів УВІМКНЕНА (тестування порогів досягнень).").withColor(0xFEE440));
        } else {
            player.sendSystemMessage(Component.literal("✦ Перевірка рівня для порталів ВИМКНЕНА (пропускає без обмежень).").withColor(0x00F5D4));
        }
    }

    /** Returns the virtual advancement count in test mode, or {@code -1} when no override is set. */
    public static int getFakeAdvancementsOrMinusOne(ServerPlayer player) {
        if (player == null) return -1;
        return FAKE_ADVANCEMENTS.getOrDefault(player.getUUID(), -1);
    }

    public static Integer getFakeAdvancements(ServerPlayer player) {
        return player != null ? FAKE_ADVANCEMENTS.get(player.getUUID()) : null;
    }

    public static void setFakeAdvancements(ServerPlayer player, Integer count) {
        if (player == null) return;
        if (!isInTestMode(player)) {
            player.sendSystemMessage(Component.literal("◇ Спочатку увімкни тест-мод (/tm on).").withColor(0xFF2A85));
            return;
        }
        MinecraftServer server = player.level().getServer();
        if (count == null) {
            FAKE_ADVANCEMENTS.remove(player.getUUID());
            if (server != null) setBacScore(server, player, 0);
            LhtrkPortalsMod.clearCooldown(player.getUUID());
            player.sendSystemMessage(Component.literal("✦ Віртуальні досягнення скинуто (реальний стан тест-сесії).").withColor(0x00F5D4));
            return;
        }
        int clamped = Math.max(0, Math.min(2000, count));
        FAKE_ADVANCEMENTS.put(player.getUUID(), clamped);
        if (server != null) setBacScore(server, player, clamped);
        LhtrkPortalsMod.clearCooldown(player.getUUID());
        player.sendSystemMessage(Component.literal("✦ Рівень досягнень (тест-мод) встановлено: " + clamped).withColor(0x00F5D4));
    }

    public static void adjustFakeAdvancements(ServerPlayer player, int delta) {
        if (player == null) return;
        Integer cur = FAKE_ADVANCEMENTS.get(player.getUUID());
        int base = cur != null ? cur : 0;
        setFakeAdvancements(player, Math.max(0, Math.min(2000, base + delta)));
    }

    public static String getSimulatedRole(ServerPlayer player) {
        if (player == null) return "none";
        return SIMULATED_ROLE.getOrDefault(player.getUUID(), "none");
    }

    public static String normalizeRole(String raw) {
        if (raw == null) return null;
        String r = raw.trim().toLowerCase(Locale.ROOT);
        return VALID_ROLES.contains(r) ? r : null;
    }

    public static String roleLabelUa(String role) {
        if (role == null) return "Звичайна";
        return switch (role.toLowerCase(Locale.ROOT)) {
            case "guest" -> "Гість";
            case "sub" -> "Гравець";
            case "media" -> "Медіа";
            case "moder" -> "Модер";
            default -> "Звичайна (без симуляції)";
        };
    }

    public static void setSimulatedRole(ServerPlayer player, String role) {
        if (player == null) return;
        if (!isInTestMode(player)) {
            player.sendSystemMessage(Component.literal("◇ Спочатку увімкни тест-мод (/tm on).").withColor(0xFF2A85));
            return;
        }
        String normalized = normalizeRole(role);
        if (normalized == null) {
            player.sendSystemMessage(Component.literal("◇ Невідома роль. Доступні: none, guest, sub, media, moder.").withColor(0xFF2A85));
            return;
        }
        if ("none".equals(normalized)) {
            SIMULATED_ROLE.remove(player.getUUID());
        } else {
            SIMULATED_ROLE.put(player.getUUID(), normalized);
        }
        MinecraftServer server = player.level().getServer();
        if (server != null) {
            server.getCommands().sendCommands(player);
        }
        LhtrkPortalsMod.clearCooldown(player.getUUID());
        player.sendSystemMessage(Component.literal("✦ Симуляція ролі: " + roleLabelUa(normalized)).withColor(0x00F5D4));
    }

    public static int getFlightSpeedLevel(ServerPlayer player) {
        return player != null ? FLIGHT_SPEED_LEVEL.getOrDefault(player.getUUID(), 1) : 1;
    }

    public static int cycleFlightSpeed(ServerPlayer player) {
        if (player == null) return 1;
        if (!isInTestMode(player)) {
            player.sendSystemMessage(Component.literal("◇ Спочатку увімкни тест-мод (/tm on).").withColor(0xFF2A85));
            return 1;
        }
        int cur = getFlightSpeedLevel(player);
        int next = (cur % 3) + 1;
        FLIGHT_SPEED_LEVEL.put(player.getUUID(), next);
        player.getAbilities().setFlyingSpeed(0.05F * next);
        player.onUpdateAbilities();
        player.sendSystemMessage(Component.literal("✦ Швидкість польоту: " + next + "x").withColor(0x00F5D4));
        return next;
    }

    public static void setXpLevel(ServerPlayer player, int level) {
        if (player == null) return;
        if (!isInTestMode(player)) {
            player.sendSystemMessage(Component.literal("◇ Спочатку увімкни тест-мод (/tm on).").withColor(0xFF2A85));
            return;
        }
        int clamped = Math.max(0, Math.min(1000, level));
        player.experienceLevel = clamped;
        player.experienceProgress = 0.0F;
        player.totalExperience = 0;
        player.connection.send(new ClientboundSetExperiencePacket(0.0F, 0, clamped));
        player.sendSystemMessage(Component.literal("✦ Рівень XP встановлено: " + clamped).withColor(0x00F5D4));
    }

    public static void resetTestSettings(ServerPlayer player) {
        if (player == null) return;
        if (!isInTestMode(player)) {
            player.sendSystemMessage(Component.literal("◇ Спочатку увімкни тест-мод (/tm on).").withColor(0xFF2A85));
            return;
        }
        UUID id = player.getUUID();
        PORTAL_LEVEL_CHECK.remove(id);
        FAKE_ADVANCEMENTS.remove(id);
        SIMULATED_ROLE.remove(id);
        FLIGHT_SPEED_LEVEL.remove(id);
        player.getAbilities().setFlyingSpeed(0.05F);
        player.onUpdateAbilities();
        MinecraftServer server = player.level().getServer();
        if (server != null) {
            if (isInTestMode(player)) {
                setBacScore(server, player, 0);
            }
            server.getCommands().sendCommands(player);
        }
        LhtrkPortalsMod.clearCooldown(id);
        LhtrkAccessMod.clearCombatCooldown(id);
        player.sendSystemMessage(Component.literal("✦ Налаштування тест-моду скинуто (перевірка порталів ВИМК, роль звичайна, політ 1x, кулдауни очищено).").withColor(0x00F5D4));
    }

    public static int enableFor(CommandSourceStack actor, ServerPlayer target, Logger logger) {
        if (target == null) return 0;
        int res = enable(target, logger);
        if (res > 0 && actor != null && actor.getEntity() != target) {
            String actorName = actor.getTextName();
            target.sendSystemMessage(Component.literal("✦ " + actorName + " увімкнув для тебе тест-мод. Меню: /tm").withColor(0xFEE440));
            actor.sendSuccess(() -> Component.literal("✦ Тест-мод увімкнено для " + target.getName().getString()).withColor(0x00F5D4), true);
        }
        return res;
    }

    public static int disableFor(CommandSourceStack actor, ServerPlayer target, Logger logger, boolean stayHere) {
        if (target == null) return 0;
        int res = disable(target, logger, stayHere);
        if (res > 0 && actor != null && actor.getEntity() != target) {
            String actorName = actor.getTextName();
            target.sendSystemMessage(Component.literal("✦ " + actorName + " вимкнув твій тест-мод.").withColor(0xFEE440));
            actor.sendSuccess(() -> Component.literal("✦ Тест-мод вимкнено для " + target.getName().getString()).withColor(0x00F5D4), true);
        }
        return res;
    }

    public static List<ServerPlayer> getOnlineTestModePlayers(MinecraftServer server) {
        List<ServerPlayer> list = new ArrayList<>();
        if (server == null) return list;
        for (ServerPlayer sp : server.getPlayerList().getPlayers()) {
            if (isInTestMode(sp)) list.add(sp);
        }
        return list;
    }

    public static int getActiveTestModeCount() {
        return ACTIVE_TEST_MODE.size();
    }

    public static int enable(ServerPlayer player, Logger logger) {
        if (storeDir == null) {
            player.sendSystemMessage(Component.literal("◇ Сховище тестового режиму ще не ініціалізовано.").withColor(0xFF2A85));
            return 0;
        }
        if (isInTestMode(player)) {
            player.sendSystemMessage(Component.literal("◇ Ти вже в тестовому режимі! Вихід: /tm off").withColor(0xFF2A85));
            return 0;
        }
        return enterTestMode(player, logger);
    }

    public static int disable(ServerPlayer player, Logger logger, boolean stayHere) {
        if (storeDir == null) {
            player.sendSystemMessage(Component.literal("◇ Сховище тестового режиму ще не ініціалізовано.").withColor(0xFF2A85));
            return 0;
        }
        if (!isInTestMode(player)) {
            player.sendSystemMessage(Component.literal("◇ Ти зараз не в тестовому режимі! Вхід: /tm on").withColor(0xFF2A85));
            return 0;
        }
        return exitTestMode(player, logger, stayHere);
    }

    public static int setSandbox(ServerPlayer player, boolean sandbox) {
        if (!isInTestMode(player)) {
            player.sendSystemMessage(Component.literal("◇ Ця команда працює лише в тестовому режимі (/tm on).").withColor(0xFF2A85));
            return 0;
        }
        if (sandbox) {
            setKeepContainers(player.getUUID(), false);
            player.sendSystemMessage(Component.literal("✦ Відкат скринь УВІМКНЕНО — усі відкриті скрині повернуться до початкового стану при виході.")
                    .withColor(0x00F5D4));
        } else {
            setKeepContainers(player.getUUID(), true);
            player.sendSystemMessage(Component.literal("⚠ Відкат скринь ВИМКНЕНО — зміни в скринях збережуться після виходу з тест-моду.")
                    .withColor(0xFEE440));
        }
        return 1;
    }

    private static void setKeepContainers(UUID uuid, boolean keep) {
        if (keep) {
            KEEP_CONTAINERS.add(uuid);
        } else {
            KEEP_CONTAINERS.remove(uuid);
        }
        if (storeDir == null) return;
        try {
            if (keep) {
                Files.writeString(keepFlagPath(uuid), "keep", StandardCharsets.UTF_8);
            } else {
                Files.deleteIfExists(keepFlagPath(uuid));
            }
        } catch (Exception e) {
            LhtrkAdminMod.LOGGER.error("Помилка збереження прапорця /tm keep для " + uuid, e);
        }
    }

    public static int toggleSandbox(ServerPlayer player) {
        boolean currentlyKeeping = KEEP_CONTAINERS.contains(player.getUUID());
        return setSandbox(player, currentlyKeeping);
    }

    public static int clearTestInventory(ServerPlayer player, Logger logger) {
        if (storeDir == null) return 0;
        if (!isInTestMode(player)) {
            player.sendSystemMessage(Component.literal("◇ Спочатку увімкни тест-мод (/tm on).").withColor(0xFF2A85));
            return 0;
        }
        try {
            Files.deleteIfExists(testInvPath(player));
            if (isInTestMode(player)) {
                player.getInventory().clearContent();
                for (EquipmentSlot slot : EXTRA_SLOTS) {
                    player.setItemSlot(slot, ItemStack.EMPTY);
                }
                player.containerMenu.broadcastChanges();
            }
            player.sendSystemMessage(Component.literal("✦ Збережений інвентар тест-моду очищено.").withColor(0x00F5D4));
            return 1;
        } catch (Exception e) {
            logger.error("Помилка очищення інвентаря тест-моду для " + player.getName().getString(), e);
            return 0;
        }
    }

    /**
     * Saves the admin's full Survival state, clears/loads their test inventory, resets advancements
     * silently, switches to Creative mode, and marks them in {@link #ACTIVE_TEST_MODE}.
     */
    private static int enterTestMode(ServerPlayer player, Logger logger) {
        try {
            Files.createDirectories(storeDir);
            MinecraftServer server = player.level().getServer();
            KEEP_CONTAINERS.remove(player.getUUID());
            SNAPSHOTTED_CONTAINERS.remove(player.getUUID());
            PORTAL_LEVEL_CHECK.remove(player.getUUID());
            FAKE_ADVANCEMENTS.remove(player.getUUID());
            SIMULATED_ROLE.remove(player.getUUID());
            FLIGHT_SPEED_LEVEL.remove(player.getUUID());
            Files.deleteIfExists(containersPath(player));
            Files.deleteIfExists(keepFlagPath(player.getUUID()));

            // 1. Save survival inventory, armor/offhand, ender chest, XP, and return spot
            TagValueOutput output = TagValueOutput.createWithContext(ProblemReporter.DISCARDING, player.registryAccess());
            writeInventory(player, output);
            player.getEnderChestInventory().storeAsSlots(output.list("EnderItems", ItemStackWithSlot.CODEC));
            output.putFloat("XpP", player.experienceProgress);
            output.putInt("XpLevel", player.experienceLevel);
            output.putInt("XpTotal", player.totalExperience);
            output.putInt("BacAdvancements", getBacScore(server, player));
            output.putString("GameMode", player.gameMode.getGameModeForPlayer().getName());
            output.putString("ReturnDim", player.level().dimension().identifier().toString());
            output.putDouble("ReturnX", player.getX());
            output.putDouble("ReturnY", player.getY());
            output.putDouble("ReturnZ", player.getZ());
            output.putFloat("ReturnYaw", player.getYRot());
            output.putFloat("ReturnPitch", player.getXRot());
            output.putFloat("SavedHealth", player.getHealth());
            output.putInt("SavedFood", player.getFoodData().getFoodLevel());
            output.putFloat("SavedSaturation", player.getFoodData().getSaturationLevel());
            output.putInt("SavedFireTicks", player.getRemainingFireTicks());
            var savedEffects = output.list("SavedEffects", MobEffectInstance.CODEC);
            for (MobEffectInstance effect : player.getActiveEffects()) {
                savedEffects.add(effect);
            }
            CompoundTag savedTag = output.buildResult();

            // 2. Save advancements file directly (zero chat spam & zero datapack reward triggers)
            player.getAdvancements().save();
            Path worldAdvFile = worldAdvPath(server, player);
            Path backupAdvFile = advPath(player);
            if (Files.exists(worldAdvFile)) {
                Files.copy(worldAdvFile, backupAdvFile, StandardCopyOption.REPLACE_EXISTING);
            } else {
                Files.writeString(backupAdvFile, "{}", StandardCharsets.UTF_8);
            }

            // 3. Load saved test-mode inventory if present, otherwise clear
            clearPlayerItems(player);
            player.getEnderChestInventory().clearContent();
            player.setRemainingFireTicks(0);
            player.removeAllEffects();
            Path testInv = testInvPath(player);
            if (Files.exists(testInv)) {
                CompoundTag testTag = NbtIo.readCompressed(testInv, NbtAccounter.unlimitedHeap());
                ValueInput testInput = TagValueInput.create(ProblemReporter.DISCARDING, player.registryAccess(), testTag);
                readInventory(player, testInput);
            }
            player.containerMenu.broadcastChanges();

            player.experienceProgress = 0.0F;
            player.experienceLevel = 0;
            player.totalExperience = 0;
            player.connection.send(new ClientboundSetExperiencePacket(0.0F, 0, 0));

            Files.createDirectories(worldAdvFile.getParent());
            Files.writeString(worldAdvFile, "{}", StandardCharsets.UTF_8);
            player.getAdvancements().reload(server.getAdvancements());
            player.getAdvancements().flushDirty(player, false);
            setBacScore(server, player, 0);
            player.getAbilities().setFlyingSpeed(0.05F);
            player.onUpdateAbilities();
            player.setGameMode(GameType.CREATIVE);

            updateRedName(server, player, true);

            NbtIo.writeCompressed(savedTag, nbtPath(player));
            ACTIVE_TEST_MODE.add(player.getUUID());
            server.getCommands().sendCommands(player);

            player.sendSystemMessage(Component.literal("✦ Тестовий режим УВІМКНЕНО! Інвентар виживання збережено, завантажено тестовий інвентар. Відкат скринь активний (/tm keep щоб вимкнути).\nВідкрити меню тест-моду: /tm · Перевірка рівня порталів за замовчуванням ВИМКНЕНА.")
                    .withColor(0xFEE440));
            return 1;
        } catch (Exception e) {
            try {
                Files.deleteIfExists(nbtPath(player));
            } catch (Exception cleanupError) {
                logger.error("Не вдалося прибрати частковий бекап тест-моду", cleanupError);
            }
            logger.error("Помилка входу в тестовий режим для " + player.getName().getString(), e);
            player.sendSystemMessage(Component.literal("◇ Помилка збереження даних тестового режиму.").withColor(0xFF2A85));
            return 0;
        }
    }

    /**
     * Persists the current test inventory, rolls back any snapshotted Survival containers (unless
     * {@code /tm keep} is active), restores advancements/inventory/vitals/position, and starts the
     * 8-second post-exit invulnerability window.
     */
    private static int exitTestMode(ServerPlayer player, Logger logger, boolean stayHere) {
        try {
            MinecraftServer server = player.level().getServer();

            // 1. Save current test-mode inventory for future /tm on sessions
            TagValueOutput testOut = TagValueOutput.createWithContext(ProblemReporter.DISCARDING, player.registryAccess());
            writeInventory(player, testOut);
            NbtIo.writeCompressed(testOut.buildResult(), testInvPath(player));

            // 2. Roll back any survival containers touched during this session (unless /tm keep was used)
            int restoredContainers = 0;
            if (!KEEP_CONTAINERS.contains(player.getUUID())) {
                restoredContainers = rollbackContainers(server, player, logger);
            }
            KEEP_CONTAINERS.remove(player.getUUID());
            SNAPSHOTTED_CONTAINERS.remove(player.getUUID());
            PORTAL_LEVEL_CHECK.remove(player.getUUID());
            FAKE_ADVANCEMENTS.remove(player.getUUID());
            SIMULATED_ROLE.remove(player.getUUID());
            FLIGHT_SPEED_LEVEL.remove(player.getUUID());
            player.getAbilities().setFlyingSpeed(0.05F);
            player.onUpdateAbilities();
            Files.deleteIfExists(containersPath(player));
            Files.deleteIfExists(keepFlagPath(player.getUUID()));

            // 3. Restore advancements file silently (no chat spam, no duplicate rewards)
            Path worldAdvFile = worldAdvPath(server, player);
            Path backupAdvFile = advPath(player);
            if (Files.exists(backupAdvFile)) {
                Files.createDirectories(worldAdvFile.getParent());
                Files.copy(backupAdvFile, worldAdvFile, StandardCopyOption.REPLACE_EXISTING);
                player.getAdvancements().reload(server.getAdvancements());
                player.getAdvancements().flushDirty(player, false);
            }

            // 4. Restore survival inventory, armor/offhand, ender chest, and XP
            Path nbtFile = nbtPath(player);
            if (Files.exists(nbtFile)) {
                CompoundTag tag = NbtIo.readCompressed(nbtFile, NbtAccounter.unlimitedHeap());
                ValueInput input = TagValueInput.create(ProblemReporter.DISCARDING, player.registryAccess(), tag);
                clearPlayerItems(player);
                readInventory(player, input);
                player.getEnderChestInventory().clearContent();
                player.getEnderChestInventory().fromSlots(input.listOrEmpty("EnderItems", ItemStackWithSlot.CODEC));
                player.containerMenu.broadcastChanges();

                player.experienceProgress = input.getFloatOr("XpP", 0.0F);
                player.experienceLevel = input.getIntOr("XpLevel", 0);
                player.totalExperience = input.getIntOr("XpTotal", 0);
                player.connection.send(new ClientboundSetExperiencePacket(
                        player.experienceProgress, player.totalExperience, player.experienceLevel));
                setBacScore(server, player, input.getIntOr("BacAdvancements", 0));

                String modeName = input.getStringOr("GameMode", "survival");
                GameType savedMode = GameType.byName(modeName, GameType.SURVIVAL);
                player.setGameMode(savedMode);

                // Відновлюємо лише ті поля, що реально є у файлі (старі .nbt сумісні).
                if (tag.contains("SavedHealth")) {
                    float savedHealth = input.getFloatOr("SavedHealth", player.getMaxHealth());
                    player.setHealth(Math.max(1.0F, Math.min(savedHealth, player.getMaxHealth())));
                }
                if (tag.contains("SavedFood")) {
                    player.getFoodData().setFoodLevel(input.getIntOr("SavedFood", 20));
                }
                if (tag.contains("SavedSaturation")) {
                    player.getFoodData().setSaturation(input.getFloatOr("SavedSaturation", 5.0F));
                }
                if (tag.contains("SavedFireTicks")) {
                    player.setRemainingFireTicks(input.getIntOr("SavedFireTicks", 0));
                }
                if (tag.contains("SavedEffects")) {
                    player.removeAllEffects();
                    for (MobEffectInstance effect : input.listOrEmpty("SavedEffects", MobEffectInstance.CODEC)) {
                        player.addEffect(new MobEffectInstance(effect));
                    }
                }

                if (!stayHere) {
                    String dimStr = input.getStringOr("ReturnDim", "");
                    if (!dimStr.isEmpty()) {
                        Identifier dimId = Identifier.tryParse(dimStr);
                        ServerLevel returnLevel = dimId != null
                                ? server.getLevel(ResourceKey.create(Registries.DIMENSION, dimId))
                                : null;
                        if (returnLevel != null) {
                            double rx = input.getDoubleOr("ReturnX", player.getX());
                            double ry = input.getDoubleOr("ReturnY", player.getY());
                            double rz = input.getDoubleOr("ReturnZ", player.getZ());
                            float ryaw = input.getFloatOr("ReturnYaw", player.getYRot());
                            float rpitch = input.getFloatOr("ReturnPitch", player.getXRot());
                            player.teleportTo(returnLevel, rx, ry, rz, Set.of(), ryaw, rpitch, true);
                        }
                    }
                }
            }

            Files.deleteIfExists(nbtFile);
            Files.deleteIfExists(backupAdvFile);
            ACTIVE_TEST_MODE.remove(player.getUUID());

            player.resetFallDistance();
            INVULNERABLE_UNTIL.put(player.getUUID(), System.currentTimeMillis() + POST_EXIT_INVULN_MS);

            updateRedName(server, player, false);

            String extra = restoredContainers > 0 ? (" Відкочено контейнерів: " + restoredContainers + ".") : "";
            player.sendSystemMessage(Component.literal("✦ Тестовий режим ВИМКНЕНО! Тестовий інвентар збережено, дані виживання повернуто (8 сек невразливості)." + extra)
                    .withColor(0x00F5D4));
            return 1;
        } catch (Exception e) {
            logger.error("Помилка виходу з тестового режиму для " + player.getName().getString(), e);
            player.sendSystemMessage(Component.literal("◇ Помилка відновлення даних тестового режиму (бекап збережено на диску).")
                    .withColor(0xFF2A85));
            return 0;
        }
    }

    /**
     * Snapshots a container block entity (and its connected partner if it is a double chest) before
     * the test-mode admin opens or modifies it.
     */
    private static void snapshotContainerAt(ServerPlayer player, ServerLevel level, BlockPos pos) {
        BlockEntity be = level.getBlockEntity(pos);
        if (!(be instanceof Container)) {
            return;
        }
        snapshotSingleBlockEntity(player, level, pos, be);

        BlockState state = level.getBlockState(pos);
        if (state.getBlock() instanceof ChestBlock && state.getValue(ChestBlock.TYPE) != ChestType.SINGLE) {
            Direction connectedDir = ChestBlock.getConnectedDirection(state);
            BlockPos otherPos = pos.relative(connectedDir);
            BlockEntity otherBe = level.getBlockEntity(otherPos);
            if (otherBe instanceof Container) {
                snapshotSingleBlockEntity(player, level, otherPos, otherBe);
            }
        }
    }

    private static synchronized void snapshotSingleBlockEntity(ServerPlayer player, ServerLevel level, BlockPos pos, BlockEntity be) {
        if (storeDir == null) return;
        String dim = level.dimension().identifier().toString();
        String key = dim + ":" + pos.getX() + "," + pos.getY() + "," + pos.getZ();
        Set<String> seen = SNAPSHOTTED_CONTAINERS.computeIfAbsent(player.getUUID(), k -> ConcurrentHashMap.newKeySet());
        if (seen.contains(key)) {
            return;
        }
        try {
            Path file = containersPath(player);
            CompoundTag root = Files.exists(file)
                    ? NbtIo.readCompressed(file, NbtAccounter.unlimitedHeap())
                    : new CompoundTag();
            ListTag list = root.getListOrEmpty("Containers");

            for (int i = 0; i < list.size(); i++) {
                Optional<CompoundTag> opt = list.getCompound(i);
                if (opt.isPresent()) {
                    CompoundTag entry = opt.get();
                    if (dim.equals(entry.getStringOr("Dim", ""))
                            && entry.getIntOr("X", 0) == pos.getX()
                            && entry.getIntOr("Y", 0) == pos.getY()
                            && entry.getIntOr("Z", 0) == pos.getZ()) {
                        seen.add(key);
                        return;
                    }
                }
            }

            TagValueOutput out = TagValueOutput.createWithContext(ProblemReporter.DISCARDING, level.registryAccess());
            be.saveWithFullMetadata(out);
            CompoundTag entry = new CompoundTag();
            entry.putString("Dim", dim);
            entry.putInt("X", pos.getX());
            entry.putInt("Y", pos.getY());
            entry.putInt("Z", pos.getZ());
            entry.put("Data", out.buildResult());
            TagValueOutput stateOut = TagValueOutput.createWithContext(ProblemReporter.DISCARDING, level.registryAccess());
            stateOut.store("BlockState", BlockState.CODEC, level.getBlockState(pos));
            Tag stateTag = stateOut.buildResult().get("BlockState");
            if (stateTag != null) {
                entry.put("BlockState", stateTag);
            }
            list.add(entry);
            root.put("Containers", list);
            NbtIo.writeCompressed(root, file);
            seen.add(key);
        } catch (Exception e) {
            LhtrkAdminMod.LOGGER.error("Помилка збереження контейнера {} для {}",
                    pos, player.getName().getString(), e);
        }
    }

    /**
     * Restores all containers snapshotted during the test session. If a container block was broken
     * and replaced with air, the saved {@link BlockState} and block entity NBT are both restored;
     * if another block occupies the spot, rollback is skipped with a warning.
     */
    private static synchronized int rollbackContainers(MinecraftServer server, ServerPlayer player, Logger logger) {
        Path file = containersPath(player);
        if (!Files.exists(file)) return 0;
        int count = 0;
        try {
            CompoundTag root = NbtIo.readCompressed(file, NbtAccounter.unlimitedHeap());
            ListTag list = root.getListOrEmpty("Containers");
            for (int i = 0; i < list.size(); i++) {
                Optional<CompoundTag> opt = list.getCompound(i);
                if (opt.isEmpty()) continue;
                CompoundTag entry = opt.get();
                String dimStr = entry.getStringOr("Dim", "");
                Identifier dimId = Identifier.tryParse(dimStr);
                if (dimId == null) continue;
                ServerLevel level = server.getLevel(ResourceKey.create(Registries.DIMENSION, dimId));
                if (level == null) continue;

                BlockPos pos = new BlockPos(
                        entry.getIntOr("X", 0),
                        entry.getIntOr("Y", 0),
                        entry.getIntOr("Z", 0));
                BlockEntity be = level.getBlockEntity(pos);
                BlockState savedState = entry.read("BlockState", BlockState.CODEC).orElse(null);
                if (be instanceof Container) {
                    CompoundTag data = entry.getCompoundOrEmpty("Data");
                    ValueInput input = TagValueInput.create(ProblemReporter.DISCARDING, level.registryAccess(), data);
                    be.loadWithComponents(input);
                    be.setChanged();
                    count++;
                } else if (savedState != null) {
                    BlockState current = level.getBlockState(pos);
                    if (current.isAir()) {
                        level.setBlock(pos, savedState, 3);
                        BlockEntity restored = level.getBlockEntity(pos);
                        if (restored != null) {
                            CompoundTag data = entry.getCompoundOrEmpty("Data");
                            ValueInput input = TagValueInput.create(ProblemReporter.DISCARDING, level.registryAccess(), data);
                            restored.loadWithComponents(input);
                            restored.setChanged();
                            count++;
                        }
                    } else if (current.getBlock() != savedState.getBlock()) {
                        logger.warn("Відкат контейнера {} пропущено: там уже інший блок {}", pos, current.getBlock());
                    }
                }
            }
        } catch (Exception e) {
            logger.error("Помилка відкату контейнерів для " + player.getName().getString(), e);
        }
        return count;
    }

    private static void writeInventory(ServerPlayer player, TagValueOutput output) {
        player.getInventory().save(output.list("Inventory", ItemStackWithSlot.CODEC));
        output.putInt("SelectedItemSlot", player.getInventory().getSelectedSlot());
        for (EquipmentSlot slot : EXTRA_SLOTS) {
            ItemStack stack = player.getItemBySlot(slot);
            if (!stack.isEmpty()) {
                output.store("eq_" + slot.getName(), ItemStack.CODEC, stack);
            }
        }
    }

    private static void readInventory(ServerPlayer player, ValueInput input) {
        player.getInventory().load(input.listOrEmpty("Inventory", ItemStackWithSlot.CODEC));
        player.getInventory().setSelectedSlot(input.getIntOr("SelectedItemSlot", 0));
        for (EquipmentSlot slot : EXTRA_SLOTS) {
            ItemStack restored = input.read("eq_" + slot.getName(), ItemStack.CODEC).orElse(ItemStack.EMPTY);
            player.setItemSlot(slot, restored);
        }
    }

    private static void clearPlayerItems(ServerPlayer player) {
        player.getInventory().clearContent();
        for (EquipmentSlot slot : EXTRA_SLOTS) {
            player.setItemSlot(slot, ItemStack.EMPTY);
        }
    }

    /**
     * Returns {@code true} while {@code player} is inside the 8-second post-exit invulnerability
     * window; lazily evicts expired entries.
     */
    public static boolean isPostExitInvulnerable(ServerPlayer player) {
        Long until = INVULNERABLE_UNTIL.get(player.getUUID());
        if (until == null) return false;
        if (System.currentTimeMillis() >= until) {
            INVULNERABLE_UNTIL.remove(player.getUUID());
            return false;
        }
        return true;
    }

    private static int getBacScore(MinecraftServer server, ServerPlayer player) {
        ServerScoreboard scoreboard = server.getScoreboard();
        Objective obj = scoreboard.getObjective("bac_advancements");
        if (obj == null) return 0;
        var info = scoreboard.getPlayerScoreInfo(player, obj);
        return info != null ? info.value() : 0;
    }

    private static void setBacScore(MinecraftServer server, ServerPlayer player, int value) {
        ServerScoreboard scoreboard = server.getScoreboard();
        Objective obj = scoreboard.getObjective("bac_advancements");
        if (obj != null) {
            ScoreAccess access = scoreboard.getOrCreatePlayerScore(player, obj);
            access.set(value);
        }
    }

    private static void updateRedName(MinecraftServer server, ServerPlayer player, boolean active) {
        ServerScoreboard scoreboard = server.getScoreboard();
        String teamName = "lhtrk_testmode";
        PlayerTeam team = scoreboard.getPlayerTeam(teamName);
        if (active) {
            if (team == null) {
                team = scoreboard.addPlayerTeam(teamName);
                team.setColor(Optional.of(TeamColor.RED));
            }
            scoreboard.addPlayerToTeam(player.getScoreboardName(), team);
        } else if (team != null) {
            scoreboard.removePlayerFromTeam(player.getScoreboardName(), team);
        }
        server.getPlayerList().broadcastAll(
                new ClientboundPlayerInfoUpdatePacket(ClientboundPlayerInfoUpdatePacket.Action.UPDATE_DISPLAY_NAME, player));
    }

    private static Path worldAdvPath(MinecraftServer server, ServerPlayer player) {
        return server.getWorldPath(LevelResource.PLAYER_ADVANCEMENTS_DIR).resolve(player.getUUID() + ".json");
    }

    private static Path nbtPath(ServerPlayer player) {
        return storeDir.resolve(player.getUUID() + ".nbt");
    }

    private static Path testInvPath(ServerPlayer player) {
        return storeDir.resolve(player.getUUID() + "_testinv.nbt");
    }

    private static Path containersPath(ServerPlayer player) {
        return storeDir.resolve(player.getUUID() + "_containers.nbt");
    }

    private static Path keepFlagPath(UUID uuid) {
        return storeDir.resolve(uuid + "_keep.flag");
    }

    private static Path advPath(ServerPlayer player) {
        return storeDir.resolve(player.getUUID() + "_adv.json");
    }
}
