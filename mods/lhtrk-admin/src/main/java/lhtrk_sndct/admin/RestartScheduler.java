package lhtrk_sndct.admin;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import lhtrk_sndct.access.ActionBarBus;
import lhtrk_sndct.core.LhtrkJson;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundSetSubtitleTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetTitleTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetTitlesAnimationPacket;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import org.slf4j.Logger;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.time.ZoneId;
import java.time.ZonedDateTime;

/**
 * Scheduled daily restart (default 04:00 {@code Europe/Kyiv}) and on-demand {@code /techrestart}
 * countdown manager.
 *
 * <p><b>Purpose:</b> Coordinates player warnings (chat announcements, note-block bell, title banner,
 * and {@link ActionBarBus} countdowns on {@link ActionBarBus#CH_RESTART}), saves world state, and
 * triggers a clean restart either via the Pelican Panel client power API or {@code server.halt(false)}.
 *
 * <p><b>Owned config file:</b> {@code config/lhtrk_restart.json} — schedule hour/minute/timezone,
 * localized countdown messages, and optional Pelican Panel API credentials.
 *
 * <p><b>Cross-module callers/dependencies:</b>
 * <ul>
 *   <li>Initialized, ticked, reloaded, and commanded ({@code /techrestart}, {@code /trestart},
 *       {@code /tr}) by {@link LhtrkAdminMod}.</li>
 *   <li>Publishes highest-priority countdown HUD messages via {@link ActionBarBus}
 *       ({@link ActionBarBus#CH_RESTART} / {@link ActionBarBus#PRIO_RESTART}).</li>
 * </ul>
 *
 * <p><b>Key invariants:</b>
 * <ul>
 *   <li><b>No-kick proxy hold invariant:</b> {@link #executeRestart} saves all worlds/players and
 *       halts (or signals Pelican) <em>without</em> calling {@code player.connection.disconnect(...)}.
 *       Explicitly kicking players would drop them to the client disconnect screen instead of
 *       letting the Velocity proxy's restart-hold plugin park and seamlessly reconnect them.</li>
 *   <li><b>Pelican fallback:</b> If Pelican API credentials are configured but the HTTP call fails
 *       or returns {@code >= 400}, shutdown falls back to {@code server.halt(false)} on the server
 *       thread so a panel outage never hangs a restart.</li>
 *   <li><b>Cancelling a scheduled warning:</b> Cancelling during a daily warning window advances
 *       the next scheduled epoch to tomorrow so the countdown does not immediately re-trigger.</li>
 * </ul>
 */
public final class RestartScheduler {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

    private static Path configPath;
    private static RestartConfig config = new RestartConfig();

    private static long nextScheduledEpochSec = -1L;
    private static boolean warned15m = false;
    private static boolean warned1m = false;
    private static boolean warned15s = false;

    private static boolean techRestartActive = false;
    private static long techRestartTargetEpochSec = -1L;
    private static long lastCountdownShownSec = -1L;
    private static boolean restartTriggered = false;

    public static class RestartConfig {
        public boolean enabled = true;
        public int scheduledHour = 4;
        public int scheduledMinute = 0;
        public String timezone = "Europe/Kyiv";
        public int defaultTechSeconds = 15;
        public String techTitle = "ТЕХНІЧНИЙ РЕСТАРТ";
        public String techSubtitle = "Перезавантаження через {seconds} сек...";
        public String techChatStart = "УВАГА! Технічний рестарт сервера через {seconds} сек!";
        public String techActionBar = "Технічний рестарт через {seconds} сек";
        public String techDisconnect = "Технічний рестарт сервера!\nПовертайтесь за мить.";
        public String scheduledWarn15m = "✦ Планове перезавантаження сервера через 15 хвилин (о {time}).";
        public String scheduledWarn1m = "✦ Планове перезавантаження сервера через 1 хвилину!";
        public String scheduledWarn15s = "◇ Перезавантаження сервера через 15 секунд! Зберігаємо світ...";
        public String scheduledActionBar = "◇ Перезавантаження через {seconds} сек...";
        public String scheduledDisconnect = "✦ Планове перезавантаження сервера!\nПовертайтесь за 15–30 секунд.";
        public String cancelMessage = "✦ Перезавантаження сервера скасовано.";
        public String pelicanApiUrl = "";
        public String pelicanServerId = "";
        public String pelicanApiToken = "";
    }

    private RestartScheduler() {}

    public static void init(MinecraftServer server, Logger logger) {
        configPath = server.getServerDirectory().resolve("config").resolve("lhtrk_restart.json");
        loadConfig(logger);
        scheduleNextDailyRestart();
        techRestartActive = false;
        restartTriggered = false;
        lastCountdownShownSec = -1L;
    }

    public static void reloadConfig(Logger logger) {
        loadConfig(logger);
        if (!techRestartActive) {
            scheduleNextDailyRestart();
        }
    }

