package lhtrk_sndct.admin;

import net.minecraft.server.MinecraftServer;
import org.slf4j.Logger;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

/**
 * Clean daily append-only audit logger for player chat and connection events.
 *
 * <p><b>Purpose:</b> Writes human-readable daily logs separating chat/whisper/join/leave activity
 * from the noisy main {@code latest.log}, using the {@code Europe/Kyiv} timezone for both file
 * rotation ({@code YYYY-MM-DD.log}) and per-line timestamps ({@code HH:mm:ss}).
 *
 * <p><b>Owned files:</b> {@code logs/chat/YYYY-MM-DD.log} (created on demand, appended in UTF-8).
 *
 * <p><b>Cross-module callers/dependencies:</b> Initialized and fed by {@link LhtrkAdminMod} from
 * Fabric's {@code CHAT_MESSAGE}, {@code COMMAND_MESSAGE}, {@code JOIN}, and {@code DISCONNECT}
 * events.
 *
 * <p><b>Key invariants:</b>
 * <ul>
 *   <li>All appends are synchronized and strip CR/LF characters ({@link #sanitizeLine}) so a
 *       player message can never forge fake multi-line log entries.</li>
 *   <li>I/O errors are logged as warnings and never propagate to disrupt chat or connection handling.</li>
 * </ul>
 */
public final class ChatLogger {
    private static final ZoneId ZONE = ZoneId.of("Europe/Kyiv");
    private static final DateTimeFormatter FILE_DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd").withZone(ZONE);
    private static final DateTimeFormatter LINE_TIME = DateTimeFormatter.ofPattern("HH:mm:ss").withZone(ZONE);

    private static Path chatLogDir;
    private static Logger logger;

    private ChatLogger() {
    }

    public static synchronized void init(MinecraftServer server, Logger log) {
        logger = log;
        chatLogDir = server.getServerDirectory().resolve("logs").resolve("chat");
        try {
            Files.createDirectories(chatLogDir);
        } catch (IOException e) {
            if (logger != null) {
                logger.warn("Не вдалося створити папку logs/chat: {}", e.getMessage());
            }
        }
    }

    public static void logChat(String playerName, String message) {
        append("CHAT", playerName + ": " + sanitizeLine(message));
    }

    public static void logCommandMessage(String senderName, String message) {
        append("MSG", senderName + ": " + sanitizeLine(message));
    }

    public static void logJoin(String playerName) {
        append("JOIN", "+ " + playerName);
    }

    public static void logLeave(String playerName) {
        append("LEAVE", "- " + playerName);
    }

    private static synchronized void append(String tag, String body) {
        if (chatLogDir == null) return;
        Instant now = Instant.now();
        String fileName = FILE_DATE.format(now) + ".log";
        String line = "[" + LINE_TIME.format(now) + "] [" + tag + "] " + body + System.lineSeparator();
        try {
            Files.createDirectories(chatLogDir);
            Files.writeString(
                    chatLogDir.resolve(fileName),
                    line,
                    StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.APPEND
            );
        } catch (IOException e) {
            if (logger != null) {
                logger.warn("Не вдалося записати в logs/chat/{}: {}", fileName, e.getMessage());
            }
        }
    }

    private static String sanitizeLine(String raw) {
        if (raw == null) return "";
        return raw.replace('\r', ' ').replace('\n', ' ').trim();
    }
}
