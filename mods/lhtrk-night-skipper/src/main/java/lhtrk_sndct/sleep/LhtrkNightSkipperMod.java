package lhtrk_sndct.sleep;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import lhtrk_sndct.access.ActionBarBus;
import lhtrk_sndct.access.LhtrkAccessMod;
import lhtrk_sndct.afk.LhtrkAfkMod;
import lhtrk_sndct.core.LhtrkJson;
import lhtrk_sndct.core.LhtrkText;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.core.Holder;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.clock.ServerClockManager;
import net.minecraft.world.clock.WorldClock;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.gamerules.GameRules;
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
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Adaptive, smooth night-skipping system spanning both the Overworld and the custom Mayak dimension.
 *
 * <p><b>Config/Data files owned:</b>
 * <ul>
 *   <li>{@code config/lhtrk_night_skipper.json} — adaptive percentage bounds/step, warp speed,
 *       AFK exclusion, disconnect grace window, weather clearing, and localized messages.</li>
 * </ul>
 *
 * <p><b>Cross-module callers/dependencies:</b>
 * <ul>
 *   <li>Depends on {@code lhtrk-core} ({@link LhtrkJson}, {@link LhtrkText}), {@code lhtrk-access}
 *       ({@link LhtrkAccessMod#MAYAK_DIM}, {@link LhtrkAccessMod#isFullPlayer}, {@link ActionBarBus}),
 *       and {@code lhtrk-afk} ({@link LhtrkAfkMod#isAfk}).</li>
 *   <li>Called by {@code lhtrk-admin} ({@link #reloadConfig}) during config reloads.</li>
 * </ul>
 *
 * <p><b>Key invariants:</b>
 * <ul>
 *   <li>Vanilla instant night-skipping is permanently disabled by keeping gamerule
 *       {@code playersSleepingPercentage} at {@code 101} in Overworld and Mayak.</li>
 *   <li>Only non-spectator full players (and non-AFK when {@code ignoreAfkPlayers} is true) in
 *       Overworld or Mayak count toward sleep quorum.</li>
 *   <li><b>Disconnect grace:</b> eligible players who disconnect still count toward the denominator
 *       for {@code disconnectGraceSeconds} so players cannot game the threshold by relogging.</li>
 *   <li><b>Adaptive threshold:</b> successful night skips raise {@code currentSleepPercentage} by
 *       {@code percentageStep} (up to {@code maxSleepPercentage}); an unsuccessful sleep attempt
 *       lasting at least 100 ticks (5 s) lowers it by {@code percentageStep} (down to
 *       {@code minSleepPercentage}), at most once per in-game day.</li>
 *   <li><b>Clock warp:</b> advances {@link ServerClockManager} smoothly toward morning while
 *       compensating for the server's natural +1 tick per tick, and mirrors the warp onto Mayak's
 *       clock if it uses a distinct {@link WorldClock}. Daytime thunderstorm sleeps skip straight
 *       to weather clear without warping ~22,000 ticks.</li>
 * </ul>
 */
public class LhtrkNightSkipperMod implements ModInitializer {
    public static final String MOD_ID = "lhtrk_night_skipper";
    public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    private static final int DAY_LENGTH = 24000;

    private static Path configPath;
    private static NightSkipperConfig config = new NightSkipperConfig();

    /** Serializable configuration persisted to {@code config/lhtrk_night_skipper.json}. */
    public static class NightSkipperConfig {
        public double minSleepPercentage = 0.20;
        public double defaultSleepPercentage = 0.50;
        public double maxSleepPercentage = 0.90;
        public double percentageStep = 0.10;
        public int targetMorningTime = 0;
        public int maxWarpDurationTicks = 1200;
        public boolean ignoreAfkPlayers = true;
        public boolean clearWeatherOnDawn = true;
        public int disconnectGraceSeconds = 60;
        public int minSessionMinutes = 30;
        public String msgSleepingPrefix = "🛏 Сплять: ";
        public String msgSleepingNeeded = " • Ще потрібно: ";
        public String msgDawnChat = "☀ Настає світанок... Ніч пропускається!";
        public String msgWarpingActionBar = "☀ Пропуск ночі...";
    }

    // Adaptive sleep threshold state (server-thread only)
    private static double currentSleepPercentage = 0.50;
    private static boolean failedAttemptPending = false;
    private static boolean adjustedDownThisNight = false;
    private static int attemptSleepTicks = 0;
    private static long lastDayIndex = -1L;

    // Smooth ServerClockManager warp & action-bar deduplication state
    private static boolean isWarping = false;
    private static long targetOverworldTotalTicks = 0L;
    private static long targetMayakTotalTicks = 0L;
    private static double fractionalAccumulator = 0.0;
    private static boolean wasSleepOverlayActive = false;
    private static int lastActionBarSleeping = -1;
    private static int lastActionBarRequired = -1;
    // Tracks eligible Overworld/Mayak players who disconnected within disconnectGraceSeconds
    private static final Map<UUID, Long> RECENTLY_DISCONNECTED = new HashMap<>();
    // Tracks when each player joined the server (preserved across quick relogs within disconnectGraceSeconds)
    private static final Map<UUID, Long> SESSION_JOIN_MS = new HashMap<>();

    @Override
    public void onInitialize() {
        ServerLifecycleEvents.SERVER_STARTING.register(server -> {
            configPath = server.getServerDirectory().resolve("config").resolve("lhtrk_night_skipper.json");
            reloadConfig();
            currentSleepPercentage = config.defaultSleepPercentage;
            RECENTLY_DISCONNECTED.clear();
            SESSION_JOIN_MS.clear();
        });

        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
            UUID uuid = handler.getPlayer().getUUID();
            boolean wasInGrace = RECENTLY_DISCONNECTED.remove(uuid) != null;
            if (!wasInGrace || !SESSION_JOIN_MS.containsKey(uuid)) {
                SESSION_JOIN_MS.put(uuid, System.currentTimeMillis());
            }
        });

        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
            ServerPlayer player = handler.getPlayer();
            UUID uuid = player.getUUID();
            long now = System.currentTimeMillis();
            boolean keepGrace = false;
            if (config.disconnectGraceSeconds > 0 && isEligible(player) && hasMinSession(uuid, now)) {
                var dim = player.level().dimension();
                if (dim.equals(Level.OVERWORLD) || dim.equals(LhtrkAccessMod.MAYAK_DIM)) {
                    RECENTLY_DISCONNECTED.put(uuid, now);
                    keepGrace = true;
                }
            }
            if (!keepGrace) {
                SESSION_JOIN_MS.remove(uuid);
            }
        });

        // Disable vanilla instant sleep-skip on startup (101% is unreachable by vanilla logic)
        ServerLifecycleEvents.SERVER_STARTED.register(server -> {
            for (ServerLevel level : server.getAllLevels()) {
                level.getGameRules().set(GameRules.PLAYERS_SLEEPING_PERCENTAGE, 101, server);
            }
        });

        ServerTickEvents.END_SERVER_TICK.register(this::handleSmoothSleep);
        LOGGER.info("Модуль LHTRK sndct Night Skipper завантажено!");
    }

    /**
     * Per-tick state machine managing sleep quorum, adaptive threshold adjustments, and smooth
     * dawn warping across Overworld and Mayak.
     */
    private void handleSmoothSleep(MinecraftServer server) {
        ServerLevel overworld = server.getLevel(Level.OVERWORLD);
        if (overworld == null) return;
        ServerLevel mayakLevel = server.getLevel(LhtrkAccessMod.MAYAK_DIM);

        // Guard against manual /gamerule changes re-enabling vanilla instant night skip
        if (overworld.getGameRules().get(GameRules.PLAYERS_SLEEPING_PERCENTAGE) <= 100) {
            overworld.getGameRules().set(GameRules.PLAYERS_SLEEPING_PERCENTAGE, 101, server);
        }
        if (mayakLevel != null && mayakLevel.getGameRules().get(GameRules.PLAYERS_SLEEPING_PERCENTAGE) <= 100) {
            mayakLevel.getGameRules().set(GameRules.PLAYERS_SLEEPING_PERCENTAGE, 101, server);
        }

        // --- 1. Gather eligible players and active sleepers across Overworld + Mayak ---
        long now = System.currentTimeMillis();
        List<ServerPlayer> eligiblePlayers = new ArrayList<>();
        int quorumPlayers = 0;
        int sleepingCount = 0;

        for (ServerPlayer p : overworld.players()) {
            if (isEligible(p)) {
                eligiblePlayers.add(p);
                boolean sleeping = p.isSleeping();
                if (sleeping) {
                    sleepingCount++;
                    quorumPlayers++;
                } else if (hasMinSession(p.getUUID(), now)) {
                    quorumPlayers++;
                }
            }
        }

        if (mayakLevel != null) {
            for (ServerPlayer p : mayakLevel.players()) {
                if (isEligible(p)) {
                    eligiblePlayers.add(p);
                    boolean sleeping = p.isSleeping();
                    if (sleeping) {
                        sleepingCount++;
                        quorumPlayers++;
                    } else if (hasMinSession(p.getUUID(), now)) {
                        quorumPlayers++;
                    }
                }
            }
        }

        // Expire disconnect-grace entries and drop anyone who has already reconnected
        long graceMs = Math.max(0, config.disconnectGraceSeconds) * 1000L;
        RECENTLY_DISCONNECTED.entrySet().removeIf(e -> {
            if (now - e.getValue() >= graceMs) {
                SESSION_JOIN_MS.remove(e.getKey());
                return true;
            }
            return false;
        });
        for (ServerPlayer p : eligiblePlayers) {
            RECENTLY_DISCONNECTED.remove(p.getUUID());
        }

        if (eligiblePlayers.isEmpty()) {
            resetWarpState();
            return;
        }

        // --- 2. Resolve world clocks and reset per-day adaptive-decrease guard on day rollover ---
        Holder<WorldClock> overworldClock = overworld.dimensionType().defaultClock().orElse(null);
        if (overworldClock == null) return;

        ServerClockManager clockManager = overworld.clockManager();
        Holder<WorldClock> mayakClock = (mayakLevel != null)
                ? mayakLevel.dimensionType().defaultClock().orElse(null)
                : null;
        boolean hasSeparateMayakClock = mayakClock != null && !mayakClock.equals(overworldClock);

        long dayIndex = Math.floorDiv(clockManager.getInstance(overworldClock).totalTicks(), DAY_LENGTH);
        if (dayIndex != lastDayIndex) {
            lastDayIndex = dayIndex;
            adjustedDownThisNight = false;
        }

        // --- 3. Idle / Quorum evaluation phase (not currently warping) ---
        if (!isWarping) {
            if (sleepingCount == 0) {
                // Everyone got out of bed without reaching quorum: if the attempt lasted >= 5s (100 ticks),
                // ease the threshold down once for this in-game day so future attempts are more achievable.
                if (failedAttemptPending) {
                    failedAttemptPending = false;
                    if (!adjustedDownThisNight && attemptSleepTicks >= 100) {
                        adjustedDownThisNight = true;
                        currentSleepPercentage = Math.max(config.minSleepPercentage,
                                Math.round((currentSleepPercentage - config.percentageStep) * 100.0) / 100.0);
                    }
                }
                attemptSleepTicks = 0;

                if (wasSleepOverlayActive) {
                    for (ServerPlayer p : eligiblePlayers) {
                        ActionBarBus.clear(p, ActionBarBus.CH_SLEEP);
                    }
                    wasSleepOverlayActive = false;
                    lastActionBarSleeping = -1;
                    lastActionBarRequired = -1;
                }
                return;
            }

            // Include recently disconnected players (who met minSessionMinutes) in the denominator
            int totalCount = Math.max(sleepingCount, quorumPlayers + RECENTLY_DISCONNECTED.size());
            int requiredCount = Math.max(1, (int) Math.ceil(totalCount * currentSleepPercentage));
            int neededMore = Math.max(0, requiredCount - sleepingCount);

            if (neededMore > 0) {
                failedAttemptPending = true;
                attemptSleepTicks++;

                // Refresh action bar immediately on count change, or every 0.5s (10 ticks) to keep TTL alive
                boolean changed = (sleepingCount != lastActionBarSleeping || requiredCount != lastActionBarRequired);
                if (changed || server.getTickCount() % 10 == 0) {
                    lastActionBarSleeping = sleepingCount;
                    lastActionBarRequired = requiredCount;
                    String peopleWord = pluralPlayers(neededMore);

                    Component actionBar = Component.literal(config.msgSleepingPrefix)
                            .withColor(0x00F5D4)
                            .append(Component.literal(sleepingCount + "/" + requiredCount).withColor(0xFEE440))
                            .append(Component.literal(config.msgSleepingNeeded).withColor(0xAAAAAA))
                            .append(Component.literal(peopleWord).withColor(0xFF2A85));

                    for (ServerPlayer p : eligiblePlayers) {
                        ActionBarBus.set(p, ActionBarBus.CH_SLEEP, ActionBarBus.PRIO_SLEEP, actionBar, 2_500L);
                    }
                    wasSleepOverlayActive = true;
                }
                return;
            }

            // Quorum reached: compute target dawn timestamps, bump threshold upward, wake players, and start warp
            long currentOverworldTotal = clockManager.getInstance(overworldClock).totalTicks();
            long ticksToTarget = computeTicksToDawn(currentOverworldTotal);
            targetOverworldTotalTicks = currentOverworldTotal + ticksToTarget;

            if (hasSeparateMayakClock) {
                long currentMayakTotal = mayakLevel.clockManager().getInstance(mayakClock).totalTicks();
                targetMayakTotalTicks = currentMayakTotal + computeTicksToDawn(currentMayakTotal);
            } else {
                targetMayakTotalTicks = 0L;
            }

            failedAttemptPending = false;
            attemptSleepTicks = 0;
            adjustedDownThisNight = false;
            currentSleepPercentage = Math.min(config.maxSleepPercentage,
                    Math.round((currentSleepPercentage + config.percentageStep) * 100.0) / 100.0);

            isWarping = true;
            fractionalAccumulator = 0.0;

            for (ServerPlayer p : eligiblePlayers) {
                if (p.isSleeping()) {
                    p.stopSleepInBed(false, true);
                }
            }

            Component chatMsg = Component.literal(config.msgDawnChat).withColor(0x00F5D4);
            for (ServerPlayer p : eligiblePlayers) {
                p.sendSystemMessage(chatMsg);
            }

            // Сон під час денної грози: не перемотуємо ~22000 тіків, одразу завершуємо.
            if (Math.floorMod(currentOverworldTotal, DAY_LENGTH) < 12541) {
                finishNightSkip(overworld, mayakLevel, eligiblePlayers);
                return;
            }
        }

        // --- 4. Active warp phase: advance ServerClockManager smoothly with fractional accumulation ---
        // Враховуємо природний тік (+1), який сервер уже зробив у цьому тіку, щоб не перелітати світанок
        int maxNightTicks = DAY_LENGTH - 12541 + config.targetMorningTime;
        double ticksPerServerTick = (double) maxNightTicks / Math.max(1, config.maxWarpDurationTicks);
        fractionalAccumulator += ticksPerServerTick;
        int desiredTotalStep = (int) Math.floor(fractionalAccumulator);
        fractionalAccumulator -= desiredTotalStep;
        int extraTicksThisTick = Math.max(0, desiredTotalStep - 1);

        long currentOverworldTotal = clockManager.getInstance(overworldClock).totalTicks();
        long remainingOverworld = targetOverworldTotalTicks - currentOverworldTotal;

        if (remainingOverworld > 0 && extraTicksThisTick > 0) {
            int stepNow = (int) Math.min(extraTicksThisTick, remainingOverworld);
            clockManager.addTicks(overworldClock, stepNow);
            remainingOverworld -= stepNow;
        }

        if (hasSeparateMayakClock) {
            ServerClockManager mayakClockManager = mayakLevel.clockManager();
            long currentMayakTotal = mayakClockManager.getInstance(mayakClock).totalTicks();
            long remainingMayak = targetMayakTotalTicks - currentMayakTotal;
            if (remainingMayak > 0 && extraTicksThisTick > 0) {
                int stepMayak = (int) Math.min(extraTicksThisTick, remainingMayak);
                mayakClockManager.addTicks(mayakClock, stepMayak);
            }
        }

        if (remainingOverworld <= 0) {
            finishNightSkip(overworld, mayakLevel, eligiblePlayers);
            return;
        }

        Component actionBar = Component.literal(config.msgWarpingActionBar).withColor(0x00F5D4);
        for (ServerPlayer p : eligiblePlayers) {
            ActionBarBus.set(p, ActionBarBus.CH_SLEEP, ActionBarBus.PRIO_SLEEP, actionBar, 2_000L);
        }
        wasSleepOverlayActive = true;
    }

    /** Formats a Ukrainian player count ("1 гравець", "2 гравці", "5 гравців"); package/public for unit tests. */
    public static String pluralPlayers(int count) {
        return LhtrkText.pluralUa(count, count + " гравець", count + " гравці", count + " гравців");
    }

    /** Computes forward tick distance from {@code totalTicks} to the next {@code targetMorningTime} (never 0). */
    private static long computeTicksToDawn(long totalTicks) {
        long dayTime = Math.floorMod(totalTicks, DAY_LENGTH);
        long ticksToTarget = Math.floorMod(config.targetMorningTime - dayTime, DAY_LENGTH);
        return ticksToTarget == 0 ? DAY_LENGTH : ticksToTarget;
    }

    /** Ends the warp, optionally clears rain/thunder in Overworld and Mayak, and clears the sleep action-bar channel. */
    private static void finishNightSkip(ServerLevel overworld, ServerLevel mayakLevel, List<ServerPlayer> eligiblePlayers) {
        resetWarpState();

        if (config.clearWeatherOnDawn) {
            if (overworld.isRaining() || overworld.isThundering()) {
                overworld.resetWeatherCycle();
            }
            if (mayakLevel != null && (mayakLevel.isRaining() || mayakLevel.isThundering())) {
                mayakLevel.resetWeatherCycle();
            }
        }

        for (ServerPlayer p : eligiblePlayers) {
            ActionBarBus.clear(p, ActionBarBus.CH_SLEEP);
        }
    }

    /** Reloads {@code config/lhtrk_night_skipper.json} from disk, or writes defaults if missing. */
    public static synchronized void reloadConfig() {
        if (configPath == null) return;
        if (!Files.exists(configPath)) {
            saveConfig();
            return;
        }
        try (Reader reader = Files.newBufferedReader(configPath, StandardCharsets.UTF_8)) {
            NightSkipperConfig loaded = GSON.fromJson(reader, NightSkipperConfig.class);
            if (loaded != null) {
                config = loaded;
            }
        } catch (IOException | JsonParseException e) {
            LOGGER.error("Помилка читання config/lhtrk_night_skipper.json", e);
        }
    }

    private static void saveConfig() {
        LhtrkJson.writeAtomic(configPath, config, GSON, LOGGER, "config/lhtrk_night_skipper.json");
    }

    /** Eligible for sleep quorum: non-spectator full player, and not AFK when {@code ignoreAfkPlayers} is enabled. */
    private static boolean isEligible(ServerPlayer p) {
        return !p.isSpectator()
                && LhtrkAccessMod.isFullPlayer(p)
                && (!config.ignoreAfkPlayers || !LhtrkAfkMod.isAfk(p));
    }

    /** True if the player has been in the current session for at least {@code minSessionMinutes}. */
    private static boolean hasMinSession(UUID uuid, long nowMs) {
        long minMs = Math.max(0, config.minSessionMinutes) * 60_000L;
        if (minMs == 0L) return true;
        Long joinedAt = SESSION_JOIN_MS.get(uuid);
        return joinedAt != null && (nowMs - joinedAt) >= minMs;
    }

    private static void resetWarpState() {
        isWarping = false;
        targetOverworldTotalTicks = 0L;
        targetMayakTotalTicks = 0L;
        fractionalAccumulator = 0.0;
        wasSleepOverlayActive = false;
    }
}