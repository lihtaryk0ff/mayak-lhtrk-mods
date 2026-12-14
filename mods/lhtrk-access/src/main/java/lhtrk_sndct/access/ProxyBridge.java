package lhtrk_sndct.access;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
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
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

public final class ProxyBridge {
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();
    private static final String SUB_TAB_SYNC = "lhtrk:tab_sync";
    private static final String SUB_ACL_SYNC = "lhtrk:acl_sync";
    private static final long SNAPSHOT_TTL_MS = 7000L;

    private static volatile boolean initialized = false;
    private static final Map<String, ServerSnapshot> REMOTE_SERVERS = new ConcurrentHashMap<>();
    private static volatile Consumer<AclSyncPayload> aclSyncListener;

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
        public List<RemotePlayerInfo> players = new ArrayList<>();
    }

    public static class AclSyncPayload {
        public List<LhtrkAccessMod.SubscriberEntry> subscribers = new ArrayList<>();
        public List<LhtrkAccessMod.SubscriberEntry> media = new ArrayList<>();
        public List<LhtrkAccessMod.SubscriberEntry> moders = new ArrayList<>();
    }

    private static class ServerSnapshot {
        final long updatedAtMs;
        final List<RemotePlayerInfo> players;

        ServerSnapshot(long updatedAtMs, List<RemotePlayerInfo> players) {
            this.updatedAtMs = updatedAtMs;
            this.players = players;
        }
    }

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
            if (raw == null || raw.length < 4) return;
            MinecraftServer server = context.server();
            server.execute(() -> handleIncoming(raw));
        });
    }

    private static void handleIncoming(byte[] raw) {
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(raw))) {
            String subChannel = in.readUTF();
            if (SUB_TAB_SYNC.equals(subChannel)) {
                int len = in.readUnsignedShort();
                byte[] body = new byte[len];
                in.readFully(body);
                String json = new String(body, StandardCharsets.UTF_8);
                TabSyncPayload msg = GSON.fromJson(json, TabSyncPayload.class);
                if (msg != null && msg.server != null && !msg.server.equalsIgnoreCase(LhtrkAccessMod.getProxyServerName())) {
                    List<RemotePlayerInfo> list = msg.players != null ? msg.players : List.of();
                    REMOTE_SERVERS.put(msg.server.toLowerCase(), new ServerSnapshot(System.currentTimeMillis(), list));
                }
            } else if (SUB_ACL_SYNC.equals(subChannel)) {
                int len = in.readUnsignedShort();
                byte[] body = new byte[len];
                in.readFully(body);
                String json = new String(body, StandardCharsets.UTF_8);
                AclSyncPayload msg = GSON.fromJson(json, AclSyncPayload.class);
                Consumer<AclSyncPayload> listener = aclSyncListener;
                if (msg != null && listener != null) {
                    listener.accept(msg);
                }
            }
        } catch (Exception e) {
            LhtrkAccessMod.LOGGER.debug("ProxyBridge incoming parse error: {}", e.getMessage());
        }
    }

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

    public static void broadcastTabState(MinecraftServer server, String selfServerName, List<RemotePlayerInfo> localPlayers) {
        if (server == null) return;
        ServerPlayer carrier = firstOnlinePlayer(server);
        if (carrier == null) return;

        TabSyncPayload payload = new TabSyncPayload();
        payload.server = selfServerName;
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
        payload.subscribers = new ArrayList<>(subs);
        payload.media = new ArrayList<>(media);
        payload.moders = new ArrayList<>(moders);
        byte[] jsonBytes = GSON.toJson(payload).getBytes(StandardCharsets.UTF_8);
        if (jsonBytes.length > 32000) return;
        sendForwardAll(carrier, SUB_ACL_SYNC, jsonBytes);
    }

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
