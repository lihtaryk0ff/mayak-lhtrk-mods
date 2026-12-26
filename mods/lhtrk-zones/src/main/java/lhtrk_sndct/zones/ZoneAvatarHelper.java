package lhtrk_sndct.zones;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.io.DataInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.zip.GZIPInputStream;

/**
 * Zero-circular-dependency helper that loads 20x20 GUI-pixel mini-avatars from
 * {@code config/lhtrk_profiles/<uuid>.rgb}, caches compact layered components,
 * and defines shared player specialization presets for Regions and Cooperatives.
 */
final class ZoneAvatarHelper {
    static final List<String> SPECIALIZATIONS = List.of(
            "Архітектор",
            "Будівельник",
            "Редстоунер",
            "Фермер / Ресурси",
            "Декоратор",
            "Торговець",
            "Логіст",
            "Дослідник"
    );

    private static final int SRC_SIZE = 256;
    private static final int MINI_GUI = 20;

    private record CachedMini(long mtimeMs, List<Component> layers) {}

    private static final Map<String, CachedMini> MINI_CACHE = new ConcurrentHashMap<>();
    private static final Map<String, String> NAME_TO_UUID_CACHE = new ConcurrentHashMap<>();

    private ZoneAvatarHelper() {
    }

    static void openPlayerProfile(ServerPlayer viewer, String targetName) {
        if (viewer == null || targetName == null || targetName.isBlank()) return;
        MinecraftServer server = viewer.level().getServer();
        if (server == null) return;
        String clean = targetName.trim().replaceAll("[^a-zA-Z0-9_]", "");
        if (clean.isEmpty()) return;
        server.getCommands().performPrefixedCommand(viewer.createCommandSourceStack(), "profile " + clean);
    }

    static List<Component> getMiniAvatar(Path serverDir, String uuidHint, String playerName, int fallbackAccent) {
        String uuidStr = uuidHint;
        if ((uuidStr == null || uuidStr.isBlank()) && playerName != null && !playerName.isBlank()) {
            uuidStr = resolveUuidByName(serverDir, playerName);
        }
        String cacheKey = (uuidStr != null && !uuidStr.isBlank()) ? uuidStr : ("name_" + (playerName == null ? "?" : playerName.toLowerCase(Locale.ROOT)));

        Path rgbFile = null;
        long mtime = -1L;
        if (serverDir != null && uuidStr != null && !uuidStr.isBlank()) {
            rgbFile = serverDir.resolve("config").resolve("lhtrk_profiles").resolve(uuidStr + ".rgb");
            if (Files.exists(rgbFile)) {
                try {
                    mtime = Files.getLastModifiedTime(rgbFile).toMillis();
                } catch (IOException ignored) {
                }
            }
        }

        CachedMini cached = MINI_CACHE.get(cacheKey);
        if (cached != null && cached.mtimeMs() == mtime) {
            return cached.layers();
        }

        int[] mini20 = null;
        if (rgbFile != null && mtime >= 0L) {
            mini20 = readAndDownscaleTo20(rgbFile);
        }
        if (mini20 == null) {
            mini20 = buildPlaceholder20(fallbackAccent);
        }

        List<Component> layers = buildMini20Layers(mini20);
        if (MINI_CACHE.size() > 256) {
            MINI_CACHE.clear();
        }
        MINI_CACHE.put(cacheKey, new CachedMini(mtime, layers));
        return layers;
    }

    private static String resolveUuidByName(Path serverDir, String playerName) {
        if (serverDir == null || playerName == null || playerName.isBlank()) return null;
        String lower = playerName.trim().toLowerCase(Locale.ROOT);
        String cached = NAME_TO_UUID_CACHE.get(lower);
        if (cached != null) return cached;

        Path pDir = serverDir.resolve("config").resolve("lhtrk_profiles");
        if (!Files.isDirectory(pDir)) return null;
        try (var stream = Files.list(pDir)) {
            for (Path p : stream.toList()) {
                String fn = p.getFileName().toString();
                if (!fn.endsWith(".json")) continue;
                try {
                    JsonObject obj = JsonParser.parseString(Files.readString(p, StandardCharsets.UTF_8)).getAsJsonObject();
                    if (obj.has("name") && !obj.get("name").isJsonNull()) {
                        String n = obj.get("name").getAsString();
                        String u = obj.has("uuid") && !obj.get("uuid").isJsonNull()
                                ? obj.get("uuid").getAsString()
                                : fn.substring(0, fn.length() - 5);
                        if (n != null && !n.isBlank() && u != null && !u.isBlank()) {
                            NAME_TO_UUID_CACHE.put(n.toLowerCase(Locale.ROOT), u);
                        }
                    }
                } catch (Exception ignored) {
                }
            }
        } catch (IOException ignored) {
        }
        return NAME_TO_UUID_CACHE.get(lower);
    }

