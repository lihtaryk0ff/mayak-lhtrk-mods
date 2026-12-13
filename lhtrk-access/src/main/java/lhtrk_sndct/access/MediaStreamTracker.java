package lhtrk_sndct.access;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.Style;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MediaStreamTracker {
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(6))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "lhtrk-stream-checker");
        t.setDaemon(true);
        return t;
    });

    private static final String TWITCH_WEB_CLIENT_ID = "kimne78kx3ncx6brgo4mv6wki5h1ko";
    private static final long REANNOUNCE_COOLDOWN_MS = 30L * 60L * 1000L;

    private static final Map<UUID, Boolean> LIVE_TWITCH = new ConcurrentHashMap<>();
    private static final Map<UUID, Boolean> LIVE_YOUTUBE = new ConcurrentHashMap<>();
    private static final Map<String, Long> LAST_ANNOUNCED = new ConcurrentHashMap<>();

    private static volatile String cachedTwitchToken = "";
    private static volatile long cachedTwitchTokenExpiryMs = 0L;
    private static volatile long lastPollMs = 0L;

    private MediaStreamTracker() {
    }

    public static void tick(MinecraftServer server, LhtrkAccessMod.AccessConfig cfg, List<LhtrkAccessMod.SubscriberEntry> mediaList) {
        if (!cfg.streamCheckEnabled || mediaList.isEmpty()) return;

        long now = System.currentTimeMillis();
        long intervalMs = Math.max(15, cfg.streamCheckIntervalSeconds) * 1000L;
        if (now - lastPollMs < intervalMs) return;
        lastPollMs = now;

        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            LhtrkAccessMod.SubscriberEntry entry = findMediaEntry(mediaList, player);
            if (entry != null) {
                checkPlayerAsync(server, player.getUUID(), player.getName().getString(), entry.twitch, entry.youtube, cfg, false);
            }
        }
    }

    public static void checkOnJoin(MinecraftServer server, ServerPlayer player, LhtrkAccessMod.AccessConfig cfg, LhtrkAccessMod.SubscriberEntry entry) {
        if (!cfg.streamCheckEnabled || entry == null) return;
        checkPlayerAsync(server, player.getUUID(), player.getName().getString(), entry.twitch, entry.youtube, cfg, true);
    }

    public static void onDisconnect(UUID uuid) {
        LIVE_TWITCH.remove(uuid);
        LIVE_YOUTUBE.remove(uuid);
    }

    public static boolean isStreaming(UUID uuid) {
        return Boolean.TRUE.equals(LIVE_TWITCH.get(uuid)) || Boolean.TRUE.equals(LIVE_YOUTUBE.get(uuid));
    }

    private static final java.util.regex.Pattern VALID_TWITCH = java.util.regex.Pattern.compile("^[a-z0-9_]{1,32}$");
    private static final java.util.regex.Pattern VALID_YOUTUBE = java.util.regex.Pattern.compile("^(@[A-Za-z0-9._-]{1,64}|UC[A-Za-z0-9_-]{18,32})$");

    public static String normalizeTwitch(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        if (s.isEmpty()) return "";
        s = s.replaceFirst("^https?://(www\\.)?twitch\\.tv/", "");
        int slash = s.indexOf('/');
        if (slash >= 0) s = s.substring(0, slash);
        int q = s.indexOf('?');
        if (q >= 0) s = s.substring(0, q);
        s = s.trim().toLowerCase(java.util.Locale.ROOT);
        return VALID_TWITCH.matcher(s).matches() ? s : "";
    }

    public static String normalizeYouTube(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        if (s.isEmpty()) return "";
        s = s.replaceFirst("^https?://(www\\.)?youtube\\.com/", "");
        s = s.replaceFirst("^https?://youtu\\.be/", "");
        s = s.replaceAll("/live/?$", "");
        if (s.startsWith("channel/")) {
            s = s.substring("channel/".length());
        }
        int slash = s.indexOf('/');
        if (slash >= 0) s = s.substring(0, slash);
        int q = s.indexOf('?');
        if (q >= 0) s = s.substring(0, q);
        s = s.trim();
        if (!s.isEmpty() && !s.startsWith("@") && !(s.startsWith("UC") && s.length() >= 20)) {
            s = "@" + s;
        }
        return VALID_YOUTUBE.matcher(s).matches() ? s : "";
    }

    private static LhtrkAccessMod.SubscriberEntry findMediaEntry(List<LhtrkAccessMod.SubscriberEntry> list, ServerPlayer player) {
        String uuid = player.getUUID().toString();
        String name = player.getName().getString();
        for (LhtrkAccessMod.SubscriberEntry e : list) {
            if ((e.uuid != null && !e.uuid.isEmpty() && uuid.equalsIgnoreCase(e.uuid))
                    || ((e.uuid == null || e.uuid.isEmpty()) && name.equalsIgnoreCase(e.name))) {
                return e;
            }
        }
        return null;
    }

    private static void checkPlayerAsync(MinecraftServer server, UUID uuid, String playerName,
                                         String twitchRaw, String youtubeRaw,
                                         LhtrkAccessMod.AccessConfig cfg, boolean onJoin) {
        String twitch = normalizeTwitch(twitchRaw);
        String youtube = normalizeYouTube(youtubeRaw);
        if (twitch.isEmpty() && youtube.isEmpty()) return;

        EXECUTOR.submit(() -> {
            if (!twitch.isEmpty()) {
                boolean live = isTwitchLive(twitch, cfg);
                boolean wasLive = Boolean.TRUE.equals(LIVE_TWITCH.put(uuid, live));
                if (live && (!wasLive || onJoin)) {
                    maybeBroadcast(server, uuid, playerName, "Twitch", "https://www.twitch.tv/" + twitch, cfg);
                }
            }
            if (!youtube.isEmpty()) {
                String ytUrl = buildYouTubeLiveUrl(youtube);
                boolean live = isYouTubeLive(ytUrl);
                boolean wasLive = Boolean.TRUE.equals(LIVE_YOUTUBE.put(uuid, live));
                if (live && (!wasLive || onJoin)) {
                    maybeBroadcast(server, uuid, playerName, "YouTube", ytUrl, cfg);
                }
            }
        });
    }

    private static void maybeBroadcast(MinecraftServer server, UUID uuid, String playerName,
                                       String platform, String url, LhtrkAccessMod.AccessConfig cfg) {
        String key = uuid + ":" + platform;
        long now = System.currentTimeMillis();
        long prev = LAST_ANNOUNCED.getOrDefault(key, 0L);
        if (now - prev < REANNOUNCE_COOLDOWN_MS) return;
        LAST_ANNOUNCED.put(key, now);

        server.execute(() -> {
            if (server.getPlayerList().getPlayer(uuid) == null) return;
            URI uri;
            try {
                uri = URI.create(url);
            } catch (IllegalArgumentException e) {
                return;
            }
            String body = cfg.msgStreamLiveBody
                    .replace("{player}", playerName)
                    .replace("{platform}", platform);

            Component link = Component.literal(cfg.msgStreamOpenLabel)
                    .setStyle(Style.EMPTY
                            .withColor(0x00F5D4)
                            .withUnderlined(true)
                            .withClickEvent(new ClickEvent.OpenUrl(uri))
                            .withHoverEvent(new HoverEvent.ShowText(Component.literal(url))));

            Component full = Component.literal(cfg.msgStreamLivePrefix).withColor(0xFF2A85)
                    .append(Component.literal(body).withColor(0xFEE440))
                    .append(link);

            server.getPlayerList().broadcastSystemMessage(full, false);
        });
    }

    private static boolean isTwitchLive(String login, LhtrkAccessMod.AccessConfig cfg) {
        try {
            if (cfg.twitchClientId != null && !cfg.twitchClientId.isBlank()
                    && cfg.twitchClientSecret != null && !cfg.twitchClientSecret.isBlank()) {
                String token = getTwitchAppToken(cfg.twitchClientId.trim(), cfg.twitchClientSecret.trim());
                if (!token.isEmpty()) {
                    String encoded = URLEncoder.encode(login, StandardCharsets.UTF_8);
                    HttpRequest req = HttpRequest.newBuilder()
                            .uri(URI.create("https://api.twitch.tv/helix/streams?user_login=" + encoded))
                            .timeout(Duration.ofSeconds(6))
                            .header("Client-Id", cfg.twitchClientId.trim())
                            .header("Authorization", "Bearer " + token)
                            .GET()
                            .build();
                    HttpResponse<String> res = HTTP.send(req, HttpResponse.BodyHandlers.ofString());
                    if (res.statusCode() == 200) {
                        JsonObject json = JsonParser.parseString(res.body()).getAsJsonObject();
                        JsonArray data = json.getAsJsonArray("data");
                        return data != null && !data.isEmpty();
                    }
                }
            }

            String gqlBody = "{\"query\":\"query{user(login:\\\"" + login + "\\\"){stream{id}}}\"}";
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create("https://gql.twitch.tv/gql"))
                    .timeout(Duration.ofSeconds(6))
                    .header("Client-ID", TWITCH_WEB_CLIENT_ID)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(gqlBody))
                    .build();
            HttpResponse<String> res = HTTP.send(req, HttpResponse.BodyHandlers.ofString());
            if (res.statusCode() == 200) {
                JsonObject json = JsonParser.parseString(res.body()).getAsJsonObject();
                JsonObject data = json.getAsJsonObject("data");
                if (data != null && data.has("user") && data.get("user").isJsonObject()) {
                    JsonObject user = data.getAsJsonObject("user");
                    return user.has("stream") && !user.get("stream").isJsonNull();
                }
            }
        } catch (Exception e) {
            LhtrkAccessMod.LOGGER.debug("Помилка перевірки Twitch для {}: {}", login, e.getMessage());
        }
        return false;
    }

    private static String getTwitchAppToken(String clientId, String clientSecret) {
        long now = System.currentTimeMillis();
        if (!cachedTwitchToken.isEmpty() && now < cachedTwitchTokenExpiryMs) {
            return cachedTwitchToken;
        }
        try {
            String form = "client_id=" + URLEncoder.encode(clientId, StandardCharsets.UTF_8)
                    + "&client_secret=" + URLEncoder.encode(clientSecret, StandardCharsets.UTF_8)
                    + "&grant_type=client_credentials";
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create("https://id.twitch.tv/oauth2/token"))
                    .timeout(Duration.ofSeconds(6))
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .POST(HttpRequest.BodyPublishers.ofString(form))
                    .build();
            HttpResponse<String> res = HTTP.send(req, HttpResponse.BodyHandlers.ofString());
            if (res.statusCode() == 200) {
                JsonObject json = JsonParser.parseString(res.body()).getAsJsonObject();
                if (json.has("access_token")) {
                    cachedTwitchToken = json.get("access_token").getAsString();
                    long expiresIn = json.has("expires_in") ? json.get("expires_in").getAsLong() : 3600L;
                    cachedTwitchTokenExpiryMs = now + Math.max(60L, expiresIn - 120L) * 1000L;
                    return cachedTwitchToken;
                }
            }
        } catch (Exception e) {
            LhtrkAccessMod.LOGGER.debug("Помилка отримання Twitch OAuth токену: {}", e.getMessage());
        }
        return "";
    }

    private static String buildYouTubeLiveUrl(String youtube) {
        if (youtube.startsWith("UC") && youtube.length() >= 20) {
            return "https://www.youtube.com/channel/" + youtube + "/live";
        }
        return "https://www.youtube.com/" + youtube + "/live";
    }

    private static boolean isYouTubeLive(String url) {
        try {
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .timeout(Duration.ofSeconds(6))
                    .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36")
                    .header("Accept-Language", "en-US,en;q=0.9")
                    .GET()
                    .build();
            HttpResponse<String> res = HTTP.send(req, HttpResponse.BodyHandlers.ofString());
            if (res.statusCode() == 200) {
                String body = res.body();
                return body.contains("\"isLiveNow\":true") || body.contains("\"isLive\":true");
            }
        } catch (Exception e) {
            LhtrkAccessMod.LOGGER.debug("Помилка перевірки YouTube ({}): {}", url, e.getMessage());
        }
        return false;
    }
}
