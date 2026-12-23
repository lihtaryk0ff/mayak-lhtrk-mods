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

/**
 * Shared JSON serialization and crash-safe atomic file I/O utilities for all LHTRK modules.
 *
 * <p><b>Config/Data files owned:</b> None directly; provides generic read/write helpers used by
 * module configs and state files across the workspace.
 *
 * <p><b>Cross-module callers/dependencies:</b> Leaf utility in {@code lhtrk-core} (no LHTRK
 * dependencies). Called by {@code lhtrk-access}, {@code lhtrk-admin}, {@code lhtrk-afk},
 * {@code lhtrk-milestones}, {@code lhtrk-night-skipper}, {@code lhtrk-placeholders},
 * {@code lhtrk-portals}, {@code lhtrk-profile}, and {@code lhtrk-zones}.
 *
 * <p><b>Key invariants:</b>
 * <ul>
 *   <li>All writes go through a sibling {@code .tmp} file followed by {@code ATOMIC_MOVE} (with a
 *       fallback to {@code REPLACE_EXISTING} on filesystems that do not support atomic moves) so
 *       server crashes never leave truncated/corrupt JSON files.</li>
 *   <li>HTML escaping is disabled so Ukrainian text and custom Unicode/PUA glyphs serialize verbatim.</li>
 *   <li>All I/O errors are logged via the caller's SLF4J logger rather than thrown to callers.</li>
 * </ul>
 */
public final class LhtrkJson {
    /** Pretty-printed UTF-8 Gson instance with HTML escaping disabled (default for human-edited configs). */
    public static final Gson PRETTY = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    /** Single-line compact Gson instance with HTML escaping disabled (for wire payloads or dense state). */
    public static final Gson COMPACT = new GsonBuilder().disableHtmlEscaping().create();

    private LhtrkJson() {
    }

    /**
     * Reads and deserializes a UTF-8 JSON file into {@code type}.
     *
     * @return the deserialized object, or {@code null} if the file does not exist or fails to parse.
     */
    public static <T> T read(Path path, Class<T> type, Logger logger, String label) {
        return read(path, (Type) type, logger, label);
    }

    /**
     * Reads and deserializes a UTF-8 JSON file into a generic {@link Type} (e.g. via {@code TypeToken}).
     *
     * @return the deserialized object, or {@code null} if {@code path} is null, missing, or unreadable.
     */
    public static <T> T read(Path path, Type type, Logger logger, String label) {
        if (path == null || !Files.exists(path)) return null;
        try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            return PRETTY.fromJson(reader, type);
        } catch (IOException | JsonParseException e) {
            logger.error("Помилка читання " + label, e);
            return null;
        }
    }

    /**
     * Serializes {@code data} with {@code gson} and atomically replaces {@code path}.
     * Creates missing parent directories automatically.
     */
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

    /**
     * Writes raw UTF-8 text {@code content} to {@code path} via a sibling {@code .tmp} file
     * and atomic rename. Creates missing parent directories automatically.
     */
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

    // Attempt an atomic rename first; fall back to standard replace on filesystems (e.g. some Windows/FUSE mounts)
    // that reject ATOMIC_MOVE across handles or directories.
    private static void moveAtomic(Path tmp, Path target) throws IOException {
        try {
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
