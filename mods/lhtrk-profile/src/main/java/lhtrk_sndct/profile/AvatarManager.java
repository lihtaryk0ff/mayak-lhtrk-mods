package lhtrk_sndct.profile;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.authlib.GameProfile;
import com.mojang.authlib.properties.Property;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.server.level.ServerPlayer;

import javax.imageio.ImageIO;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Asynchronous avatar fetcher, median-cut quantizer, and PUA-glyph renderer for {@code lhtrk-profile}.
 *
 * <p>Key design &amp; invariants:
 * <ul>
 *   <li><b>External RGB storage:</b> Full 256&times;256 RGB source pixels ({@value #SIZE}&times;{@value #SIZE})
 *       are persisted outside profile JSON in gzip-compressed {@code config/lhtrk_profiles/<uuid>.rgb}
 *       via {@link ProfileStorage#saveAvatarPixels}. Older 16&times;16 / 64&times;64 profiles are
 *       seamlessly upscaled on read and upgraded asynchronously.</li>
 *   <li><b>2&times;2 PUA bitmap quantization &amp; quad cap:</b> Full profile avatars are box-averaged
 *       to {@value #GUI_SIZE}&times;{@value #GUI_SIZE} GUI pixels and median-cut quantized to at most
 *       {@value #MAX_PALETTE_COLORS} colors. Each pixel is emitted as a solid PUA bitmap cell
 *       ({@code U+E300 + row*15 + 14}, mask 15 of the 2&times;2 sub-pixel glyph grid) followed by
 *       negative advance {@code U+E131} so every color layer has net horizontal width 0 px and stays
 *       well below OpenGL's 65,536 uint16 vertex index limit.</li>
 *   <li><b>Mini-avatars:</b> Wall comments store a 64&times;64 Base64 RGB snapshot (~12 KB) rendered
 *       as 20&times;20 GUI-pixel layers (48-color median cut) in {@link #MINI_LAYER_CACHE}.</li>
 *   <li><b>SSRF guard ({@link #downloadImageSafe}):</b> Allows only {@code https://} URLs (plus
 *       {@code http://textures.minecraft.net} for Mojang skins), rejects control/whitespace chars,
 *       resolves all DNS records and blocks loopback, link-local, site-local, multicast, IPv6 ULA
 *       ({@code fc00::/7}), and IPv4 CGNAT ({@code 100.64.0.0/10}), manually follows at most 3
 *       redirects with re-validation on every hop, and caps downloads at 5 MB with 5 s timeouts.</li>
 * </ul>
 */
public final class AvatarManager {
    public static final int SIZE = 256;          // 256x256 stored HD source pixels
    public static final int GUI_SIZE = 112;      // 112x112 GUI px -> 100% flush inside all 5 ornate avatar frames (22..133, 16..127)!
    public static final int GUI_Y_OFFSET = 9;    // gy=9..120 -> y_card = 16..127 (0px gap, cleanly above nickname!)
    private static final int MAX_PALETTE_COLORS = 128;
    private static final int MAX_DOWNLOAD_BYTES = 5 * 1024 * 1024; // 5 MB

    private record CachedLayers(int pixelsHash, List<Component> layers) {}
    private static final Map<String, CachedLayers> LAYER_CACHE = new ConcurrentHashMap<>();
    private static final Map<String, CachedLayers> MINI_LAYER_CACHE = new ConcurrentHashMap<>();

    private AvatarManager() {
    }

    /**
     * Ensures the player's 256x256 avatar is populated (either from custom avatarUrl
     * or from their Minecraft skin face+hat / mc-heads 256x256 fallback), seamlessly
     * upgrading any older 16x16 or 64x64 cached profiles automatically.
     */
    public static void ensureSkinAvatarAsync(ProfileStorage.ProfileData data, ServerPlayer online) {
        if (data.avatarPixels != null && data.avatarPixels.size() == SIZE * SIZE) {
            return;
        }
        if (data.avatarUrl != null && !data.avatarUrl.isBlank()) {
            String customUrl = data.avatarUrl;
            CompletableFuture.runAsync(() -> {
                try {
                    BufferedImage img = downloadImageSafe(customUrl);
                    if (img != null && img.getWidth() >= 4 && img.getHeight() >= 4) {
                        List<Integer> pixels = downscaleSquareTo256(img);
                        synchronized (ProfileStorage.class) {
                            data.avatarPixels = pixels;
                            LAYER_CACHE.remove(data.uuid);
                            ProfileStorage.saveAvatarPixels(data);
                            ProfileStorage.save(data);
                        }
                    }
                } catch (Exception ignored) {
                }
            });
            return;
        }

        String skinUrl = online != null ? extractSkinUrl(online.getGameProfile()) : null;
        String name = data.name;
        CompletableFuture.runAsync(() -> {
            try {
                List<Integer> pixels = null;
                if (skinUrl != null) {
                    BufferedImage skin = downloadImageSafe(skinUrl);
                    if (skin != null) {
                        pixels = extractFace256FromSkin(skin);
                    }
                }
                if (pixels == null && name != null && !name.isBlank()) {
                    BufferedImage head = downloadImageSafe("https://mc-heads.net/avatar/" + name + "/256");
                    if (head != null) {
                        pixels = downscaleSquareTo256(head);
                    }
                }
                if (pixels != null && pixels.size() == SIZE * SIZE) {
                    synchronized (ProfileStorage.class) {
                        if (data.avatarUrl == null || data.avatarUrl.isBlank()) {
                            data.avatarPixels = pixels;
                            LAYER_CACHE.remove(data.uuid);
                            ProfileStorage.saveAvatarPixels(data);
                            ProfileStorage.save(data);
                        }
                    }
                }
            } catch (Exception ignored) {
            }
        });
    }

    /**
     * Asynchronously downloads, center-crops, super-samples to 256&times;256, and saves a custom
     * avatar from an {@code https://} URL (or clears it back to the player's Minecraft skin when
     * {@code rawUrl} is blank, {@code "clear"}, or {@code "reset"}).
     */
    public static void setCustomAvatarFromUrlAsync(ProfileStorage.ProfileData data, String rawUrl, Runnable onSuccess, java.util.function.Consumer<String> onError) {
        if (rawUrl == null || rawUrl.isBlank() || rawUrl.equalsIgnoreCase("clear") || rawUrl.equalsIgnoreCase("reset")) {
            data.avatarUrl = "";
            data.avatarPixels = new ArrayList<>();
            LAYER_CACHE.remove(data.uuid);
            ProfileStorage.deleteAvatarPixels(data);
            ProfileStorage.save(data);
            onSuccess.run();
            return;
        }
        String url = rawUrl.trim();
        if (!url.startsWith("https://")) {
            onError.accept("Дозволені лише прямі посилання https:// на PNG або JPG картинку.");
            return;
        }
        CompletableFuture.runAsync(() -> {
            try {
                BufferedImage img = downloadImageSafe(url);
                if (img == null || img.getWidth() < 4 || img.getHeight() < 4) {
                    onError.accept("Не вдалося завантажити картинку за посиланням (перевір, що це прямий лінк на .png / .jpg).");
                    return;
                }
                List<Integer> pixels = downscaleSquareTo256(img);
                synchronized (ProfileStorage.class) {
                    data.avatarUrl = url;
                    data.avatarPixels = pixels;
                    LAYER_CACHE.remove(data.uuid);
                    ProfileStorage.saveAvatarPixels(data);
                    ProfileStorage.save(data);
                }
                onSuccess.run();
            } catch (Exception e) {
                onError.accept("Помилка завантаження картинки: " + e.getMessage());
            }
        });
    }

    /**
     * Returns pre-compiled & cached 108x108 GUI px Component layers (each net width = 0px!),
     * box-averaging 256x256 -> 108x108 with 128 smooth colors (zero dithering grain!) and capping
     * total quads strictly at 11,664 (46,656 vertices << 65,536 uint16 OpenGL index limit -> zero diagonal streaks!).
     */
    public static List<Component> getOrBuildAvatarLayers(ProfileStorage.ProfileData data, int accentRgb) {
        int[] pixels = getPixelsOrPlaceholder(data, accentRgb);
        int hash = Arrays.hashCode(pixels) ^ 0x108108;
        String cacheKey = data.uuid != null ? data.uuid : "tmp";
        CachedLayers cached = LAYER_CACHE.get(cacheKey);
        if (cached != null && cached.pixelsHash() == hash) {
            return cached.layers();
        }

        // Smooth area-averaged 256x256 -> 108x108 downsample + 128-color median cut (zero noisy artifacts!)
        int[] raw108 = new int[GUI_SIZE * GUI_SIZE];
        double step = (double) SIZE / GUI_SIZE;
        for (int gy = 0; gy < GUI_SIZE; gy++) {
            int y0 = (int) Math.floor(gy * step);
            int y1 = Math.min(SIZE, Math.max(y0 + 1, (int) Math.ceil((gy + 1) * step)));
            for (int gx = 0; gx < GUI_SIZE; gx++) {
                int x0 = (int) Math.floor(gx * step);
                int x1 = Math.min(SIZE, Math.max(x0 + 1, (int) Math.ceil((gx + 1) * step)));
                int rSum = 0, gSum = 0, bSum = 0, cnt = 0;
                for (int py = y0; py < y1; py++) {
                    for (int px = x0; px < x1; px++) {
                        int c = pixels[py * SIZE + px];
                        rSum += (c >> 16) & 0xFF;
                        gSum += (c >> 8) & 0xFF;
                        bSum += c & 0xFF;
                        cnt++;
                    }
                }
                raw108[gy * GUI_SIZE + gx] = (((rSum / cnt) & 0xFF) << 16) | (((gSum / cnt) & 0xFF) << 8) | ((bSum / cnt) & 0xFF);
            }
        }
        List<Integer> q108 = quantizeMedianCut(raw108, MAX_PALETTE_COLORS);

        Map<Integer, StringBuilder> byColor = new LinkedHashMap<>(MAX_PALETTE_COLORS);
        Map<Integer, Integer> lastGxByColor = new HashMap<>(MAX_PALETTE_COLORS);
        List<Component> layers = new ArrayList<>(MAX_PALETTE_COLORS + 8);

        for (int gx = 0; gx < GUI_SIZE; gx++) {
            for (int gy = 0; gy < GUI_SIZE; gy++) {
                int rgb = q108.get(gy * GUI_SIZE + gx) & 0xFFFFFF;
                StringBuilder sb = byColor.get(rgb);
                int prevGx;
                if (sb == null) {
                    sb = new StringBuilder(128);
                    byColor.put(rgb, sb);
                    prevGx = 0;
                    lastGxByColor.put(rgb, 0);
                } else {
                    prevGx = lastGxByColor.get(rgb);
                }

                if (sb.length() >= 4000) {
                    if (prevGx != 0) {
                        sb.append(pxShift(-prevGx));
                    }
                    layers.add(Component.literal(sb.toString()).setStyle(Style.EMPTY.withColor(rgb).withoutShadow()));
                    sb.setLength(0);
                    prevGx = 0;
                    lastGxByColor.put(rgb, 0);
                }

                int dx = gx - prevGx;
                if (dx != 0) {
                    sb.append(pxShift(dx));
                    lastGxByColor.put(rgb, gx);
                }
                int glyphRow = GUI_Y_OFFSET + gy;
                // mask 15 (index 14) = solid crisp 1x1 GUI pixel cell, 1 quad per cell!
                sb.append((char) (0xE300 + glyphRow * 15 + 14)).append('\uE131');
            }
        }

        for (Map.Entry<Integer, StringBuilder> e : byColor.entrySet()) {
            int rgb = e.getKey();
            StringBuilder sb = e.getValue();
            if (sb.length() == 0) continue;
            int endGx = lastGxByColor.getOrDefault(rgb, 0);
            if (endGx != 0) {
                sb.append(pxShift(-endGx));
            }
            layers.add(Component.literal(sb.toString()).setStyle(Style.EMPTY.withColor(rgb).withoutShadow()));
        }

        List<Component> immutable = List.copyOf(layers);
        if (LAYER_CACHE.size() > 256) {
            LAYER_CACHE.clear();
        }
        LAYER_CACHE.put(cacheKey, new CachedLayers(hash, immutable));
        return immutable;
    }

    /**
     * Captures a 64x64 RGB snapshot of a player's current avatar (Base64-encoded 12 KB)
     * to store permanently alongside their wall comment.
     */
    public static String snapshotAvatar64Base64(ProfileStorage.ProfileData authorProfile) {
        int[] src256 = getPixelsOrPlaceholder(authorProfile, 0xEF7FAA);
        byte[] rgb64 = new byte[64 * 64 * 3];
        int idx = 0;
        for (int y = 0; y < 64; y++) {
            for (int x = 0; x < 64; x++) {
                int rSum = 0, gSum = 0, bSum = 0;
                for (int dy = 0; dy < 4; dy++) {
                    for (int dx = 0; dx < 4; dx++) {
                        int c = src256[(y * 4 + dy) * SIZE + (x * 4 + dx)];
                        rSum += (c >> 16) & 0xFF;
                        gSum += (c >> 8) & 0xFF;
                        bSum += c & 0xFF;
                    }
                }
                rgb64[idx++] = (byte) (rSum / 16);
                rgb64[idx++] = (byte) (gSum / 16);
                rgb64[idx++] = (byte) (bSum / 16);
            }
        }
        return Base64.getEncoder().encodeToString(rgb64);
    }

    /**
     * Renders a 20x20 GUI px (40x40 physical sub-pixels via 2x2 bitmasks) mini-avatar
     * for a wall comment author from its stored 64x64 snapshot (or falls back to the author's profile).
     */
    public static List<Component> getOrBuildWallMiniAvatarLayers(ProfileStorage.WallComment comment, int fallbackAccent) {
        return getOrBuildMiniAvatarFromB64OrUuid(comment.authorAvatar64, comment.authorUuid, "w_" + comment.timestampMs, fallbackAccent);
    }

    /**
     * Builds (or retrieves from {@link #MINI_LAYER_CACHE}) 20&times;20 GUI-pixel mini-avatar layers
     * directly from a player's current 256&times;256 profile avatar.
     */
    public static List<Component> getOrBuildProfileMiniAvatarLayers(ProfileStorage.ProfileData profile, int fallbackAccent) {
        if (profile == null) return List.of();
        int[] full = getPixelsOrPlaceholder(profile, fallbackAccent);
        int[] src64 = new int[64 * 64];
        for (int y = 0; y < 64; y++) {
            for (int x = 0; x < 64; x++) {
                src64[y * 64 + x] = full[(y * 4 + 1) * SIZE + (x * 4 + 1)] & 0xFFFFFF;
            }
        }
        return buildMini20Layers(src64, "p_" + profile.uuid);
    }

    /**
     * Decodes a Base64 64&times;64 RGB snapshot if present, falling back to the author's live
     * profile avatar or a darkened accent placeholder, and returns cached 20&times;20 mini-avatar layers.
     */
    public static List<Component> getOrBuildMiniAvatarFromB64OrUuid(String b64, String uuidStr, String cacheSuffix, int fallbackAccent) {
        int[] src64 = decodeSnapshot64(b64);
        if (src64 == null && uuidStr != null && !uuidStr.isEmpty()) {
            try {
                ProfileStorage.ProfileData authorData = ProfileStorage.findByUuid(java.util.UUID.fromString(uuidStr));
                if (authorData != null) {
                    int[] full = getPixelsOrPlaceholder(authorData, fallbackAccent);
                    src64 = new int[64 * 64];
                    for (int y = 0; y < 64; y++) {
                        for (int x = 0; x < 64; x++) {
                            src64[y * 64 + x] = full[(y * 4 + 1) * SIZE + (x * 4 + 1)] & 0xFFFFFF;
                        }
                    }
                }
            } catch (Exception ignored) {
            }
        }
        if (src64 == null) {
            src64 = new int[64 * 64];
            Arrays.fill(src64, darken(fallbackAccent, 0.45));
        }
        return buildMini20Layers(src64, (uuidStr != null ? uuidStr : "m") + "_" + cacheSuffix);
    }

    private static List<Component> buildMini20Layers(int[] src64, String key) {
        int hash = Arrays.hashCode(src64) ^ 0x2020;
        CachedLayers cached = MINI_LAYER_CACHE.get(key);
        if (cached != null && cached.pixelsHash() == hash) {
            return cached.layers();
        }

        // Crisp 20x20 GUI px (400 quads max, smooth 48-color area average -> zero noisy artifacts!)
        final int miniGui = 20;
        int[] raw20 = new int[miniGui * miniGui];
        double step = 64.0 / miniGui;
        for (int y = 0; y < miniGui; y++) {
            int y0 = (int) Math.floor(y * step);
            int y1 = Math.min(64, Math.max(y0 + 1, (int) Math.ceil((y + 1) * step)));
            for (int x = 0; x < miniGui; x++) {
                int x0 = (int) Math.floor(x * step);
                int x1 = Math.min(64, Math.max(x0 + 1, (int) Math.ceil((x + 1) * step)));
                int rSum = 0, gSum = 0, bSum = 0, cnt = 0;
                for (int yy = y0; yy < y1; yy++) {
                    for (int xx = x0; xx < x1; xx++) {
                        int c = src64[yy * 64 + xx];
                        rSum += (c >> 16) & 0xFF;
                        gSum += (c >> 8) & 0xFF;
                        bSum += c & 0xFF;
                        cnt++;
                    }
                }
                raw20[y * miniGui + x] = (((rSum / cnt) & 0xFF) << 16) | (((gSum / cnt) & 0xFF) << 8) | ((bSum / cnt) & 0xFF);
            }
        }
        List<Integer> qList = quantizeMedianCut(raw20, 48);

        Map<Integer, StringBuilder> byColor = new LinkedHashMap<>(48);
        Map<Integer, Integer> lastGxByColor = new HashMap<>(48);
        for (int gx = 0; gx < miniGui; gx++) {
            for (int gy = 0; gy < miniGui; gy++) {
                int rgb = qList.get(gy * miniGui + gx) & 0xFFFFFF;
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
        List<Component> immutable = List.copyOf(layers);
        if (MINI_LAYER_CACHE.size() > 512) {
            MINI_LAYER_CACHE.clear();
        }
        MINI_LAYER_CACHE.put(key, new CachedLayers(hash, immutable));
        return immutable;
    }

    private static int[] decodeSnapshot64(String b64) {
        if (b64 == null || b64.isEmpty()) return null;
        try {
            byte[] bytes = Base64.getDecoder().decode(b64);
            if (bytes.length != 64 * 64 * 3) return null;
            int[] out = new int[64 * 64];
            for (int i = 0, j = 0; i < out.length; i++, j += 3) {
                out[i] = ((bytes[j] & 0xFF) << 16) | ((bytes[j + 1] & 0xFF) << 8) | (bytes[j + 2] & 0xFF);
            }
            return out;
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * Encodes a horizontal cursor shift in GUI pixels using the custom PUA advance-space glyphs
     * ({@code U+E120..U+E127} for +1..+128 px; {@code U+E130..U+E138} for -1..-256 px).
     */
    private static String pxShift(int px) {
        if (px == 0) return "";
        StringBuilder sb = new StringBuilder();
        if (px > 0) {
            int rem = px;
            int[] vals = {128, 64, 32, 16, 8, 4, 2, 1};
            char[] chs = {'\uE127', '\uE126', '\uE125', '\uE124', '\uE123', '\uE122', '\uE121', '\uE120'};
            for (int i = 0; i < vals.length; i++) {
                while (rem >= vals[i]) {
                    sb.append(chs[i]);
                    rem -= vals[i];
                }
            }
        } else {
            int rem = -px;
            int[] vals = {256, 128, 64, 32, 16, 8, 4, 2, 1};
            char[] chs = {'\uE138', '\uE137', '\uE136', '\uE135', '\uE134', '\uE133', '\uE132', '\uE131', '\uE130'};
            for (int i = 0; i < vals.length; i++) {
                while (rem >= vals[i]) {
                    sb.append(chs[i]);
                    rem -= vals[i];
                }
            }
        }
        return sb.toString();
    }

    /**
     * Returns the player's 256&times;256 RGB pixel buffer, seamlessly upscaling legacy 64&times;64
     * or 16&times;16 buffers if present, or synthesizing a silhouette placeholder tinted with {@code accentRgb}.
     */
    public static int[] getPixelsOrPlaceholder(ProfileStorage.ProfileData data, int accentRgb) {
        int[] out = new int[SIZE * SIZE];
        if (data.avatarPixels != null && data.avatarPixels.size() == SIZE * SIZE) {
            for (int i = 0; i < SIZE * SIZE; i++) {
                Integer v = data.avatarPixels.get(i);
                out[i] = v != null ? (v & 0xFFFFFF) : 0x1A1C20;
            }
            return out;
        }
        // Seamless nearest-neighbor upscale if old 64x64 (4096) or 16x16 (256) data is momentarily present during upgrade
        if (data.avatarPixels != null && (data.avatarPixels.size() == 4096 || data.avatarPixels.size() == 256)) {
            int oldSide = data.avatarPixels.size() == 4096 ? 64 : 16;
            int factor = SIZE / oldSide;
            for (int y = 0; y < SIZE; y++) {
                int sy = y / factor;
                for (int x = 0; x < SIZE; x++) {
                    int sx = x / factor;
                    Integer v = data.avatarPixels.get(sy * oldSide + sx);
                    out[y * SIZE + x] = v != null ? (v & 0xFFFFFF) : 0x1A1C20;
                }
            }
            return out;
        }
        int fg = darken(accentRgb, 0.72);
        for (int y = 0; y < SIZE; y++) {
            for (int x = 0; x < SIZE; x++) {
                int dx = x - 128;
                int dyHead = y - 92;
                boolean head = (dx * dx + dyHead * dyHead) <= 44 * 44;
                boolean shoulders = Math.abs(dx) <= 76 && y >= 156 && y <= 226 && ((dx * dx) / 5776.0 + Math.pow((y - 226) / 72.0, 2) <= 1.05);
                out[y * SIZE + x] = (head || shoulders) ? fg : 0x1F2228;
            }
        }
        return out;
    }

    private static int darken(int rgb, double factor) {
        int r = (int) (((rgb >> 16) & 0xFF) * factor);
        int g = (int) (((rgb >> 8) & 0xFF) * factor);
        int b = (int) ((rgb & 0xFF) * factor);
        return ((r & 0xFF) << 16) | ((g & 0xFF) << 8) | (b & 0xFF);
    }

    private static String extractSkinUrl(GameProfile profile) {
        try {
            Collection<Property> textures = profile.properties().get("textures");
            if (textures == null || textures.isEmpty()) return null;
            Property prop = textures.iterator().next();
            String jsonStr = new String(Base64.getDecoder().decode(prop.value()), StandardCharsets.UTF_8);
            JsonObject root = JsonParser.parseString(jsonStr).getAsJsonObject();
            JsonObject texObj = root.getAsJsonObject("textures");
            if (texObj != null && texObj.has("SKIN")) {
                return texObj.getAsJsonObject("SKIN").get("url").getAsString();
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private static List<Integer> extractFace256FromSkin(BufferedImage skin) {
        int w = skin.getWidth();
        int scale = Math.max(1, w / 64);
        int faceSize = 8 * scale;
        BufferedImage composited = new BufferedImage(faceSize, faceSize, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = composited.createGraphics();
        g.drawImage(skin, 0, 0, faceSize, faceSize, 8 * scale, 8 * scale, 16 * scale, 16 * scale, null);
        if (skin.getWidth() >= 48 * scale && skin.getHeight() >= 16 * scale) {
            g.drawImage(skin, 0, 0, faceSize, faceSize, 40 * scale, 8 * scale, 48 * scale, 16 * scale, null);
        }
        g.dispose();

        BufferedImage out256 = new BufferedImage(SIZE, SIZE, BufferedImage.TYPE_INT_RGB);
        Graphics2D g2 = out256.createGraphics();
        g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION,
                faceSize <= SIZE ? RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR : RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        g2.drawImage(composited, 0, 0, SIZE, SIZE, null);
        g2.dispose();

        int[] raw = new int[SIZE * SIZE];
        for (int y = 0; y < SIZE; y++) {
            for (int x = 0; x < SIZE; x++) {
                raw[y * SIZE + x] = out256.getRGB(x, y) & 0xFFFFFF;
            }
        }
        return quantizeMedianCut(raw, MAX_PALETTE_COLORS);
    }

    private static List<Integer> downscaleSquareTo256(BufferedImage src) {
        int sw = src.getWidth();
        int sh = src.getHeight();
        int side = Math.min(sw, sh);
        int ox = (sw - side) / 2;
        int oy = (sh - side) / 2;

        // 2x super-sampled (512x512 -> 256x256 box average) downscaling for razor-sharp 256x256 photos!
        int superSize = side <= SIZE ? SIZE : (SIZE * 2); // 512x512
        BufferedImage mid = new BufferedImage(superSize, superSize, BufferedImage.TYPE_INT_ARGB);
        Graphics2D gm = mid.createGraphics();
        gm.setColor(new java.awt.Color(26, 28, 32));
        gm.fillRect(0, 0, superSize, superSize);
        gm.setRenderingHint(RenderingHints.KEY_INTERPOLATION,
                side <= 32 ? RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR : RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        gm.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        gm.drawImage(src, 0, 0, superSize, superSize, ox, oy, ox + side, oy + side, null);
        gm.dispose();

        int[] raw = new int[SIZE * SIZE];
        int factor = superSize / SIZE; // 1 or 2
        int cnt = factor * factor;
        for (int py = 0; py < SIZE; py++) {
            for (int px = 0; px < SIZE; px++) {
                int rSum = 0, gSum = 0, bSum = 0;
                for (int dy = 0; dy < factor; dy++) {
                    for (int dx = 0; dx < factor; dx++) {
                        int argb = mid.getRGB(px * factor + dx, py * factor + dy);
                        rSum += (argb >> 16) & 0xFF;
                        gSum += (argb >> 8) & 0xFF;
                        bSum += argb & 0xFF;
                    }
                }
                raw[py * SIZE + px] = (((rSum / cnt) & 0xFF) << 16) | (((gSum / cnt) & 0xFF) << 8) | ((bSum / cnt) & 0xFF);
            }
        }
        return quantizeMedianCut(raw, MAX_PALETTE_COLORS);
    }

    /**
     * Runs median-cut color quantization on an RGB pixel array, splitting the highest-score
     * {@link ColorBox} until {@code maxColors} buckets are formed and mapping each pixel to its bucket mean.
     */
    private static List<Integer> quantizeMedianCut(int[] pixels, int maxColors) {
        List<int[]> pts = new ArrayList<>(pixels.length);
        for (int i = 0; i < pixels.length; i++) {
            int c = pixels[i];
            pts.add(new int[]{(c >> 16) & 0xFF, (c >> 8) & 0xFF, c & 0xFF, i});
        }

        PriorityQueue<ColorBox> pq = new PriorityQueue<>(Comparator.comparingInt(ColorBox::score).reversed());
        pq.add(new ColorBox(pts));

        List<ColorBox> finalBoxes = new ArrayList<>();
        while (!pq.isEmpty() && (pq.size() + finalBoxes.size()) < maxColors) {
            ColorBox box = pq.poll();
            if (!box.canSplit()) {
                finalBoxes.add(box);
                continue;
            }
            ColorBox[] split = box.split();
            pq.add(split[0]);
            pq.add(split[1]);
        }
        finalBoxes.addAll(pq);

        int[] quantized = new int[pixels.length];
        for (ColorBox box : finalBoxes) {
            int avgRgb = box.averageRgb();
            for (int[] p : box.points) {
                quantized[p[3]] = avgRgb;
            }
        }

        List<Integer> out = new ArrayList<>(pixels.length);
        for (int rgb : quantized) {
            out.add(rgb);
        }
        return out;
    }

    private static final class ColorBox {
        final List<int[]> points;
        int minR = 255, maxR = 0, minG = 255, maxG = 0, minB = 255, maxB = 0;

        ColorBox(List<int[]> points) {
            this.points = points;
            for (int[] p : points) {
                if (p[0] < minR) minR = p[0];
                if (p[0] > maxR) maxR = p[0];
                if (p[1] < minG) minG = p[1];
                if (p[1] > maxG) maxG = p[1];
                if (p[2] < minB) minB = p[2];
                if (p[2] > maxB) maxB = p[2];
            }
        }

        int rangeR() { return maxR - minR; }
        int rangeG() { return maxG - minG; }
        int rangeB() { return maxB - minB; }
        int maxRange() { return Math.max(rangeR(), Math.max(rangeG(), rangeB())); }
        boolean canSplit() { return points.size() > 1 && maxRange() > 0; }
        int score() { return canSplit() ? (maxRange() * (int) Math.sqrt(points.size())) : 0; }

        ColorBox[] split() {
            int ch = (rangeG() >= rangeR() && rangeG() >= rangeB()) ? 1 : (rangeR() >= rangeB() ? 0 : 2);
            points.sort(Comparator.comparingInt(a -> a[ch]));
            int mid = points.size() / 2;
            return new ColorBox[]{
                    new ColorBox(new ArrayList<>(points.subList(0, mid))),
                    new ColorBox(new ArrayList<>(points.subList(mid, points.size())))
            };
        }

        int averageRgb() {
            long r = 0, g = 0, b = 0;
            for (int[] p : points) {
                r += p[0];
                g += p[1];
                b += p[2];
            }
            int n = Math.max(1, points.size());
            return (((int) (r / n) & 0xFF) << 16) | (((int) (g / n) & 0xFF) << 8) | ((int) (b / n) & 0xFF);
        }
    }

    /**
     * SSRF-hardened HTTP image downloader.
     *
     * <p>Enforces scheme allow-list ({@code https://}, plus {@code http://textures.minecraft.net}),
     * validates every resolved IP via {@link #isSafeRemoteAddress} on the initial URL and up to 3
     * manual redirects, applies 5 s connect/read timeouts, and caps payload size at {@value #MAX_DOWNLOAD_BYTES} bytes.
     */
    private static BufferedImage downloadImageSafe(String urlStr) throws Exception {
        if (urlStr == null) return null;
        String candidate = urlStr.trim();
        if (candidate.isEmpty()) return null;
        for (int i = 0; i < candidate.length(); i++) {
            char c = candidate.charAt(i);
            if (Character.isWhitespace(c) || Character.isISOControl(c)) {
                return null;
            }
        }

        int redirects = 0;
        while (true) {
            URI uri;
            try {
                uri = URI.create(candidate);
            } catch (IllegalArgumentException e) {
                return null;
            }

            String scheme = uri.getScheme();
            String host = uri.getHost();
            if (scheme == null || host == null || host.isBlank()) return null;
            boolean https = scheme.equalsIgnoreCase("https");
            boolean allowedHttp = scheme.equalsIgnoreCase("http") && host.equalsIgnoreCase("textures.minecraft.net");
            if (!https && !allowedHttp) return null;

            InetAddress[] addrs = InetAddress.getAllByName(host);
            if (addrs.length == 0) return null;
            for (InetAddress addr : addrs) {
                if (!isSafeRemoteAddress(addr)) return null;
            }

            HttpURLConnection conn = (HttpURLConnection) uri.toURL().openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(5000);
            conn.setReadTimeout(5000);
            conn.setRequestProperty("User-Agent", "MayakProfileAvatar/2.0");
            try {
                int code = conn.getResponseCode();
                if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                    String location = conn.getHeaderField("Location");
                    if (location == null || location.isBlank()) return null;
                    if (++redirects > 3) return null;
                    candidate = uri.resolve(location.trim()).toString();
                    if (candidate.chars().anyMatch(ch -> Character.isWhitespace(ch) || Character.isISOControl(ch))) {
                        return null;
                    }
                    continue;
                }
                if (code != 200) return null;
                try (InputStream in = conn.getInputStream()) {
                    byte[] bytes = in.readNBytes(MAX_DOWNLOAD_BYTES + 1);
                    if (bytes.length > MAX_DOWNLOAD_BYTES) return null;
                    return ImageIO.read(new ByteArrayInputStream(bytes));
                }
            } finally {
                conn.disconnect();
            }
        }
    }

    /**
     * Rejects non-public/internal IP ranges (loopback, wildcard, link-local, site-local/RFC1918,
     * multicast, IPv6 ULA {@code fc00::/7}, and IPv4 CGNAT {@code 100.64.0.0/10}) to prevent SSRF.
     */
    private static boolean isSafeRemoteAddress(InetAddress addr) {
        if (addr.isLoopbackAddress() || addr.isAnyLocalAddress() || addr.isLinkLocalAddress()
                || addr.isSiteLocalAddress() || addr.isMulticastAddress()) {
            return false;
        }
        byte[] b = addr.getAddress();
        if (b.length == 16 && (b[0] & 0xFE) == 0xFC) {
            return false; // IPv6 ULA fc00::/7
        }
        if (b.length == 4 && (b[0] & 0xFF) == 100 && (b[1] & 0xC0) == 64) {
            return false; // IPv4 CGNAT 100.64.0.0/10
        }
        return true;
    }
}
