package lhtrk_sndct.admin;

import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundSetExperiencePacket;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.ServerScoreboard;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.scores.PlayerTeam;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.ItemStackWithSlot;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.level.storage.TagValueOutput;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.scores.Objective;
import net.minecraft.world.scores.ScoreAccess;
import net.minecraft.world.scores.TeamColor;
import org.slf4j.Logger;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

public final class TestModeManager {
    private static final long POST_EXIT_INVULN_MS = 8000L;
    private static final Map<UUID, Long> INVULNERABLE_UNTIL = new HashMap<>();
    private static final List<EquipmentSlot> EXTRA_SLOTS = List.of(
            EquipmentSlot.HEAD,
            EquipmentSlot.CHEST,
            EquipmentSlot.LEGS,
            EquipmentSlot.FEET,
            EquipmentSlot.OFFHAND
    );

    private static Path storeDir;

    private TestModeManager() {
    }

    public static void init(MinecraftServer server) {
        storeDir = server.getServerDirectory().resolve("config").resolve("lhtrk_testmode");
    }

    public static boolean isInTestMode(ServerPlayer player) {
        if (storeDir == null) return false;
        return Files.exists(nbtPath(player));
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

    public static int disable(ServerPlayer player, Logger logger) {
        if (storeDir == null) {
            player.sendSystemMessage(Component.literal("◇ Сховище тестового режиму ще не ініціалізовано.").withColor(0xFF2A85));
            return 0;
        }
        if (!isInTestMode(player)) {
            player.sendSystemMessage(Component.literal("◇ Ти зараз не в тестовому режимі! Вхід: /tm on").withColor(0xFF2A85));
            return 0;
        }
        return exitTestMode(player, logger);
    }

    private static int enterTestMode(ServerPlayer player, Logger logger) {
        try {
            Files.createDirectories(storeDir);
            MinecraftServer server = player.level().getServer();

            // 1. Save main inventory, armor/offhand equipment, and XP
            TagValueOutput output = TagValueOutput.createWithContext(ProblemReporter.DISCARDING, player.registryAccess());
            player.getInventory().save(output.list("Inventory", ItemStackWithSlot.CODEC));
            output.putInt("SelectedItemSlot", player.getInventory().getSelectedSlot());
            for (EquipmentSlot slot : EXTRA_SLOTS) {
                ItemStack stack = player.getItemBySlot(slot);
                if (!stack.isEmpty()) {
                    output.store("eq_" + slot.getName(), ItemStack.CODEC, stack);
                }
            }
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
            CompoundTag tag = output.buildResult();
            NbtIo.writeCompressed(tag, nbtPath(player));

            // 2. Save advancements file directly (zero chat spam & zero datapack reward triggers)
            player.getAdvancements().save();
            Path worldAdvFile = worldAdvPath(server, player);
            Path backupAdvFile = advPath(player);
            if (Files.exists(worldAdvFile)) {
                Files.copy(worldAdvFile, backupAdvFile, StandardCopyOption.REPLACE_EXISTING);
            } else {
                Files.writeString(backupAdvFile, "{}", StandardCharsets.UTF_8);
            }

            // 3. Clear inventory, equipment, XP, and advancements silently
            player.getInventory().clearContent();
            for (EquipmentSlot slot : EXTRA_SLOTS) {
                player.setItemSlot(slot, ItemStack.EMPTY);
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
            player.setGameMode(GameType.CREATIVE);

            updateRedName(server, player, true);

            player.sendSystemMessage(Component.literal("✦ Тестовий режим УВІМКНЕНО! Інвентар, броню, досвід і досягнення збережено та очищено.")
                    .withColor(0xFEE440));
            return 1;
        } catch (Exception e) {
            logger.error("Помилка входу в тестовий режим для " + player.getName().getString(), e);
            player.sendSystemMessage(Component.literal("◇ Помилка збереження даних тестового режиму.").withColor(0xFF2A85));
            return 0;
        }
    }

    private static int exitTestMode(ServerPlayer player, Logger logger) {
        try {
            MinecraftServer server = player.level().getServer();

            // 1. Restore advancements file silently (no chat spam, no duplicate rewards)
            Path worldAdvFile = worldAdvPath(server, player);
            Path backupAdvFile = advPath(player);
            if (Files.exists(backupAdvFile)) {
                Files.createDirectories(worldAdvFile.getParent());
                Files.copy(backupAdvFile, worldAdvFile, StandardCopyOption.REPLACE_EXISTING);
                player.getAdvancements().reload(server.getAdvancements());
                player.getAdvancements().flushDirty(player, false);
            }

            // 2. Restore inventory, armor/offhand equipment, and XP
            Path nbtFile = nbtPath(player);
            if (Files.exists(nbtFile)) {
                CompoundTag tag = NbtIo.readCompressed(nbtFile, NbtAccounter.unlimitedHeap());
                ValueInput input = TagValueInput.create(ProblemReporter.DISCARDING, player.registryAccess(), tag);
                player.getInventory().clearContent();
                player.getInventory().load(input.listOrEmpty("Inventory", ItemStackWithSlot.CODEC));
                player.getInventory().setSelectedSlot(input.getIntOr("SelectedItemSlot", 0));
                for (EquipmentSlot slot : EXTRA_SLOTS) {
                    ItemStack restored = input.read("eq_" + slot.getName(), ItemStack.CODEC).orElse(ItemStack.EMPTY);
                    player.setItemSlot(slot, restored);
                }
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

            Files.deleteIfExists(nbtFile);
            Files.deleteIfExists(backupAdvFile);

            player.resetFallDistance();
            INVULNERABLE_UNTIL.put(player.getUUID(), System.currentTimeMillis() + POST_EXIT_INVULN_MS);

            updateRedName(server, player, false);

            player.sendSystemMessage(Component.literal("✦ Тестовий режим ВИМКНЕНО! Інвентар, броню, режим гри, досвід і досягнення повернуто (8 сек невразливості).")
                    .withColor(0x00F5D4));
            return 1;
        } catch (Exception e) {
            logger.error("Помилка виходу з тестового режиму для " + player.getName().getString(), e);
            player.sendSystemMessage(Component.literal("◇ Помилка відновлення даних тестового режиму (бекап збережено на диску).")
                    .withColor(0xFF2A85));
            return 0;
        }
    }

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

    private static Path advPath(ServerPlayer player) {
        return storeDir.resolve(player.getUUID() + "_adv.json");
    }
}
