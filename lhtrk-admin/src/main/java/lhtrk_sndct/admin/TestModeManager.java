package lhtrk_sndct.admin;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;
import net.minecraft.advancements.AdvancementHolder;
import net.minecraft.advancements.AdvancementProgress;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundSetExperiencePacket;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.PlayerAdvancements;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.ItemStackWithSlot;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.level.storage.TagValueOutput;
import net.minecraft.world.level.storage.ValueInput;
import org.slf4j.Logger;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public final class TestModeManager {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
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

    public static int toggle(ServerPlayer player, Logger logger) {
        if (storeDir == null) {
            player.sendSystemMessage(Component.literal("◇ Сховище тестового режиму ще не ініціалізовано.").withColor(0xFF2A85));
            return 0;
        }
        if (isInTestMode(player)) {
            return exitTestMode(player, logger);
        }
        return enterTestMode(player, logger);
    }

    private static int enterTestMode(ServerPlayer player, Logger logger) {
        try {
            Files.createDirectories(storeDir);

            // 1. Save inventory + XP
            TagValueOutput output = TagValueOutput.createWithContext(ProblemReporter.DISCARDING, player.registryAccess());
            player.getInventory().save(output.list("Inventory", ItemStackWithSlot.CODEC));
            output.putInt("SelectedItemSlot", player.getInventory().getSelectedSlot());
            output.putFloat("XpP", player.experienceProgress);
            output.putInt("XpLevel", player.experienceLevel);
            output.putInt("XpTotal", player.totalExperience);
            CompoundTag tag = output.buildResult();
            NbtIo.writeCompressed(tag, nbtPath(player));

            // 2. Save advancements snapshot
            MinecraftServer server = player.level().getServer();
            PlayerAdvancements advs = player.getAdvancements();
            Map<String, List<String>> savedAdvs = new HashMap<>();
            for (AdvancementHolder holder : server.getAdvancements().getAllAdvancements()) {
                AdvancementProgress prog = advs.getOrStartProgress(holder);
                List<String> completed = new ArrayList<>();
                for (String criterion : prog.getCompletedCriteria()) {
                    completed.add(criterion);
                }
                if (!completed.isEmpty()) {
                    savedAdvs.put(holder.id().toString(), completed);
                }
            }
            try (Writer writer = Files.newBufferedWriter(advPath(player), StandardCharsets.UTF_8)) {
                GSON.toJson(savedAdvs, writer);
            }

            // 3. Clear inventory, XP, and advancements
            player.getInventory().clearContent();
            player.containerMenu.broadcastChanges();
            player.experienceProgress = 0.0F;
            player.experienceLevel = 0;
            player.totalExperience = 0;
            player.connection.send(new ClientboundSetExperiencePacket(0.0F, 0, 0));

            revokeAllAdvancements(server, player);

            player.sendSystemMessage(Component.literal("✦ Тестовий режим УВІМКНЕНО! Інвентар, досвід і досягнення збережено та очищено.")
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

            // 1. Revoke any advancements earned during testing
            revokeAllAdvancements(server, player);

            // 2. Restore advancements snapshot
            Path advFile = advPath(player);
            if (Files.exists(advFile)) {
                Type mapType = new TypeToken<Map<String, List<String>>>() {}.getType();
                Map<String, List<String>> savedAdvs;
                try (Reader reader = Files.newBufferedReader(advFile, StandardCharsets.UTF_8)) {
                    savedAdvs = GSON.fromJson(reader, mapType);
                }
                if (savedAdvs != null) {
                    PlayerAdvancements advs = player.getAdvancements();
                    for (Map.Entry<String, List<String>> entry : savedAdvs.entrySet()) {
                        Identifier id = Identifier.tryParse(entry.getKey());
                        if (id == null) continue;
                        AdvancementHolder holder = server.getAdvancements().get(id);
                        if (holder == null) continue;
                        for (String criterion : entry.getValue()) {
                            advs.award(holder, criterion);
                        }
                    }
                }
            }

            // 3. Restore inventory + XP
            Path nbtFile = nbtPath(player);
            if (Files.exists(nbtFile)) {
                CompoundTag tag = NbtIo.readCompressed(nbtFile, NbtAccounter.unlimitedHeap());
                ValueInput input = TagValueInput.create(ProblemReporter.DISCARDING, player.registryAccess(), tag);
                player.getInventory().clearContent();
                player.getInventory().load(input.listOrEmpty("Inventory", ItemStackWithSlot.CODEC));
                player.getInventory().setSelectedSlot(input.getIntOr("SelectedItemSlot", 0));
                player.containerMenu.broadcastChanges();

                player.experienceProgress = input.getFloatOr("XpP", 0.0F);
                player.experienceLevel = input.getIntOr("XpLevel", 0);
                player.totalExperience = input.getIntOr("XpTotal", 0);
                player.connection.send(new ClientboundSetExperiencePacket(
                        player.experienceProgress, player.totalExperience, player.experienceLevel));
            }

            Files.deleteIfExists(nbtFile);
            Files.deleteIfExists(advFile);

            player.sendSystemMessage(Component.literal("✦ Тестовий режим ВИМКНЕНО! Інвентар, досвід і досягнення повернуто.")
                    .withColor(0x00F5D4));
            return 1;
        } catch (Exception e) {
            logger.error("Помилка виходу з тестового режиму для " + player.getName().getString(), e);
            player.sendSystemMessage(Component.literal("◇ Помилка відновлення даних тестового режиму (бекап збережено на диску).")
                    .withColor(0xFF2A85));
            return 0;
        }
    }

    private static void revokeAllAdvancements(MinecraftServer server, ServerPlayer player) {
        PlayerAdvancements advs = player.getAdvancements();
        for (AdvancementHolder holder : server.getAdvancements().getAllAdvancements()) {
            AdvancementProgress prog = advs.getOrStartProgress(holder);
            List<String> criteria = new ArrayList<>();
            prog.getCompletedCriteria().forEach(criteria::add);
            for (String criterion : criteria) {
                advs.revoke(holder, criterion);
            }
        }
    }

    private static Path nbtPath(ServerPlayer player) {
        return storeDir.resolve(player.getUUID() + ".nbt");
    }

    private static Path advPath(ServerPlayer player) {
        return storeDir.resolve(player.getUUID() + "_adv.json");
    }
}
