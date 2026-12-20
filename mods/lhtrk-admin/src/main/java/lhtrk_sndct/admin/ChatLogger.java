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
 * Clean daily append-only chat log under logs/chat/YYYY-MM-DD.log (Europe/Kyiv timezone).
 * Captures public chat, command whispers (/msg, /tell, /me, /say), and join/leave markers.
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
