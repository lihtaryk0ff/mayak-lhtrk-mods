package lhtrk_sndct.access;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import lhtrk_sndct.core.LhtrkJson;
import lhtrk_sndct.core.LhtrkText;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/**
 * Cross-server messaging bridge over the Velocity / BungeeCord {@code bungeecord:main} plugin channel.
 *
 * <p><b>Purpose:</b> Connects the Survival ({@code mayak}) and Creative ({@code creative}) backend
 * servers through the proxy without requiring a separate database or socket server. Handles:
 * <ul>
 *   <li>Player server transfers ({@code Connect} subchannel).</li>
 *   <li>Cross-server TAB list snapshots ({@code lhtrk:tab_sync}).</li>
 *   <li>Role/whitelist replication from Survival to Creative ({@code lhtrk:acl_sync}).</li>
 *   <li>Advancement, playtime, and custom-bio metadata sync ({@code lhtrk:meta_sync}).</li>
 *   <li>Cross-server global chat relay ({@code lhtrk:chat_sync}).</li>
 * </ul>
 *
 * <p><b>Owned files:</b> {@code config/lhtrk_sync_cache.json} — persisted cross-server cache of
 * advancement counts, survival/creative playtime ticks, and custom-bio flags so stats remain
 * available across restarts and when players are offline.
 *
 * <p><b>Cross-module callers/dependencies:</b>
 * <ul>
 *   <li>Initialized and configured by {@link LhtrkAccessMod} (ACL sync listener, chat sync
 *       listener, shared secret, periodic meta/ACL broadcasts).</li>
 *   <li>Used by {@code lhtrk-portals} (via {@link LhtrkAccessMod#transferToProxyServer}) for
 *       portal-triggered server transfers, and by tab/HUD/stats modules querying
 *       {@link #getRemotePlayers}, {@link #getTotalOnlineCount}, {@link #getRemoteAdvancements},
 *       and playtime getters.</li>
 *   <li>Uses {@link LhtrkJson#writeAtomic} and {@link LhtrkText#stripPua} from {@code lhtrk-core}.</li>
 * </ul>
 *
 * <p><b>Key invariants:</b>
 * <ul>
 *   <li><b>Wire format:</b> Outbound broadcasts wrap UTF-8 JSON inside a BungeeCord
 *       {@code Forward("ALL", subChannel, uint16 length, bytes)} frame piggybacked on an arbitrary
 *       online carrier player's {@code bungeecord:main} connection. Inbound frames arrive as
 *       {@code (subChannel, uint16 length, bytes)} and are bounded by {@link #MAX_RAW_BYTES} and
 *       {@link #MAX_BODY_BYTES} before JSON parsing on the server thread (never on Netty IO).</li>
 *   <li><b>Constant-time secret verification:</b> Because any malicious client can forge
 *       serverbound {@code bungeecord:main} packets, every sync payload embeds {@code secret},
 *       verified via {@link MessageDigest#isEqual} in {@link #secretMatches(String)}.</li>
 *   <li><b>Sanitization &amp; anti-loop:</b> All incoming strings strip Private Use Area glyphs
 *       (preventing custom icon spoofing), control characters, and oversized fields; messages whose
 *       {@code server} matches this backend's own name are dropped so chat/tab never echoes back.</li>
 *   <li><b>32 KB frame ceiling:</b> BungeeCord's {@code Forward} length field is a signed/unsigned
 *       short; {@link #broadcastTabState} automatically strips skin textures if the serialized
 *       payload exceeds 32,000 bytes.</li>
 * </ul>
 */
public final class ProxyBridge {
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();
    private static final String SUB_TAB_SYNC = "lhtrk:tab_sync";
    private static final String SUB_ACL_SYNC = "lhtrk:acl_sync";
    private static final String SUB_META_SYNC = "lhtrk:meta_sync";
    /** Public subchannel identifier for cross-server global chat messages. */
    public static final String SUB_CHAT_SYNC = "lhtrk:chat_sync";
    // Remote server TAB snapshots expire after 7s if the peer stops broadcasting (e.g. empty or restarting).
    private static final long SNAPSHOT_TTL_MS = 7000L;
    // Defensive wire-size and collection caps against malformed or forged plugin-channel packets.
    static final int MAX_RAW_BYTES = 40_000;
    static final int MAX_BODY_BYTES = 32_768;
    static final int MAX_REMOTE_PLAYERS = 256;
    static final int MAX_ACL_ENTRIES = 4096;
    static final int MAX_CHAT_LENGTH = 256;
    private static final Pattern SAFE_NAME = Pattern.compile("^[A-Za-z0-9_]{3,16}$");
    private static final Pattern SAFE_SERVER = Pattern.compile("^[A-Za-z0-9_\\-]{1,32}$");

