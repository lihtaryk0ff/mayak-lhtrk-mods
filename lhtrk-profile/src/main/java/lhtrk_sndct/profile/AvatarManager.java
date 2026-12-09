package lhtrk_sndct.profile;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.authlib.GameProfile;
import com.mojang.authlib.properties.Property;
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
import java.util.Base64;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.PriorityQueue;
import java.util.concurrent.CompletableFuture;

public final class AvatarManager {
    public static final int SIZE = 64;
    private static final int MAX_PALETTE_COLORS = 256;
    private static final int MAX_DOWNLOAD_BYTES = 4 * 1024 * 1024; // 4 MB

    private AvatarManager() {
    }

    /**
     * Ensures the player's 64x64 avatar is populated (either from custom avatarUrl
     * or from their Minecraft skin face+hat / mc-heads 64x64 fallback), seamlessly
     * upgrading any older 16x16 cached profiles automatically.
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
                        List<Integer> pixels = downscaleSquareTo64(img);
                        synchronized (ProfileStorage.class) {
                            data.avatarPixels = pixels;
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
                        pixels = extractFace64FromSkin(skin);
                    }
                }
                if (pixels == null && name != null && !name.isBlank()) {
                    BufferedImage head64 = downloadImageSafe("https://mc-heads.net/avatar/" + name + "/64");
                    if (head64 != null) {
                        pixels = downscaleSquareTo64(head64);
                    }
                }
                if (pixels != null && pixels.size() == SIZE * SIZE) {
                    synchronized (ProfileStorage.class) {
                        if (data.avatarUrl == null || data.avatarUrl.isBlank()) {
                            data.avatarPixels = pixels;
                            ProfileStorage.save(data);
                        }
                    }
                }
            } catch (Exception ignored) {
            }
        });
    }

    /**
     * Downloads a custom avatar image (any size PNG/JPG) from an HTTPS URL,
     * center-crops and downscales cleanly to 64x64 RGB pixels (quantized to 256 adaptive 24-bit colors),
     * and invokes callback when done.
     */
    public static void setCustomAvatarFromUrlAsync(ProfileStorage.ProfileData data, String rawUrl, Runnable onSuccess, java.util.function.Consumer<String> onError) {
        if (rawUrl == null || rawUrl.isBlank() || rawUrl.equalsIgnoreCase("clear") || rawUrl.equalsIgnoreCase("reset")) {
            data.avatarUrl = "";
            data.avatarPixels = new ArrayList<>();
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
                List<Integer> pixels = downscaleSquareTo64(img);
                synchronized (ProfileStorage.class) {
                    data.avatarUrl = url;
                    data.avatarPixels = pixels;
                    ProfileStorage.save(data);
                }
                onSuccess.run();
            } catch (Exception e) {
                onError.accept("Помилка завантаження картинки: " + e.getMessage());
            }
        });
    }

    public static int[] getPixelsOrPlaceholder(ProfileStorage.ProfileData data, int accentRgb) {
        int[] out = new int[SIZE * SIZE];
        if (data.avatarPixels != null && data.avatarPixels.size() == SIZE * SIZE) {
            for (int i = 0; i < SIZE * SIZE; i++) {
                Integer v = data.avatarPixels.get(i);
                out[i] = v != null ? (v & 0xFFFFFF) : 0x151C2C;
            }
            return out;
        }
        // Seamless nearest-neighbor upscale if old 16x16 (256-pixel) data is momentarily present while 64x64 upgrades
        if (data.avatarPixels != null && data.avatarPixels.size() == 256) {
            for (int y = 0; y < SIZE; y++) {
                int sy = y / 4;
                for (int x = 0; x < SIZE; x++) {
                    int sx = x / 4;
                    Integer v = data.avatarPixels.get(sy * 16 + sx);
                    out[y * SIZE + x] = v != null ? (v & 0xFFFFFF) : 0x151C2C;
                }
            }
            return out;
        }
        // Clean geometric dark placeholder while skin loads on first open
        for (int y = 0; y < SIZE; y++) {
            for (int x = 0; x < SIZE; x++) {
                int dx = x - 32;
                int dyHead = y - 23;
                boolean head = (dx * dx + dyHead * dyHead) <= 11 * 11;
                boolean shoulders = Math.abs(dx) <= 19 && y >= 39 && y <= 56 && ((dx * dx) / 361.0 + Math.pow((y - 56) / 18.0, 2) <= 1.05);
                out[y * SIZE + x] = (head || shoulders) ? darken(accentRgb, 0.65) : 0x111726;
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

    private static List<Integer> extractFace64FromSkin(BufferedImage skin) {
        int w = skin.getWidth();
        int scale = Math.max(1, w / 64); // 1 for 64x64, 2 for 128x128, 8 for 512x512 HD skins!
        int faceSize = 8 * scale;
        BufferedImage composited = new BufferedImage(faceSize, faceSize, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = composited.createGraphics();
        g.drawImage(skin, 0, 0, faceSize, faceSize, 8 * scale, 8 * scale, 16 * scale, 16 * scale, null);
        if (skin.getWidth() >= 48 * scale && skin.getHeight() >= 16 * scale) {
            g.drawImage(skin, 0, 0, faceSize, faceSize, 40 * scale, 8 * scale, 48 * scale, 16 * scale, null);
        }
        g.dispose();

        BufferedImage out64 = new BufferedImage(SIZE, SIZE, BufferedImage.TYPE_INT_RGB);
        Graphics2D g2 = out64.createGraphics();
        g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION,
                faceSize <= SIZE ? RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR : RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        g2.drawImage(composited, 0, 0, SIZE, SIZE, null);
        g2.dispose();

        int[] raw = new int[SIZE * SIZE];
        for (int y = 0; y < SIZE; y++) {
            for (int x = 0; x < SIZE; x++) {
                raw[y * SIZE + x] = out64.getRGB(x, y) & 0xFFFFFF;
            }
        }
        return quantizeMedianCut(raw, MAX_PALETTE_COLORS);
    }

    private static List<Integer> downscaleSquareTo64(BufferedImage src) {
        int sw = src.getWidth();
        int sh = src.getHeight();
        int side = Math.min(sw, sh);
        int ox = (sw - side) / 2;
        int oy = (sh - side) / 2;

        // Progressive multi-step 4x super-sampled (256x256 -> 64x64 box average) downscaling for razor-sharp 64x64 photos!
        int superSize = side <= SIZE ? SIZE : (SIZE * 4); // 256x256
        BufferedImage mid = new BufferedImage(superSize, superSize, BufferedImage.TYPE_INT_ARGB);
        Graphics2D gm = mid.createGraphics();
        gm.setColor(new java.awt.Color(13, 18, 28));
        gm.fillRect(0, 0, superSize, superSize);
        gm.setRenderingHint(RenderingHints.KEY_INTERPOLATION,
                side <= SIZE ? RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR : RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        gm.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        gm.drawImage(src, 0, 0, superSize, superSize, ox, oy, ox + side, oy + side, null);
        gm.dispose();

        int[] raw = new int[SIZE * SIZE];
        int factor = superSize / SIZE; // 1 or 4
        for (int py = 0; py < SIZE; py++) {
            for (int px = 0; px < SIZE; px++) {
                long rSum = 0, gSum = 0, bSum = 0;
                for (int dy = 0; dy < factor; dy++) {
                    for (int dx = 0; dx < factor; dx++) {
                        int argb = mid.getRGB(px * factor + dx, py * factor + dy);
                        rSum += (argb >> 16) & 0xFF;
                        gSum += (argb >> 8) & 0xFF;
                        bSum += argb & 0xFF;
                    }
                }
                int cnt = factor * factor;
                int r = (int) (rSum / cnt);
                int g = (int) (gSum / cnt);
                int b = (int) (bSum / cnt);
                raw[py * SIZE + px] = ((r & 0xFF) << 16) | ((g & 0xFF) << 8) | (b & 0xFF);
            }
        }
        return quantizeMedianCut(raw, MAX_PALETTE_COLORS);
    }

    /**
     * Adaptive 256-color Median-Cut quantizer preserving full 24-bit RGB palette fidelity
     * so 64x64 photos look vivid and smooth while keeping Dialog NBT packets compact (~24 KB).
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
        conn.setRequestProperty("User-Agent", "MayakProfileAvatar/1.0");
        try (InputStream in = conn.getInputStream()) {
            byte[] bytes = in.readNBytes(MAX_DOWNLOAD_BYTES + 1);
            if (bytes.length > MAX_DOWNLOAD_BYTES) return null;
            return ImageIO.read(new ByteArrayInputStream(bytes));
        } finally {
            conn.disconnect();
        }
    }
}
