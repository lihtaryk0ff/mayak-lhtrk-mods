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

public final class AvatarManager {
    public static final int SIZE = 256;          // 256x256 true HD pixels!
    public static final int GUI_SIZE = 128;      // 128x128 GUI px (2x2 sub-pixels per GUI px)
    private static final int MAX_PALETTE_COLORS = 96;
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
                            ProfileStorage.save(data);
                        }
                    }
                }
            } catch (Exception ignored) {
            }
        });
    }

    public static void setCustomAvatarFromUrlAsync(ProfileStorage.ProfileData data, String rawUrl, Runnable onSuccess, java.util.function.Consumer<String> onError) {
        if (rawUrl == null || rawUrl.isBlank() || rawUrl.equalsIgnoreCase("clear") || rawUrl.equalsIgnoreCase("reset")) {
            data.avatarUrl = "";
            data.avatarPixels = new ArrayList<>();
            LAYER_CACHE.remove(data.uuid);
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
                    ProfileStorage.save(data);
                }
                onSuccess.run();
            } catch (Exception e) {
                onError.accept("Помилка завантаження картинки: " + e.getMessage());
            }
        });
    }

    /**
     * Returns pre-compiled & cached 2x2-subpixel mask Component layers (each net width = 0px!),
     * rendering all 65,536 pixels of the 256x256 avatar inside 128x128 GUI px in ~0.0ms!
     */
    public static List<Component> getOrBuildAvatarLayers(ProfileStorage.ProfileData data, int accentRgb) {
        int[] pixels = getPixelsOrPlaceholder(data, accentRgb);
        int hash = Arrays.hashCode(pixels);
        String cacheKey = data.uuid != null ? data.uuid : "tmp";
        CachedLayers cached = LAYER_CACHE.get(cacheKey);
        if (cached != null && cached.pixelsHash() == hash) {
            return cached.layers();
        }

        Map<Integer, StringBuilder> byColor = new LinkedHashMap<>(MAX_PALETTE_COLORS);
        Map<Integer, Integer> lastGxByColor = new HashMap<>(MAX_PALETTE_COLORS);
        List<Component> layers = new ArrayList<>(MAX_PALETTE_COLORS + 8);

        int[] cellColors = new int[4];
        int[] cellMasks = new int[4];

        for (int gx = 0; gx < GUI_SIZE; gx++) {
            int px0 = gx * 2;
            for (int gy = 0; gy < GUI_SIZE; gy++) {
                int py0 = gy * 2;
                int c0 = pixels[py0 * SIZE + px0] & 0xFFFFFF;
                int c1 = pixels[py0 * SIZE + (px0 + 1)] & 0xFFFFFF;
                int c2 = pixels[(py0 + 1) * SIZE + px0] & 0xFFFFFF;
                int c3 = pixels[(py0 + 1) * SIZE + (px0 + 1)] & 0xFFFFFF;

                int uniqueCnt = 0;
                int[] cs = {c0, c1, c2, c3};
                int[] bits = {1, 2, 4, 8};
                for (int k = 0; k < 4; k++) {
                    int col = cs[k];
                    int found = -1;
                    for (int u = 0; u < uniqueCnt; u++) {
                        if (cellColors[u] == col) {
                            found = u;
                            break;
                        }
                    }
                    if (found >= 0) {
                        cellMasks[found] |= bits[k];
                    } else {
                        cellColors[uniqueCnt] = col;
                        cellMasks[uniqueCnt] = bits[k];
                        uniqueCnt++;
                    }
                }

                for (int u = 0; u < uniqueCnt; u++) {
                    int rgb = cellColors[u];
                    int mask = cellMasks[u]; // 1..15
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

                    // Safety flush well below Java DataOutput.writeUTF 65,535-byte StringTag limit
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
                    // 0xE300 + gy*15 + (mask - 1) advances +2 GUI px; \uE131 shifts -2 GUI px -> net 0!
                    sb.append((char) (0xE300 + gy * 15 + (mask - 1))).append('\uE131');
                }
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
        int[] src64 = decodeSnapshot64(comment.authorAvatar64);
        if (src64 == null && comment.authorUuid != null && !comment.authorUuid.isEmpty()) {
            try {
                ProfileStorage.ProfileData authorData = ProfileStorage.findByUuid(java.util.UUID.fromString(comment.authorUuid));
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

        int hash = Arrays.hashCode(src64);
        String key = (comment.authorUuid != null ? comment.authorUuid : "w") + "_" + comment.timestampMs;
        CachedLayers cached = MINI_LAYER_CACHE.get(key);
        if (cached != null && cached.pixelsHash() == hash) {
            return cached.layers();
        }

        // Downscale 64x64 -> 40x40 sub-pixels (20x20 GUI px) with box average + 48-color median cut
        final int miniSub = 40;
        final int miniGui = 20;
        int[] raw40 = new int[miniSub * miniSub];
        double step = 64.0 / miniSub;
        for (int y = 0; y < miniSub; y++) {
            int y0 = (int) Math.floor(y * step);
            int y1 = Math.min(64, Math.max(y0 + 1, (int) Math.floor((y + 1) * step)));
            for (int x = 0; x < miniSub; x++) {
                int x0 = (int) Math.floor(x * step);
                int x1 = Math.min(64, Math.max(x0 + 1, (int) Math.floor((x + 1) * step)));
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
                raw40[y * miniSub + x] = (((rSum / cnt) & 0xFF) << 16) | (((gSum / cnt) & 0xFF) << 8) | ((bSum / cnt) & 0xFF);
            }
        }
        List<Integer> qList = quantizeMedianCut(raw40, 48);

        Map<Integer, StringBuilder> byColor = new LinkedHashMap<>(48);
        Map<Integer, Integer> lastGxByColor = new HashMap<>(48);
        int[] cellColors = new int[4];
        int[] cellMasks = new int[4];

        for (int gx = 0; gx < miniGui; gx++) {
            int px0 = gx * 2;
            for (int gy = 0; gy < miniGui; gy++) {
                int py0 = gy * 2;
                int[] cs = {
                        qList.get(py0 * miniSub + px0) & 0xFFFFFF,
                        qList.get(py0 * miniSub + px0 + 1) & 0xFFFFFF,
                        qList.get((py0 + 1) * miniSub + px0) & 0xFFFFFF,
                        qList.get((py0 + 1) * miniSub + px0 + 1) & 0xFFFFFF
                };
                int[] bits = {1, 2, 4, 8};
                int uniqueCnt = 0;
                for (int k = 0; k < 4; k++) {
                    int col = cs[k];
                    int found = -1;
                    for (int u = 0; u < uniqueCnt; u++) {
                        if (cellColors[u] == col) { found = u; break; }
                    }
                    if (found >= 0) cellMasks[found] |= bits[k];
                    else { cellColors[uniqueCnt] = col; cellMasks[uniqueCnt] = bits[k]; uniqueCnt++; }
                }
                for (int u = 0; u < uniqueCnt; u++) {
                    int rgb = cellColors[u];
                    int mask = cellMasks[u];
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
                    sb.append((char) (0xE300 + gy * 15 + (mask - 1))).append('\uE131');
                }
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

    private static BufferedImage downloadImageSafe(String urlStr) throws Exception {
        URI uri = URI.create(urlStr);
        String scheme = uri.getScheme();
        if (scheme == null || (!scheme.equalsIgnoreCase("https") && !scheme.equalsIgnoreCase("http"))) {
            return null;
        }
        String host = uri.getHost();
        if (host == null) return null;
        if (scheme.equalsIgnoreCase("http") && !host.equalsIgnoreCase("textures.minecraft.net")) {
            return null;
        }
        InetAddress addr = InetAddress.getByName(host);
        if (addr.isLoopbackAddress() || addr.isAnyLocalAddress() || addr.isLinkLocalAddress() || addr.isSiteLocalAddress()) {
            return null;
        }

        HttpURLConnection conn = (HttpURLConnection) uri.toURL().openConnection();
        conn.setInstanceFollowRedirects(true);
        conn.setConnectTimeout(5000);
        conn.setReadTimeout(5000);
        conn.setRequestProperty("User-Agent", "MayakProfileAvatar/2.0");
        try (InputStream in = conn.getInputStream()) {
            byte[] bytes = in.readNBytes(MAX_DOWNLOAD_BYTES + 1);
            if (bytes.length > MAX_DOWNLOAD_BYTES) return null;
            return ImageIO.read(new ByteArrayInputStream(bytes));
        } finally {
            conn.disconnect();
        }
    }
}
