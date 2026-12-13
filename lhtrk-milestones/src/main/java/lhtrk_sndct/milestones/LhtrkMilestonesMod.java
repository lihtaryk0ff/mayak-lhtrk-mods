package lhtrk_sndct.milestones;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import com.google.gson.reflect.TypeToken;
import lhtrk_sndct.access.LhtrkAccessMod;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.advancements.AdvancementHolder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public class LhtrkMilestonesMod implements ModInitializer {
    public static final String MOD_ID = "lhtrk_milestones";
    public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

    private static Path configPath;
    private static Path statePath;
    private static MilestonesConfig config = new MilestonesConfig();
    private static final Map<UUID, Integer> ANNOUNCED_TIER = new HashMap<>();

    public static class MilestonesConfig {
        public int step = 50;
        public int checkIntervalSeconds = 60;
        public float soundVolume = 0.55F;
        public float soundPitch = 1.0F;
        public String msgPrefix = "✦ ";
        public String msgTemplate = "{player} досягнув(ла) {count} виконаних досягнень!";
    }

    @Override
    public void onInitialize() {
        ServerLifecycleEvents.SERVER_STARTING.register(server -> {
            configPath = server.getServerDirectory().resolve("config").resolve("lhtrk_milestones.json");
            statePath = server.getServerDirectory().resolve("config").resolve("lhtrk_milestones_state.json");
            reloadConfig();
            loadState();
        });

        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
            ServerPlayer player = handler.getPlayer();
            if (isInTestMode(player)) return;
            int step = Math.max(1, config.step);
            int done = countDoneAdvancements(server, player);
            int tier = done / step;
            UUID u = player.getUUID();
            Integer prev = ANNOUNCED_TIER.get(u);
            if (prev == null || tier > prev) {
                ANNOUNCED_TIER.put(u, tier);
                saveState();
            }
        });

        ServerTickEvents.END_SERVER_TICK.register(this::onServerTick);

        LOGGER.info("Модуль LHTRK sndct Milestones завантажено!");
    }

    private void onServerTick(MinecraftServer server) {
        int intervalTicks = Math.max(20, config.checkIntervalSeconds * 20);
        if (server.getTickCount() % intervalTicks != 0) return;

        int step = Math.max(1, config.step);
        for (ServerPlayer player : List.copyOf(server.getPlayerList().getPlayers())) {
            if (!LhtrkAccessMod.isFullPlayer(player) || isInTestMode(player)) continue;

            int done = countDoneAdvancements(server, player);
            int tier = done / step;
            UUID uuid = player.getUUID();
            Integer prevTier = ANNOUNCED_TIER.get(uuid);

            if (prevTier == null) {
                ANNOUNCED_TIER.put(uuid, tier);
                saveState();
                continue;
            }

            if (tier > prevTier) {
                ANNOUNCED_TIER.put(uuid, tier);
                saveState();
                int milestone = tier * step;
                announceMilestone(server, player, milestone);
            }
        }
    }

    private static void announceMilestone(MinecraftServer server, ServerPlayer achiever, int milestone) {
        String text = config.msgTemplate
                .replace("{player}", achiever.getName().getString())
                .replace("{count}", String.valueOf(milestone));

        Component msg = Component.literal(config.msgPrefix).withColor(0xFEE440)
                .append(Component.literal(text).withColor(0x00F5D4));

        server.getPlayerList().broadcastSystemMessage(msg, false);

        var soundEvent = selectMilestoneSound(milestone);
        var soundHolder = BuiltInRegistries.SOUND_EVENT.wrapAsHolder(soundEvent);
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            p.connection.send(new ClientboundSoundPacket(
                    soundHolder,
                    SoundSource.PLAYERS,
                    p.getX(), p.getY(), p.getZ(),
                    config.soundVolume,
                    config.soundPitch,
                    p.level().getRandom().nextLong()
            ));
        }
    }

    private static net.minecraft.sounds.SoundEvent selectMilestoneSound(int milestone) {
        if (milestone < 100) {
            return SoundEvents.EXPERIENCE_ORB_PICKUP;
        } else if (milestone < 200) {
            return SoundEvents.PLAYER_LEVELUP;
        } else if (milestone < 300) {
            return SoundEvents.BEACON_POWER_SELECT;
        } else if (milestone < 500) {
            return SoundEvents.BEACON_ACTIVATE;
        }
        return SoundEvents.UI_TOAST_CHALLENGE_COMPLETE;
    }

    private static int countDoneAdvancements(MinecraftServer server, ServerPlayer player) {
        int done = 0;
        for (AdvancementHolder holder : server.getAdvancements().getAllAdvancements()) {
            if (holder.value().display().isPresent() && player.getAdvancements().getOrStartProgress(holder).isDone()) {
                done++;
            }
        }
        return done;
    }

    public static synchronized void reloadConfig() {
        if (configPath == null) return;
        if (!Files.exists(configPath)) {
            saveConfig();
            return;
        }
        try (Reader reader = Files.newBufferedReader(configPath, StandardCharsets.UTF_8)) {
            MilestonesConfig loaded = GSON.fromJson(reader, MilestonesConfig.class);
            if (loaded != null) {
                config = loaded;
            }
        } catch (IOException | JsonParseException e) {
            LOGGER.error("Помилка читання config/lhtrk_milestones.json", e);
        }
    }

    private static void saveConfig() {
        writeJsonAtomic(configPath, config, "config/lhtrk_milestones.json");
    }

    private static void loadState() {
        ANNOUNCED_TIER.clear();
        if (statePath == null || !Files.exists(statePath)) return;
        try (Reader reader = Files.newBufferedReader(statePath, StandardCharsets.UTF_8)) {
            Map<String, Integer> loaded = GSON.fromJson(reader, new TypeToken<Map<String, Integer>>() {}.getType());
            if (loaded != null) {
                for (var entry : loaded.entrySet()) {
                    try {
                        ANNOUNCED_TIER.put(UUID.fromString(entry.getKey()), entry.getValue());
                    } catch (IllegalArgumentException ignored) {
                    }
                }
            }
        } catch (IOException | JsonParseException e) {
            LOGGER.error("Помилка читання config/lhtrk_milestones_state.json", e);
        }
    }

    private static void saveState() {
        if (statePath == null) return;
        Map<String, Integer> out = new HashMap<>();
        for (var entry : ANNOUNCED_TIER.entrySet()) {
            out.put(entry.getKey().toString(), entry.getValue());
        }
        writeJsonAtomic(statePath, out, "config/lhtrk_milestones_state.json");
    }

    private static void writeJsonAtomic(Path path, Object data, String label) {
        if (path == null) return;
        try {
            Files.createDirectories(path.getParent());
            Path tmp = path.resolveSibling(path.getFileName() + ".tmp");
            try (Writer writer = Files.newBufferedWriter(tmp, StandardCharsets.UTF_8)) {
                GSON.toJson(data, writer);
            }
            try {
                Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            LOGGER.error("Помилка запису " + label, e);
        }
    }

    private static volatile java.lang.reflect.Method testModeMethod;
    private static volatile boolean testModeLookupDone;

    private static boolean isInTestMode(ServerPlayer player) {
        if (!testModeLookupDone) {
            try {
                Class<?> cls = Class.forName("lhtrk_sndct.admin.TestModeManager");
                testModeMethod = cls.getMethod("isInTestMode", ServerPlayer.class);
            } catch (Throwable ignored) {
                testModeMethod = null;
            }
            testModeLookupDone = true;
        }
        if (testModeMethod == null) return false;
        try {
            return Boolean.TRUE.equals(testModeMethod.invoke(null, player));
        } catch (Throwable ignored) {
            return false;
        }
    }
}
