package lhtrk_sndct.rofl;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundSetSubtitleTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetTitleTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetTitlesAnimationPacket;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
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
        public int rainLookUpSeconds = 30;
        public int lingerAfterMoveSeconds = 3;
        public float minLookUpPitch = -65.0F;
        public int cooldownSeconds = 300;
        public String titleText = "хулі єбало задер";
        public String subtitleText = "ти шо, під солями?";
    }

    private static class PlayerLookState {
        double x, y, z;
        float yaw, pitch;
        int seconds;
        boolean triggered;
        long lastRefreshMs;

        PlayerLookState(double x, double y, double z, float yaw, float pitch) {
            this.x = x;
            this.y = y;
            this.z = z;
            this.yaw = yaw;
            this.pitch = pitch;
            this.seconds = 0;
            this.triggered = false;
            this.lastRefreshMs = 0L;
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

        int tick = server.getTickCount();
        long now = System.currentTimeMillis();

        // Швидка перевірка руху (раз на 0.5 сек) лише для тих, у кого вже висить напис
        if (tick % 10 == 0 && !LOOK_STATES.isEmpty()) {
            var it = LOOK_STATES.entrySet().iterator();
            while (it.hasNext()) {
                var entry = it.next();
                PlayerLookState state = entry.getValue();
                if (!state.triggered) continue;

                ServerPlayer player = server.getPlayerList().getPlayer(entry.getKey());
                if (player == null) {
                    it.remove();
                    continue;
                }

                if (hasMovedOrRotated(player, state)) {
                    int lingerTicks = Math.max(1, config.lingerAfterMoveSeconds) * 20;
                    sendTitle(player, 0, lingerTicks, 20);
                    COOLDOWNS.put(player.getUUID(), now);
                    it.remove();
                } else if (now - state.lastRefreshMs >= 4000L) {
                    state.lastRefreshMs = now;
                    sendTitle(player, 0, 200, 0);
                }
            }
        }

        if (tick % 100 != 0) return;

        boolean anyRaining = false;
        for (ServerLevel lvl : server.getAllLevels()) {
            if (lvl.isRaining()) {
                anyRaining = true;
                break;
            }
        }
        if (!anyRaining) {
            LOOK_STATES.entrySet().removeIf(e -> !e.getValue().triggered);
            return;
        }

        long cooldownMs = Math.max(10, config.cooldownSeconds) * 1000L;

        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            UUID uuid = player.getUUID();
            PlayerLookState prev = LOOK_STATES.get(uuid);
            if (prev != null && prev.triggered) {
                continue;
            }

            if (player.getXRot() > config.minLookUpPitch) {
                LOOK_STATES.remove(uuid);
                continue;
            }

            ServerLevel level = player.level();
            if (!level.isRaining() || !level.isRainingAt(player.blockPosition().above())) {
                LOOK_STATES.remove(uuid);
                continue;
            }

            if (prev == null) {
                LOOK_STATES.put(uuid, new PlayerLookState(
                        player.getX(), player.getY(), player.getZ(), player.getYRot(), player.getXRot()));
                continue;
            }

            if (hasMovedOrRotated(player, prev)) {
                prev.x = player.getX();
                prev.y = player.getY();
                prev.z = player.getZ();
                prev.yaw = player.getYRot();
                prev.pitch = player.getXRot();
                prev.seconds = 0;
                continue;
            }

            prev.seconds += 5;
            if (prev.seconds >= Math.max(5, config.rainLookUpSeconds)) {
                long lastShown = COOLDOWNS.getOrDefault(uuid, 0L);
                if (now - lastShown >= cooldownMs) {
                    prev.triggered = true;
                    prev.lastRefreshMs = now;
                    sendTitle(player, 10, 200, 0);
                    player.connection.send(new ClientboundSoundPacket(
                            BuiltInRegistries.SOUND_EVENT.wrapAsHolder(SoundEvents.VILLAGER_NO),
                            SoundSource.PLAYERS,
                            player.getX(), player.getY(), player.getZ(),
                            0.85F, 0.85F,
                            level.getRandom().nextLong()
                    ));
                }
            }
        }
    }

    private static boolean hasMovedOrRotated(ServerPlayer player, PlayerLookState prev) {
        double dx = player.getX() - prev.x;
        double dy = player.getY() - prev.y;
        double dz = player.getZ() - prev.z;
        double movedSq = dx * dx + dy * dy + dz * dz;
        return movedSq > 0.01
                || Math.abs(player.getYRot() - prev.yaw) > 2.5F
                || Math.abs(player.getXRot() - prev.pitch) > 2.5F;
    }

    private static void sendTitle(ServerPlayer player, int fadeIn, int stay, int fadeOut) {
        player.connection.send(new ClientboundSetTitlesAnimationPacket(fadeIn, stay, fadeOut));
        player.connection.send(new ClientboundSetTitleTextPacket(
                Component.literal(config.titleText).withColor(0xFF2A85)));
        player.connection.send(new ClientboundSetSubtitleTextPacket(
                Component.literal(config.subtitleText).withColor(0xFEE440)));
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
