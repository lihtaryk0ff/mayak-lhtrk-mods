package lhtrk_sndct.rofl;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundSetSubtitleTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetTitleTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetTitlesAnimationPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

public class LhtrkRoflMod implements ModInitializer {
    public static final String MOD_ID = "lhtrk_rofl";
    public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    private static Path configPath;
    private static RoflConfig config = new RoflConfig();

    private static final Map<UUID, PlayerLookState> LOOK_STATES = new HashMap<>();
    private static final Map<UUID, Long> COOLDOWNS = new HashMap<>();

    public static class RoflConfig {
        public boolean enabled = true;
        public int rainLookUpSeconds = 60;
        public float minLookUpPitch = -65.0F;
        public int cooldownSeconds = 300;
        public String titleText = "хулі єбало задер";
        public String subtitleText = "ти шо, під солями?";
    }

    private static class PlayerLookState {
        double x, y, z;
        float yaw, pitch;
        int seconds;

        PlayerLookState(double x, double y, double z, float yaw, float pitch) {
            this.x = x;
            this.y = y;
            this.z = z;
            this.yaw = yaw;
            this.pitch = pitch;
            this.seconds = 0;
        }
    }

    @Override
    public void onInitialize() {
        ServerLifecycleEvents.SERVER_STARTING.register(server -> {
            configPath = server.getServerDirectory().resolve("config").resolve("lhtrk_rofl.json");
            reloadConfig();
            LOOK_STATES.clear();
            COOLDOWNS.clear();
        });

        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) ->
                LOOK_STATES.remove(handler.getPlayer().getUUID()));

        ServerTickEvents.END_SERVER_TICK.register(this::onServerTick);
        LOGGER.info("Модуль LHTRK sndct Rofl завантажено!");
    }

    private void onServerTick(MinecraftServer server) {
        if (!config.enabled) return;
        if (server.getTickCount() % 100 != 0) return;

        boolean anyRaining = false;
        for (ServerLevel lvl : server.getAllLevels()) {
            if (lvl.isRaining()) {
                anyRaining = true;
                break;
            }
        }
        if (!anyRaining) {
            if (!LOOK_STATES.isEmpty()) {
                LOOK_STATES.clear();
            }
            return;
        }

        long now = System.currentTimeMillis();
        long cooldownMs = Math.max(10, config.cooldownSeconds) * 1000L;

        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            UUID uuid = player.getUUID();
            // Найшвидша перевірка: якщо гравець не дивиться вгору, не чіпаємо чанки й біоми
            if (player.getXRot() > config.minLookUpPitch) {
                LOOK_STATES.remove(uuid);
                continue;
            }

            ServerLevel level = player.level();
            if (!level.isRaining() || !level.isRainingAt(player.blockPosition().above())) {
                LOOK_STATES.remove(uuid);
                continue;
            }

            PlayerLookState prev = LOOK_STATES.get(uuid);
            double x = player.getX();
            double y = player.getY();
            double z = player.getZ();
            float yaw = player.getYRot();
            float pitch = player.getXRot();

            if (prev == null) {
                LOOK_STATES.put(uuid, new PlayerLookState(x, y, z, yaw, pitch));
                continue;
            }

            double movedSq = (x - prev.x) * (x - prev.x) + (y - prev.y) * (y - prev.y) + (z - prev.z) * (z - prev.z);
            boolean rotated = Math.abs(yaw - prev.yaw) > 2.5F || Math.abs(pitch - prev.pitch) > 2.5F;

            if (movedSq > 0.01 || rotated) {
                prev.x = x;
                prev.y = y;
                prev.z = z;
                prev.yaw = yaw;
                prev.pitch = pitch;
                prev.seconds = 0;
                continue;
            }

            prev.seconds += 5;
            if (prev.seconds >= Math.max(1, config.rainLookUpSeconds)) {
                long lastShown = COOLDOWNS.getOrDefault(uuid, 0L);
                if (now - lastShown >= cooldownMs) {
                    COOLDOWNS.put(uuid, now);
                    prev.seconds = 0;
                    player.connection.send(new ClientboundSetTitlesAnimationPacket(10, 80, 20));
                    player.connection.send(new ClientboundSetTitleTextPacket(
                            Component.literal(config.titleText).withColor(0xFF2A85)));
                    player.connection.send(new ClientboundSetSubtitleTextPacket(
                            Component.literal(config.subtitleText).withColor(0xFEE440)));
                }
            }
        }
    }

    public static synchronized void reloadConfig() {
        if (configPath == null) return;
        if (!Files.exists(configPath)) {
            saveConfig();
            return;
        }
        try (Reader reader = Files.newBufferedReader(configPath, StandardCharsets.UTF_8)) {
            RoflConfig loaded = GSON.fromJson(reader, RoflConfig.class);
            if (loaded != null) {
                config = loaded;
            }
        } catch (IOException e) {
            LOGGER.error("Помилка читання config/lhtrk_rofl.json", e);
        }
    }

    private static void saveConfig() {
        if (configPath == null) return;
        try {
            Files.createDirectories(configPath.getParent());
            try (Writer writer = Files.newBufferedWriter(configPath, StandardCharsets.UTF_8)) {
                GSON.toJson(config, writer);
            }
        } catch (IOException e) {
            LOGGER.error("Помилка запису config/lhtrk_rofl.json", e);
        }
    }
}
