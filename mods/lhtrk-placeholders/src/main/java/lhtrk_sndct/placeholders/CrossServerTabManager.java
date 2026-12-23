package lhtrk_sndct.placeholders;

import com.google.common.collect.ImmutableMultimap;
import com.mojang.authlib.GameProfile;
import com.mojang.authlib.properties.Property;
import com.mojang.authlib.properties.PropertyMap;
import lhtrk_sndct.access.LhtrkAccessMod;
import lhtrk_sndct.access.MediaStreamTracker;
import lhtrk_sndct.access.ProxyBridge;
import lhtrk_sndct.afk.LhtrkAfkMod;
import lhtrk_sndct.placeholders.mixin.PlayerInfoUpdatePacketAccessor;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.numbers.FixedFormat;
import net.minecraft.network.protocol.game.ClientboundPlayerInfoRemovePacket;
import net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundResetScorePacket;
import net.minecraft.network.protocol.game.ClientboundSetScorePacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.stats.Stats;
import net.minecraft.world.level.GameType;

import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Synchronizes cross-server TAB list entries ("ghost" players from peer backend servers) and
 * dimension-based TAB sort ordering across the Mayak proxy network (Survival + Creative).
 *
 * <p><b>Config/Data files owned:</b> None directly; reads icons/badges from
 * {@link LhtrkPlaceholdersMod#getConfig()} and exchanges snapshots via {@link ProxyBridge}.
 *
 * <p><b>Cross-module callers/dependencies:</b>
 * <ul>
 *   <li>Initialized by {@link LhtrkPlaceholdersMod#onInitialize()}.</li>
 *   <li>Depends on {@code lhtrk-access} ({@link LhtrkAccessMod}, {@link MediaStreamTracker},
 *       {@link ProxyBridge}), {@code lhtrk-afk} ({@link LhtrkAfkMod}), and this module's mixins
 *       ({@link PlayerInfoUpdatePacketAccessor}, {@code ServerPlayerTabOrderMixin}).</li>
 *   <li>Called by {@link LhtrkPlaceholdersMod} ({@link #formatCreativeNick}) and
 *       {@code ServerPlayerTabOrderMixin} ({@link #computeListOrder}).</li>
 * </ul>
 *
 * <p><b>Key invariants:</b>
 * <ul>
 *   <li><b>TAB ordering:</b> Higher {@code listOrder} appears first in vanilla TAB:
 *       Mayak (500) &gt; Overworld (400) &gt; Nether (300) &gt; End (200) &gt; Other (150) &gt; Creative (100).</li>
 *   <li><b>Ghost deduplication on server switch:</b> When a player joins this server, any stale
 *       remote ghost with their UUID is immediately removed (including its {@code ■SPL_OBJ} score)
 *       so the client never sees duplicate TAB rows.</li>
 *   <li><b>Diff-based packet sync:</b> Ghost {@code ClientboundPlayerInfoUpdatePacket} updates are
 *       only resent when {@link #ghostStateHash} changes (with ping bucketed to 50 ms steps to avoid
 *       churn), while {@code ■SPL_OBJ} right-column score packets are always re-sent so StyledPlayerList
 *       creating the objective after JOIN cannot wipe them.</li>
 *   <li><b>Skin &amp; display fidelity:</b> Ghost entries carry the remote player's signed
 *       {@code textures} property and mirror local StyledPlayerList formatting (world icon, role/AFK/test
 *       badges, gradient or status-colored nickname, and {@code [★ N]} right-column score).</li>
 * </ul>
 */
public final class CrossServerTabManager {
    // TAB sort priorities (higher value sorts closer to the top of the player list)
    public static final int ORDER_MAYAK = 500;
    public static final int ORDER_OVERWORLD = 400;
    public static final int ORDER_NETHER = 300;
    public static final int ORDER_END = 200;
    public static final int ORDER_OTHER = 150;
    public static final int ORDER_CREATIVE = 100;

    // Per-player and per-viewer tracking caches (cleared on SERVER_STARTING and player DISCONNECT)
    private static final Map<UUID, Integer> LAST_LOCAL_ORDER = new ConcurrentHashMap<>();
    private static final Map<UUID, Set<UUID>> VIEWER_GHOSTS = new ConcurrentHashMap<>();
    private static final Map<UUID, Map<UUID, Integer>> VIEWER_GHOST_HASHES = new ConcurrentHashMap<>();
    private static final Map<UUID, Map<UUID, String>> VIEWER_GHOST_NAMES = new ConcurrentHashMap<>();
    /** StyledPlayerList's internal right-column TAB scoreboard objective name ("■SPL_OBJ"). */
    private static final String SPL_OBJECTIVE_NAME = "\u25A0SPL_OBJ";

    // Actions required when first introducing a remote ghost to a viewer's TAB list
    private static final EnumSet<ClientboundPlayerInfoUpdatePacket.Action> GHOST_ADD_ACTIONS = EnumSet.of(
            ClientboundPlayerInfoUpdatePacket.Action.ADD_PLAYER,
            ClientboundPlayerInfoUpdatePacket.Action.UPDATE_GAME_MODE,
            ClientboundPlayerInfoUpdatePacket.Action.UPDATE_LISTED,
            ClientboundPlayerInfoUpdatePacket.Action.UPDATE_LATENCY,
            ClientboundPlayerInfoUpdatePacket.Action.UPDATE_DISPLAY_NAME,
            ClientboundPlayerInfoUpdatePacket.Action.UPDATE_LIST_ORDER,
            ClientboundPlayerInfoUpdatePacket.Action.UPDATE_HAT
    );

    // Lighter action set for updating an already-added ghost without re-sending GameProfile/skin
    private static final EnumSet<ClientboundPlayerInfoUpdatePacket.Action> GHOST_UPDATE_ACTIONS = EnumSet.of(
            ClientboundPlayerInfoUpdatePacket.Action.UPDATE_LISTED,
            ClientboundPlayerInfoUpdatePacket.Action.UPDATE_LATENCY,
            ClientboundPlayerInfoUpdatePacket.Action.UPDATE_DISPLAY_NAME,
            ClientboundPlayerInfoUpdatePacket.Action.UPDATE_LIST_ORDER
    );

    /** Registers lifecycle, connection, and 2-second (40-tick) sync hooks for cross-server TAB state. */
    public static void init() {
        ServerLifecycleEvents.SERVER_STARTING.register(server -> {
            LAST_LOCAL_ORDER.clear();
            VIEWER_GHOSTS.clear();
            VIEWER_GHOST_HASHES.clear();
            VIEWER_GHOST_NAMES.clear();
        });

        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
            ServerPlayer joined = handler.getPlayer();
            UUID joinedId = joined.getUUID();

            // If this player was previously shown as a remote ghost to other viewers, remove that ghost immediately
            for (ServerPlayer viewer : server.getPlayerList().getPlayers()) {
                Set<UUID> ghosts = VIEWER_GHOSTS.get(viewer.getUUID());
                if (ghosts != null && ghosts.remove(joinedId)) {
                    Map<UUID, Integer> hashes = VIEWER_GHOST_HASHES.get(viewer.getUUID());
                    if (hashes != null) hashes.remove(joinedId);
                    Map<UUID, String> names = VIEWER_GHOST_NAMES.get(viewer.getUUID());
                    if (names != null) {
                        String oldName = names.remove(joinedId);
                        if (oldName != null) {
                            viewer.connection.send(new ClientboundResetScorePacket(oldName, SPL_OBJECTIVE_NAME));
                        }
                    }
                    viewer.connection.send(new ClientboundPlayerInfoRemovePacket(List.of(joinedId)));
                }
            }

            int order = computeListOrder(joined);
            LAST_LOCAL_ORDER.put(joinedId, order);

            // Push correct listOrder for everyone to the joining player and for joining player to everyone
            server.execute(() -> {
                List<ServerPlayer> all = server.getPlayerList().getPlayers();
                if (!all.isEmpty()) {
                    ClientboundPlayerInfoUpdatePacket orderAll = new ClientboundPlayerInfoUpdatePacket(
                            EnumSet.of(ClientboundPlayerInfoUpdatePacket.Action.UPDATE_LIST_ORDER), all);
                    joined.connection.send(orderAll);
                    ClientboundPlayerInfoUpdatePacket orderJoined = new ClientboundPlayerInfoUpdatePacket(
                            ClientboundPlayerInfoUpdatePacket.Action.UPDATE_LIST_ORDER, joined);
                    for (ServerPlayer viewer : all) {
                        viewer.connection.send(orderJoined);
                    }
                }
                syncGhostsToViewer(joined, ProxyBridge.getRemotePlayers(server));
            });
        });

        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
            UUID id = handler.getPlayer().getUUID();
            LAST_LOCAL_ORDER.remove(id);
            VIEWER_GHOSTS.remove(id);
            VIEWER_GHOST_HASHES.remove(id);
            VIEWER_GHOST_NAMES.remove(id);
        });

        ServerTickEvents.END_SERVER_TICK.register(server -> {
            int tick = server.getTickCount();
            if (tick % 40 != 0) return;

            List<ServerPlayer> players = server.getPlayerList().getPlayers();
            if (players.isEmpty()) return;

            // 1. Update local players' TAB listOrder if dimension changed
            List<ServerPlayer> changedOrder = null;
            for (ServerPlayer sp : players) {
                int order = computeListOrder(sp);
                Integer prev = LAST_LOCAL_ORDER.put(sp.getUUID(), order);
                if (prev == null || prev != order) {
                    if (changedOrder == null) changedOrder = new ArrayList<>();
                    changedOrder.add(sp);
                }
            }
            if (changedOrder != null && !changedOrder.isEmpty()) {
                ClientboundPlayerInfoUpdatePacket pkt = new ClientboundPlayerInfoUpdatePacket(
                        EnumSet.of(ClientboundPlayerInfoUpdatePacket.Action.UPDATE_LIST_ORDER), changedOrder);
                for (ServerPlayer viewer : players) {
                    viewer.connection.send(pkt);
                }
            }

            // 2. Broadcast local players to other servers via RadProxy bungeecord:main Forward
            List<ProxyBridge.RemotePlayerInfo> localSnapshot = buildLocalSnapshot(players);
            ProxyBridge.broadcastTabState(server, LhtrkAccessMod.getProxyServerName(), localSnapshot);

            // 3. Sync remote ghost players into every local viewer's TAB
            List<ProxyBridge.RemotePlayerInfo> remotePlayers = ProxyBridge.getRemotePlayers(server);
            for (ServerPlayer viewer : players) {
                syncGhostsToViewer(viewer, remotePlayers);
            }
        });
    }

    /** Computes the TAB {@code listOrder} for a local player (Creative always sorts at {@link #ORDER_CREATIVE}). */
    public static int computeListOrder(ServerPlayer player) {
        if (player == null) return ORDER_OTHER;
        if (LhtrkAccessMod.isCreativeServerMode()) {
            return ORDER_CREATIVE;
        }
        String dim = player.level().dimension().identifier().toString();
        return computeListOrderByDim(dim);
    }

    /** Maps a dimension identifier (or {@code "creative"}) to its TAB sort priority. */
    public static int computeListOrderByDim(String dim) {
        if (dim == null) return ORDER_OTHER;
        return switch (dim) {
            case "mayak:mayak" -> ORDER_MAYAK;
            case "minecraft:overworld" -> ORDER_OVERWORLD;
            case "minecraft:the_nether" -> ORDER_NETHER;
            case "minecraft:the_end" -> ORDER_END;
            case "creative" -> ORDER_CREATIVE;
            default -> ORDER_OTHER;
        };
    }

    /** Formats a Creative player's nickname with a warm gold-to-amber horizontal gradient. */
    public static Component formatCreativeNick(String name) {
        // Distinct warm gold -> amber gradient (#FFE66D -> #FF9F1C) so Creative players stand out cleanly in TAB
        return formatGradientNick(name, 0xFFE66D, 0xFF9F1C);
    }

    /** Linearly interpolates RGB color per character across {@code name} from {@code startRgb} to {@code endRgb}. */
    private static Component formatGradientNick(String name, int startRgb, int endRgb) {
        if (name == null || name.isEmpty()) return Component.empty();
        int r1 = (startRgb >> 16) & 0xFF, g1 = (startRgb >> 8) & 0xFF, b1 = startRgb & 0xFF;
        int r2 = (endRgb >> 16) & 0xFF, g2 = (endRgb >> 8) & 0xFF, b2 = endRgb & 0xFF;
        MutableComponent out = Component.empty();
        int len = name.length();
        for (int i = 0; i < len; i++) {
            float t = len == 1 ? 0f : (float) i / (float) (len - 1);
            int r = Math.round(r1 + (r2 - r1) * t);
            int g = Math.round(g1 + (g2 - g1) * t);
            int b = Math.round(b1 + (b2 - b1) * t);
            int rgb = (r << 16) | (g << 8) | b;
            out.append(Component.literal(String.valueOf(name.charAt(i))).withColor(rgb));
        }
        return out;
    }

    /**
     * Serializes all currently online local players into {@link ProxyBridge.RemotePlayerInfo} records
     * for broadcast over the proxy bridge (including role code, AFK/test flags, playtime, advancements,
     * and signed skin textures).
     */
    private static List<ProxyBridge.RemotePlayerInfo> buildLocalSnapshot(List<ServerPlayer> players) {
        boolean isCreative = LhtrkAccessMod.isCreativeServerMode();
        String selfServer = LhtrkAccessMod.getProxyServerName();
        List<ProxyBridge.RemotePlayerInfo> list = new ArrayList<>(players.size());

        for (ServerPlayer sp : players) {
            ProxyBridge.RemotePlayerInfo info = new ProxyBridge.RemotePlayerInfo();
            info.uuid = sp.getUUID().toString();
            info.name = sp.getName().getString();
            info.server = selfServer;
            info.dim = isCreative ? "creative" : sp.level().dimension().identifier().toString();
            if (LhtrkAccessMod.isModer(sp)) {
                info.role = 4;
            } else if (LhtrkAccessMod.isMedia(sp)) {
                info.role = MediaStreamTracker.isStreaming(sp.getUUID()) ? 3 : 2;
            } else if (LhtrkAccessMod.isFullPlayer(sp)) {
                info.role = 1;
            } else {
                info.role = 0;
            }
            info.afk = LhtrkAfkMod.isAfk(sp);
            info.testMode = LhtrkPlaceholdersMod.isInTestModePublic(sp);
            info.ping = sp.connection.latency();
            long localTicks = sp.getStats().getValue(Stats.CUSTOM.get(Stats.PLAY_TIME));
            ProxyBridge.recordLocalPlaytime(sp.getUUID(), localTicks, isCreative);
            info.playtimeTicks = localTicks;
            info.hasCustomBio = ProxyBridge.hasCustomBio(sp.getUUID());
            if (isCreative) {
                Integer syncedAdv = ProxyBridge.getRemoteAdvancements(sp.level().getServer(), sp.getUUID());
                info.advancements = syncedAdv != null ? syncedAdv : 0;
            } else {
                int adv = (int) LhtrkPlaceholdersMod.getCachedAdvancements(sp);
                ProxyBridge.recordLocalAdvancements(sp.getUUID(), adv);
                info.advancements = adv;
            }

            Collection<Property> textures = sp.getGameProfile().properties().get("textures");
            if (textures != null && !textures.isEmpty()) {
                Property tex = textures.iterator().next();
                info.skinValue = tex.value();
                info.skinSignature = tex.signature();
            }
            list.add(info);
        }
        return list;
    }

    /**
     * Computes a change-detection hash for a remote ghost's TAB appearance.
     * Package-private for unit testing.
     */
    static int ghostStateHash(ProxyBridge.RemotePlayerInfo rp) {
        if (rp == null) return 0;
        // Ping bucketed to 50ms steps: latency jitter alone must not resend UPDATE packets every sync.
        return java.util.Objects.hash(rp.name, rp.dim, rp.server, rp.role, rp.afk, rp.testMode,
                rp.advancements, rp.hasCustomBio, Math.max(0, rp.ping) / 50);
    }

    /**
     * Reconciles the set of remote ghost players displayed in {@code viewer}'s TAB list:
     * <ol>
     *   <li>Removes departed ghosts and resets their {@code ■SPL_OBJ} scoreboard entries.</li>
     *   <li>Resolves each ghost's advancement count (payload → ProxyBridge cache → local
     *       {@code bac_advancements} scoreboard fallback) and prepares a {@link FixedFormat} score
     *       packet for {@code ■SPL_OBJ}.</li>
     *   <li>Batches newly appearing ghosts into {@code GHOST_ADD_ACTIONS} and hash-changed ghosts
     *       into {@code GHOST_UPDATE_ACTIONS} via {@link PlayerInfoUpdatePacketAccessor}.</li>
     * </ol>
     */
    private static void syncGhostsToViewer(ServerPlayer viewer, List<ProxyBridge.RemotePlayerInfo> remotePlayers) {
        Set<UUID> shown = VIEWER_GHOSTS.computeIfAbsent(viewer.getUUID(), k -> ConcurrentHashMap.newKeySet());
        Map<UUID, Integer> hashes = VIEWER_GHOST_HASHES.computeIfAbsent(viewer.getUUID(), k -> new ConcurrentHashMap<>());
        Map<UUID, String> names = VIEWER_GHOST_NAMES.computeIfAbsent(viewer.getUUID(), k -> new ConcurrentHashMap<>());

        // Filter out invalid UUIDs and the viewer themselves (in case of brief overlap during server switch)
        Map<UUID, ProxyBridge.RemotePlayerInfo> currentMap = new HashMap<>();
        for (ProxyBridge.RemotePlayerInfo rp : remotePlayers) {
            UUID u = rp.parsedUuid();
            if (u != null && !u.equals(viewer.getUUID())) {
                currentMap.put(u, rp);
            }
        }

        // Remove ghosts no longer on remote server
        List<UUID> toRemove = new ArrayList<>();
        for (UUID oldId : shown) {
            if (!currentMap.containsKey(oldId)) {
                toRemove.add(oldId);
            }
        }
        if (!toRemove.isEmpty()) {
            shown.removeAll(toRemove);
            for (UUID remId : toRemove) {
                hashes.remove(remId);
                String oldName = names.remove(remId);
                if (oldName != null) {
                    viewer.connection.send(new ClientboundResetScorePacket(oldName, SPL_OBJECTIVE_NAME));
                }
            }
            viewer.connection.send(new ClientboundPlayerInfoRemovePacket(toRemove));
        }

        if (currentMap.isEmpty()) return;

        List<ClientboundPlayerInfoUpdatePacket.Entry> newEntries = new ArrayList<>();
        List<ClientboundPlayerInfoUpdatePacket.Entry> updateEntries = new ArrayList<>();
        List<ClientboundSetScorePacket> scorePackets = new ArrayList<>();

        for (Map.Entry<UUID, ProxyBridge.RemotePlayerInfo> e : currentMap.entrySet()) {
            UUID u = e.getKey();
            ProxyBridge.RemotePlayerInfo rp = e.getValue();
            String safeName = (rp.name != null && !rp.name.isBlank()) ? rp.name : "Player";

            // Resolve advancements with fallback to Main's cache / bac_advancements scoreboard so Creative players always show [★ N]
            int effectiveAdv = rp.advancements;
            if (effectiveAdv <= 0) {
                Integer cachedAdv = ProxyBridge.getRemoteAdvancements(viewer.level().getServer(), u);
                if (cachedAdv != null && cachedAdv > 0) {
                    effectiveAdv = cachedAdv;
                } else if (!LhtrkAccessMod.isCreativeServerMode() && viewer.level().getServer() != null) {
                    var sb = viewer.level().getServer().getScoreboard();
                    var obj = sb.getObjective("bac_advancements");
                    if (obj != null) {
                        var score = sb.getPlayerScoreInfo(net.minecraft.world.scores.ScoreHolder.forNameOnly(safeName), obj);
                        if (score != null && score.value() > 0) {
                            effectiveAdv = score.value();
                            ProxyBridge.recordLocalAdvancements(u, effectiveAdv);
                        }
                    }
                }
            }

            // Always send right-column score packet (■SPL_OBJ) so it is never lost if StyledPlayerList creates ■SPL_OBJ after JOIN
            Component rightText = effectiveAdv > 0
                    ? Component.literal(" [").withStyle(ChatFormatting.DARK_GRAY)
                            .append(Component.literal("\u2605 " + effectiveAdv).withColor(0xFEE440))
                            .append(Component.literal("]").withStyle(ChatFormatting.DARK_GRAY))
                    : Component.empty();
            scorePackets.add(new ClientboundSetScorePacket(
                    safeName,
                    SPL_OBJECTIVE_NAME,
                    0,
                    java.util.Optional.empty(),
                    java.util.Optional.of(new FixedFormat(rightText))
            ));

            // Skip PlayerInfoUpdate if nothing visible changed (reduces packet spam on 2s sync cadence)
            int hash = ghostStateHash(rp);
            Integer previousHash = hashes.get(u);
            if (shown.contains(u) && previousHash != null && previousHash == hash) {
                continue; // Нічого не змінилось у профілі/іконках — PlayerInfoUpdate не пересилаємо.
            }
            ClientboundPlayerInfoUpdatePacket.Entry entry = buildGhostEntry(u, rp);
            hashes.put(u, hash);
            names.put(u, entry.profile().name());
            if (shown.add(u)) {
                newEntries.add(entry);
            } else {
                updateEntries.add(entry);
            }
        }

        // Inject synthetic entries via PlayerInfoUpdatePacketAccessor since vanilla constructors require real ServerPlayers
        if (!newEntries.isEmpty()) {
            ClientboundPlayerInfoUpdatePacket pkt = new ClientboundPlayerInfoUpdatePacket(GHOST_ADD_ACTIONS, List.of());
            ((PlayerInfoUpdatePacketAccessor) pkt).lhtrk$setEntries(newEntries);
            viewer.connection.send(pkt);
        }
        if (!updateEntries.isEmpty()) {
            ClientboundPlayerInfoUpdatePacket pkt = new ClientboundPlayerInfoUpdatePacket(GHOST_UPDATE_ACTIONS, List.of());
            ((PlayerInfoUpdatePacketAccessor) pkt).lhtrk$setEntries(updateEntries);
            viewer.connection.send(pkt);
        }
        for (ClientboundSetScorePacket sp : scorePackets) {
            viewer.connection.send(sp);
        }
    }

    /** Constructs a synthetic TAB entry (GameProfile + skin + formatted display name + listOrder) for a remote ghost player. */
    private static ClientboundPlayerInfoUpdatePacket.Entry buildGhostEntry(UUID uuid, ProxyBridge.RemotePlayerInfo rp) {
        PropertyMap props = PropertyMap.EMPTY;
        if (rp.skinValue != null && !rp.skinValue.isEmpty()) {
            Property tex = rp.skinSignature != null && !rp.skinSignature.isEmpty()
                    ? new Property("textures", rp.skinValue, rp.skinSignature)
                    : new Property("textures", rp.skinValue);
            props = new PropertyMap(ImmutableMultimap.of("textures", tex));
        }
        String safeName = rp.name != null && !rp.name.isBlank() ? rp.name : "Player";
        GameProfile profile = new GameProfile(uuid, safeName, props);

        LhtrkPlaceholdersMod.PlaceholdersConfig cfg = LhtrkPlaceholdersMod.getConfig();
        boolean isCreative = "creative".equalsIgnoreCase(rp.dim) || "creative".equalsIgnoreCase(rp.server);

        String worldIcon = switch (rp.dim != null ? rp.dim : "") {
            case "mayak:mayak" -> cfg.worldIconMayak;
            case "minecraft:overworld" -> cfg.worldIconOverworld;
            case "minecraft:the_nether" -> cfg.worldIconNether;
            case "minecraft:the_end" -> cfg.worldIconEnd;
            case "creative" -> cfg.worldIconCreative;
            default -> isCreative ? cfg.worldIconCreative : cfg.worldIconOther;
        };

        String roleBadge = switch (rp.role) {
            case 4 -> cfg.moderBadge;
            case 3 -> cfg.mediaLiveBadge;
            case 2 -> cfg.mediaBadge;
            case 1 -> rp.hasCustomBio
                    ? (cfg.playerBioBadge != null && !cfg.playerBioBadge.isEmpty() ? cfg.playerBioBadge : "\u2736")
                    : cfg.playerBadge;
            default -> cfg.guestBadge;
        };
        int roleColor = rp.role == 0 ? 0x888888 : 0xFFFFFF;

        MutableComponent display = Component.empty()
                .append(Component.literal(worldIcon).withColor(0xFFFFFF))
                .append(Component.literal(roleBadge).withColor(roleColor));
        if (rp.afk) {
            display.append(Component.literal(cfg.afkBadgeText).withColor(0xFFFFFF));
        }
        if (rp.testMode) {
            display.append(Component.literal(cfg.testBadgeText).withColor(0xFFFFFF));
        }
        display.append(Component.literal(" "));

        if (rp.afk) {
            display.append(Component.literal(safeName).withStyle(ChatFormatting.GRAY));
        } else if (rp.testMode) {
            display.append(Component.literal(safeName).withStyle(ChatFormatting.RED));
        } else if (isCreative) {
            display.append(formatCreativeNick(safeName));
        } else if (rp.role == 0) {
            display.append(Component.literal(safeName).withColor(0xAAAAAA));
        } else {
            display.append(formatGradientNick(safeName, 0x00F5D4, 0x9B5DE5));
        }

        int listOrder = isCreative ? ORDER_CREATIVE : computeListOrderByDim(rp.dim);
        GameType gameType = isCreative ? GameType.CREATIVE : GameType.SURVIVAL;

        return new ClientboundPlayerInfoUpdatePacket.Entry(
                uuid,
                profile,
                true,
                Math.max(0, rp.ping),
                gameType,
                display,
                true,
                listOrder,
                null
        );
    }
}