    public static int getDefaultTechSeconds() {
        return Math.max(1, config.defaultTechSeconds);
    }

    public static void startTechRestart(MinecraftServer server, int seconds) {
        int clampedSeconds = Math.max(1, seconds);
        long now = System.currentTimeMillis() / 1000L;
        techRestartActive = true;
        techRestartTargetEpochSec = now + clampedSeconds;
        lastCountdownShownSec = -1L;
        restartTriggered = false;

        // Показуємо великий Title перед очима лише один раз на старті тех-рестарту
        Component title = Component.literal(config.techTitle)
                .withStyle(ChatFormatting.BOLD)
                .withColor(0xFF2A85);
        Component subtitle = Component.literal(config.techSubtitle.replace("{seconds}", String.valueOf(clampedSeconds)))
                .withColor(0xFEE440);
        sendTitleToAll(server, title, subtitle, 5, 50, 15);
        playBellToAll(server);

        Component chat = Component.literal(config.techChatStart.replace("{seconds}", String.valueOf(clampedSeconds)))
                .withColor(0xFEE440);
        broadcastChat(server, chat);
    }

    public static boolean cancelRestart(MinecraftServer server) {
        if (restartTriggered) {
            return false;
        }
        if (!techRestartActive && !warned15s && !warned1m && !warned15m) {
            return false;
        }
        if (techRestartActive) {
            techRestartActive = false;
            techRestartTargetEpochSec = -1L;
        } else {
            // Skip today's scheduled restart by advancing to tomorrow
            scheduleNextDailyRestart(true);
        }
        lastCountdownShownSec = -1L;
        restartTriggered = false;

        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            player.connection.send(new ClientboundSetTitleTextPacket(Component.empty()));
            player.connection.send(new ClientboundSetSubtitleTextPacket(Component.empty()));
            ActionBarBus.clear(player, ActionBarBus.CH_RESTART);
        }
        broadcastChat(server, Component.literal(config.cancelMessage).withColor(0x00F5D4));
        return true;
    }

    public static void onServerTick(MinecraftServer server) {
        if (restartTriggered) return;
        if (server.getTickCount() % 10 != 0) return; // Перевіряємо двічі на секунду

        long nowSec = System.currentTimeMillis() / 1000L;

        if (techRestartActive) {
            long remaining = techRestartTargetEpochSec - nowSec;
            handleTechCountdown(server, remaining);
            return;
        }

        if (!config.enabled || nextScheduledEpochSec <= 0) return;

        long remaining = nextScheduledEpochSec - nowSec;
        handleScheduledCountdown(server, remaining);
    }

    private static void handleTechCountdown(MinecraftServer server, long remaining) {
        if (remaining <= 0) {
            executeRestart(server, true);
            return;
        }
        if (remaining == lastCountdownShownSec) return;
        lastCountdownShownSec = remaining;

        Component actionBar = Component.literal(config.techActionBar.replace("{seconds}", String.valueOf(remaining)))
                .withColor(0xFEE440);
        sendActionBarToAll(server, actionBar);
    }

    private static void handleScheduledCountdown(MinecraftServer server, long remaining) {
        if (remaining <= 0) {
            executeRestart(server, false);
            return;
        }

        if (remaining <= 900 && !warned15m) {
            warned15m = true;
            String timeStr = String.format("%02d:%02d", config.scheduledHour, config.scheduledMinute);
            broadcastChat(server, Component.literal(config.scheduledWarn15m.replace("{time}", timeStr))
                    .withColor(0x00F5D4));
            playBellToAll(server);
        }

        if (remaining <= 60 && !warned1m) {
            warned1m = true;
            broadcastChat(server, Component.literal(config.scheduledWarn1m)
                    .withColor(0xFEE440));
            playBellToAll(server);
        }

        if (remaining <= 15 && !warned15s) {
            warned15s = true;
            broadcastChat(server, Component.literal(config.scheduledWarn15s)
                    .withColor(0xFF2A85));
            playBellToAll(server);
        }

        if (remaining <= 5 && remaining != lastCountdownShownSec) {
            lastCountdownShownSec = remaining;
            sendActionBarToAll(server, Component.literal(config.scheduledActionBar.replace("{seconds}", String.valueOf(remaining)))
                    .withColor(0xFEE440));
        }
    }

    /**
     * Saves all worlds and initiates server shutdown.
     *
     * <p><b>No-kick invariant:</b> Players are intentionally NOT disconnected before halt/Pelican
     * signal so the upstream proxy's restart-hold catches the backend drop cleanly.
     */
    private static void executeRestart(MinecraftServer server, boolean isTech) {
        restartTriggered = true;
        LhtrkAdminMod.LOGGER.info("Запуск безшовного перезавантаження (tech={})...", isTech);

        server.saveEverything(false, true, true);

        // Do NOT send explicit player.connection.disconnect(...) before shutdown:
        // let the proxy restart-hold catch the backend shutdown cleanly just like a panel restart!
        if (config.pelicanApiUrl != null && !config.pelicanApiUrl.isBlank()
                && config.pelicanServerId != null && !config.pelicanServerId.isBlank()
                && config.pelicanApiToken != null && !config.pelicanApiToken.isBlank()) {
            triggerPelicanRestartAsync(server);
        } else {
            server.halt(false);
        }
    }

    /**
     * Asynchronously sends {@code {"signal":"restart"}} to the configured Pelican Panel server
     * endpoint, falling back to {@code server.halt(false)} on network or HTTP error.
     */
    private static void triggerPelicanRestartAsync(MinecraftServer server) {
        try {
            String url = config.pelicanApiUrl.replaceAll("/+$", "")
                    + "/api/client/servers/" + config.pelicanServerId + "/power";
            HttpClient client = HttpClient.newBuilder()
                    .connectTimeout(Duration.ofSeconds(5))
                    .build();
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .timeout(Duration.ofSeconds(8))
                    .header("Authorization", "Bearer " + config.pelicanApiToken.trim())
                    .header("Content-Type", "application/json")
                    .header("Accept", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString("{\"signal\":\"restart\"}"))
                    .build();

            client.sendAsync(req, HttpResponse.BodyHandlers.ofString())
                    .whenComplete((resp, err) -> {
                        if (err != null || resp.statusCode() >= 400) {
                            LhtrkAdminMod.LOGGER.warn("Pelican restart API не відповів ({}), виконуємо server.halt(false)",
                                    err != null ? err.getMessage() : resp.statusCode());
                            server.execute(() -> server.halt(false));
                        }
                    });
        } catch (Exception e) {
            LhtrkAdminMod.LOGGER.warn("Помилка виклику Pelican restart API ({}), виконуємо server.halt(false)", e.getMessage());
            server.execute(() -> server.halt(false));
        }
    }

    private static void scheduleNextDailyRestart() {
        scheduleNextDailyRestart(false);
    }

    private static void scheduleNextDailyRestart(boolean forceTomorrow) {
        ZoneId zone;
        try {
            zone = ZoneId.of(config.timezone);
        } catch (Exception e) {
            zone = ZoneId.systemDefault();
        }
        ZonedDateTime now = ZonedDateTime.now(zone);
        ZonedDateTime target = now.withHour(config.scheduledHour).withMinute(config.scheduledMinute).withSecond(0).withNano(0);
        if (forceTomorrow || !target.isAfter(now.plusSeconds(30))) {
            target = target.plusDays(1);
        }
        nextScheduledEpochSec = target.toEpochSecond();
        warned15m = false;
        warned1m = false;
        warned15s = false;
    }

    private static void broadcastChat(MinecraftServer server, Component msg) {
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            player.sendSystemMessage(msg);
        }
        LhtrkAdminMod.LOGGER.info(msg.getString());
    }

    private static void sendActionBarToAll(MinecraftServer server, Component msg) {
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            ActionBarBus.set(player, ActionBarBus.CH_RESTART, ActionBarBus.PRIO_RESTART, msg, 2_500L);
        }
    }

    private static void sendTitleToAll(MinecraftServer server, Component title, Component subtitle, int fadeIn, int stay, int fadeOut) {
        var anim = new ClientboundSetTitlesAnimationPacket(fadeIn, stay, fadeOut);
        var titlePkt = new ClientboundSetTitleTextPacket(title);
        var subPkt = new ClientboundSetSubtitleTextPacket(subtitle);
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            player.connection.send(anim);
            player.connection.send(titlePkt);
            player.connection.send(subPkt);
        }
    }

    private static void playBellToAll(MinecraftServer server) {
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            player.connection.send(new ClientboundSoundPacket(
                    SoundEvents.NOTE_BLOCK_BELL,
                    SoundSource.MASTER,
                    player.getX(), player.getY(), player.getZ(),
                    0.8F, 1.0F,
                    player.level().getRandom().nextLong()
            ));
        }
    }

    private static void loadConfig(Logger logger) {
        if (configPath == null) return;
        if (!Files.exists(configPath)) {
            saveConfig(logger);
            return;
        }
        try (Reader reader = Files.newBufferedReader(configPath, StandardCharsets.UTF_8)) {
            RestartConfig loaded = GSON.fromJson(reader, RestartConfig.class);
            if (loaded != null) {
                config = loaded;
            }
        } catch (IOException | JsonParseException e) {
            logger.error("Помилка читання config/lhtrk_restart.json", e);
        }
    }

    private static void saveConfig(Logger logger) {
        LhtrkJson.writeAtomic(configPath, config, GSON, logger, "config/lhtrk_restart.json");
    }
}
