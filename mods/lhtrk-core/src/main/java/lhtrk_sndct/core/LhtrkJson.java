package lhtrk_sndct.core;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import org.slf4j.Logger;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

public final class LhtrkJson {
    public static final Gson PRETTY = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    public static final Gson COMPACT = new GsonBuilder().disableHtmlEscaping().create();

    private LhtrkJson() {
    }

    public static <T> T read(Path path, Class<T> type, Logger logger, String label) {
        return read(path, (Type) type, logger, label);
    }

    public static <T> T read(Path path, Type type, Logger logger, String label) {
        if (path == null || !Files.exists(path)) return null;
        try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            return PRETTY.fromJson(reader, type);
        } catch (IOException | JsonParseException e) {
            logger.error("Помилка читання " + label, e);
            return null;
        }
    }

    public static void writeAtomic(Path path, Object data, Gson gson, Logger logger, String label) {
        if (path == null) return;
        try {
            createParent(path);
            Path tmp = path.resolveSibling(path.getFileName() + ".tmp");
            try (Writer writer = Files.newBufferedWriter(tmp, StandardCharsets.UTF_8)) {
                gson.toJson(data, writer);
            }
            moveAtomic(tmp, path);
        } catch (IOException e) {
            logger.error("Помилка запису " + label, e);
        }
    }

    public static void writeStringAtomic(Path path, String content, Logger logger, String label) {
        if (path == null) return;
        try {
            createParent(path);
            Path tmp = path.resolveSibling(path.getFileName() + ".tmp");
            Files.writeString(tmp, content, StandardCharsets.UTF_8);
            moveAtomic(tmp, path);
        } catch (IOException e) {
            logger.error("Помилка запису " + label, e);
        }
    }

    private static void createParent(Path path) throws IOException {
        Path parent = path.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
    }

    private static void moveAtomic(Path tmp, Path target) throws IOException {
        try {
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