    private static volatile boolean initialized = false;
    private static volatile String proxySecret = "";
    private static volatile long lastBadSecretWarnMs = 0L;
    private static final Map<String, ServerSnapshot> REMOTE_SERVERS = new ConcurrentHashMap<>();
    private static final Map<UUID, Integer> KNOWN_ADVANCEMENTS = new ConcurrentHashMap<>();
    private static final Map<UUID, Long> SURVIVAL_PLAYTIME_TICKS = new ConcurrentHashMap<>();
    private static final Map<UUID, Long> CREATIVE_PLAYTIME_TICKS = new ConcurrentHashMap<>();
    private static final Map<UUID, Boolean> KNOWN_CUSTOM_BIO = new ConcurrentHashMap<>();
    private static volatile Path syncCachePath;
    private static volatile boolean syncCacheDirty = false;
    private static volatile Consumer<AclSyncPayload> aclSyncListener;
    private static volatile Consumer<ChatSyncPayload> chatSyncListener;

    /**
     * Raw Fabric custom payload wrapper for the {@code bungeecord:main} plugin channel.
     * Encodes and decodes opaque BungeeCord/Velocity binary frames verbatim.
     */
    public record BungeePayload(byte[] data) implements CustomPacketPayload {
        public static final Type<BungeePayload> TYPE =
                new Type<>(Identifier.fromNamespaceAndPath("bungeecord", "main"));
        public static final StreamCodec<FriendlyByteBuf, BungeePayload> CODEC = StreamCodec.of(
                (buf, val) -> buf.writeBytes(val.data()),
                buf -> {
                    byte[] bytes = new byte[buf.readableBytes()];
                    buf.readBytes(bytes);
                    return new BungeePayload(bytes);
                }
        );

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public static class RemotePlayerInfo {
        public String uuid;
        public String name;
        public String server; // "mayak" or "creative"
        public String dim;    // "mayak:mayak", "minecraft:overworld", "minecraft:the_nether", "minecraft:the_end", "creative"
        public int role;      // 0=guest, 1=player, 2=media, 3=media_live, 4=moder
        public boolean afk;
        public boolean testMode;
        public int ping;
        public int advancements;
        public long playtimeTicks;
        public boolean hasCustomBio;
        public String skinValue;
        public String skinSignature;

        public UUID parsedUuid() {
            try {
                return UUID.fromString(uuid);
            } catch (Exception e) {
                return null;
            }
        }
    }

    public static class TabSyncPayload {
        public String server;
        public String secret;
        public List<RemotePlayerInfo> players = new ArrayList<>();
    }

    public static class AclSyncPayload {
        public String secret;
        public List<LhtrkAccessMod.SubscriberEntry> subscribers = new ArrayList<>();
        public List<LhtrkAccessMod.SubscriberEntry> media = new ArrayList<>();
        public List<LhtrkAccessMod.SubscriberEntry> moders = new ArrayList<>();
    }

    public static class ChatSyncPayload {
        public String server;
        public String senderUuid;
        public String senderName;
        public int role;
        public String dim;
        public String message;
        public String secret;
    }

    private static class ServerSnapshot {
        final long updatedAtMs;
        final List<RemotePlayerInfo> players;

        ServerSnapshot(long updatedAtMs, List<RemotePlayerInfo> players) {
            this.updatedAtMs = updatedAtMs;
            this.players = players;
        }
    }

    /**
     * Registers the {@code bungeecord:main} payload codec (idempotently, tolerating prior
     * registration by another mod) and installs the global serverbound receiver.
     *
     * @param onAclSync callback invoked on the server thread when a verified {@code lhtrk:acl_sync}
     *                  snapshot arrives from another backend
     */
    public static synchronized void init(Consumer<AclSyncPayload> onAclSync) {
        aclSyncListener = onAclSync;
        if (initialized) return;
        initialized = true;

        try {
            PayloadTypeRegistry.serverboundPlay().register(BungeePayload.TYPE, BungeePayload.CODEC);
        } catch (IllegalArgumentException ignored) {
            // Already registered by another mod
        }
        try {
            PayloadTypeRegistry.clientboundPlay().register(BungeePayload.TYPE, BungeePayload.CODEC);
        } catch (IllegalArgumentException ignored) {
            // Already registered by another mod
        }

        ServerPlayNetworking.registerGlobalReceiver(BungeePayload.TYPE, (payload, context) -> {
            byte[] raw = payload.data();
            if (raw == null || raw.length < 4 || raw.length > MAX_RAW_BYTES) return;
            MinecraftServer server = context.server();
            // Heavy JSON parsing/sanitization happens on the server thread, never on Netty IO.
            server.execute(() -> handleIncoming(raw));
        });
    }