    private static int[] readAndDownscaleTo20(Path rgbFile) {
        try (DataInputStream in = new DataInputStream(new GZIPInputStream(Files.newInputStream(rgbFile)))) {
            byte[] bytes = in.readAllBytes();
            int totalPx = bytes.length / 3;
            int side = (int) Math.round(Math.sqrt(totalPx));
            if (side * side != totalPx || side < 16) return null;

            int[] out = new int[MINI_GUI * MINI_GUI];
            double step = (double) side / MINI_GUI;
            for (int y = 0; y < MINI_GUI; y++) {
                int y0 = (int) Math.floor(y * step);
                int y1 = Math.min(side, Math.max(y0 + 1, (int) Math.ceil((y + 1) * step)));
                for (int x = 0; x < MINI_GUI; x++) {
                    int x0 = (int) Math.floor(x * step);
                    int x1 = Math.min(side, Math.max(x0 + 1, (int) Math.ceil((x + 1) * step)));
                    int rSum = 0, gSum = 0, bSum = 0, cnt = 0;
                    for (int yy = y0; yy < y1; yy++) {
                        int rowBase = yy * side * 3;
                        for (int xx = x0; xx < x1; xx++) {
                            int idx = rowBase + xx * 3;
                            rSum += bytes[idx] & 0xFF;
                            gSum += bytes[idx + 1] & 0xFF;
                            bSum += bytes[idx + 2] & 0xFF;
                            cnt++;
                        }
                    }
                    // Quantize to 5-bit RGB (32 levels) to keep color layers compact
                    int r = ((rSum / cnt) >> 3) << 3;
                    int g = ((gSum / cnt) >> 3) << 3;
                    int b = ((bSum / cnt) >> 3) << 3;
                    out[y * MINI_GUI + x] = (r << 16) | (g << 8) | b;
                }
            }
            return out;
        } catch (Exception e) {
            return null;
        }
    }

    private static int[] buildPlaceholder20(int accentRgb) {
        int[] out = new int[MINI_GUI * MINI_GUI];
        Arrays.fill(out, 0x20242C);
        int fg = darken(accentRgb, 0.72);
        for (int y = 0; y < MINI_GUI; y++) {
            for (int x = 0; x < MINI_GUI; x++) {
                int dx = x - 10;
                boolean head = (dx * dx + (y - 7) * (y - 7)) <= 13;
                boolean shoulders = Math.abs(dx) <= 6 && y >= 13 && y <= 18;
                if (head || shoulders) {
                    out[y * MINI_GUI + x] = fg;
                }
            }
        }
        return out;
    }

    private static List<Component> buildMini20Layers(int[] pixels) {
        Map<Integer, StringBuilder> byColor = new LinkedHashMap<>(48);
        Map<Integer, Integer> lastGxByColor = new HashMap<>(48);
        for (int gx = 0; gx < MINI_GUI; gx++) {
            for (int gy = 0; gy < MINI_GUI; gy++) {
                int rgb = pixels[gy * MINI_GUI + gx] & 0xFFFFFF;
                StringBuilder sb = byColor.get(rgb);
                int prevGx;
                if (sb == null) {
                    sb = new StringBuilder(64);
                    byColor.put(rgb, sb);
                    prevGx = 0;
                    lastGxByColor.put(rgb, 0);
                } else {
                    prevGx = lastGxByColor.get(rgb);
                }
                int dx = gx - prevGx;
                if (dx != 0) {
                    sb.append(pxShift(dx));
                    lastGxByColor.put(rgb, gx);
                }
                sb.append((char) (0xE300 + gy * 15 + 14)).append('\uE131');
            }
        }
        List<Component> layers = new ArrayList<>(byColor.size());
        for (Map.Entry<Integer, StringBuilder> e : byColor.entrySet()) {
            StringBuilder sb = e.getValue();
            int endGx = lastGxByColor.getOrDefault(e.getKey(), 0);
            if (endGx != 0) sb.append(pxShift(-endGx));
            layers.add(Component.literal(sb.toString()).setStyle(Style.EMPTY.withColor(e.getKey()).withoutShadow()));
        }
        return List.copyOf(layers);
    }

    private static int darken(int rgb, double factor) {
        int r = (int) (((rgb >> 16) & 0xFF) * factor);
        int g = (int) (((rgb >> 8) & 0xFF) * factor);
        int b = (int) ((rgb & 0xFF) * factor);
        return ((r & 0xFF) << 16) | ((g & 0xFF) << 8) | (b & 0xFF);
    }

    private static String pxShift(int px) {
        if (px == 0) return "";
        StringBuilder sb = new StringBuilder();
        if (px > 0) {
            int rem = px;
            int[] vals = {128, 64, 32, 16, 8, 4, 2, 1};
            char[] chs = {'\uE127', '\uE126', '\uE125', '\uE124', '\uE123', '\uE122', '\uE121', '\uE120'};
            for (int i = 0; i < vals.length; i++) while (rem >= vals[i]) { sb.append(chs[i]); rem -= vals[i]; }
        } else {
            int rem = -px;
            int[] vals = {256, 128, 64, 32, 16, 8, 4, 2, 1};
            char[] chs = {'\uE138', '\uE137', '\uE136', '\uE135', '\uE134', '\uE133', '\uE132', '\uE131', '\uE130'};
            for (int i = 0; i < vals.length; i++) while (rem >= vals[i]) { sb.append(chs[i]); rem -= vals[i]; }
        }
        return sb.toString();
    }
}
