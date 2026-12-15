package lhtrk_sndct.access;

import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Unified ActionBar HUD multiplexer for all LHTRK modules.
 * Prevents different systems (restart countdown, portals, zones, sleep, alerts)
 * from overwriting each other by composing active channels side-by-side in priority order.
 */
public final class ActionBarBus {
    public static final String CH_RESTART = "restart";
    public static final String CH_ALERT   = "alert";
    public static final String CH_PORTAL  = "portal";
    public static final String CH_ZONE    = "zone";
    public static final String CH_SLEEP   = "sleep";

    public static final int PRIO_RESTART = 100;
    public static final int PRIO_ALERT   = 90;
    public static final int PRIO_PORTAL  = 80;
    public static final int PRIO_ZONE    = 60;
    public static final int PRIO_SLEEP   = 40;

    private static final int MAX_VISIBLE_CHANNELS = 2;
    private static final int SEPARATOR_COLOR = 0x525B6B;
    private static final long KEEPALIVE_INTERVAL_MS = 1_000L;

    public record Entry(String channel, int priority, Component message, long expiresAtMs, long updatedAtMs) {}

    private static final Map<UUID, Map<String, Entry>> PLAYER_CHANNELS = new ConcurrentHashMap<>();
    private static final Map<UUID, Long> LAST_SENT_MS = new ConcurrentHashMap<>();
    private static final Map<UUID, String> LAST_SENT_KEY = new ConcurrentHashMap<>();
    private static int tickCounter = 0;

    private ActionBarBus() {}

    /**
     * Publish or update a channel message for a player.
     *
     * @param ttlMs duration in milliseconds before auto-expiry (minimum 500 ms)
     */
    public static void set(ServerPlayer player, String channel, int priority, Component message, long ttlMs) {
        if (player == null || channel == null || message == null) return;
        long now = System.currentTimeMillis();
        long expires = now + Math.max(500L, ttlMs);
        UUID uuid = player.getUUID();
        PLAYER_CHANNELS
                .computeIfAbsent(uuid, k -> new ConcurrentHashMap<>())
                .put(channel, new Entry(channel, priority, message, expires, now));
        flushPlayer(player, now, false);
    }

    /**
     * Clear a specific channel for a player and immediately refresh remaining channels.
     */
    public static void clear(ServerPlayer player, String channel) {
        if (player == null || channel == null) return;
        UUID uuid = player.getUUID();
        Map<String, Entry> map = PLAYER_CHANNELS.get(uuid);
        if (map == null || map.remove(channel) == null) return;
        long now = System.currentTimeMillis();
        flushPlayer(player, now, true);
    }

    /**
     * Clean up state on player disconnect.
     */
    public static void onDisconnect(UUID uuid) {
        if (uuid == null) return;
        PLAYER_CHANNELS.remove(uuid);
        LAST_SENT_MS.remove(uuid);
        LAST_SENT_KEY.remove(uuid);
    }

    /**
     * Server tick hook: expires timed notifications and keeps persistent channels visible without flicker.
     */
    public static void tick(MinecraftServer server) {
        if (++tickCounter < 5) return;
        tickCounter = 0;
        if (PLAYER_CHANNELS.isEmpty()) return;

        long now = System.currentTimeMillis();
        Iterator<Map.Entry<UUID, Map<String, Entry>>> it = PLAYER_CHANNELS.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<UUID, Map<String, Entry>> pe = it.next();
            UUID uuid = pe.getKey();
            ServerPlayer player = server.getPlayerList().getPlayer(uuid);
            if (player == null) {
                it.remove();
                LAST_SENT_MS.remove(uuid);
                LAST_SENT_KEY.remove(uuid);
                continue;
            }
            Map<String, Entry> channels = pe.getValue();
            boolean removedAny = channels.entrySet().removeIf(e -> now >= e.getValue().expiresAtMs());
            if (channels.isEmpty()) {
                it.remove();
                if (removedAny) {
                    player.sendSystemMessage(Component.empty(), true);
                }
                LAST_SENT_MS.remove(uuid);
                LAST_SENT_KEY.remove(uuid);
            } else {
                flushPlayer(player, now, removedAny);
            }
        }
    }

    /**
     * Pure composition helper: filters expired entries, sorts by priority DESC then recency DESC,
     * and joins up to {@link #MAX_VISIBLE_CHANNELS} channels with a clean vertical separator.
     */
    public static Component compose(Collection<Entry> entries, long nowMs) {
        if (entries == null || entries.isEmpty()) return null;
        List<Entry> active = new ArrayList<>();
        for (Entry e : entries) {
            if (e != null && nowMs < e.expiresAtMs()) {
                active.add(e);
            }
        }
        if (active.isEmpty()) return null;

        active.sort(Comparator.comparingInt(Entry::priority).reversed()
                .thenComparing(Comparator.comparingLong(Entry::updatedAtMs).reversed()));

        int count = Math.min(MAX_VISIBLE_CHANNELS, active.size());
        if (count == 1) {
            return active.get(0).message();
        }
        MutableComponent out = Component.empty();
        for (int i = 0; i < count; i++) {
            if (i > 0) {
                out.append(Component.literal("  │  ").withColor(SEPARATOR_COLOR));
            }
            out.append(active.get(i).message().copy());
        }
        return out;
    }

    private static void flushPlayer(ServerPlayer player, long now, boolean forceSend) {
        UUID uuid = player.getUUID();
        Map<String, Entry> channels = PLAYER_CHANNELS.get(uuid);
        if (channels == null || channels.isEmpty()) {
            PLAYER_CHANNELS.remove(uuid);
            LAST_SENT_MS.remove(uuid);
            LAST_SENT_KEY.remove(uuid);
            if (forceSend) {
                player.sendSystemMessage(Component.empty(), true);
            }
            return;
        }
        Component composed = compose(channels.values(), now);
        if (composed == null) {
            PLAYER_CHANNELS.remove(uuid);
            LAST_SENT_MS.remove(uuid);
            LAST_SENT_KEY.remove(uuid);
            if (forceSend) {
                player.sendSystemMessage(Component.empty(), true);
            }
            return;
        }
        String key = composed.getString();
        String prevKey = LAST_SENT_KEY.get(uuid);
        long prevMs = LAST_SENT_MS.getOrDefault(uuid, 0L);
        if (forceSend || !key.equals(prevKey) || (now - prevMs) >= KEEPALIVE_INTERVAL_MS) {
            player.sendSystemMessage(composed, true);
            LAST_SENT_KEY.put(uuid, key);
            LAST_SENT_MS.put(uuid, now);
        }
    }
}
