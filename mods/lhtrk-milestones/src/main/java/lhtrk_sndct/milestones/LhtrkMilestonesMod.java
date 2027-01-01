package lhtrk_sndct.milestones;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import com.google.gson.reflect.TypeToken;
import lhtrk_sndct.access.LhtrkAccessMod;
import lhtrk_sndct.core.LhtrkJson;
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

/**
 * Periodically checks each full player's completed displayable advancements and broadcasts a
 * server-wide celebration message + tiered sound whenever a player crosses a configured milestone
 * (every {@code step} advancements, default 50).
 *
 * <p><b>Config/Data files owned:</b>
 * <ul>
 *   <li>{@code config/lhtrk_milestones.json} — milestone step size, poll interval, sound
 *       volume/pitch, and announcement template.</li>
 *   <li>{@code config/lhtrk_milestones_state.json} — persisted map of {@code UUID -> highest
 *       announced tier} ({@code done / step}) so milestones are never re-announced across restarts.</li>
 * </ul>
 *
 * <p><b>Cross-module callers/dependencies:</b>
 * <ul>
 *   <li>Depends on {@code lhtrk-core} ({@link LhtrkJson}) and {@code lhtrk-access}
 *       ({@link LhtrkAccessMod#isFullPlayer}).</li>
 *   <li>Optionally reflects into {@code lhtrk_sndct.admin.TestModeManager#isInTestMode} (soft
 *       dependency) so staff in admin test mode do not trigger or poison milestone tiers.</li>
 *   <li>Called by {@code lhtrk-admin} ({@link #reloadConfig}) during config reloads.</li>
 * </ul>
 *
 * <p><b>Key invariants:</b>
 * <ul>
 *   <li>On player join, the player's current tier is silently baselined (if higher than stored)
 *       without broadcasting, preventing retroactive spam when existing players first join after
 *       installing or reconfiguring the module.</li>
 *   <li>Only advancements with {@code display().isPresent()} are counted (excluding internal
 *       recipe unlocks and hidden triggers).</li>
 *   <li>Guests and players in admin test mode are skipped.</li>
 * </ul>
 */
public class LhtrkMilestonesMod implements ModInitializer {
    public static final String MOD_ID = "lhtrk_milestones";
    public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

    private static Path configPath;
    private static Path statePath;
    private static MilestonesConfig config = new MilestonesConfig();
    private static final Map<UUID, Integer> ANNOUNCED_TIER = new HashMap<>();

    /** Serializable configuration persisted to {@code config/lhtrk_milestones.json}. */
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

        // Baseline the player's current tier on join without announcing, so pre-existing progress
        // or offline advancement grants don't trigger retroactive milestone broadcasts.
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

    /**
     * Polls online full players every {@code checkIntervalSeconds} (minimum 1 second) and
     * announces whenever {@code done / step} advances past the player's last recorded tier.
     */
    private void onServerTick(MinecraftServer server) {
        int intervalTicks = Math.max(20, config.checkIntervalSeconds * 20);
        if (server.getTickCount() % intervalTicks != 0) return;

        int step = Math.max(1, config.step);
        // Copy player list to avoid concurrent modification if a broadcast/hook mutates online state
        for (ServerPlayer player : List.copyOf(server.getPlayerList().getPlayers())) {
            if (!LhtrkAccessMod.isFullPlayer(player) || isInTestMode(player)) continue;

            int done = countDoneAdvancements(server, player);
            int tier = done / step;
            UUID uuid = player.getUUID();
            Integer prevTier = ANNOUNCED_TIER.get(uuid);

            // First observation (e.g. if player was in test mode during JOIN): baseline silently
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

    /** Broadcasts the formatted milestone chat line and plays a tier-scaled sound at every online player's position. */
    private static void announceMilestone(MinecraftServer server, ServerPlayer achiever, int milestone) {
        String text = config.msgTemplate
                .replace("{player}", achiever.getName().getString())
                .replace("{count}", String.valueOf(milestone));

        Component msg = Component.literal(config.msgPrefix).withColor(0xFEE440)
                .append(Component.literal(text).withColor(0x00F5D4));

        server.getPlayerList().broadcastSystemMessage(msg, false);

        var soundHolder = selectMilestoneSound(milestone);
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

    /** Scales celebration fanfare with milestone magnitude: <100 orb, <200 levelup, <300 beacon select, <500 beacon activate, 500+ challenge toast. */
    private static net.minecraft.core.Holder<net.minecraft.sounds.SoundEvent> selectMilestoneSound(int milestone) {
        if (milestone < 100) {
            return BuiltInRegistries.SOUND_EVENT.wrapAsHolder(SoundEvents.EXPERIENCE_ORB_PICKUP);
        } else if (milestone < 200) {
            return BuiltInRegistries.SOUND_EVENT.wrapAsHolder(SoundEvents.PLAYER_LEVELUP);
        } else if (milestone < 300) {
            return BuiltInRegistries.SOUND_EVENT.wrapAsHolder(SoundEvents.BEACON_POWER_SELECT);
        } else if (milestone < 500) {
            return BuiltInRegistries.SOUND_EVENT.wrapAsHolder(SoundEvents.BEACON_ACTIVATE);
        }
        return SoundEvents.UI_TOAST_CHALLENGE_COMPLETE;
    }

    /** Counts all visible (non-recipe) advancements completed by {@code player}. */
    private static int countDoneAdvancements(MinecraftServer server, ServerPlayer player) {
        int done = 0;
        for (AdvancementHolder holder : server.getAdvancements().getAllAdvancements()) {
            if (holder.value().display().isPresent() && player.getAdvancements().getOrStartProgress(holder).isDone()) {
                done++;
            }
        }
        return done;
    }

    /** Reloads {@code config/lhtrk_milestones.json} from disk, or writes defaults if missing. */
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
        LhtrkJson.writeAtomic(configPath, config, GSON, LOGGER, "config/lhtrk_milestones.json");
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
        LhtrkJson.writeAtomic(statePath, out, GSON, LOGGER, "config/lhtrk_milestones_state.json");
    }


    // Cached reflection handle for optional lhtrk-admin TestModeManager dependency (avoids hard compile/runtime coupling).
    private static volatile java.lang.reflect.Method testModeMethod;
    private static volatile boolean testModeLookupDone;

    /** Returns {@code true} if {@code lhtrk-admin} is loaded and {@code player} is currently in admin test mode. */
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