    public static void setChatSyncListener(Consumer<ChatSyncPayload> listener) {
        chatSyncListener = listener;
    }

    public static void setProxySecret(String secret) {
        proxySecret = secret != null ? secret : "";
    }

    /**
     * Constant-time comparison of the payload's shared secret against {@link #proxySecret}.
     * When {@link #proxySecret} is blank (unconfigured), all payloads are accepted (a startup
     * warning is logged by {@link LhtrkAccessMod}).
     */
    static boolean secretMatches(String provided) {
        String expected = proxySecret;
        if (expected == null || expected.isEmpty()) return true;
        if (provided == null) return false;
        return MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8),
                provided.getBytes(StandardCharsets.UTF_8));
    }

    private static void warnBadSecret(String subChannel) {
        long now = System.currentTimeMillis();
        if (now - lastBadSecretWarnMs < 10_000L) return;
        lastBadSecretWarnMs = now;
        LhtrkAccessMod.LOGGER.warn("ProxyBridge: відхилено {} із невірним proxySyncSecret", subChannel);
    }

    static boolean isOwnServerMessage(String payloadServer, String currentServer) {
        return payloadServer == null || currentServer == null
                || payloadServer.equalsIgnoreCase(currentServer);
    }

    static String sanitizeChatMessage(String raw) {
        if (raw == null) return "";
        String cleaned = LhtrkText.stripPua(raw);
        StringBuilder out = new StringBuilder(cleaned.length());
        for (int i = 0; i < cleaned.length(); i++) {
            char c = cleaned.charAt(i);
            if (c == '\n' || c == '\r' || c == '\t' || Character.isISOControl(c)) {
                out.append(' ');
            } else {
                out.append(c);
            }
        }
        String trimmed = out.toString().trim();
        return trimmed.length() > MAX_CHAT_LENGTH ? trimmed.substring(0, MAX_CHAT_LENGTH) : trimmed;
    }

    static ChatSyncPayload sanitizeChatPayload(ChatSyncPayload in, String currentServer) {
        if (in == null) return null;
        if (isOwnServerMessage(in.server, currentServer)) return null;
        if (in.server == null || !SAFE_SERVER.matcher(in.server.trim()).matches()) return null;
        if (in.senderName == null || !SAFE_NAME.matcher(in.senderName.trim()).matches()) return null;
        try {
            UUID.fromString(in.senderUuid == null ? "" : in.senderUuid.trim());
        } catch (IllegalArgumentException e) {
            return null;
        }
        String message = sanitizeChatMessage(in.message);
        if (message.isEmpty()) return null;
        ChatSyncPayload out = new ChatSyncPayload();
        out.server = in.server.trim();
        out.senderUuid = in.senderUuid.trim();
        out.senderName = in.senderName.trim();
        out.role = Math.max(0, Math.min(4, in.role));
        out.dim = truncate(LhtrkText.stripPua(in.dim), 64);
        out.message = message;
        return out;
    }

    static RemotePlayerInfo sanitizeRemotePlayer(RemotePlayerInfo in) {
        if (in == null) return null;
        if (in.parsedUuid() == null) return null;
        String name = in.name != null ? LhtrkText.stripPua(in.name).trim() : "";
        if (!SAFE_NAME.matcher(name).matches()) return null;
        in.name = name;
        in.server = in.server != null && SAFE_SERVER.matcher(in.server.trim()).matches() ? in.server.trim() : "";
        in.dim = truncate(LhtrkText.stripPua(in.dim), 64);
        in.role = Math.max(0, Math.min(4, in.role));
        in.ping = Math.max(0, Math.min(10_000, in.ping));
        in.advancements = Math.max(0, Math.min(100_000, in.advancements));
        in.playtimeTicks = Math.max(0L, Math.min(10_000_000_000L, in.playtimeTicks));
        if (in.skinValue != null && in.skinValue.length() > 8192) {
            in.skinValue = null;
            in.skinSignature = null;
        }
        if (in.skinSignature != null && in.skinSignature.length() > 8192) {
            in.skinValue = null;
            in.skinSignature = null;
        }
        return in;
    }

    static List<RemotePlayerInfo> sanitizeRemotePlayers(List<RemotePlayerInfo> in) {
        List<RemotePlayerInfo> out = new ArrayList<>();
        if (in == null) return out;
        for (RemotePlayerInfo rp : in) {
            if (out.size() >= MAX_REMOTE_PLAYERS) break;
            RemotePlayerInfo clean = sanitizeRemotePlayer(rp);
            if (clean != null) out.add(clean);
        }
        return out;
    }

    static List<LhtrkAccessMod.SubscriberEntry> sanitizeAclEntries(List<LhtrkAccessMod.SubscriberEntry> in) {
        List<LhtrkAccessMod.SubscriberEntry> out = new ArrayList<>();
        if (in == null) return out;
        for (LhtrkAccessMod.SubscriberEntry e : in) {
            if (out.size() >= MAX_ACL_ENTRIES || e == null) continue;
            String name = truncate(LhtrkText.stripPua(e.name).trim(), 32);
            if (name.isEmpty()) continue;
            String uuid = e.uuid != null ? e.uuid.trim() : "";
            if (!uuid.isEmpty()) {
                try {
                    UUID.fromString(uuid);
                } catch (IllegalArgumentException ex) {
                    uuid = "";
                }
            }
            LhtrkAccessMod.SubscriberEntry clean = new LhtrkAccessMod.SubscriberEntry(
                    uuid,
                    name,
                    truncate(LhtrkText.stripPua(e.created), 64),
                    truncate(LhtrkText.stripPua(e.source), 64));
            clean.twitch = truncate(LhtrkText.stripPua(e.twitch), 128);
            clean.youtube = truncate(LhtrkText.stripPua(e.youtube), 128);
            out.add(clean);
        }
        return out;
    }

    private static String truncate(String s, int max) {
        if (s == null) return "";
        return s.length() > max ? s.substring(0, max) : s;
    }

    /**
     * Parses and dispatches an inbound {@code bungeecord:main} frame on the main server thread.
     * Validates subchannel, body length, shared secret, and self-server anti-loop before invoking
     * any listener or mutating caches.
     */
    private static void handleIncoming(byte[] raw) {
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(raw))) {
            String subChannel = in.readUTF();
            boolean isTab = SUB_TAB_SYNC.equals(subChannel);
            boolean isAcl = SUB_ACL_SYNC.equals(subChannel);
            boolean isChat = SUB_CHAT_SYNC.equals(subChannel);
            boolean isMeta = SUB_META_SYNC.equals(subChannel);
            if (!isTab && !isAcl && !isChat && !isMeta) return;

            int len = in.readUnsignedShort();
            if (len <= 0 || len > MAX_BODY_BYTES) {
                LhtrkAccessMod.LOGGER.debug("ProxyBridge: відхилено {} із некоректною довжиною {}", subChannel, len);
                return;
            }
            byte[] body = new byte[len];
            in.readFully(body);
            String json = new String(body, StandardCharsets.UTF_8);

            if (isTab) {
                TabSyncPayload msg = GSON.fromJson(json, TabSyncPayload.class);
                if (msg == null) return;
                if (!secretMatches(msg.secret)) {
                    warnBadSecret(SUB_TAB_SYNC);
                    return;
                }
                if (msg.server != null && !msg.server.equalsIgnoreCase(LhtrkAccessMod.getProxyServerName())) {
                    recordTabSnapshot(msg.server, msg.players);
                }
            } else if (isAcl) {
                AclSyncPayload msg = GSON.fromJson(json, AclSyncPayload.class);
                if (msg == null) return;
                if (!secretMatches(msg.secret)) {
                    warnBadSecret(SUB_ACL_SYNC);
                    return;
                }
                Consumer<AclSyncPayload> listener = aclSyncListener;
                if (listener != null) {
                    AclSyncPayload clean = new AclSyncPayload();
                    clean.subscribers = sanitizeAclEntries(msg.subscribers);
                    clean.media = sanitizeAclEntries(msg.media);
                    clean.moders = sanitizeAclEntries(msg.moders);
                    listener.accept(clean);
                }
            } else if (isChat) {
                ChatSyncPayload msg = GSON.fromJson(json, ChatSyncPayload.class);
                if (msg == null) return;
                if (!secretMatches(msg.secret)) {
                    warnBadSecret(SUB_CHAT_SYNC);
                    return;
                }
                ChatSyncPayload clean = sanitizeChatPayload(msg, LhtrkAccessMod.getProxyServerName());
                Consumer<ChatSyncPayload> listener = chatSyncListener;
                if (clean != null && listener != null) {
                    listener.accept(clean);
                }
            } else if (isMeta) {
                MetaSyncPayload msg = GSON.fromJson(json, MetaSyncPayload.class);
                if (msg == null) return;
                if (!secretMatches(msg.secret)) {
                    warnBadSecret(SUB_META_SYNC);
                    return;
                }
                if (msg.server != null && !msg.server.equalsIgnoreCase(LhtrkAccessMod.getProxyServerName())) {
                    applyMetaSync(msg);
                }
            }
        } catch (IOException | JsonParseException e) {
            LhtrkAccessMod.LOGGER.debug("ProxyBridge incoming parse error: {}", e.getMessage());
        }
    }

    /**
     * Sends a BungeeCord/Velocity {@code Connect} instruction for {@code player} to switch them
     * to {@code targetServer}.
     */
    public static boolean sendConnect(ServerPlayer player, String targetServer) {
        if (player == null || targetServer == null || targetServer.isBlank()) return false;
        try {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            try (DataOutputStream out = new DataOutputStream(baos)) {
                out.writeUTF("Connect");
                out.writeUTF(targetServer);
            }
            ServerPlayNetworking.send(player, new BungeePayload(baos.toByteArray()));
            return true;
        } catch (IOException e) {
            LhtrkAccessMod.LOGGER.warn("Failed to send Connect payload to {}: {}", targetServer, e.getMessage());
            return false;
        }
    }

    /**
     * Broadcasts this server's current online player snapshot to all peer backends for cross-server
     * TAB rendering. Falls back to a skinless payload if serialized JSON exceeds 32,000 bytes.
     */
    public static void broadcastTabState(MinecraftServer server, String selfServerName, List<RemotePlayerInfo> localPlayers) {
        if (server == null) return;
        ServerPlayer carrier = firstOnlinePlayer(server);
        if (carrier == null) return;

        TabSyncPayload payload = new TabSyncPayload();
        payload.server = selfServerName;
        payload.secret = proxySecret;
        payload.players = localPlayers;
        byte[] jsonBytes = GSON.toJson(payload).getBytes(StandardCharsets.UTF_8);
        if (jsonBytes.length > 32000) {
            // Strip skin textures if payload ever exceeds 32KB BungeeCord Forward short limit
            List<RemotePlayerInfo> slim = new ArrayList<>(localPlayers.size());
            for (RemotePlayerInfo p : localPlayers) {
                RemotePlayerInfo copy = new RemotePlayerInfo();
                copy.uuid = p.uuid;
                copy.name = p.name;
                copy.server = p.server;
                copy.dim = p.dim;
                copy.role = p.role;
                copy.afk = p.afk;
                copy.testMode = p.testMode;
                copy.ping = p.ping;
                copy.advancements = p.advancements;
                copy.playtimeTicks = p.playtimeTicks;
                copy.hasCustomBio = p.hasCustomBio;
                slim.add(copy);
            }
            payload.players = slim;
            jsonBytes = GSON.toJson(payload).getBytes(StandardCharsets.UTF_8);
            if (jsonBytes.length > 32000) return;
        }

        sendForwardAll(carrier, SUB_TAB_SYNC, jsonBytes);
    }

    public static void broadcastAclSync(MinecraftServer server,
                                        List<LhtrkAccessMod.SubscriberEntry> subs,
                                        List<LhtrkAccessMod.SubscriberEntry> media,
                                        List<LhtrkAccessMod.SubscriberEntry> moders) {
        if (server == null) return;
        ServerPlayer carrier = firstOnlinePlayer(server);
        if (carrier == null) return;

        AclSyncPayload payload = new AclSyncPayload();
        payload.secret = proxySecret;
        payload.subscribers = new ArrayList<>(subs);
        payload.media = new ArrayList<>(media);
        payload.moders = new ArrayList<>(moders);
        byte[] jsonBytes = GSON.toJson(payload).getBytes(StandardCharsets.UTF_8);
        if (jsonBytes.length > 32000) return;
        sendForwardAll(carrier, SUB_ACL_SYNC, jsonBytes);
    }

    public static boolean sendChatSync(MinecraftServer server, ChatSyncPayload payload) {
        if (server == null || payload == null) return false;
        String message = sanitizeChatMessage(payload.message);
        if (message.isEmpty()) return false;
        payload.message = message;
        payload.secret = proxySecret;
        ServerPlayer carrier = firstOnlinePlayer(server);
        if (carrier == null) {
            LhtrkAccessMod.LOGGER.debug("ProxyBridge: chat sync пропущено — немає онлайн-гравця-носія на сервері {}", payload.server);
            return false;
        }
        byte[] jsonBytes = GSON.toJson(payload).getBytes(StandardCharsets.UTF_8);
        if (jsonBytes.length > 32000) return false;
        sendForwardAll(carrier, SUB_CHAT_SYNC, jsonBytes);
        return true;
    }

    /**
     * Wraps {@code body} in a BungeeCord {@code Forward("ALL", subChannel, short len, body)} frame
     * and sends it through {@code carrier}'s connection to the proxy.
     */
    private static void sendForwardAll(ServerPlayer carrier, String subChannel, byte[] body) {
        try {
            ByteArrayOutputStream baos = new ByteArrayOutputStream(body.length + 64);
            try (DataOutputStream out = new DataOutputStream(baos)) {
                out.writeUTF("Forward");
                out.writeUTF("ALL");
                out.writeUTF(subChannel);
                out.writeShort(body.length);
                out.write(body);
            }
            ServerPlayNetworking.send(carrier, new BungeePayload(baos.toByteArray()));
        } catch (IOException e) {
            LhtrkAccessMod.LOGGER.debug("ProxyBridge Forward failed: {}", e.getMessage());
        }
    }

    private static ServerPlayer firstOnlinePlayer(MinecraftServer server) {
        List<ServerPlayer> list = server.getPlayerList().getPlayers();
        return list.isEmpty() ? null : list.get(0);
    }

    public static void clearRemote() {
        REMOTE_SERVERS.clear();
    }

    /**
     * Returns deduplicated remote players from all non-expired peer snapshots, excluding any UUID
     * currently connected to {@code localServer} (avoids duplicates during server switches).
     */
    public static List<RemotePlayerInfo> getRemotePlayers(MinecraftServer localServer) {
        long now = System.currentTimeMillis();
        REMOTE_SERVERS.entrySet().removeIf(e -> now - e.getValue().updatedAtMs > SNAPSHOT_TTL_MS);

        Set<UUID> localUuids = new HashSet<>();
        if (localServer != null) {
            for (ServerPlayer sp : localServer.getPlayerList().getPlayers()) {
                localUuids.add(sp.getUUID());
            }
        }

        List<RemotePlayerInfo> result = new ArrayList<>();
        Set<UUID> seen = new HashSet<>(localUuids);
        for (ServerSnapshot snap : REMOTE_SERVERS.values()) {
            for (RemotePlayerInfo info : snap.players) {
                UUID u = info.parsedUuid();
                if (u != null && seen.add(u)) {
                    result.add(info);
                }
            }
        }
        return result;
    }

    /**
     * Records a sanitized TAB snapshot from a peer server and opportunistically updates the
     * persistent metadata caches (creative playtime from Creative; advancements, survival playtime,
     * and custom-bio flags from Survival).
     */
    static void recordTabSnapshot(String serverName, List<RemotePlayerInfo> players) {
        if (serverName == null || serverName.isBlank()) return;
        List<RemotePlayerInfo> clean = sanitizeRemotePlayers(players);
        REMOTE_SERVERS.put(serverName.toLowerCase(), new ServerSnapshot(System.currentTimeMillis(), clean));
        boolean fromCreative = "creative".equalsIgnoreCase(serverName);
        for (RemotePlayerInfo rp : clean) {
            UUID u = rp.parsedUuid();
            if (u == null) continue;
            if (fromCreative) {
                if (rp.playtimeTicks > 0L) {
                    Long prev = CREATIVE_PLAYTIME_TICKS.put(u, rp.playtimeTicks);
                    if (prev == null || prev != rp.playtimeTicks) syncCacheDirty = true;
                }
            } else {
                if (rp.advancements >= 0) {
                    Integer prevAdv = KNOWN_ADVANCEMENTS.put(u, rp.advancements);
                    if (prevAdv == null || prevAdv != rp.advancements) syncCacheDirty = true;
                }
                if (rp.playtimeTicks > 0L) {
                    Long prevPt = SURVIVAL_PLAYTIME_TICKS.put(u, rp.playtimeTicks);
                    if (prevPt == null || prevPt != rp.playtimeTicks) syncCacheDirty = true;
                }
                Boolean prevBio = KNOWN_CUSTOM_BIO.put(u, rp.hasCustomBio);
                if (prevBio == null || prevBio != rp.hasCustomBio) syncCacheDirty = true;
            }
        }
    }

    public static class SyncCacheFile {
        public Map<String, Integer> advancements = new java.util.HashMap<>();
        public Map<String, Long> survivalPlaytimeTicks = new java.util.HashMap<>();
        public Map<String, Long> creativePlaytimeTicks = new java.util.HashMap<>();
        public Map<String, Boolean> customBio = new java.util.HashMap<>();
    }

    public static class MetaSyncPayload {
        public String server;
        public String secret;
        public Map<String, Integer> advancements = new java.util.HashMap<>();
        public Map<String, Long> survivalPlaytimeTicks = new java.util.HashMap<>();
        public Map<String, Long> creativePlaytimeTicks = new java.util.HashMap<>();
        public Map<String, Boolean> customBio = new java.util.HashMap<>();
    }

    public static void broadcastMetaSync(MinecraftServer server, boolean fromCreative) {
        if (server == null) return;
        ServerPlayer carrier = firstOnlinePlayer(server);
        if (carrier == null) return;

        MetaSyncPayload payload = new MetaSyncPayload();
        payload.server = LhtrkAccessMod.getProxyServerName();
        payload.secret = proxySecret;
        if (fromCreative) {
            CREATIVE_PLAYTIME_TICKS.forEach((k, v) -> payload.creativePlaytimeTicks.put(k.toString(), v));
        } else {
            KNOWN_ADVANCEMENTS.forEach((k, v) -> payload.advancements.put(k.toString(), v));
            SURVIVAL_PLAYTIME_TICKS.forEach((k, v) -> payload.survivalPlaytimeTicks.put(k.toString(), v));
            KNOWN_CUSTOM_BIO.forEach((k, v) -> payload.customBio.put(k.toString(), v));
        }
        byte[] jsonBytes = GSON.toJson(payload).getBytes(StandardCharsets.UTF_8);
        if (jsonBytes.length > 32000) return;
        sendForwardAll(carrier, SUB_META_SYNC, jsonBytes);
    }

    private static void applyMetaSync(MetaSyncPayload msg) {
        boolean fromCreative = "creative".equalsIgnoreCase(msg.server);
        if (fromCreative) {
            if (msg.creativePlaytimeTicks != null) {
                msg.creativePlaytimeTicks.forEach((k, v) -> {
                    try {
                        if (v != null && v > 0L) {
                            UUID u = UUID.fromString(k);
                            Long prev = CREATIVE_PLAYTIME_TICKS.put(u, v);
                            if (prev == null || prev != v) syncCacheDirty = true;
                        }
                    } catch (Exception ignored) {}
                });
            }
        } else {
            if (msg.advancements != null) {
                msg.advancements.forEach((k, v) -> {
                    try {
                        if (v != null && v >= 0) {
                            UUID u = UUID.fromString(k);
                            Integer prev = KNOWN_ADVANCEMENTS.put(u, v);
                            if (prev == null || prev != v) syncCacheDirty = true;
                        }
                    } catch (Exception ignored) {}
                });
            }
            if (msg.survivalPlaytimeTicks != null) {
                msg.survivalPlaytimeTicks.forEach((k, v) -> {
                    try {
                        if (v != null && v > 0L) {
                            UUID u = UUID.fromString(k);
                            Long prev = SURVIVAL_PLAYTIME_TICKS.put(u, v);
                            if (prev == null || prev != v) syncCacheDirty = true;
                        }
                    } catch (Exception ignored) {}
                });
            }
            if (msg.customBio != null) {
                msg.customBio.forEach((k, v) -> {
                    try {
                        if (v != null) {
                            UUID u = UUID.fromString(k);
                            Boolean prev = KNOWN_CUSTOM_BIO.put(u, v);
                            if (prev == null || prev != v) syncCacheDirty = true;
                        }
                    } catch (Exception ignored) {}
                });
            }
        }
    }

    public static void recordLocalAdvancements(UUID uuid, int count) {
        if (uuid == null || count < 0) return;
        Integer prev = KNOWN_ADVANCEMENTS.put(uuid, count);
        if (prev == null || prev != count) syncCacheDirty = true;
    }

    /**
     * Loads persisted cross-server metadata from {@code config/lhtrk_sync_cache.json} on startup.
     */
    public static synchronized void loadSyncCache(Path path) {
        syncCachePath = path;
        syncCacheDirty = false;
        if (path == null || !Files.exists(path)) return;
        try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            SyncCacheFile loaded = GSON.fromJson(reader, SyncCacheFile.class);
            if (loaded == null) return;
            if (loaded.advancements != null) {
                loaded.advancements.forEach((k, v) -> {
                    try { if (v != null && v >= 0) KNOWN_ADVANCEMENTS.put(UUID.fromString(k), v); } catch (Exception ignored) {}
                });
            }
            if (loaded.survivalPlaytimeTicks != null) {
                loaded.survivalPlaytimeTicks.forEach((k, v) -> {
                    try { if (v != null && v >= 0L) SURVIVAL_PLAYTIME_TICKS.put(UUID.fromString(k), v); } catch (Exception ignored) {}
                });
            }
            if (loaded.creativePlaytimeTicks != null) {
                loaded.creativePlaytimeTicks.forEach((k, v) -> {
                    try { if (v != null && v >= 0L) CREATIVE_PLAYTIME_TICKS.put(UUID.fromString(k), v); } catch (Exception ignored) {}
                });
            }
            if (loaded.customBio != null) {
                loaded.customBio.forEach((k, v) -> {
                    try { if (v != null) KNOWN_CUSTOM_BIO.put(UUID.fromString(k), v); } catch (Exception ignored) {}
                });
            }
        } catch (IOException | JsonParseException e) {
            LhtrkAccessMod.LOGGER.warn("Помилка читання config/lhtrk_sync_cache.json: {}", e.getMessage());
        }
    }

    /**
     * Atomically writes {@code config/lhtrk_sync_cache.json} only when cached metadata has changed.
     */
    public static synchronized void saveSyncCacheIfDirty() {
        if (!syncCacheDirty || syncCachePath == null) return;
        syncCacheDirty = false;
        SyncCacheFile out = new SyncCacheFile();
        KNOWN_ADVANCEMENTS.forEach((k, v) -> out.advancements.put(k.toString(), v));
        SURVIVAL_PLAYTIME_TICKS.forEach((k, v) -> out.survivalPlaytimeTicks.put(k.toString(), v));
        CREATIVE_PLAYTIME_TICKS.forEach((k, v) -> out.creativePlaytimeTicks.put(k.toString(), v));
        KNOWN_CUSTOM_BIO.forEach((k, v) -> out.customBio.put(k.toString(), v));
        LhtrkJson.writeAtomic(syncCachePath, out, GSON, LhtrkAccessMod.LOGGER, "config/lhtrk_sync_cache.json");
    }

    public static void setCustomBio(UUID uuid, boolean custom) {
        if (uuid == null) return;
        Boolean prev = KNOWN_CUSTOM_BIO.put(uuid, custom);
        if (prev == null || prev != custom) syncCacheDirty = true;
    }

    public static boolean hasCustomBio(UUID uuid) {
        return uuid != null && Boolean.TRUE.equals(KNOWN_CUSTOM_BIO.get(uuid));
    }

    public static long getSurvivalPlaytimeTicks(UUID uuid) {
        return uuid == null ? 0L : SURVIVAL_PLAYTIME_TICKS.getOrDefault(uuid, 0L);
    }

    public static long getCreativePlaytimeTicks(UUID uuid) {
        return uuid == null ? 0L : CREATIVE_PLAYTIME_TICKS.getOrDefault(uuid, 0L);
    }

    public static long getCreativePlaytimeMinutes(UUID uuid) {
        return getCreativePlaytimeTicks(uuid) / 1200L;
    }

    public static void recordLocalPlaytime(UUID uuid, long ticks, boolean isCreativeServer) {
        if (uuid == null || ticks < 0L) return;
        if (isCreativeServer) {
            Long prev = CREATIVE_PLAYTIME_TICKS.put(uuid, ticks);
            if (prev == null || Math.abs(prev - ticks) >= 1200L) syncCacheDirty = true;
        } else {
            Long prev = SURVIVAL_PLAYTIME_TICKS.put(uuid, ticks);
            if (prev == null || Math.abs(prev - ticks) >= 1200L) syncCacheDirty = true;
        }
    }

    public static Integer getRemoteAdvancements(MinecraftServer localServer, UUID uuid) {
        if (uuid == null) return null;
        Integer cached = KNOWN_ADVANCEMENTS.get(uuid);
        if (cached != null) return cached;
        if (localServer == null) return null;
        for (RemotePlayerInfo info : getRemotePlayers(localServer)) {
            if (uuid.equals(info.parsedUuid())) {
                return info.advancements;
            }
        }
        return null;
    }

    public static int getTotalOnlineCount(MinecraftServer localServer) {
        if (localServer == null) return 0;
        return localServer.getPlayerList().getPlayerCount() + getRemotePlayers(localServer).size();
    }

    public static Collection<String> getRemotePlayerNames(MinecraftServer localServer) {
        List<RemotePlayerInfo> list = getRemotePlayers(localServer);
        List<String> names = new ArrayList<>(list.size());
        for (RemotePlayerInfo info : list) {
            if (info.name != null && !info.name.isBlank()) {
                names.add(info.name);
            }
        }
        return names;
    }
}
