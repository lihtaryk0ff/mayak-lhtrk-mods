package lhtrk_sndct.zones;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import com.mojang.brigadier.arguments.BoolArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import lhtrk_sndct.access.ActionBarBus;
import lhtrk_sndct.access.LhtrkAccessMod;
import lhtrk_sndct.core.LhtrkJson;
import lhtrk_sndct.core.LhtrkPerms;
import lhtrk_sndct.core.LhtrkText;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.loader.api.FabricLoader;
import com.mojang.math.Transformation;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.network.protocol.game.ClientboundAddEntityPacket;
import net.minecraft.network.protocol.game.ClientboundRemoveEntitiesPacket;
import net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Brightness;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3f;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Fabric entrypoint and core state manager for the {@code lhtrk_zones} module.
 *
 * <p><b>Data files owned:</b>
 * <ul>
 *   <li>{@code config/lhtrk_zones.json} &mdash; global zone settings, player/system regions
 *       (rectangular or arbitrary polygons), expansion sub-slots, and infrastructure POIs.</li>
 *   <li>{@code config/lhtrk_coops.json} &mdash; managed via {@link #COOP_MANAGER} ({@link CoopManager}).</li>
 * </ul>
 *
 * <p><b>Cross-module APIs &amp; bridges:</b>
 * <ul>
 *   <li>Exposes read-only queries via {@link MayakZonesAPI} (consumed by {@code lhtrk-profile}'s
 *       {@code ZonesBridge} and registered as the creative-access zone check in {@link LhtrkAccessMod}).</li>
 *   <li>Sends throttled enter/leave ActionBar notifications via {@link ActionBarBus} (10 min cooldown).</li>
 *   <li>Syncs all markers to BlueMap via optional {@link BlueMapBridge} when {@code bluemap} is loaded.</li>
 * </ul>
 *
 * <p><b>Key invariants:</b>
 * <ul>
 *   <li><b>Levels 0..3:</b> Level 0 = temporary (14 d default, 0 expansion slots); Level 1 = permanent
 *       (up to 3 slots); Level 2 = developed (up to 6 slots + unlocks a 2nd temporary zone &ge; 256 bl.
 *       away); Level 3 = center (up to 12 slots, gold BlueMap outline).</li>
 *   <li><b>Self-renew window:</b> Temporary zones and temporary sub-slots can be self-renewed
 *       ({@code /zone renew}) at most {@code maxSelfRenews} (default 1) time for +{@code renewAddDays}
 *       (7 d) when remaining time falls inside {@code [renewWindowMinDays, renewWindowMaxDays]} (0..5 d).
 *       48-hour expiry reminders fire on join and every 5 minutes.</li>
 *   <li><b>Grants:</b> Staff can issue timed Level 2/3 project grants ({@code /zone admin grant})
 *       with {@code isGrant=true} and {@code permanent=false} until promoted.</li>
 *   <li><b>Non-conflicting grey buffers:</b> {@code bufferBlocksConflict} defaults to {@code false},
 *       meaning grey 32&times;32 outer-ring expansion slots may visually overlap neighboring buffers
 *       and only actual occupied zone/sub-slot footprints block placement.</li>
 *   <li><b>System islands:</b> {@code mayak_island} and {@code public_build_island} are auto-seeded
 *       as permanent polygon regions on startup if missing.</li>
 * </ul>
 */
public class LhtrkZonesMod implements ModInitializer {
    public static final String MOD_ID = "lhtrk_zones";
    public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    private static final DateTimeFormatter DATE_FMT =
            DateTimeFormatter.ofPattern("dd.MM.yyyy").withZone(ZoneId.of("Europe/Kyiv"));
    private static final long DAY_MS = 86_400_000L;
    private static final long NOTIFY_COOLDOWN_MS = 10L * 60_000L; // 10 хвилин антиспам
    private static final int PREVIEW_PARTICLE_RED = 0xFF3344;
    private static final int MAX_MEMBERS_PER_ZONE = 5;
    private static final int MAX_SUBZONES_PER_MEMBER = 3;

    private static Path configPath;
    private static Path serverDir;
    private static ZonesConfig config = new ZonesConfig();
    private static final CoopManager COOP_MANAGER = new CoopManager();
    private static boolean blueMapAvailable = false;

    public static CoopManager getCoopManager() {
        return COOP_MANAGER;
    }

    private static final Map<UUID, String> PLAYER_CURRENT_ZONE = new HashMap<>();
    private static final Map<String, Long> PLAYER_ZONE_LAST_NOTIFY_MS = new HashMap<>();
    private static final Map<UUID, BorderPreview> ACTIVE_PREVIEWS = new HashMap<>();

    private static final Identifier BORDER_BEAM_MODEL =
            Identifier.fromNamespaceAndPath("mayak", "region_border_beam");

    private static class BorderPreview {
        final List<RegionGrid.GridCell> claimedCells;
        final List<double[]> fallbackRects;
        long expiresAtMs;
        boolean permanent;
        double lastCenterY;
        int[] virtualEntityIds = new int[0];

        BorderPreview(List<RegionGrid.GridCell> claimedCells, List<double[]> fallbackRects,
                      long expiresAtMs, boolean permanent) {
            this.claimedCells = claimedCells;
            this.fallbackRects = fallbackRects;
            this.expiresAtMs = expiresAtMs;
            this.permanent = permanent;
        }
    }

    // ==================== CONFIG & DATA MODELS ====================

    /** Root configuration and persisted state stored in {@code config/lhtrk_zones.json}. */
    public static class ZonesConfig {
        public String blueMapId = "mayak";
        public int defaultSizeBlocks = 64;
        public int subZoneSizeBlocks = 32;
        public int playerBufferBlocks = 16;
        public int subZoneBufferBlocks = 16;
        public boolean bufferBlocksConflict = false;
        public int tempDurationDays = 14;
        public int subTempDurationDays = 14;
        public int renewAddDays = 7;
        public int renewWindowMinDays = 0;
        public int renewWindowMaxDays = 5;
        public int maxSelfRenews = 1;
        public int grantDefaultDays = 30;
        public int level0MaxCells = 4;
        public int level1MaxCells = 6;
        public int level2MaxCells = 10;
        public int level3MaxCells = 16;
        public int level1MaxSubs = 3;
        public int level2MaxSubs = 6;
        public int level3MaxSubs = 12;
        public int minSecondZoneDistanceBlocks = 256;
        public int coopMaxMembers = 6;
        public int coopLeaveCooldownDays = 7;
        public int coopNewbieMinDays = 7;
        public int coopVoteHours = 24;
        public int moveCooldownHours = 24;
        public int memberCooldownHours = 24;
        public int editCooldownMinutes = 10;
        public int spawnProtectBlocks = 32;
        public String discordUrl = "https://discord.gg/gxEgpubfqa";
        public String webMapUrl = "http://51.195.148.135:40001";
        public List<String> purposes = new ArrayList<>(ZonePurpose.DEFAULT_PURPOSES);
        public List<ZoneEntry> zones = new ArrayList<>();
        public List<ZoneEntry> expiredZones = new ArrayList<>();
        public List<InfraPoi> infraPois = new ArrayList<>();
    }

    /** Staff-managed infrastructure marker (bridge, metro station, or port) rendered on BlueMap. */
    public static class InfraPoi {
        public String id;
        public String type; // bridge, metro, port
        public String name;
        public double x;
        public double y;
        public double z;
    }

    /**
     * 32&times;32 block expansion sub-slot attached to one of the 12 outer-ring cells (4&times;4 grid
     * excluding the center 2&times;2) of a parent zone. Starts temporary (14 d) until approved by staff.
     */
    public static class SubZone {
        public String memberUuid;
        public String memberName;
        public int slotCol = -1; // 0..3
        public int slotRow = -1; // 0..3
        public int centerBlockX;
        public int centerBlockZ;
        public int sizeBlocks = 32;
        public long createdAtMs;
        public Boolean permanent = null; // null on legacy JSON -> migrated to true
        public long expiresAtMs = 0L;
        public int renewCount = 0;
        public boolean reminded48h = false;

        public boolean isPermanent() {
            return permanent == null || permanent;
        }

        public double minBlockX() {
            return centerBlockX - (sizeBlocks / 2.0);
        }

        public double maxBlockX() {
            return minBlockX() + sizeBlocks;
        }

        public double minBlockZ() {
            return centerBlockZ - (sizeBlocks / 2.0);
        }

        public double maxBlockZ() {
            return minBlockZ() + sizeBlocks;
        }

        public boolean containsBlock(int bx, int bz) {
            double x = bx + 0.5;
            double z = bz + 0.5;
            return x >= minBlockX() && x <= maxBlockX() && z >= minBlockZ() && z <= maxBlockZ();
        }
    }

    /**
     * Single player or system region entry supporting either a centered square (plus {@link SubZone}
     * outer-ring slots) or an arbitrary polygon, with lazy cached bounding-box acceleration.
     */
    public static class ZoneEntry {
        public String id;
        public String ownerUuid;
        public String ownerName;
        public String name;
        public String style = "medieval";
        public List<String> styles = new ArrayList<>();
        public String customStyleName = null;
        public String customStyleDescription = null;
        public String purpose = null;
        public List<RegionGrid.GridCell> cells = new ArrayList<>();
        public int level = -1; // -1 on legacy JSON -> migrated: permanent ? 1 : 0
        public boolean isGrant = false;
        public int renewCount = 0;
        public boolean reminded48h = false;
        public boolean openToNeighbors = false;
        public String baseType = null; // private, open, proposals
        public Integer centerBlockX = null;
        public Integer centerBlockZ = null;
        public Integer sizeBlocks = null;
        public int centerChunkX;
        public int centerChunkZ;
        public int sizeChunks = 4;
        public float markerY = 70.0f;
        public boolean permanent = false;
        public long createdAtMs;
        public long expiresAtMs;
        public long expiredAtMs = 0L;
        public long lastMovedAtMs;
        public long lastEditedAtMs;
        public List<String> members = new ArrayList<>();
        public Map<String, Long> memberAddedAtMs = new HashMap<>();
        public Map<String, String> memberSpecs = new HashMap<>();
        public List<SubZone> subZones = new ArrayList<>();
        public Map<String, Long> memberCooldowns = new HashMap<>();
        public List<double[]> polygon = null;
        public String customBadge = null;
        public String customNote = null;
        public String customColorHex = null;

        public transient double cachedMinX;
        public transient double cachedMaxX;
        public transient double cachedMinZ;
        public transient double cachedMaxZ;
        public transient boolean bboxValid = false;

        public int resolvedLevel() {
            if (level >= 0) return Math.min(3, level);
            return permanent ? 1 : 0;
        }

        public String resolvedBaseType() {
            if (baseType != null && !baseType.isBlank()) return baseType;
            return openToNeighbors ? "open" : "private";
        }

        public int resolvedSizeBlocks() {
            if (sizeBlocks != null && sizeBlocks >= 16) return sizeBlocks;
            return Math.max(1, sizeChunks) * 16;
        }

        public int resolvedCenterBlockX() {
            if (centerBlockX != null) return centerBlockX;
            return centerChunkX * 16 + 8;
        }

        public int resolvedCenterBlockZ() {
            if (centerBlockZ != null) return centerBlockZ;
            return centerChunkZ * 16 + 8;
        }

        public void invalidateBounds() {
            bboxValid = false;
        }

        public void ensureBounds() {
            if (bboxValid) return;
            if (cells != null && !cells.isEmpty()) {
                double minX = Double.POSITIVE_INFINITY;
                double maxX = Double.NEGATIVE_INFINITY;
                double minZ = Double.POSITIVE_INFINITY;
                double maxZ = Double.NEGATIVE_INFINITY;
                for (RegionGrid.GridCell c : cells) {
                    if (c == null) continue;
                    minX = Math.min(minX, c.minBlockX());
                    maxX = Math.max(maxX, c.maxBlockX());
                    minZ = Math.min(minZ, c.minBlockZ());
                    maxZ = Math.max(maxZ, c.maxBlockZ());
                }
                cachedMinX = minX;
                cachedMaxX = maxX;
                cachedMinZ = minZ;
                cachedMaxZ = maxZ;
            } else if (polygon != null && polygon.size() >= 3) {
                double minX = Double.POSITIVE_INFINITY;
                double maxX = Double.NEGATIVE_INFINITY;
                double minZ = Double.POSITIVE_INFINITY;
                double maxZ = Double.NEGATIVE_INFINITY;
                for (double[] p : polygon) {
                    if (p == null || p.length < 2) continue;
                    minX = Math.min(minX, p[0]);
                    maxX = Math.max(maxX, p[0]);
                    minZ = Math.min(minZ, p[1]);
                    maxZ = Math.max(maxZ, p[1]);
                }
                cachedMinX = minX;
                cachedMaxX = maxX;
                cachedMinZ = minZ;
                cachedMaxZ = maxZ;
            } else {
                cachedMinX = resolvedCenterBlockX() - (resolvedSizeBlocks() / 2.0);
                cachedMaxX = cachedMinX + resolvedSizeBlocks();
                cachedMinZ = resolvedCenterBlockZ() - (resolvedSizeBlocks() / 2.0);
                cachedMaxZ = cachedMinZ + resolvedSizeBlocks();
            }
            bboxValid = true;
        }

        public double minBlockX() {
            ensureBounds();
            return cachedMinX;
        }

        public double maxBlockX() {
            ensureBounds();
            return cachedMaxX;
        }

        public double minBlockZ() {
            ensureBounds();
            return cachedMinZ;
        }

        public double maxBlockZ() {
            ensureBounds();
            return cachedMaxZ;
        }

        public boolean hasCells() {
            return cells != null && !cells.isEmpty();
        }

        public String displayStyleLabel() {
            if (customStyleName != null && !customStyleName.isBlank()) {
                return customStyleName.trim();
            }
            if (styles != null && !styles.isEmpty()) {
                List<String> labels = new ArrayList<>();
                for (String s : styles) {
                    labels.add(ZoneStyle.fromId(s).displayName);
                }
                return String.join(" + ", labels);
            }
            return ZoneStyle.fromId(style).displayName;
        }

        public boolean containsBlock(int bx, int bz) {
            ensureBounds();
            if (cells != null && !cells.isEmpty()) {
                int gx = RegionGrid.blockToGrid(bx);
                int gz = RegionGrid.blockToGrid(bz);
                for (RegionGrid.GridCell c : cells) {
                    if (c != null && c.gx == gx && c.gz == gz) return true;
                }
                return false;
            }
            double x = bx + 0.5;
            double z = bz + 0.5;
            boolean insideBBox = x >= cachedMinX && x <= cachedMaxX && z >= cachedMinZ && z <= cachedMaxZ;
            if (polygon != null && polygon.size() >= 3) {
                if (insideBBox && pointInPolygon(x, z, polygon)) {
                    return true;
                }
            } else if (insideBBox) {
                return true;
            }
            if (subZones != null) {
                for (SubZone sub : subZones) {
                    if (sub.containsBlock(bx, bz)) return true;
                }
            }
            return false;
        }
    }

    private static boolean pointInPolygon(double x, double z, List<double[]> poly) {
        boolean inside = false;
        int n = poly.size();
        for (int i = 0, j = n - 1; i < n; j = i++) {
            double xi = poly.get(i)[0], zi = poly.get(i)[1];
            double xj = poly.get(j)[0], zj = poly.get(j)[1];
            boolean intersect = ((zi > z) != (zj > z))
                    && (x < (xj - xi) * (z - zi) / ((zj - zi) == 0 ? 1e-9 : (zj - zi)) + xi);
            if (intersect) inside = !inside;
        }
        return inside;
    }

    // ==================== LIFECYCLE & SERVER TICK ====================

    @Override
    public void onInitialize() {
        blueMapAvailable = FabricLoader.getInstance().isModLoaded("bluemap");

        ServerLifecycleEvents.SERVER_STARTING.register(server -> {
            serverDir = server.getServerDirectory();
            configPath = serverDir.resolve("config").resolve("lhtrk_zones.json");
            COOP_MANAGER.init(serverDir.resolve("config").resolve("lhtrk_coops.json"));
            reloadConfig();
            ensureDefaultPermanentZones();
            PLAYER_CURRENT_ZONE.clear();
            PLAYER_ZONE_LAST_NOTIFY_MS.clear();
            ACTIVE_PREVIEWS.clear();
            cleanupExpiredZones();
            COOP_MANAGER.cleanupExpired(System.currentTimeMillis());
            syncBlueMap();
        });

        if (blueMapAvailable) {
            try {
                BlueMapBridge.init();
            } catch (Throwable t) {
                LOGGER.warn("Не вдалося ініціалізувати BlueMapBridge: {}", t.getMessage());
                blueMapAvailable = false;
            }
        }

        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
            ServerPlayer player = handler.getPlayer();
            long now = System.currentTimeMillis();
            long profileFirstJoin = readProfileFirstJoinMs(player.getUUID());
            COOP_MANAGER.recordFirstSeen(player.getUUID(), player.getName().getString(), now, profileFirstJoin);

            if (!LhtrkAccessMod.isFullPlayer(player)) return;
            notifyExpiringForPlayer(player, now, false);
        });

        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
            UUID id = handler.getPlayer().getUUID();
            PLAYER_CURRENT_ZONE.remove(id);
            String prefix = id.toString() + ":";
            PLAYER_ZONE_LAST_NOTIFY_MS.entrySet().removeIf(e -> e.getKey().startsWith(prefix));
            ACTIVE_PREVIEWS.remove(id);
        });

        ServerTickEvents.END_SERVER_TICK.register(this::onServerTick);
        LhtrkAccessMod.setCreativeAccessZoneCheck(sp ->
                MayakZonesAPI.getPlayerRegionSummary(sp.getUUID(), sp.getName().getString()) != null);
        registerCommands();
        LOGGER.info("Модуль LHTRK sndct Zones завантажено! (BlueMap={})", blueMapAvailable);
    }

    /**
     * Periodic tick handler:
     * <ul>
     *   <li>Every 6000 ticks (5 min): purges expired temporary zones/sub-slots/coop votes and sends 48 h reminders.</li>
     *   <li>Every 10 ticks (0.5 s): renders active red dust border previews and checks Mayak zone enter/leave.</li>
     * </ul>
     */
    private void onServerTick(MinecraftServer server) {
        int tick = server.getTickCount();
        long now = System.currentTimeMillis();

        // Очищення прострочених зон/суб-слотів/голосувань та 48-годинні нагадування раз на 5 хвилин
        if (tick % 6000 == 0) {
            if (cleanupExpiredZones()) {
                syncBlueMap();
            }
            COOP_MANAGER.cleanupExpired(now);
            for (ServerPlayer sp : server.getPlayerList().getPlayers()) {
                notifyExpiringForPlayer(sp, now, true);
            }
        }

        // Віртуальні променеві межі (Client-only Display.ItemDisplay, без спаму частинками)
        if (tick % 10 == 0 && !ACTIVE_PREVIEWS.isEmpty()) {
            ServerLevel mayak = server.getLevel(LhtrkAccessMod.MAYAK_DIM);
            var it = ACTIVE_PREVIEWS.entrySet().iterator();
            while (it.hasNext()) {
                var e = it.next();
                BorderPreview p = e.getValue();
                ServerPlayer player = server.getPlayerList().getPlayer(e.getKey());
                if (player == null || mayak == null || !player.level().dimension().equals(LhtrkAccessMod.MAYAK_DIM)) {
                    if (player != null) clearBorderBeamDisplays(player, p);
                    it.remove();
                    continue;
                }
                if (!p.permanent && now >= p.expiresAtMs) {
                    clearBorderBeamDisplays(player, p);
                    it.remove();
                    continue;
                }
                double targetY = player.getY() + 1.0;
                if (p.virtualEntityIds.length == 0 || Math.abs(targetY - p.lastCenterY) > 6.0) {
                    spawnBorderBeamDisplays(mayak, player, p);
                }
            }
        }

        // Перевірка входу/виходу в зони на Маяку (раз на 10 тіків = 0.5с, без спаму)
        if (tick % 10 == 0 && !config.zones.isEmpty()) {
            ServerLevel mayak = server.getLevel(LhtrkAccessMod.MAYAK_DIM);
            if (mayak == null) return;

            for (ServerPlayer player : mayak.players()) {
                UUID uuid = player.getUUID();
                ZoneEntry current = findZoneAt(player.getBlockX(), player.getBlockZ(), now);
                String newId = current != null ? current.id : null;
                String prevId = PLAYER_CURRENT_ZONE.get(uuid);

                if ((newId == null && prevId == null) || (newId != null && newId.equals(prevId))) {
                    continue;
                }

                if (newId == null) {
                    ZoneEntry prevZone = findById(prevId);
                    PLAYER_CURRENT_ZONE.remove(uuid);
                    if (prevZone != null) {
                        String key = uuid + ":leave:" + prevId;
                        long lastNotify = PLAYER_ZONE_LAST_NOTIFY_MS.getOrDefault(key, 0L);
                        if (now - lastNotify >= NOTIFY_COOLDOWN_MS) {
                            PLAYER_ZONE_LAST_NOTIFY_MS.put(key, now);
                            ActionBarBus.set(player, ActionBarBus.CH_ZONE, ActionBarBus.PRIO_ZONE,
                                    Component.literal("◇ Ви вийшли з регіону: " + prevZone.name).withColor(0xAAAAAA), 2_500L);
                        }
                    }
                } else {
                    PLAYER_CURRENT_ZONE.put(uuid, newId);
                    String key = uuid + ":enter:" + newId;
                    long lastNotify = PLAYER_ZONE_LAST_NOTIFY_MS.getOrDefault(key, 0L);
                    if (now - lastNotify >= NOTIFY_COOLDOWN_MS) {
                        PLAYER_ZONE_LAST_NOTIFY_MS.put(key, now);
                        ZoneStyle style = ZoneStyle.fromId(current.style);
                        int enterColor = parseHexColor(current.customColorHex, style.colorRgb);
                        String badgeLabel = (current.customBadge != null && !current.customBadge.isBlank())
                                ? current.customBadge : style.displayName;
                        String prefix = (current.permanent && current.resolvedLevel() >= 3) ? "★ " : (current.permanent ? "✦ " : "⏳ ");
                        MutableComponent enterMsg = Component.literal(prefix + current.name)
                                .withColor(enterColor)
                                .append(Component.literal(" • " + badgeLabel).withColor(0xE2E8F0));
                        if (current.purpose != null && !current.purpose.isBlank()) {
                            enterMsg.append(Component.literal(" [" + current.purpose + "]").withColor(0x00F5D4));
                        }
                        if (current.ownerUuid != null && !current.ownerUuid.isBlank() && !"server".equalsIgnoreCase(current.ownerUuid)) {
                            enterMsg.append(Component.literal(" (" + current.ownerName + ")").withColor(0x94A3B8));
                        }
                        ActionBarBus.set(player, ActionBarBus.CH_ZONE, ActionBarBus.PRIO_ZONE, enterMsg, 3_500L);
                    }
                }
            }
        }
    }

    // ==================== COMMAND REGISTRATION ====================

    private void registerCommands() {
        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) -> {
            for (String regRoot : new String[]{"region", "регіон", "reg", "рег"}) {
                dispatcher.register(Commands.literal(regRoot)
                        .requires(src -> src.getEntity() instanceof ServerPlayer sp
                                && (LhtrkAccessMod.isConsoleOrOp(src) || LhtrkAccessMod.isFullPlayer(sp)))
                        .executes(ctx -> {
                            RegionDialog.openMain(ctx.getSource().getPlayerOrException());
                            return 1;
                        }));
            }

            // OP-only UI Tour command for automated live screenshot QA: /regtour <player> <screen>
            dispatcher.register(Commands.literal("regtour")
                    .requires(LhtrkAccessMod::isConsoleOrOp)
                    .then(Commands.argument("player", StringArgumentType.word())
                            .then(Commands.argument("screen", StringArgumentType.word())
                                    .executes(ctx -> {
                                        String pName = StringArgumentType.getString(ctx, "player");
                                        String screen = StringArgumentType.getString(ctx, "screen");
                                        ServerPlayer target = ctx.getSource().getServer().getPlayerList().getPlayerByName(pName);
                                        if (target == null) {
                                            ctx.getSource().sendFailure(Component.literal("Player not online: " + pName));
                                            return 0;
                                        }
                                        boolean ok = RegionDialog.openTourScreen(target, screen);
                                        if (!ok) {
                                            ctx.getSource().sendFailure(Component.literal("Unknown region screen: " + screen));
                                            return 0;
                                        }
                                        ctx.getSource().sendSuccess(() -> Component.literal("Opened region/" + screen + " for " + pName), false);
                                        return 1;
                                    }))));

            for (String root : new String[]{"zone", "zn"}) {
                dispatcher.register(Commands.literal(root)
                        .requires(src -> LhtrkAccessMod.isConsoleOrOp(src)
                                || (src.getEntity() instanceof ServerPlayer sp && LhtrkAccessMod.isFullPlayer(sp)))
                        .executes(ctx -> {
                            ServerPlayer player = ctx.getSource().getPlayerOrException();
                            RegionDialog.openMain(player);
                            return 1;
                        })
                        .then(Commands.literal("create")
                                .then(Commands.argument("name", StringArgumentType.greedyString())
                                        .executes(ctx -> {
                                            ServerPlayer player = ctx.getSource().getPlayerOrException();
                                            String name = StringArgumentType.getString(ctx, "name").trim();
                                            RegionDialog.openCreateWithPrefilledName(player, name);
                                            return 1;
                                        })))
                        .then(Commands.literal("move")
                                .executes(ctx -> moveOwnZone(ctx.getSource().getPlayerOrException())))
                        .then(Commands.literal("rename")
                                .then(Commands.argument("name", StringArgumentType.greedyString())
                                        .executes(ctx -> renameOwnZone(ctx.getSource().getPlayerOrException(), StringArgumentType.getString(ctx, "name").trim()))))
                        .then(Commands.literal("style")
                                .then(Commands.argument("style", StringArgumentType.word())
                                        .suggests((ctx, builder) -> SharedSuggestionProvider.suggest(ZoneStyle.ids(), builder))
                                        .executes(ctx -> changeOwnStyle(ctx.getSource().getPlayerOrException(), StringArgumentType.getString(ctx, "style")))))
                        .then(Commands.literal("purpose")
                                .then(Commands.argument("purpose", StringArgumentType.greedyString())
                                        .suggests((ctx, builder) -> {
                                            List<String> opts = new ArrayList<>(getConfiguredPurposes());
                                            opts.add("clear");
                                            return SharedSuggestionProvider.suggest(opts, builder);
                                        })
                                        .executes(ctx -> changeOwnPurpose(ctx.getSource().getPlayerOrException(), StringArgumentType.getString(ctx, "purpose")))))
                        .then(Commands.literal("renew")
                                .executes(ctx -> renewOwnZoneOrSub(ctx.getSource().getPlayerOrException(), null))
                                .then(Commands.argument("name", StringArgumentType.greedyString())
                                        .executes(ctx -> renewOwnZoneOrSub(ctx.getSource().getPlayerOrException(), StringArgumentType.getString(ctx, "name").trim()))))
                        .then(Commands.literal("open")
                                .then(Commands.argument("allowed", BoolArgumentType.bool())
                                        .executes(ctx -> changeOwnOpen(ctx.getSource().getPlayerOrException(), BoolArgumentType.getBool(ctx, "allowed")))))
                        .then(Commands.literal("status")
                                .then(Commands.argument("type", StringArgumentType.word())
                                        .suggests((ctx, builder) -> SharedSuggestionProvider.suggest(List.of("private", "open", "proposals"), builder))
                                        .executes(ctx -> changeOwnBaseType(ctx.getSource().getPlayerOrException(), StringArgumentType.getString(ctx, "type")))))
                        .then(Commands.literal("add")
                                .then(Commands.argument("player", StringArgumentType.word())
                                        .suggests((ctx, builder) -> SharedSuggestionProvider.suggest(ctx.getSource().getServer().getPlayerNames(), builder))
                                        .executes(ctx -> modifyMember(ctx.getSource().getPlayerOrException(), StringArgumentType.getString(ctx, "player"), true))))
                        .then(Commands.literal("remove")
                                .then(Commands.argument("player", StringArgumentType.word())
                                        .executes(ctx -> modifyMember(ctx.getSource().getPlayerOrException(), StringArgumentType.getString(ctx, "player"), false))))
                        .then(Commands.literal("leave")
                                .executes(ctx -> leaveZone(ctx.getSource().getPlayerOrException())))
                        .then(Commands.literal("show")
                                .executes(ctx -> showOwnBorder(ctx.getSource().getPlayerOrException())))
                        .then(Commands.literal("info")
                                .executes(ctx -> showZoneInfo(ctx.getSource().getPlayerOrException())))
                        .then(Commands.literal("delete")
                                .executes(ctx -> deleteOwnZone(ctx.getSource().getPlayerOrException())))
                        .then(Commands.literal("list")
                                .executes(ctx -> listZones(ctx.getSource())))
                        .then(Commands.literal("permanent")
                                .requires(LhtrkAccessMod::hasStaffAccess)
                                .then(Commands.argument("target", StringArgumentType.word())
                                        .suggests((ctx, builder) -> SharedSuggestionProvider.suggest(getZoneIdentifiers(), builder))
                                        .executes(ctx -> setZonePermanent(ctx.getSource(), StringArgumentType.getString(ctx, "target"), true, null))
                                        .then(Commands.argument("sizeChunks", IntegerArgumentType.integer(3, 15))
                                                .executes(ctx -> setZonePermanent(ctx.getSource(), StringArgumentType.getString(ctx, "target"), true, IntegerArgumentType.getInteger(ctx, "sizeChunks"))))))
                        .then(Commands.literal("unpermanent")
                                .requires(LhtrkAccessMod::hasStaffAccess)
                                .then(Commands.argument("target", StringArgumentType.word())
                                        .suggests((ctx, builder) -> SharedSuggestionProvider.suggest(getZoneIdentifiers(), builder))
                                        .executes(ctx -> setZonePermanent(ctx.getSource(), StringArgumentType.getString(ctx, "target"), false, null))))
                        .then(Commands.literal("adminremove")
                                .requires(LhtrkAccessMod::hasStaffAccess)
                                .then(Commands.argument("target", StringArgumentType.word())
                                        .suggests((ctx, builder) -> SharedSuggestionProvider.suggest(getZoneIdentifiers(), builder))
                                        .executes(ctx -> adminRemoveZone(ctx.getSource(), StringArgumentType.getString(ctx, "target")))))
                        .then(Commands.literal("adminkick")
                                .requires(LhtrkAccessMod::hasStaffAccess)
                                .then(Commands.argument("target", StringArgumentType.word())
                                        .suggests((ctx, builder) -> SharedSuggestionProvider.suggest(getZoneIdentifiers(), builder))
                                        .then(Commands.argument("member", StringArgumentType.word())
                                                .executes(ctx -> adminKickMember(ctx.getSource(), StringArgumentType.getString(ctx, "target"), StringArgumentType.getString(ctx, "member"))))))
                        .then(Commands.literal("poi")
                                .requires(LhtrkAccessMod::hasStaffAccess)
                                .then(Commands.literal("add")
                                        .then(Commands.argument("type", StringArgumentType.word())
                                                .suggests((ctx, builder) -> SharedSuggestionProvider.suggest(List.of("bridge", "metro", "port"), builder))
                                                .then(Commands.argument("name", StringArgumentType.greedyString())
                                                        .executes(ctx -> addInfraPoi(ctx.getSource().getPlayerOrException(), StringArgumentType.getString(ctx, "type"), StringArgumentType.getString(ctx, "name").trim())))))
                                .then(Commands.literal("remove")
                                        .then(Commands.argument("name", StringArgumentType.greedyString())
                                                .executes(ctx -> removeInfraPoi(ctx.getSource(), StringArgumentType.getString(ctx, "name").trim())))))
                        .then(Commands.literal("admin")
                                .requires(LhtrkAccessMod::hasStaffAccess)
                                .then(Commands.literal("promote")
                                        .then(Commands.argument("target", StringArgumentType.word())
                                                .suggests((ctx, builder) -> SharedSuggestionProvider.suggest(getZoneIdentifiers(), builder))
                                                .executes(ctx -> adminPromoteZone(ctx.getSource(), StringArgumentType.getString(ctx, "target")))))
                                .then(Commands.literal("setlevel")
                                        .then(Commands.argument("target", StringArgumentType.word())
                                                .suggests((ctx, builder) -> SharedSuggestionProvider.suggest(getZoneIdentifiers(), builder))
                                                .then(Commands.argument("level", IntegerArgumentType.integer(0, 3))
                                                        .executes(ctx -> adminSetZoneLevel(ctx.getSource(), StringArgumentType.getString(ctx, "target"), IntegerArgumentType.getInteger(ctx, "level"))))))
                                .then(Commands.literal("approve-subs")
                                        .then(Commands.argument("target", StringArgumentType.word())
                                                .suggests((ctx, builder) -> SharedSuggestionProvider.suggest(getZoneIdentifiers(), builder))
                                                .executes(ctx -> adminApproveSubs(ctx.getSource(), StringArgumentType.getString(ctx, "target")))))
                                .then(Commands.literal("grant")
                                        .then(Commands.argument("player", StringArgumentType.word())
                                                .suggests((ctx, builder) -> SharedSuggestionProvider.suggest(ctx.getSource().getServer().getPlayerNames(), builder))
                                                .then(Commands.argument("level", IntegerArgumentType.integer(2, 3))
                                                        .then(Commands.argument("days", IntegerArgumentType.integer(1, 180))
                                                                .then(Commands.argument("name", StringArgumentType.greedyString())
                                                                        .executes(ctx -> adminGrantZone(
                                                                                ctx.getSource(),
                                                                                StringArgumentType.getString(ctx, "player"),
                                                                                IntegerArgumentType.getInteger(ctx, "level"),
                                                                                IntegerArgumentType.getInteger(ctx, "days"),
                                                                                StringArgumentType.getString(ctx, "name").trim())))))))
                                .then(Commands.literal("extend")
                                        .then(Commands.argument("target", StringArgumentType.word())
                                                .suggests((ctx, builder) -> SharedSuggestionProvider.suggest(getZoneIdentifiers(), builder))
                                                .then(Commands.argument("days", IntegerArgumentType.integer(1, 180))
                                                        .executes(ctx -> adminExtendZone(ctx.getSource(), StringArgumentType.getString(ctx, "target"), IntegerArgumentType.getInteger(ctx, "days")))))))
                        .then(Commands.literal("reload")
                                .requires(LhtrkAccessMod::hasStaffAccess)
                                .executes(ctx -> {
                                    reloadConfig();
                                    COOP_MANAGER.reload();
                                    cleanupExpiredZones();
                                    syncBlueMap();
                                    ctx.getSource().sendSuccess(() -> Component.literal("✦ Конфіг зон перезавантажено (" + config.zones.size() + ") і синхронізовано з BlueMap.").withColor(0x00F5D4), true);
                                    return 1;
                                })));
            }

            // Cooperatives UI & CLI: /coop and /кооп
            for (String coopRoot : new String[]{"coop", "кооп"}) {
                dispatcher.register(Commands.literal(coopRoot)
                        .requires(src -> LhtrkAccessMod.isConsoleOrOp(src)
                                || (src.getEntity() instanceof ServerPlayer sp && LhtrkAccessMod.isFullPlayer(sp)))
                        .executes(ctx -> {
                            ServerPlayer p = ctx.getSource().getPlayerOrException();
                            CoopDialog.openMain(p);
                            return 1;
                        })
                        .then(Commands.literal("info")
                                .executes(ctx -> showCoopInfo(ctx.getSource().getPlayerOrException())))
                        .then(Commands.literal("create")
                                .then(Commands.argument("name", StringArgumentType.greedyString())
                                        .executes(ctx -> {
                                            ServerPlayer p = ctx.getSource().getPlayerOrException();
                                            String n = StringArgumentType.getString(ctx, "name").trim();
                                            CoopManager.ActionResult res = COOP_MANAGER.createCoop(p.getUUID(), p.getName().getString(), n, System.currentTimeMillis());
                                            p.sendSystemMessage(Component.literal(res.message()).withColor(res.ok() ? 0x00F5D4 : 0xFF5555));
                                            if (res.ok()) CoopDialog.openMain(p);
                                            return res.ok() ? 1 : 0;
                                        })))
                        .then(Commands.literal("rename")
                                .then(Commands.argument("name", StringArgumentType.greedyString())
                                        .executes(ctx -> {
                                            ServerPlayer p = ctx.getSource().getPlayerOrException();
                                            String n = StringArgumentType.getString(ctx, "name").trim();
                                            CoopManager.ActionResult res = COOP_MANAGER.renameCoop(p.getUUID(), n, System.currentTimeMillis());
                                            p.sendSystemMessage(Component.literal(res.message()).withColor(res.ok() ? 0x00F5D4 : 0xFF5555));
                                            return res.ok() ? 1 : 0;
                                        })))
                        .then(Commands.literal("transfer")
                                .then(Commands.argument("player", StringArgumentType.word())
                                        .executes(ctx -> {
                                            ServerPlayer p = ctx.getSource().getPlayerOrException();
                                            String t = StringArgumentType.getString(ctx, "player");
                                            CoopManager.ActionResult res = COOP_MANAGER.transferLeadership(p.getUUID(), t);
                                            p.sendSystemMessage(Component.literal(res.message()).withColor(res.ok() ? 0x00F5D4 : 0xFF5555));
                                            return res.ok() ? 1 : 0;
                                        })))
                        .then(Commands.literal("invite")
                                .then(Commands.argument("player", StringArgumentType.word())
                                        .suggests((ctx, builder) -> SharedSuggestionProvider.suggest(ctx.getSource().getServer().getPlayerNames(), builder))
                                        .executes(ctx -> coopInvite(ctx.getSource().getPlayerOrException(), StringArgumentType.getString(ctx, "player"), null))
                                        .then(Commands.argument("name", StringArgumentType.greedyString())
                                                .executes(ctx -> coopInvite(ctx.getSource().getPlayerOrException(), StringArgumentType.getString(ctx, "player"), StringArgumentType.getString(ctx, "name").trim())))))
                        .then(Commands.literal("accept")
                                .executes(ctx -> coopAccept(ctx.getSource().getPlayerOrException())))
                        .then(Commands.literal("kick")
                                .then(Commands.argument("player", StringArgumentType.word())
                                        .executes(ctx -> coopKick(ctx.getSource().getPlayerOrException(), StringArgumentType.getString(ctx, "player")))))
                        .then(Commands.literal("vote")
                                .then(Commands.argument("decision", StringArgumentType.word())
                                        .suggests((ctx, builder) -> SharedSuggestionProvider.suggest(List.of("yes", "no", "так", "ні"), builder))
                                        .executes(ctx -> coopVote(ctx.getSource().getPlayerOrException(), StringArgumentType.getString(ctx, "decision")))))
                        .then(Commands.literal("leave")
                                .executes(ctx -> coopLeave(ctx.getSource().getPlayerOrException()))));
            }

            // OP-only UI Tour command for CoopDialog QA: /cooptour <player> <screen>
            dispatcher.register(Commands.literal("cooptour")
                    .requires(LhtrkAccessMod::isConsoleOrOp)
                    .then(Commands.argument("player", StringArgumentType.word())
                            .then(Commands.argument("screen", StringArgumentType.word())
                                    .executes(ctx -> {
                                        String pName = StringArgumentType.getString(ctx, "player");
                                        String screen = StringArgumentType.getString(ctx, "screen");
                                        ServerPlayer target = ctx.getSource().getServer().getPlayerList().getPlayerByName(pName);
                                        if (target == null) {
                                            ctx.getSource().sendFailure(Component.literal("Player not online: " + pName));
                                            return 0;
                                        }
                                        boolean ok = CoopDialog.openTourScreen(target, screen);
                                        if (!ok) {
                                            ctx.getSource().sendFailure(Component.literal("Unknown coop screen: " + screen));
                                            return 0;
                                        }
                                        ctx.getSource().sendSuccess(() -> Component.literal("Opened coop/" + screen + " for " + pName), false);
                                        return 1;
                                    }))));
        });
    }

    // ==================== ZONE CREATION, MANAGEMENT & SUB-SLOTS ====================

    /** Strips PUA glyphs and ISO control characters from a user-supplied zone name. */
    public static String sanitizeZoneName(String raw) {
        String withoutPua = LhtrkText.stripPua(raw);
        StringBuilder out = new StringBuilder(withoutPua.length());
        for (int i = 0; i < withoutPua.length(); i++) {
            char c = withoutPua.charAt(i);
            if (!Character.isISOControl(c)) {
                out.append(c);
            }
        }
        return out.toString().trim();
    }

    private static boolean validateCreatePreconditions(ServerPlayer player, String name) {
        name = sanitizeZoneName(name);
        if (!player.level().dimension().equals(LhtrkAccessMod.MAYAK_DIM)) {
            player.sendSystemMessage(Component.literal("◇ Зони забудови можна створювати лише у світі Маяк!").withColor(0xFF5555));
            return false;
        }
        if (name.length() < 2 || name.length() > 32) {
            player.sendSystemMessage(Component.literal("◇ Назва регіону має бути від 2 до 32 символів.").withColor(0xFF5555));
            return false;
        }
        List<ZoneEntry> owned = findAllByOwner(player.getUUID());
        int maxAllowed = canCreateSecondZone(owned) ? 2 : 1;
        if (owned.size() >= maxAllowed) {
            ZoneEntry first = owned.get(0);
            String hint = maxAllowed == 1
                    ? " (2-га тимчасова зона відкривається на Рівні 2)."
                    : " (максимум 2 зони на гравця).";
            player.sendSystemMessage(Component.literal("◇ У тебе вже є зона «" + first.name + "»" + hint + " Використай /zone move, /zone rename або /zone delete.").withColor(0xFF5555));
            return false;
        }
        if (owned.isEmpty()) {
            ZoneEntry memberOf = findAnyZoneByMember(player.getName().getString());
            if (memberOf != null) {
                player.sendSystemMessage(Component.literal("◇ Ти вже є учасником регіону «" + memberOf.name + "». Спочатку вийди з нього: /zone leave").withColor(0xFF5555));
                return false;
            }
        }
        int bx = player.getBlockX();
        int bz = player.getBlockZ();
        if (!owned.isEmpty() && config.minSecondZoneDistanceBlocks > 0) {
            for (ZoneEntry z : owned) {
                double dist = Math.hypot(bx - z.resolvedCenterBlockX(), bz - z.resolvedCenterBlockZ());
                if (dist < config.minSecondZoneDistanceBlocks) {
                    player.sendSystemMessage(Component.literal("◇ Друга зона має бути щонайменше за " + config.minSecondZoneDistanceBlocks + " бл. від «" + z.name + "» (зараз: " + (int) dist + " бл.).").withColor(0xFF5555));
                    return false;
                }
            }
        }
        int size = getDefaultSizeBlocks();
        return checkRectPlacementAllowed(player, bx - size / 2.0, bx + size / 2.0, bz - size / 2.0, bz + size / 2.0, null);
    }

    public static void createZoneFromGui(ServerPlayer player, String name, ZoneStyle style, String baseType) {
        createZoneFromGui(player, name, style, baseType, null);
    }

    /**
     * Creates a new Level 0 temporary zone at the player's current block coordinates after
     * confirmation in {@link ZoneMenuGui}, saves config, syncs BlueMap, and starts a 15 s border preview.
     */
    public static void createZoneFromGui(ServerPlayer player, String name, ZoneStyle style, String baseType, String purpose) {
        name = sanitizeZoneName(name);
        if (!validateCreatePreconditions(player, name)) return;

        long now = System.currentTimeMillis();
        int bx = player.getBlockX();
        int bz = player.getBlockZ();
        int size = getDefaultSizeBlocks();

        ZoneEntry entry = new ZoneEntry();
        entry.id = UUID.randomUUID().toString().substring(0, 8);
        entry.ownerUuid = player.getUUID().toString();
        entry.ownerName = player.getName().getString();
        entry.name = name;
        entry.style = style.id;
        entry.purpose = (purpose != null && !purpose.isBlank()) ? purpose.trim() : null;
        entry.level = 0;
        entry.isGrant = false;
        entry.renewCount = 0;
        entry.reminded48h = false;
        entry.baseType = baseType;
        entry.openToNeighbors = "open".equalsIgnoreCase(baseType);
        entry.centerBlockX = bx;
        entry.centerBlockZ = bz;
        entry.sizeBlocks = size;
        entry.centerChunkX = Math.floorDiv(bx, 16);
        entry.centerChunkZ = Math.floorDiv(bz, 16);
        entry.sizeChunks = Math.max(1, size / 16);
        entry.markerY = (float) player.getY();
        entry.permanent = false;
        entry.createdAtMs = now;
        entry.expiresAtMs = now + (long) Math.max(1, config.tempDurationDays) * DAY_MS;
        entry.lastMovedAtMs = now;
        entry.lastEditedAtMs = now;
        entry.invalidateBounds();

        config.zones.add(entry);
        saveConfig();
        syncBlueMap();
        startPreviewForZone(player, entry);

        String purposeSuffix = entry.purpose != null ? (", призначення: " + entry.purpose) : "";
        player.sendSystemMessage(Component.literal("✦ Зону «" + name + "» (Рівень 0, " + size + "×" + size + " бл., стиль: " + style.displayName + purposeSuffix + ") позначено на BlueMap на " + config.tempDurationDays + " днів!").withColor(0x00F5D4));
        player.sendSystemMessage(Component.literal("◇ Щоб підвищити рівень або закріпити зону назавжди — подай заявку в ").withColor(0xAAAAAA).append(discordLink()));
    }

    private static int moveOwnZone(ServerPlayer player) {
        if (!player.level().dimension().equals(LhtrkAccessMod.MAYAK_DIM)) {
            player.sendSystemMessage(Component.literal("◇ Переносити зону можна лише у світі Маяк!").withColor(0xFF5555));
            return 0;
        }
        ZoneEntry zone = findByOwner(player.getUUID());
        if (zone == null) {
            player.sendSystemMessage(Component.literal("◇ У тебе ще немає зони. Створи її: /zone create <назва>").withColor(0xFF5555));
            return 0;
        }
        if (zone.permanent) {
            player.sendSystemMessage(Component.literal("◇ Постійний регіон не можна переносити самостійно — напиши адміну в ").withColor(0xFEE440).append(discordLink()));
            return 0;
        }
        long now = System.currentTimeMillis();
        long cdMs = Math.max(1, config.moveCooldownHours) * 3_600_000L;
        long elapsed = now - zone.lastMovedAtMs;
        if (!isOp(player) && elapsed < cdMs) {
            long remMin = Math.max(1L, (cdMs - elapsed) / 60_000L);
            long h = remMin / 60L;
            long m = remMin % 60L;
            player.sendSystemMessage(Component.literal("◇ Змінювати місце зони можна раз на " + config.moveCooldownHours + " год. Залишилось: " + h + " год " + m + " хв.").withColor(0xFF5555));
            return 0;
        }

        int bx = player.getBlockX();
        int bz = player.getBlockZ();
        int size = zone.resolvedSizeBlocks();
        if (!checkRectPlacementAllowed(player, bx - size / 2.0, bx + size / 2.0, bz - size / 2.0, bz + size / 2.0, zone.id)) return 0;

        zone.centerBlockX = bx;
        zone.centerBlockZ = bz;
        zone.sizeBlocks = size;
        zone.centerChunkX = Math.floorDiv(bx, 16);
        zone.centerChunkZ = Math.floorDiv(bz, 16);
        zone.markerY = (float) player.getY();
        zone.lastMovedAtMs = now;
        zone.invalidateBounds();
        if (zone.subZones != null) zone.subZones.clear();
        saveConfig();
        syncBlueMap();
        startPreviewForZone(player, zone);
        player.sendSystemMessage(Component.literal("✦ Зону «" + zone.name + "» перенесено на поточні " + size + "×" + size + " бл.!").withColor(0x00F5D4));
        return 1;
    }

    private static int renameOwnZone(ServerPlayer player, String newName) {
        newName = sanitizeZoneName(newName);
        ZoneEntry zone = findByOwner(player.getUUID());
        if (zone == null) {
            player.sendSystemMessage(Component.literal("◇ У тебе ще немає зони.").withColor(0xFF5555));
            return 0;
        }
        if (newName.length() < 2 || newName.length() > 32) {
            player.sendSystemMessage(Component.literal("◇ Назва має бути від 2 до 32 символів.").withColor(0xFF5555));
            return 0;
        }
        if (!checkEditCooldown(player, zone)) return 0;
        zone.name = newName;
        zone.lastEditedAtMs = System.currentTimeMillis();
        saveConfig();
        syncBlueMap();
        player.sendSystemMessage(Component.literal("✦ Назву зони змінено на «" + newName + "».").withColor(0x00F5D4));
        return 1;
    }

    private static int changeOwnStyle(ServerPlayer player, String styleId) {
        ZoneEntry zone = findByOwner(player.getUUID());
        if (zone == null) {
            player.sendSystemMessage(Component.literal("◇ У тебе ще немає зони.").withColor(0xFF5555));
            return 0;
        }
        if (!checkEditCooldown(player, zone)) return 0;
        ZoneStyle style = ZoneStyle.fromId(styleId);
        zone.style = style.id;
        zone.lastEditedAtMs = System.currentTimeMillis();
        saveConfig();
        syncBlueMap();
        player.sendSystemMessage(Component.literal("✦ Стиль зони «" + zone.name + "» змінено на: " + style.displayName).withColor(style.colorRgb));
        return 1;
    }

    private static int changeOwnOpen(ServerPlayer player, boolean open) {
        return changeOwnBaseType(player, open ? "open" : "private");
    }

    private static int changeOwnBaseType(ServerPlayer player, String typeRaw) {
        ZoneEntry zone = findByOwner(player.getUUID());
        if (zone == null) {
            player.sendSystemMessage(Component.literal("◇ У тебе ще немає зони.").withColor(0xFF5555));
            return 0;
        }
        String t = typeRaw == null ? "private" : typeRaw.trim().toLowerCase(Locale.ROOT);
        if (!t.equals("private") && !t.equals("open") && !t.equals("proposals")) {
            player.sendSystemMessage(Component.literal("◇ Доступні типи: private, open, proposals.").withColor(0xFF5555));
            return 0;
        }
        zone.baseType = t;
        zone.openToNeighbors = t.equals("open");
        saveConfig();
        syncBlueMap();
        String msg = switch (t) {
            case "open" -> "🤝 Зона відкрита для сусідів.";
            case "proposals" -> "💡 Зона відкрита до пропозицій.";
            default -> "🔒 Зона позначена як особиста база.";
        };
        player.sendSystemMessage(Component.literal(msg).withColor(0x00F5D4));
        return 1;
    }

    private static int modifyMember(ServerPlayer player, String memberName, boolean add) {
        boolean op = isOp(player);
        ZoneEntry zone = findByOwner(player.getUUID());
        if (!add && op && (zone == null || zone.members == null || zone.members.stream().noneMatch(m -> m.equalsIgnoreCase(memberName)))) {
            // OP convenience: if standing in another region that has this member, remove from there
            ZoneEntry standing = findZoneAt(player.getBlockX(), player.getBlockZ(), System.currentTimeMillis());
            if (standing != null && standing.members != null && standing.members.stream().anyMatch(m -> m.equalsIgnoreCase(memberName))) {
                zone = standing;
            }
        }
        if (zone == null) {
            player.sendSystemMessage(Component.literal("◇ У тебе ще немає зони.").withColor(0xFF5555));
            return 0;
        }
        if (zone.members == null) zone.members = new ArrayList<>();
        if (zone.subZones == null) zone.subZones = new ArrayList<>();
        if (zone.memberCooldowns == null) zone.memberCooldowns = new HashMap<>();

        String key = memberName.trim().toLowerCase(Locale.ROOT);
        long now = System.currentTimeMillis();
        long cdMs = Math.max(1, config.memberCooldownHours) * 3_600_000L;
        long lastAction = zone.memberCooldowns.getOrDefault(key, 0L);
        if (!op && now - lastAction < cdMs) {
            long remMin = Math.max(1L, (cdMs - (now - lastAction)) / 60_000L);
            long h = remMin / 60L;
            long m = remMin % 60L;
            player.sendSystemMessage(Component.literal("◇ Додавати/видаляти гравця " + memberName + " можна раз на " + config.memberCooldownHours + " год. Залишилось: " + h + " год " + m + " хв.").withColor(0xFF5555));
            return 0;
        }

        if (add) {
            if (memberName.equalsIgnoreCase(zone.ownerName)) {
                player.sendSystemMessage(Component.literal("◇ Ти вже власник цієї зони.").withColor(0xAAAAAA));
                return 0;
            }
            if (zone.members.stream().anyMatch(m -> m.equalsIgnoreCase(memberName))) {
                player.sendSystemMessage(Component.literal("◇ Гравець " + memberName + " вже в списку учасників.").withColor(0xAAAAAA));
                return 0;
            }
            if (zone.members.size() >= MAX_MEMBERS_PER_ZONE) {
                player.sendSystemMessage(Component.literal("◇ Максимум " + MAX_MEMBERS_PER_ZONE + " учасники у зоні (кожен може зайняти до " + MAX_SUBZONES_PER_MEMBER + " квадратів 32×32).").withColor(0xFF5555));
                return 0;
            }
            ZoneEntry ownedByMember = findByOwnerName(memberName);
            if (ownedByMember != null) {
                player.sendSystemMessage(Component.literal("◇ Гравець " + memberName + " вже має власну зону «" + ownedByMember.name + "» (1 зона на 1 гравця).").withColor(0xFF5555));
                return 0;
            }
            ZoneEntry alreadyMember = findAnyZoneByMember(memberName);
            if (alreadyMember != null) {
                player.sendSystemMessage(Component.literal("◇ Гравець " + memberName + " вже є учасником регіону «" + alreadyMember.name + "» (1 зона на 1 гравця).").withColor(0xFF5555));
                return 0;
            }
            zone.members.add(memberName);
            zone.memberCooldowns.put(key, now);
            saveConfig();
            syncBlueMap();
            player.sendSystemMessage(Component.literal("✦ Гравця " + memberName + " додано до зони «" + zone.name + "» (" + zone.members.size() + "/" + MAX_MEMBERS_PER_ZONE + ")! Він може зайняти до " + MAX_SUBZONES_PER_MEMBER + " квадратів 32×32 через /zone sub.").withColor(0x00F5D4));
        } else {
            boolean removed = zone.members.removeIf(m -> m.equalsIgnoreCase(memberName));
            if (!removed) {
                player.sendSystemMessage(Component.literal("◇ Гравця " + memberName + " немає у списку учасників.").withColor(0xFF5555));
                return 0;
            }
            boolean removedSub = zone.subZones.removeIf(s -> memberName.equalsIgnoreCase(s.memberName));
            zone.memberCooldowns.put(key, now);
            saveConfig();
            syncBlueMap();
            String extra = removedSub ? " (його суб-зони прибрано з карти)" : "";
            player.sendSystemMessage(Component.literal("◇ Гравця " + memberName + " видалено із зони «" + zone.name + "»" + extra + ".").withColor(0xFEE440));
        }
        return 1;
    }

    private static int placeSubZone(ServerPlayer player) {
        if (!player.level().dimension().equals(LhtrkAccessMod.MAYAK_DIM)) {
            player.sendSystemMessage(Component.literal("◇ Суб-зону можна ставити лише у світі Маяк!").withColor(0xFF5555));
            return 0;
        }
        String pName = player.getName().getString();
        String pUuid = player.getUUID().toString();
        long now = System.currentTimeMillis();
        int subSize = Math.max(16, config.subZoneSizeBlocks);
        int bx = player.getBlockX();
        int bz = player.getBlockZ();

        // 1) Find a permanent Level 1+ zone (owned by player, coop mate, or legacy member) whose outer ring contains player
        ZoneEntry parent = findExpandableZoneNearPlayer(player.getUUID(), pName, bx, bz, subSize, now);
        boolean isLegacyTempMember = false;
        if (parent == null) {
            // 2) Legacy fallback: member of a temporary zone
            if (findByOwner(player.getUUID()) == null) {
                parent = findTempZoneByMember(pName);
                isLegacyTempMember = (parent != null);
            }
        }
        if (parent == null) {
            player.sendSystemMessage(Component.literal("◇ Стань у вільному слоті 32×32 навколо своєї постійної зони (Рівень 1+) або зони кооперативу, щоб розширити її.").withColor(0xFF5555));
            return 0;
        }
        if (parent.subZones == null) parent.subZones = new ArrayList<>();

        double gridOriginX = parent.minBlockX() - subSize;
        double gridOriginZ = parent.minBlockZ() - subSize;
        int col = (int) Math.floor((bx + 0.5 - gridOriginX) / subSize);
        int row = (int) Math.floor((bz + 0.5 - gridOriginZ) / subSize);

        boolean inOuterRing = col >= 0 && col <= 3 && row >= 0 && row <= 3
                && !((col == 1 || col == 2) && (row == 1 || row == 2));
        if (!inOuterRing) {
            player.sendSystemMessage(Component.literal("◇ Стань в одному з 12 сірих квадратів (" + subSize + "×" + subSize + " бл.) навколо зони «" + parent.name + "»!").withColor(0xFF5555));
            return 0;
        }

        // Check if this slot is already occupied
        for (SubZone s : parent.subZones) {
            if (!s.isPermanent() && s.expiresAtMs > 0 && s.expiresAtMs <= now) continue;
            if (s.slotCol == col && s.slotRow == row) {
                if (pUuid.equalsIgnoreCase(s.memberUuid) || pName.equalsIgnoreCase(s.memberName)) {
                    player.sendSystemMessage(Component.literal("◇ Цей слот вже зайнятий тобою! Стань в іншому вільному сірому квадраті.").withColor(0xAAAAAA));
                } else {
                    player.sendSystemMessage(Component.literal("◇ Цей слот вже зайнятий гравцем " + s.memberName + "!").withColor(0xFF5555));
                }
                return 0;
            }
        }

        if (isLegacyTempMember) {
            long myCount = parent.subZones.stream()
                    .filter(s -> pUuid.equalsIgnoreCase(s.memberUuid) || pName.equalsIgnoreCase(s.memberName))
                    .count();
            if (myCount >= MAX_SUBZONES_PER_MEMBER) {
                player.sendSystemMessage(Component.literal("◇ Ти вже зайняв максимум " + MAX_SUBZONES_PER_MEMBER + "/" + MAX_SUBZONES_PER_MEMBER + " квадратів у «" + parent.name + "».").withColor(0xFF5555));
                return 0;
            }
        } else {
            int maxSlots = maxSubSlotsForLevel(parent.resolvedLevel());
            long activeSubs = parent.subZones.stream()
                    .filter(s -> s.isPermanent() || s.expiresAtMs == 0 || s.expiresAtMs > now)
                    .count();
            if (activeSubs >= maxSlots) {
                player.sendSystemMessage(Component.literal("◇ Досягнуто ліміт слотів розширення для Рівня " + parent.resolvedLevel() + " (" + activeSubs + "/" + maxSlots + "). Підвищ рівень зони через Discord!").withColor(0xFF5555));
                return 0;
            }
        }

        double minX = gridOriginX + col * (double) subSize;
        double minZ = gridOriginZ + row * (double) subSize;
        double maxX = minX + subSize;
        double maxZ = minZ + subSize;
        int sx = (int) Math.round(minX + subSize / 2.0);
        int sz = (int) Math.round(minZ + subSize / 2.0);

        if (!checkRectPlacementAllowed(player, minX, maxX, minZ, maxZ, parent.id)) {
            return 0;
        }

        SubZone sub = new SubZone();
        sub.memberUuid = pUuid;
        sub.memberName = pName;
        sub.slotCol = col;
        sub.slotRow = row;
        sub.centerBlockX = sx;
        sub.centerBlockZ = sz;
        sub.sizeBlocks = subSize;
        sub.createdAtMs = now;
        sub.permanent = false;
        sub.expiresAtMs = now + (long) Math.max(1, config.subTempDurationDays) * DAY_MS;
        sub.renewCount = 0;
        sub.reminded48h = false;
        parent.subZones.add(sub);

        saveConfig();
        syncBlueMap();
        startPreviewForZone(player, parent);
        int maxSlots = isLegacyTempMember ? MAX_SUBZONES_PER_MEMBER : maxSubSlotsForLevel(parent.resolvedLevel());
        player.sendSystemMessage(Component.literal("✦ Тимчасовий слот розширення " + subSize + "×" + subSize + " бл. (" + parent.subZones.size() + "/" + maxSlots + ") приєднано до «" + parent.name + "» на " + config.subTempDurationDays + " днів!").withColor(0x00F5D4));
        return 1;
    }

    private static int deleteOwnSubZone(ServerPlayer player) {
        String pName = player.getName().getString();
        String pUuid = player.getUUID().toString();
        int bx = player.getBlockX();
        int bz = player.getBlockZ();

        // Check own permanent/temp zones first, then member zones
        List<ZoneEntry> candidates = new ArrayList<>(findAllByOwner(player.getUUID()));
        ZoneEntry memberParent = findAnyZoneByMember(pName);
        if (memberParent != null && !candidates.contains(memberParent)) {
            candidates.add(memberParent);
        }
        ZoneEntry standingParent = player.level().dimension().equals(LhtrkAccessMod.MAYAK_DIM)
                ? findZoneAt(bx, bz, System.currentTimeMillis()) : null;
        if (standingParent != null && canManageZoneSubs(player.getUUID(), pName, standingParent) && !candidates.contains(standingParent)) {
            candidates.add(0, standingParent);
        }

        for (ZoneEntry parent : candidates) {
            if (parent.subZones == null || parent.subZones.isEmpty()) continue;
            for (SubZone s : parent.subZones) {
                boolean ownsSub = pUuid.equalsIgnoreCase(s.memberUuid) || pName.equalsIgnoreCase(s.memberName)
                        || pUuid.equalsIgnoreCase(parent.ownerUuid);
                if (ownsSub && player.level().dimension().equals(LhtrkAccessMod.MAYAK_DIM) && s.containsBlock(bx, bz)) {
                    if (s.isPermanent() && !isOp(player)) {
                        player.sendSystemMessage(Component.literal("◇ Затверджений постійний слот може видалити лише адмін.").withColor(0xFEE440));
                        return 0;
                    }
                    parent.subZones.remove(s);
                    saveConfig();
                    syncBlueMap();
                    player.sendSystemMessage(Component.literal("◇ Слот 32×32 прибрано з регіону «" + parent.name + "».").withColor(0xFEE440));
                    return 1;
                }
            }
        }
        player.sendSystemMessage(Component.literal("◇ Стань усередині тимчасового слоту розширення, який хочеш видалити, і пропиши /zone sub delete.").withColor(0xFF5555));
        return 0;
    }

    private static int leaveZone(ServerPlayer player) {
        String pName = player.getName().getString();
        String pUuid = player.getUUID().toString();
        ZoneEntry parent = findAnyZoneByMember(pName);
        if (parent == null) {
            player.sendSystemMessage(Component.literal("◇ Ти не є учасником жодного чужого регіону.").withColor(0xFF5555));
            return 0;
        }
        if (parent.members != null) {
            parent.members.removeIf(m -> m.equalsIgnoreCase(pName));
        }
        boolean removedSub = parent.subZones != null
                && parent.subZones.removeIf(s -> pUuid.equalsIgnoreCase(s.memberUuid) || pName.equalsIgnoreCase(s.memberName));
        if (!isOp(player)) {
            if (parent.memberCooldowns == null) parent.memberCooldowns = new HashMap<>();
            parent.memberCooldowns.put(pName.toLowerCase(Locale.ROOT), System.currentTimeMillis());
        }
        saveConfig();
        syncBlueMap();
        String extra = removedSub ? " (усі твої суб-зони прибрано з карти)" : "";
        player.sendSystemMessage(Component.literal("◇ Ти вийшов із регіону «" + parent.name + "»" + extra + ".").withColor(0xFEE440));
        return 1;
    }

    private static boolean isInsideParentBuffer(ZoneEntry parent, int bx, int bz, int buf, SubZone ignore) {
        double x = bx + 0.5, z = bz + 0.5;
        if (x >= parent.minBlockX() - buf && x <= parent.maxBlockX() + buf
                && z >= parent.minBlockZ() - buf && z <= parent.maxBlockZ() + buf) {
            return true;
        }
        if (parent.subZones != null) {
            for (SubZone s : parent.subZones) {
                if (s == ignore) continue;
                if (x >= s.minBlockX() - buf && x <= s.maxBlockX() + buf
                        && z >= s.minBlockZ() - buf && z <= s.maxBlockZ() + buf) {
                    return true;
                }
            }
        }
        return false;
    }

    private static int[] snapToTouchParent(ZoneEntry parent, int bx, int bz, double half, SubZone ignore) {
        List<double[]> boxes = new ArrayList<>();
        boxes.add(new double[]{parent.minBlockX(), parent.maxBlockX(), parent.minBlockZ(), parent.maxBlockZ()});
        if (parent.subZones != null) {
            for (SubZone s : parent.subZones) {
                if (s != ignore) {
                    boxes.add(new double[]{s.minBlockX(), s.maxBlockX(), s.minBlockZ(), s.maxBlockZ()});
                }
            }
        }
        // If already touching/overlapping any box of parent, keep exact player center!
        for (double[] b : boxes) {
            if (rangesOverlapD(bx - half, bx + half, b[0], b[1]) && rangesOverlapD(bz - half, bz + half, b[2], b[3])) {
                return new int[]{bx, bz};
            }
        }
        // Otherwise clamp gently toward the nearest box so edges sit flush (zero gap -> 1 unified polygon)
        double[] best = boxes.get(0);
        double bestDist = Double.POSITIVE_INFINITY;
        for (double[] b : boxes) {
            double cx = Math.max(b[0], Math.min(bx, b[1]));
            double cz = Math.max(b[2], Math.min(bz, b[3]));
            double d = Math.hypot(bx - cx, bz - cz);
            if (d < bestDist) {
                bestDist = d;
                best = b;
            }
        }
        int sx = (int) Math.round(Math.max(best[0] - half, Math.min(bx, best[1] + half)));
        int sz = (int) Math.round(Math.max(best[2] - half, Math.min(bz, best[3] + half)));
        return new int[]{sx, sz};
    }

    private static ZoneEntry findTempZoneByMember(String playerName) {
        long now = System.currentTimeMillis();
        for (ZoneEntry z : config.zones) {
            if (z.permanent) continue;
            if (z.expiresAtMs > 0 && z.expiresAtMs <= now) continue;
            if (z.members != null && z.members.stream().anyMatch(m -> m.equalsIgnoreCase(playerName))) {
                return z;
            }
        }
        return null;
    }

    private static ZoneEntry findAnyZoneByMember(String playerName) {
        long now = System.currentTimeMillis();
        for (ZoneEntry z : config.zones) {
            if (!z.permanent && z.expiresAtMs > 0 && z.expiresAtMs <= now) continue;
            if (z.members != null && z.members.stream().anyMatch(m -> m.equalsIgnoreCase(playerName))) {
                return z;
            }
        }
        return null;
    }

    private static ZoneEntry findByOwnerName(String ownerName) {
        long now = System.currentTimeMillis();
        for (ZoneEntry z : config.zones) {
            if (!z.permanent && z.expiresAtMs > 0 && z.expiresAtMs <= now) continue;
            if (z.ownerUuid == null || "server".equalsIgnoreCase(z.ownerUuid)) continue;
            if (z.ownerName != null && z.ownerName.equalsIgnoreCase(ownerName)) {
                return z;
            }
        }
        return null;
    }

    private static int showOwnBorder(ServerPlayer player) {
        if (!player.level().dimension().equals(LhtrkAccessMod.MAYAK_DIM)) {
            player.sendSystemMessage(Component.literal("◇ Перегляд меж працює лише на Маяку.").withColor(0xFF5555));
            return 0;
        }
        ZoneEntry zone = findZoneAt(player.getBlockX(), player.getBlockZ(), System.currentTimeMillis());
        if (zone == null) {
            zone = findByOwner(player.getUUID());
        }
        if (zone == null) {
            zone = findTempZoneByMember(player.getName().getString());
        }
        if (zone == null || (zone.polygon != null && zone.polygon.size() >= 3)) {
            startPreviewForPlayer(player);
            return 1;
        }
        startPreviewForZone(player, zone);
        player.sendSystemMessage(Component.literal("✦ Межі зони «" + zone.name + "» підсвічено червоним на 15 сек.").withColor(0xFF5555));
        return 1;
    }

    public static void startPreviewForPlayer(ServerPlayer player) {
        int size = getDefaultSizeBlocks();
        double half = size / 2.0;
        int bx = player.getBlockX(), bz = player.getBlockZ();
        List<double[]> rects = List.of(new double[]{bx - half, bx + half, bz - half, bz + half});
        BorderPreview old = ACTIVE_PREVIEWS.remove(player.getUUID());
        if (old != null) clearBorderBeamDisplays(player, old);
        BorderPreview bp = new BorderPreview(List.of(), rects, System.currentTimeMillis() + 15_000L, false);
        ACTIVE_PREVIEWS.put(player.getUUID(), bp);
        ServerLevel mayak = player.level().getServer().getLevel(LhtrkAccessMod.MAYAK_DIM);
        if (mayak != null && player.level().dimension().equals(LhtrkAccessMod.MAYAK_DIM)) {
            spawnBorderBeamDisplays(mayak, player, bp);
        }
        player.sendSystemMessage(Component.literal("✦ Прев'ю меж " + size + "×" + size + " бл. підсвічено червоним на 15 сек.").withColor(0xFF5555));
    }

    private static void startPreviewForZone(ServerPlayer player, ZoneEntry zone) {
        BorderPreview old = ACTIVE_PREVIEWS.remove(player.getUUID());
        if (old != null) clearBorderBeamDisplays(player, old);
        BorderPreview bp;
        if (zone.hasCells()) {
            bp = new BorderPreview(List.copyOf(zone.cells), List.of(), System.currentTimeMillis() + 15_000L, false);
        } else {
            List<double[]> rects = new ArrayList<>();
            rects.add(new double[]{zone.minBlockX(), zone.maxBlockX(), zone.minBlockZ(), zone.maxBlockZ()});
            if (zone.subZones != null) {
                for (SubZone s : zone.subZones) {
                    rects.add(new double[]{s.minBlockX(), s.maxBlockX(), s.minBlockZ(), s.maxBlockZ()});
                }
            }
            bp = new BorderPreview(List.of(), rects, System.currentTimeMillis() + 15_000L, false);
        }
        ACTIVE_PREVIEWS.put(player.getUUID(), bp);
        ServerLevel mayak = player.level().getServer().getLevel(LhtrkAccessMod.MAYAK_DIM);
        if (mayak != null && player.level().dimension().equals(LhtrkAccessMod.MAYAK_DIM)) {
            spawnBorderBeamDisplays(mayak, player, bp);
        }
    }

    private static int showZoneInfo(ServerPlayer player) {
        long now = System.currentTimeMillis();
        ZoneEntry z = player.level().dimension().equals(LhtrkAccessMod.MAYAK_DIM)
                ? findZoneAt(player.getBlockX(), player.getBlockZ(), now)
                : null;
        if (z == null) {
            z = findByOwner(player.getUUID());
        }
        if (z == null) {
            player.sendSystemMessage(Component.literal("◇ Ти не в зоні й не маєш власної. Створи: /zone create <назва>").withColor(0xAAAAAA));
            return 1;
        }
        ZoneStyle style = ZoneStyle.fromId(z.style);
        int level = z.resolvedLevel();
        String status = z.permanent
                ? ((level >= 3 ? "★ " : "✦ ") + "Рівень " + level + " · " + levelDisplayName(level))
                : ("⏳ " + (z.isGrant ? ("Грант Рів. " + level) : "Рівень 0 · Тимчасова") + " до " + DATE_FMT.format(Instant.ofEpochMilli(z.expiresAtMs)));
        player.sendSystemMessage(Component.literal("✦ Регіон: " + z.name).withColor(style.colorRgb));
        String purposePart = (z.purpose != null && !z.purpose.isBlank()) ? (" | Призначення: " + z.purpose) : "";
        player.sendSystemMessage(Component.literal(" • Власник: " + z.ownerName + " | Стиль: " + style.displayName + purposePart + " | Розмір: " + z.resolvedSizeBlocks() + "×" + z.resolvedSizeBlocks() + " бл.").withColor(0xE2E8F0));
        String baseTypeLabel = switch (z.resolvedBaseType()) {
            case "open" -> "Відкритий для сусідів";
            case "proposals" -> "Відкритий до пропозицій";
            default -> "Особиста база";
        };
        player.sendSystemMessage(Component.literal(" • Статус: " + status + " | " + baseTypeLabel).withColor(0xAAAAAA));
        if (z.permanent && level >= 1) {
            int maxSlots = maxSubSlotsForLevel(level);
            int curSubs = z.subZones != null ? z.subZones.size() : 0;
            long tempSubs = z.subZones != null ? z.subZones.stream().filter(s -> !s.isPermanent()).count() : 0;
            String tempPart = tempSubs > 0 ? (" (тимчасових: " + tempSubs + ")") : "";
            player.sendSystemMessage(Component.literal(" • Слоти розширення: " + curSubs + "/" + maxSlots + tempPart).withColor(0xCBD5E1));
        }
        if (z.members != null && !z.members.isEmpty()) {
            player.sendSystemMessage(Component.literal(" • Учасники (" + z.members.size() + "/" + MAX_MEMBERS_PER_ZONE + "): " + String.join(", ", z.members)).withColor(0xCBD5E1));
        }
        if (!z.permanent) {
            player.sendSystemMessage(Component.literal(" • Самопродовження (+7 дн.): /zone renew | Постійна зона — через ").withColor(0x94A3B8).append(discordLink()));
        }
        return 1;
    }

    private static int deleteOwnZone(ServerPlayer player) {
        ZoneEntry zone = findByOwner(player.getUUID());
        if (zone == null) {
            player.sendSystemMessage(Component.literal("◇ У тебе немає активної зони.").withColor(0xFF5555));
            return 0;
        }
        if (zone.permanent) {
            player.sendSystemMessage(Component.literal("◇ Постійний регіон може видалити лише адмін (напиши в ").withColor(0xFEE440).append(discordLink()).append(Component.literal(").").withColor(0xFEE440)));
            return 0;
        }
        config.zones.remove(zone);
        saveConfig();
        syncBlueMap();
        player.sendSystemMessage(Component.literal("◇ Зону «" + zone.name + "» видалено з BlueMap.").withColor(0xFEE440));
        return 1;
    }

    private static int listZones(net.minecraft.commands.CommandSourceStack src) {
        cleanupExpiredZones();
        if (config.zones.isEmpty()) {
            src.sendSuccess(() -> Component.literal("◇ Позначених зон на Маяку поки немає.").withColor(0xAAAAAA), false);
            return 1;
        }
        src.sendSuccess(() -> Component.literal("✦ Зони забудови на Маяку (" + config.zones.size() + "):").withColor(0x00F5D4), false);
        for (ZoneEntry z : config.zones) {
            ZoneStyle st = ZoneStyle.fromId(z.style);
            String mark = z.permanent ? "✦" : "⏳";
            String line = String.format(Locale.ROOT, " %s %s — %s (%s, %dx%d)",
                    mark, z.name, z.ownerName, st.displayName, z.sizeChunks, z.sizeChunks);
            src.sendSuccess(() -> Component.literal(line).withColor(st.colorRgb), false);
        }
        return 1;
    }

    private static int setZonePermanent(net.minecraft.commands.CommandSourceStack src, String target, boolean permanent, Integer newSize) {
        ZoneEntry z = findByOwnerOrName(target);
        if (z == null) {
            src.sendFailure(Component.literal("◇ Зону за власником/назвою '" + target + "' не знайдено."));
            return 0;
        }
        z.permanent = permanent;
        if (permanent) {
            z.level = Math.max(1, z.resolvedLevel());
            z.isGrant = false;
            z.expiresAtMs = 0L;
        } else {
            z.level = 0;
            z.isGrant = false;
            z.expiresAtMs = System.currentTimeMillis() + (long) Math.max(1, config.tempDurationDays) * DAY_MS;
            z.reminded48h = false;
        }
        if (newSize != null && newSize >= 3) {
            z.sizeChunks = newSize;
            z.sizeBlocks = newSize * 16;
            z.invalidateBounds();
        }
        saveConfig();
        syncBlueMap();
        int sb = z.resolvedSizeBlocks();
        String msg = permanent
                ? ("✦ Зону «" + z.name + "» (" + z.ownerName + ") закріплено назавжди (Рівень " + z.level + ", " + sb + "×" + sb + " бл.)!")
                : ("◇ Зону «" + z.name + "» повернено у тимчасові (Рівень 0, " + config.tempDurationDays + " днів).");
        src.sendSuccess(() -> Component.literal(msg).withColor(0x00F5D4), true);
        return 1;
    }

    private static int adminRemoveZone(net.minecraft.commands.CommandSourceStack src, String target) {
        ZoneEntry z = findByOwnerOrName(target);
        if (z == null) {
            src.sendFailure(Component.literal("◇ Зону '" + target + "' не знайдено."));
            return 0;
        }
        config.zones.remove(z);
        saveConfig();
        syncBlueMap();
        src.sendSuccess(() -> Component.literal("◇ Зону «" + z.name + "» (" + z.ownerName + ") видалено.").withColor(0xFF2A85), true);
        return 1;
    }

    private static int adminKickMember(net.minecraft.commands.CommandSourceStack src, String target, String memberName) {
        ZoneEntry z = findByOwnerOrName(target);
        if (z == null) {
            src.sendFailure(Component.literal("◇ Зону '" + target + "' не знайдено."));
            return 0;
        }
        boolean removed = z.members != null && z.members.removeIf(m -> m.equalsIgnoreCase(memberName));
        boolean removedSub = z.subZones != null && z.subZones.removeIf(s -> memberName.equalsIgnoreCase(s.memberName));
        if (!removed && !removedSub) {
            src.sendFailure(Component.literal("◇ Гравця '" + memberName + "' немає в регіоні «" + z.name + "»."));
            return 0;
        }
        saveConfig();
        syncBlueMap();
        String extra = removedSub ? " (суб-зону теж видалено)" : "";
        src.sendSuccess(() -> Component.literal("◇ Гравця " + memberName + " видалено з регіону «" + z.name + "»" + extra + ".").withColor(0xFEE440), true);
        return 1;
    }

    private static boolean isOp(ServerPlayer player) {
        return LhtrkPerms.isOp(player.level().getServer(), player);
    }

    private static boolean checkEditCooldown(ServerPlayer player, ZoneEntry zone) {
        if (isOp(player)) return true;
        long now = System.currentTimeMillis();
        long cdMs = Math.max(0, config.editCooldownMinutes) * 60_000L;
        if (now - zone.lastEditedAtMs < cdMs) {
            long remSec = Math.max(1L, (cdMs - (now - zone.lastEditedAtMs)) / 1000L);
            player.sendSystemMessage(Component.literal("◇ Зачекай ще " + remSec + " сек перед наступним редагуванням.").withColor(0xFF5555));
            return false;
        }
        return true;
    }

    /**
     * Validates that a candidate rectangle does not intrude on Mayak spawn protection or overlap
     * any active zone/sub-slot (respecting {@code config.bufferBlocksConflict}, default {@code false}).
     */
    private static boolean checkRectPlacementAllowed(ServerPlayer player, double minX, double maxX, double minZ, double maxZ, String ignoreZoneId) {
        double spawnX = LhtrkAccessMod.getMayakSpawnX();
        double spawnZ = LhtrkAccessMod.getMayakSpawnZ();
        double sp = Math.max(0, config.spawnProtectBlocks);
        if (sp > 0 && rangesOverlapD(minX, maxX, spawnX - sp, spawnX + sp)
                && rangesOverlapD(minZ, maxZ, spawnZ - sp, spawnZ + sp)) {
            player.sendSystemMessage(Component.literal("◇ Не можна ставити зону надто близько до спавну Маяка!").withColor(0xFF5555));
            return false;
        }

        long now = System.currentTimeMillis();
        // Requirement #4: grey buffer zones can overlap existing zones and do NOT conflict unless bufferBlocksConflict=true!
        double playerBuf = config.bufferBlocksConflict ? getPlayerBufferBlocks() : 0.0;
        double subBufCfg = config.bufferBlocksConflict ? getSubZoneBufferBlocks() : 0.0;
        for (ZoneEntry other : config.zones) {
            if (ignoreZoneId != null && ignoreZoneId.equals(other.id)) continue;
            if (!other.permanent && other.expiresAtMs > 0 && other.expiresAtMs <= now) continue;
            boolean isSystem = other.ownerUuid == null || other.ownerUuid.isBlank() || "server".equalsIgnoreCase(other.ownerUuid);
            double buf = isSystem ? 0.0 : playerBuf;

            boolean hit = rangesOverlapD(minX, maxX, other.minBlockX() - buf, other.maxBlockX() + buf)
                    && rangesOverlapD(minZ, maxZ, other.minBlockZ() - buf, other.maxBlockZ() + buf);
            if (!hit && other.subZones != null) {
                double subBuf = isSystem ? 0.0 : subBufCfg;
                for (SubZone sub : other.subZones) {
                    if (!sub.isPermanent() && sub.expiresAtMs > 0 && sub.expiresAtMs <= now) continue;
                    if (rangesOverlapD(minX, maxX, sub.minBlockX() - subBuf, sub.maxBlockX() + subBuf)
                            && rangesOverlapD(minZ, maxZ, sub.minBlockZ() - subBuf, sub.maxBlockZ() + subBuf)) {
                        hit = true;
                        break;
                    }
                }
            }
            if (hit) {
                String reason = buf > 0
                        ? ("◇ Занадто близько до зони «" + other.name + "» (" + other.ownerName + ") — потрібна буферна відстань " + (int) buf + " бл.!")
                        : ("◇ Територія перетинається із зайнятою зоною «" + other.name + "» (" + other.ownerName + ")!");
                player.sendSystemMessage(Component.literal(reason).withColor(0xFF5555));
                return false;
            }
        }
        return true;
    }

    private static boolean rangesOverlapD(double aMin, double aMax, double bMin, double bMax) {
        return aMin < bMax && bMin < aMax;
    }

    private static void clearBorderBeamDisplays(ServerPlayer player, BorderPreview p) {
        if (player == null || p == null || p.virtualEntityIds == null || p.virtualEntityIds.length == 0) return;
        player.connection.send(new ClientboundRemoveEntitiesPacket(p.virtualEntityIds));
        p.virtualEntityIds = new int[0];
    }

    private static void spawnBorderBeamDisplays(ServerLevel level, ServerPlayer player, BorderPreview p) {
        clearBorderBeamDisplays(player, p);
        double centerY = player.getY() + 1.0;
        ItemStack stack = new ItemStack(Items.STAINED_GLASS_PANE.red());
        stack.set(DataComponents.ITEM_MODEL, BORDER_BEAM_MODEL);

        List<Integer> ids = new ArrayList<>();
        if (p.claimedCells != null && !p.claimedCells.isEmpty()) {
            Set<RegionGrid.GridCell> owned = new HashSet<>(p.claimedCells);
            for (RegionGrid.GridCell c : p.claimedCells) {
                double x0 = c.minBlockX(), x1 = c.maxBlockX(), z0 = c.minBlockZ(), z1 = c.maxBlockZ();
                float sz = (float) RegionGrid.CELL_SIZE;
                if (!owned.contains(new RegionGrid.GridCell(c.gx, c.gz - 1))) {
                    sendVirtualBeamEdge(level, player, stack, x0 + sz * 0.5, centerY, z0, 0.0F, sz, ids);
                }
                if (!owned.contains(new RegionGrid.GridCell(c.gx, c.gz + 1))) {
                    sendVirtualBeamEdge(level, player, stack, x0 + sz * 0.5, centerY, z1, 0.0F, sz, ids);
                }
                if (!owned.contains(new RegionGrid.GridCell(c.gx - 1, c.gz))) {
                    sendVirtualBeamEdge(level, player, stack, x0, centerY, z0 + sz * 0.5, 90.0F, sz, ids);
                }
                if (!owned.contains(new RegionGrid.GridCell(c.gx + 1, c.gz))) {
                    sendVirtualBeamEdge(level, player, stack, x1, centerY, z0 + sz * 0.5, 90.0F, sz, ids);
                }
            }
        } else if (p.fallbackRects != null) {
            for (double[] r : p.fallbackRects) {
                double minX = r[0], maxX = r[1], minZ = r[2], maxZ = r[3];
                float wx = (float) Math.max(1.0, maxX - minX);
                float wz = (float) Math.max(1.0, maxZ - minZ);
                sendVirtualBeamEdge(level, player, stack, (minX + maxX) * 0.5, centerY, minZ, 0.0F, wx, ids);
                sendVirtualBeamEdge(level, player, stack, (minX + maxX) * 0.5, centerY, maxZ, 0.0F, wx, ids);
                sendVirtualBeamEdge(level, player, stack, minX, centerY, (minZ + maxZ) * 0.5, 90.0F, wz, ids);
                sendVirtualBeamEdge(level, player, stack, maxX, centerY, (minZ + maxZ) * 0.5, 90.0F, wz, ids);
            }
        }
        p.virtualEntityIds = ids.stream().mapToInt(Integer::intValue).toArray();
        p.lastCenterY = centerY;
    }

    private static void sendVirtualBeamEdge(
            ServerLevel level, ServerPlayer player, ItemStack template,
            double ex, double ey, double ez, float yaw, float edgeLen, List<Integer> idsOut
    ) {
        Display.ItemDisplay d = EntityTypes.ITEM_DISPLAY.create(level, EntitySpawnReason.COMMAND);
        if (d == null) return;
        d.setPos(ex, ey, ez);
        d.setYRot(yaw);
        d.setXRot(0.0F);
        d.setItemStack(template.copy());
        d.setItemTransform(ItemDisplayContext.NONE);
        d.setBrightnessOverride(Brightness.FULL_BRIGHT);
        d.setBillboardConstraints(Display.BillboardConstraints.FIXED);
        // Span full edge width x 36 blocks vertically (red glowing strip at center + upward/downward rays)
        d.setTransformation(new Transformation(null, null, new Vector3f(edgeLen, 36.0F, 1.0F), null));
        d.setViewRange(4.0F);
        d.setShadowRadius(0.0F);
        d.setShadowStrength(0.0F);
        d.setWidth(edgeLen + 2.0F);
        d.setHeight(38.0F);
        player.connection.send(new ClientboundAddEntityPacket(
                d.getId(), d.getUUID(), ex, ey, ez, 0.0F, yaw, EntityTypes.ITEM_DISPLAY, 0, Vec3.ZERO, yaw
        ));
        var data = d.getEntityData().getNonDefaultValues();
        if (data != null && !data.isEmpty()) {
            player.connection.send(new ClientboundSetEntityDataPacket(d.getId(), data));
        }
        idsOut.add(d.getId());
    }

    private static Component discordLink() {
        return Component.literal("[Discord]")
                .setStyle(Style.EMPTY
                        .withColor(0x00F5D4)
                        .withUnderlined(true)
                        .withClickEvent(new ClickEvent.OpenUrl(URI.create(config.discordUrl)))
                        .withHoverEvent(new HoverEvent.ShowText(Component.literal("Подати заявку на постійну зону / розширення"))));
    }

    // ==================== DEFAULT ISLANDS, MIGRATION & SELF-RENEW ====================

    /** Seeds the permanent polygon definitions for {@code mayak_island} and {@code public_build_island} if absent. */
    private static void ensureDefaultPermanentZones() {
        boolean changed = false;
        long now = System.currentTimeMillis();

        if (findById("mayak_island") == null) {
            ZoneEntry mayak = new ZoneEntry();
            mayak.id = "mayak_island";
            mayak.ownerUuid = "server";
            mayak.ownerName = "LHTRK sndct";
            mayak.name = "Острів Маяк";
            mayak.style = ZoneStyle.MODERN.id;
            mayak.customBadge = "Головний острів Маяка";
            mayak.customColorHex = "#00F5D4";
            mayak.customNote = "Центральний острів сервера — головний Маяк, спавн і портали. Приватна забудова заборонена.";
            mayak.openToNeighbors = false;
            mayak.permanent = true;
            mayak.markerY = 64.0f;
            mayak.createdAtMs = now;
            mayak.cells = new ArrayList<>(RegionGrid.rasterizePolygonToCells(List.of(
                    new double[]{-21, -215},
                    new double[]{-11, -209},
                    new double[]{-4, -200},
                    new double[]{2, -186},
                    new double[]{4, -174},
                    new double[]{2, -160},
                    new double[]{-4, -148},
                    new double[]{-18, -136},
                    new double[]{-32, -122},
                    new double[]{-48, -106},
                    new double[]{-62, -91},
                    new double[]{-76, -77},
                    new double[]{-87, -67},
                    new double[]{-97, -61},
                    new double[]{-107, -59},
                    new double[]{-116, -62},
                    new double[]{-126, -60},
                    new double[]{-137, -53},
                    new double[]{-148, -46},
                    new double[]{-158, -40},
                    new double[]{-170, -38},
                    new double[]{-180, -40},
                    new double[]{-186, -48},
                    new double[]{-184, -60},
                    new double[]{-178, -75},
                    new double[]{-168, -93},
                    new double[]{-156, -111},
                    new double[]{-142, -129},
                    new double[]{-128, -146},
                    new double[]{-112, -160},
                    new double[]{-94, -176},
                    new double[]{-76, -190},
                    new double[]{-56, -203},
                    new double[]{-36, -213}
            ), 0.25));
            mayak.polygon = null;
            mayak.invalidateBounds();
            config.zones.add(mayak);
            changed = true;
        }

        if (findById("public_build_island") == null) {
            ZoneEntry pub = new ZoneEntry();
            pub.id = "public_build_island";
            pub.ownerUuid = "server";
            pub.ownerName = "Спільнота Маяка";
            pub.name = "Південний острів Маяка";
            pub.style = ZoneStyle.CITY.id;
            pub.customBadge = "Загальнодоступна зона";
            pub.customColorHex = "#4ADE80";
            pub.customNote = "Загальнодоступна зона з погодженням на будівництво. Перед початком забудови узгодь проєкт у Discord.";
            pub.openToNeighbors = true;
            pub.permanent = true;
            pub.markerY = 64.0f;
            pub.createdAtMs = now;
            ZoneEntry existingMayak = findById("mayak_island");
            Set<RegionGrid.GridCell> mayakCells = (existingMayak != null && existingMayak.hasCells())
                    ? new HashSet<>(existingMayak.cells) : Set.of();
            List<RegionGrid.GridCell> pubCells = new ArrayList<>(RegionGrid.rasterizePolygonToCells(List.of(
                    new double[]{-159, -41},
                    new double[]{-141, -48},
                    new double[]{-128, -51},
                    new double[]{-120, -52},
                    new double[]{-113, -47},
                    new double[]{-107, -37},
                    new double[]{-106, -26},
                    new double[]{-110, -16},
                    new double[]{-114, -6},
                    new double[]{-120, 2},
                    new double[]{-118, 10},
                    new double[]{-110, 18},
                    new double[]{-98, 22},
                    new double[]{-80, 23},
                    new double[]{-64, 19},
                    new double[]{-50, 10},
                    new double[]{-39, -2},
                    new double[]{-33, -16},
                    new double[]{-30, -32},
                    new double[]{-28, -48},
                    new double[]{-26, -62},
                    new double[]{-20, -76},
                    new double[]{-16, -87},
                    new double[]{-10, -96},
                    new double[]{1, -105},
                    new double[]{19, -112},
                    new double[]{34, -105},
                    new double[]{47, -84},
                    new double[]{54, -59},
                    new double[]{58, -30},
                    new double[]{57, -10},
                    new double[]{54, 2},
                    new double[]{47, 16},
                    new double[]{37, 30},
                    new double[]{26, 46},
                    new double[]{16, 64},
                    new double[]{4, 80},
                    new double[]{-10, 96},
                    new double[]{-26, 110},
                    new double[]{-44, 123},
                    new double[]{-64, 134},
                    new double[]{-86, 144},
                    new double[]{-103, 153},
                    new double[]{-117, 162},
                    new double[]{-128, 176},
                    new double[]{-134, 194},
                    new double[]{-142, 198},
                    new double[]{-148, 184},
                    new double[]{-158, 172},
                    new double[]{-168, 161},
                    new double[]{-180, 156},
                    new double[]{-190, 159},
                    new double[]{-200, 166},
                    new double[]{-206, 180},
                    new double[]{-208, 195},
                    new double[]{-204, 212},
                    new double[]{-209, 221},
                    new double[]{-223, 221},
                    new double[]{-238, 215},
                    new double[]{-253, 203},
                    new double[]{-266, 191},
                    new double[]{-275, 178},
                    new double[]{-282, 162},
                    new double[]{-284, 144},
                    new double[]{-288, 124},
                    new double[]{-292, 102},
                    new double[]{-296, 84},
                    new double[]{-300, 66},
                    new double[]{-310, 54},
                    new double[]{-326, 45},
                    new double[]{-334, 38},
                    new double[]{-334, 33},
                    new double[]{-325, 24},
                    new double[]{-307, 14},
                    new double[]{-288, 2},
                    new double[]{-266, -12},
                    new double[]{-246, -21},
                    new double[]{-224, -27},
                    new double[]{-202, -32},
                    new double[]{-180, -36}
            ), 0.25));
            pubCells.removeAll(mayakCells);
            pub.cells = pubCells;
            pub.polygon = null;
            pub.invalidateBounds();
            config.zones.add(pub);
            changed = true;
        }

        if (changed) {
            saveConfig();
        }
    }

    private static int parseHexColor(String hex, int fallback) {
        if (hex == null || hex.isBlank()) return fallback;
        try {
            String clean = hex.startsWith("#") ? hex.substring(1) : hex;
            return Integer.parseInt(clean, 16) & 0xFFFFFF;
        } catch (Exception e) {
            return fallback;
        }
    }

    private static boolean cleanupExpiredZones() {
        long now = System.currentTimeMillis();
        if (config.expiredZones == null) config.expiredZones = new ArrayList<>();
        boolean removedZones = false;
        var it = config.zones.iterator();
        while (it.hasNext()) {
            ZoneEntry z = it.next();
            if (!z.permanent && z.expiresAtMs > 0 && z.expiresAtMs <= now) {
                if (z.ownerUuid != null && !"server".equalsIgnoreCase(z.ownerUuid)) {
                    config.expiredZones.removeIf(old -> z.ownerUuid.equalsIgnoreCase(old.ownerUuid));
                    z.expiredAtMs = now;
                    config.expiredZones.add(z);
                }
                it.remove();
                removedZones = true;
            }
        }
        boolean removedSubs = false;
        for (ZoneEntry z : config.zones) {
            if (z.subZones != null && z.subZones.removeIf(s -> !s.isPermanent() && s.expiresAtMs > 0 && s.expiresAtMs <= now)) {
                removedSubs = true;
            }
        }
        boolean changed = removedZones || removedSubs;
        if (changed) {
            saveConfig();
        }
        return changed;
    }

    static ZoneEntry findExpiredByOwner(UUID ownerUuid) {
        if (ownerUuid == null || config.expiredZones == null) return null;
        String u = ownerUuid.toString();
        for (ZoneEntry z : config.expiredZones) {
            if (u.equalsIgnoreCase(z.ownerUuid)) return z;
        }
        return null;
    }

    static String restoreExpiredZone(ServerPlayer owner) {
        if (owner == null) return "Гравець не знайдений.";
        if (findPrimaryOwnZone(owner.getUUID()) != null) {
            return "У тебе вже є активний регіон.";
        }
        ZoneEntry expired = findExpiredByOwner(owner.getUUID());
        if (expired == null) {
            return "Немає згаслого регіону для відновлення.";
        }
        if (expired.hasCells()) {
            for (RegionGrid.GridCell cell : expired.cells) {
                if (isCellSpawnProtected(cell)) {
                    return "Клітинка [" + cell.gx + ", " + cell.gz + "] тепер в охоронній зоні спавну.";
                }
                ZoneEntry occ = findZoneAtCell(cell);
                if (occ != null) {
                    return "Клітинку [" + cell.gx + ", " + cell.gz + "] вже зайняв регіон «" + occ.name + "».";
                }
                ZoneEntry near = findConflictingOtherRegion(cell, expired);
                if (near != null) {
                    return "Поруч вже є буфер регіону «" + near.name + "» — відновити на цьому місці не можна.";
                }
            }
        }
        long now = System.currentTimeMillis();
        expired.expiredAtMs = 0L;
        expired.expiresAtMs = now + Math.max(1, config.tempDurationDays) * DAY_MS;
        expired.renewCount = 0;
        expired.reminded48h = false;
        expired.invalidateBounds();
        config.expiredZones.remove(expired);
        config.zones.add(expired);
        saveConfig();
        syncBlueMap();
        startRegionPreview(owner, 15);
        owner.sendSystemMessage(Component.literal("✦ Регіон «" + expired.name + "» відновлено на попередньому місці!").withColor(0x00F5D4));
        return null;
    }

    /**
     * Backfills v2 fields on legacy {@code lhtrk_zones.json} files (e.g. {@code level},
     * {@code SubZone.permanent}, purpose list, renew/coop defaults).
     *
     * @return {@code true} if any field was migrated and should be re-saved
     */
    static boolean migrateLoadedConfig(ZonesConfig cfg) {
        if (cfg == null) return false;
        boolean changed = false;
        if (cfg.zones == null) {
            cfg.zones = new ArrayList<>();
            changed = true;
        }
        if (cfg.expiredZones == null) {
            cfg.expiredZones = new ArrayList<>();
            changed = true;
        }
        if (cfg.infraPois == null) {
            cfg.infraPois = new ArrayList<>();
            changed = true;
        }
        if (cfg.purposes == null || cfg.purposes.size() < 20) {
            cfg.purposes = new ArrayList<>(ZonePurpose.DEFAULT_PURPOSES);
            changed = true;
        }
        if (cfg.level1MaxSubs <= 0) cfg.level1MaxSubs = 3;
        if (cfg.level2MaxSubs <= 0) cfg.level2MaxSubs = 6;
        if (cfg.level3MaxSubs <= 0) cfg.level3MaxSubs = 12;
        if (cfg.subTempDurationDays <= 0) cfg.subTempDurationDays = 14;
        if (cfg.renewAddDays <= 0) cfg.renewAddDays = 7;
        if (cfg.renewWindowMaxDays <= 0) cfg.renewWindowMaxDays = 5;
        if (cfg.maxSelfRenews <= 0) cfg.maxSelfRenews = 1;
        if (cfg.grantDefaultDays <= 0) cfg.grantDefaultDays = 30;
        if (cfg.coopMaxMembers < 6) { cfg.coopMaxMembers = 6; changed = true; }
        if (cfg.coopLeaveCooldownDays <= 0) cfg.coopLeaveCooldownDays = 7;
        if (cfg.coopNewbieMinDays <= 0) cfg.coopNewbieMinDays = 7;
        if (cfg.level0MaxCells <= 0) { cfg.level0MaxCells = 4; changed = true; }
        if (cfg.level1MaxCells <= 0) { cfg.level1MaxCells = 6; changed = true; }
        if (cfg.level2MaxCells <= 0) { cfg.level2MaxCells = 10; changed = true; }
        if (cfg.level3MaxCells <= 0) { cfg.level3MaxCells = 16; changed = true; }
        if (cfg.coopVoteHours <= 0) cfg.coopVoteHours = 24;

        // Snap legacy polygon definitions of mayak_island & public_build_island onto the global 32x32 grid
        Set<RegionGrid.GridCell> claimedSystemCells = new HashSet<>();
        for (ZoneEntry z : cfg.zones) {
            if ("mayak_island".equals(z.id)) {
                if (z.cells == null) z.cells = new ArrayList<>();
                if (z.cells.isEmpty() && z.polygon != null && z.polygon.size() >= 3) {
                    z.cells.addAll(RegionGrid.rasterizePolygonToCells(z.polygon, 0.25));
                    z.polygon = null;
                    z.invalidateBounds();
                    changed = true;
                }
                claimedSystemCells.addAll(z.cells);
            }
        }
        for (ZoneEntry z : cfg.zones) {
            if ("public_build_island".equals(z.id)) {
                if (z.cells == null) z.cells = new ArrayList<>();
                if (z.cells.isEmpty() && z.polygon != null && z.polygon.size() >= 3) {
                    List<RegionGrid.GridCell> snapped = new ArrayList<>(RegionGrid.rasterizePolygonToCells(z.polygon, 0.25));
                    snapped.removeAll(claimedSystemCells);
                    z.cells.addAll(snapped);
                    z.polygon = null;
                    z.invalidateBounds();
                    changed = true;
                }
            }
        }

        for (ZoneEntry z : cfg.zones) {
            if (z.level < 0) {
                z.level = z.permanent ? 1 : 0;
                changed = true;
            }
            if (z.styles == null) z.styles = new ArrayList<>();
            if (z.cells == null) z.cells = new ArrayList<>();
            boolean isSystem = z.ownerUuid == null || z.ownerUuid.isBlank()
                    || "server".equalsIgnoreCase(z.ownerUuid)
                    || "SYSTEM".equalsIgnoreCase(z.ownerUuid)
                    || (z.polygon != null && z.polygon.size() >= 3);
            if (!isSystem && z.cells.isEmpty()) {
                Set<RegionGrid.GridCell> snapped = new LinkedHashSet<>(
                        RegionGrid.snapRectToCells(z.minBlockX(), z.maxBlockX(), z.minBlockZ(), z.maxBlockZ()));
                if (z.subZones != null) {
                    for (SubZone s : z.subZones) {
                        snapped.addAll(RegionGrid.snapRectToCells(s.minBlockX(), s.maxBlockX(), s.minBlockZ(), s.maxBlockZ()));
                    }
                    z.subZones.clear();
                }
                z.cells.addAll(snapped);
                z.invalidateBounds();
                changed = true;
            } else if (z.subZones != null) {
                for (SubZone s : z.subZones) {
                    if (s.permanent == null) {
                        s.permanent = true;
                        changed = true;
                    }
                }
            }
        }
        return changed;
    }

    public static int maxCellsForLevel(int level) {
        return switch (Math.max(0, Math.min(3, level))) {
            case 1 -> Math.max(1, config.level1MaxCells);
            case 2 -> Math.max(1, config.level2MaxCells);
            case 3 -> Math.max(1, config.level3MaxCells);
            default -> Math.max(1, config.level0MaxCells);
        };
    }

    public static int getMaxMembersPerZone() {
        return MAX_MEMBERS_PER_ZONE;
    }

    public static String getWebMapUrl() {
        if (config != null && config.webMapUrl != null && !config.webMapUrl.isBlank()) {
            return config.webMapUrl.trim();
        }
        return "http://51.195.148.135:40001";
    }

    static Path getServerDir() {
        return serverDir;
    }

    static ZoneEntry findPrimaryOwnZone(UUID ownerUuid) {
        if (ownerUuid == null) return null;
        ZoneEntry best = null;
        for (ZoneEntry z : findAllByOwner(ownerUuid)) {
            if (best == null || z.resolvedLevel() > best.resolvedLevel()) {
                best = z;
            }
        }
        return best;
    }

    static ZoneEntry findZoneAtCell(RegionGrid.GridCell cell) {
        if (cell == null) return null;
        long now = System.currentTimeMillis();
        int cx = cell.centerBlockX();
        int cz = cell.centerBlockZ();
        for (ZoneEntry z : config.zones) {
            if (!z.permanent && z.expiresAtMs > 0 && z.expiresAtMs <= now) continue;
            if (z.hasCells()) {
                if (z.cells.contains(cell)) return z;
            } else if (z.containsBlock(cx, cz)) {
                return z;
            }
        }
        return null;
    }

    /**
     * Checks whether {@code cell} is occupied by or within the mandatory 1-cell ({@code 32×32} / {@code 2×2}-chunk)
     * separation buffer of any OTHER active region ({@code z != selfZone}).
     *
     * <p>Enforcing at least one empty {@code 32×32} cell between distinct regions guarantees that
     * each region's 1-chunk ({@code 16}-block) buffer fits cleanly into its half of the gap cell
     * ({@code 16 + 16 = 32} blocks) with zero overlap and zero 1-chunk grid shift.
     */
    static ZoneEntry findConflictingOtherRegion(RegionGrid.GridCell cell, ZoneEntry selfZone) {
        if (cell == null) return null;
        long now = System.currentTimeMillis();
        for (ZoneEntry z : config.zones) {
            if (z == selfZone) continue;
            if (!z.permanent && z.expiresAtMs > 0 && z.expiresAtMs <= now) continue;
            if (z.hasCells()) {
                if (RegionGrid.conflictsWithOtherCells(z.cells, cell)) return z;
            } else {
                for (int dx = -1; dx <= 1; dx++) {
                    for (int dz = -1; dz <= 1; dz++) {
                        RegionGrid.GridCell probe = new RegionGrid.GridCell(cell.gx + dx, cell.gz + dz);
                        if (z.containsBlock(probe.centerBlockX(), probe.centerBlockZ())) {
                            return z;
                        }
                    }
                }
            }
        }
        return null;
    }

    static boolean isCellSpawnProtected(RegionGrid.GridCell cell) {
        if (cell == null || config.spawnProtectBlocks <= 0) return false;
        double sx = LhtrkAccessMod.getMayakSpawnX();
        double sz = LhtrkAccessMod.getMayakSpawnZ();
        double pad = config.spawnProtectBlocks;
        return cell.maxBlockX() > sx - pad && cell.minBlockX() < sx + pad
                && cell.maxBlockZ() > sz - pad && cell.minBlockZ() < sz + pad;
    }

    static String createGridRegion(ServerPlayer player, String rawName, List<String> selectedStyles,
                                   String customStyleName, String customStyleDesc, String baseType) {
        return createGridRegion(player, rawName, selectedStyles, customStyleName, customStyleDesc, baseType, null);
    }

    static String createGridRegion(ServerPlayer player, String rawName, List<String> selectedStyles,
                                   String customStyleName, String customStyleDesc, String baseType, String purposeRaw) {
        if (!player.level().dimension().equals(LhtrkAccessMod.MAYAK_DIM)) {
            return "Створювати регіони можна лише у світі Маяк!";
        }
        String name = sanitizeName(rawName);
        if (name.length() < 2 || name.length() > 32) {
            return "Назва регіону має бути від 2 до 32 символів.";
        }
        for (ZoneEntry z : config.zones) {
            if (z.name != null && z.name.equalsIgnoreCase(name)) {
                return "Регіон із назвою «" + name + "» вже існує.";
            }
        }
        UUID uuid = player.getUUID();
        boolean isOp = LhtrkAccessMod.isConsoleOrOp(player.createCommandSourceStack());
        List<ZoneEntry> own = findAllByOwner(uuid);
        if (!isOp && !own.isEmpty()) {
            int maxOwnLvl = getOwnMaxZoneLevel(uuid);
            if (maxOwnLvl < 2 || own.size() >= 2) {
                return "У тебе вже є регіон! (Другий тимчасовий доступний з Рівня 2).";
            }
        }
        RegionGrid.GridCell cell = RegionGrid.cellAtBlock(player.getBlockX(), player.getBlockZ());
        if (isCellSpawnProtected(cell)) {
            return "Ця клітинка 32×32 надто близько до спавну Маяка.";
        }
        ZoneEntry occupied = findZoneAtCell(cell);
        if (occupied != null) {
            return "Ця клітинка 32×32 вже належить регіону «" + occupied.name + "».";
        }
        ZoneEntry nearOther = findConflictingOtherRegion(cell, null);
        if (nearOther != null) {
            return "Надто близько до регіону «" + nearOther.name + "»! Між різними регіонами має бути мінімум 1 вільна клітинка 32×32 (по 1 чанку буфера з кожного боку).";
        }
        if (!isOp && !own.isEmpty()) {
            double minDist = Math.max(64, config.minSecondZoneDistanceBlocks);
            for (ZoneEntry z : own) {
                double dx = cell.centerBlockX() - ((z.minBlockX() + z.maxBlockX()) * 0.5);
                double dz = cell.centerBlockZ() - ((z.minBlockZ() + z.maxBlockZ()) * 0.5);
                if (Math.hypot(dx, dz) < minDist) {
                    return "Другий регіон має бути щонайменше за " + (int) minDist + " блоків від першого.";
                }
            }
        }

        ZoneEntry entry = new ZoneEntry();
        entry.id = "reg_" + UUID.randomUUID().toString().substring(0, 8);
        entry.ownerUuid = uuid.toString();
        entry.ownerName = player.getName().getString();
        entry.name = name;
        List<String> cleanStyles = new ArrayList<>();
        if (selectedStyles != null) {
            for (String s : selectedStyles) {
                if (s != null && !s.isBlank() && !cleanStyles.contains(s) && cleanStyles.size() < 3) {
                    cleanStyles.add(ZoneStyle.fromId(s).id);
                }
            }
        }
        String cleanCustomStyle = sanitizeOptionalText(customStyleName, 40);
        if (cleanStyles.isEmpty() && cleanCustomStyle == null) {
            cleanStyles.add(ZoneStyle.MEDIEVAL.id);
        }
        entry.styles = cleanStyles;
        entry.style = cleanStyles.isEmpty() ? ZoneStyle.OTHER.id : cleanStyles.get(0);
        entry.customStyleName = cleanCustomStyle;
        entry.customStyleDescription = sanitizeOptionalText(customStyleDesc, 200);
        String bt = (baseType == null || baseType.isBlank()) ? "open" : baseType.trim().toLowerCase(Locale.ROOT);
        if (!bt.equals("open") && !bt.equals("closed") && !bt.equals("private")) bt = "open";
        entry.baseType = bt;
        entry.openToNeighbors = bt.equals("open");
        if (purposeRaw != null && !purposeRaw.isBlank()) {
            entry.purpose = ZonePurpose.matchConfigured(purposeRaw, getConfiguredPurposes());
            if (entry.purpose == null) entry.purpose = purposeRaw.trim();
        }
        entry.level = 0;
        entry.permanent = false;
        entry.cells = new ArrayList<>(List.of(cell));
        entry.centerBlockX = cell.centerBlockX();
        entry.centerBlockZ = cell.centerBlockZ();
        entry.sizeBlocks = RegionGrid.CELL_SIZE;
        entry.markerY = 64.0f;
        long now = System.currentTimeMillis();
        entry.createdAtMs = now;
        entry.expiresAtMs = now + Math.max(1, config.tempDurationDays) * 86_400_000L;
        entry.invalidateBounds();

        config.zones.add(entry);
        saveConfig();
        syncBlueMap();
        startRegionPreview(player, 15);
        player.sendSystemMessage(Component.literal("✦ Регіон «" + entry.name + "» створено! (1/" + maxCellsForLevel(0) + " клітинок 32×32).").withColor(0x00F5D4));
        return null;
    }

    static String claimCellAtPlayer(ServerPlayer player) {
        return claimCellAt(player, RegionGrid.cellAtBlock(player.getBlockX(), player.getBlockZ()));
    }

    static String claimCellAt(ServerPlayer player, RegionGrid.GridCell cell) {
        if (!player.level().dimension().equals(LhtrkAccessMod.MAYAK_DIM)) {
            return "Розширювати регіон можна лише у світі Маяк!";
        }
        ZoneEntry zone = findPrimaryOwnZone(player.getUUID());
        if (zone == null) return "У тебе ще немає власного регіону.";
        if (!zone.hasCells()) return "Цей регіон не використовує сітку 32×32.";
        if (cell == null) return "Не обрано клітинку 32×32.";

        int maxCells = maxCellsForLevel(zone.resolvedLevel());
        if (zone.cells.size() >= maxCells) {
            return "Досягнуто ліміт клітинок (" + zone.cells.size() + "/" + maxCells + ") для Рівня " + zone.resolvedLevel() + ".";
        }
        if (zone.cells.contains(cell)) {
            return "Ця клітинка 32×32 вже належить твоєму регіону.";
        }
        if (!RegionGrid.isAdjacentToAny(zone.cells, cell)) {
            return "Клітинка має межувати (Пн/Пд/Зх/Сх) із вже захопленою клітинкою твого регіону!";
        }
        if (isCellSpawnProtected(cell)) {
            return "Ця клітинка надто близько до спавну Маяка.";
        }
        ZoneEntry occupied = findZoneAtCell(cell);
        if (occupied != null) {
            return "Ця клітинка вже зайнята регіоном «" + occupied.name + "».";
        }
        ZoneEntry nearOther = findConflictingOtherRegion(cell, zone);
        if (nearOther != null) {
            return "Надто близько до регіону «" + nearOther.name + "»! Між різними регіонами має бути мінімум 1 вільна клітинка 32×32 (по 1 чанку буфера з кожного боку).";
        }
        zone.cells.add(cell);
        zone.invalidateBounds();
        saveConfig();
        syncBlueMap();
        if (isBorderPermanentActive(player.getUUID())) {
            refreshBorderIfActive(player);
        } else {
            startRegionPreview(player, 15);
        }
        player.sendSystemMessage(Component.literal("✦ Додано клітинку 32×32 [" + cell.gx + ", " + cell.gz + "] до «" + zone.name + "» (" + zone.cells.size() + "/" + maxCells + ")!").withColor(0x00F5D4));
        return null;
    }

    static String unclaimCellAtPlayer(ServerPlayer player) {
        return unclaimCellAt(player, RegionGrid.cellAtBlock(player.getBlockX(), player.getBlockZ()));
    }

    static String unclaimCellAt(ServerPlayer player, RegionGrid.GridCell cell) {
        if (!player.level().dimension().equals(LhtrkAccessMod.MAYAK_DIM)) {
            return "Редагувати клітинки можна лише у світі Маяк!";
        }
        ZoneEntry zone = findPrimaryOwnZone(player.getUUID());
        if (zone == null || !zone.hasCells()) return "У тебе немає власного сіткового регіону.";
        if (cell == null) return "Не обрано клітинку 32×32.";
        if (zone.cells.size() <= 1) {
            return "Не можна видалити останню клітинку — скористайся кнопкою видалення регіону.";
        }
        if (!zone.cells.contains(cell)) {
            return "Обрана клітинка [" + cell.gx + ", " + cell.gz + "] не належить твоєму регіону.";
        }
        if (!RegionGrid.isConnectedAfterRemoval(zone.cells, cell)) {
            return "Не можна прибрати цю клітинку — регіон розпадеться на дві окремі частини!";
        }
        zone.cells.remove(cell);
        zone.invalidateBounds();
        saveConfig();
        syncBlueMap();
        if (isBorderPermanentActive(player.getUUID())) {
            refreshBorderIfActive(player);
        } else {
            startRegionPreview(player, 15);
        }
        player.sendSystemMessage(Component.literal("◇ Клітинку 32×32 [" + cell.gx + ", " + cell.gz + "] прибрано з «" + zone.name + "» (" + zone.cells.size() + "/" + maxCellsForLevel(zone.resolvedLevel()) + ").").withColor(0xFEE440));
        return null;
    }

    static String updateRegionStyleAndDesc(ServerPlayer player, List<String> selectedStyles,
                                           String customStyleName, String customStyleDesc) {
        ZoneEntry zone = findPrimaryOwnZone(player.getUUID());
        if (zone == null) return "У тебе немає власного регіону.";
        List<String> cleanStyles = new ArrayList<>();
        if (selectedStyles != null) {
            for (String s : selectedStyles) {
                if (s != null && !s.isBlank() && !cleanStyles.contains(s) && cleanStyles.size() < 3) {
                    cleanStyles.add(ZoneStyle.fromId(s).id);
                }
            }
        }
        String cleanCustomStyle = sanitizeOptionalText(customStyleName, 40);
        if (cleanStyles.isEmpty() && cleanCustomStyle == null) {
            cleanStyles.add(ZoneStyle.MEDIEVAL.id);
        }
        zone.styles = cleanStyles;
        zone.style = cleanStyles.isEmpty() ? ZoneStyle.OTHER.id : cleanStyles.get(0);
        zone.customStyleName = cleanCustomStyle;
        zone.customStyleDescription = sanitizeOptionalText(customStyleDesc, 200);
        zone.lastEditedAtMs = System.currentTimeMillis();
        saveConfig();
        syncBlueMap();
        player.sendSystemMessage(Component.literal("✦ Стиль регіону «" + zone.name + "» оновлено: " + zone.displayStyleLabel()).withColor(0x00F5D4));
        return null;
    }

    static String updateRegionSettings(ServerPlayer player, String newNameRaw, String baseType, String purposeRaw) {
        ZoneEntry zone = findPrimaryOwnZone(player.getUUID());
        if (zone == null) return "У тебе немає власного регіону.";
        if (newNameRaw != null && !newNameRaw.isBlank()) {
            String cleanName = sanitizeName(newNameRaw);
            if (cleanName.length() < 2 || cleanName.length() > 32) {
                return "Назва має бути від 2 до 32 символів.";
            }
            for (ZoneEntry other : config.zones) {
                if (other != zone && other.name != null && other.name.equalsIgnoreCase(cleanName)) {
                    return "Регіон «" + cleanName + "» вже існує.";
                }
            }
            zone.name = cleanName;
        }
        if (baseType != null && !baseType.isBlank()) {
            String bt = baseType.trim().toLowerCase(Locale.ROOT);
            if (bt.equals("open") || bt.equals("closed") || bt.equals("private")) {
                zone.baseType = bt;
                zone.openToNeighbors = bt.equals("open");
            }
        }
        if (purposeRaw != null) {
            zone.purpose = ZonePurpose.matchConfigured(purposeRaw, getConfiguredPurposes());
        }
        zone.lastEditedAtMs = System.currentTimeMillis();
        saveConfig();
        syncBlueMap();
        player.sendSystemMessage(Component.literal("✦ Налаштування регіону «" + zone.name + "» збережено!").withColor(0x00F5D4));
        return null;
    }

    static void startRegionPreview(ServerPlayer player, int seconds) {
        ZoneEntry zone = findPrimaryOwnZone(player.getUUID());
        if (zone == null) return;
        ServerLevel mayak = player.level().getServer().getLevel(LhtrkAccessMod.MAYAK_DIM);
        BorderPreview old = ACTIVE_PREVIEWS.remove(player.getUUID());
        if (old != null) clearBorderBeamDisplays(player, old);

        long until = System.currentTimeMillis() + Math.max(5, seconds) * 1000L;
        BorderPreview bp = zone.hasCells()
                ? new BorderPreview(List.copyOf(zone.cells), List.of(), until, false)
                : new BorderPreview(List.of(), List.of(new double[]{zone.minBlockX(), zone.maxBlockX(), zone.minBlockZ(), zone.maxBlockZ()}), until, false);
        ACTIVE_PREVIEWS.put(player.getUUID(), bp);
        if (mayak != null && player.level().dimension().equals(LhtrkAccessMod.MAYAK_DIM)) {
            spawnBorderBeamDisplays(mayak, player, bp);
        }
    }

    static boolean isBorderPermanentActive(UUID playerUuid) {
        BorderPreview p = ACTIVE_PREVIEWS.get(playerUuid);
        return p != null && p.permanent;
    }

    static boolean toggleOwnBorderPermanent(ServerPlayer player) {
        UUID id = player.getUUID();
        BorderPreview existing = ACTIVE_PREVIEWS.get(id);
        if (existing != null && existing.permanent) {
            clearBorderBeamDisplays(player, existing);
            ACTIVE_PREVIEWS.remove(id);
            return false;
        }
        ZoneEntry zone = findPrimaryOwnZone(id);
        if (zone == null) return false;
        if (existing != null) clearBorderBeamDisplays(player, existing);
        ServerLevel mayak = player.level().getServer().getLevel(LhtrkAccessMod.MAYAK_DIM);
        BorderPreview bp = zone.hasCells()
                ? new BorderPreview(List.copyOf(zone.cells), List.of(), Long.MAX_VALUE, true)
                : new BorderPreview(List.of(), List.of(new double[]{zone.minBlockX(), zone.maxBlockX(), zone.minBlockZ(), zone.maxBlockZ()}), Long.MAX_VALUE, true);
        ACTIVE_PREVIEWS.put(id, bp);
        if (mayak != null && player.level().dimension().equals(LhtrkAccessMod.MAYAK_DIM)) {
            spawnBorderBeamDisplays(mayak, player, bp);
        }
        return true;
    }

    static void refreshBorderIfActive(ServerPlayer player) {
        BorderPreview existing = ACTIVE_PREVIEWS.get(player.getUUID());
        if (existing == null) return;
        if (existing.permanent) {
            toggleOwnBorderPermanent(player); // off
            toggleOwnBorderPermanent(player); // back on with updated cells
        } else {
            startRegionPreview(player, 15);
        }
    }

    static String getDiscordUrl() {
        return (config.discordUrl != null && !config.discordUrl.isBlank())
                ? config.discordUrl : "https://discord.gg/gxEgpubfqa";
    }

    static int getCoopMaxMembers() {
        return Math.max(2, config.coopMaxMembers);
    }

    static int getCoopVoteHours() {
        return Math.max(1, config.coopVoteHours);
    }

    static int getCoopLeaveCooldownDays() {
        return Math.max(1, config.coopLeaveCooldownDays);
    }

    static int getCoopNewbieMinDays() {
        return Math.max(0, config.coopNewbieMinDays);
    }

    static long computeActivityScore(MinecraftServer server, UUID uuid) {
        if (uuid == null) return 0L;
        long score = 0L;
        if (server != null && server.getPlayerList().getPlayer(uuid) != null) {
            score += 1_000_000_000_000L; // online players prioritized
        }
        score += COOP_MANAGER.getFirstSeenMs(uuid);
        return score;
    }

    static CoopManager.CoopEntry findCoopByPlayerName(String name) {
        if (name == null || name.isBlank()) return null;
        for (CoopManager.CoopEntry c : COOP_MANAGER.getCoopsSnapshot()) {
            if (c.memberNames == null) continue;
            for (String n : c.memberNames.values()) {
                if (name.equalsIgnoreCase(n)) return c;
            }
        }
        return null;
    }

    static ZoneEntry findPrimaryOwnZoneByName(String playerName) {
        if (playerName == null || playerName.isBlank()) return null;
        long now = System.currentTimeMillis();
        for (ZoneEntry z : config.zones) {
            if (!z.permanent && z.expiresAtMs > 0 && z.expiresAtMs <= now) continue;
            if (z.ownerName != null && z.ownerName.equalsIgnoreCase(playerName)) return z;
        }
        return null;
    }

    static ZoneEntry findPrimaryOwnOrMemberZone(ServerPlayer player) {
        if (player == null) return null;
        ZoneEntry own = findPrimaryOwnZone(player.getUUID());
        if (own != null) return own;
        return findAnyZoneByMember(player.getName().getString());
    }

    static String setRegionMemberSpec(ServerPlayer player, String specRaw) {
        ZoneEntry zone = findPrimaryOwnOrMemberZone(player);
        if (zone == null) return "Ти не перебуваєш у жодному регіоні.";
        if (zone.memberSpecs == null) zone.memberSpecs = new HashMap<>();
        String key = player.getName().getString().toLowerCase(Locale.ROOT);
        String clean = (specRaw == null) ? "" : specRaw.trim();
        if (clean.isEmpty()) {
            zone.memberSpecs.remove(key);
        } else {
            zone.memberSpecs.put(key, clean.length() > 24 ? clean.substring(0, 24) : clean);
        }
        saveConfig();
        return null;
    }

    static int modifyMemberDirect(ServerPlayer owner, String targetName, boolean add) {
        int res = modifyMember(owner, targetName, add);
        if (res > 0) {
            ZoneEntry zone = findPrimaryOwnZone(owner.getUUID());
            if (zone != null) {
                if (zone.memberAddedAtMs == null) zone.memberAddedAtMs = new HashMap<>();
                String key = targetName.trim().toLowerCase(Locale.ROOT);
                if (add) {
                    zone.memberAddedAtMs.put(key, System.currentTimeMillis());
                } else {
                    zone.memberAddedAtMs.remove(key);
                    if (zone.memberSpecs != null) zone.memberSpecs.remove(key);
                }
                saveConfig();
            }
        }
        return res;
    }

    static int deleteOwnZoneDirect(ServerPlayer owner) {
        return deleteOwnZone(owner);
    }

    static int renewOwnZoneDirect(ServerPlayer owner) {
        return renewOwnZoneOrSub(owner, null);
    }

    private static String sanitizeName(String raw) {
        if (raw == null) return "";
        return LhtrkText.stripPua(raw).replaceAll("[\\p{Cc}\\p{Cf}]", " ").trim();
    }

    private static String sanitizeOptionalText(String raw, int maxLen) {
        if (raw == null) return null;
        String clean = LhtrkText.stripPua(raw).replaceAll("[\\p{Cc}\\p{Cf}]", " ").trim();
        if (clean.isEmpty()) return null;
        return clean.length() > maxLen ? clean.substring(0, maxLen) : clean;
    }

    public static int maxSubSlotsForLevel(int level) {
        return switch (Math.max(0, Math.min(3, level))) {
            case 1 -> Math.max(0, config.level1MaxSubs);
            case 2 -> Math.max(0, config.level2MaxSubs);
            case 3 -> Math.max(0, config.level3MaxSubs);
            default -> 0;
        };
    }

    public static String levelDisplayName(int level) {
        return switch (Math.max(0, Math.min(3, level))) {
            case 1 -> "Постійна";
            case 2 -> "Розвинена";
            case 3 -> "Центр";
            default -> "Тимчасова";
        };
    }

    public static int getSubZoneSizeBlocks() {
        return Math.max(16, config.subZoneSizeBlocks);
    }

    public static List<String> getConfiguredPurposes() {
        if (config.purposes == null || config.purposes.isEmpty()) {
            return ZonePurpose.DEFAULT_PURPOSES;
        }
        return List.copyOf(config.purposes);
    }

    private static boolean canCreateSecondZone(List<ZoneEntry> owned) {
        if (owned == null || owned.isEmpty()) return false;
        for (ZoneEntry z : owned) {
            if (z.permanent && z.resolvedLevel() >= 2) return true;
        }
        return false;
    }

    private static List<ZoneEntry> findAllByOwner(UUID ownerUuid) {
        List<ZoneEntry> out = new ArrayList<>();
        if (ownerUuid == null) return out;
        String u = ownerUuid.toString();
        long now = System.currentTimeMillis();
        for (ZoneEntry z : config.zones) {
            if (!z.permanent && z.expiresAtMs > 0 && z.expiresAtMs <= now) continue;
            if (u.equalsIgnoreCase(z.ownerUuid)) out.add(z);
        }
        return out;
    }

    private static boolean canManageZoneSubs(UUID playerUuid, String playerName, ZoneEntry z) {
        if (z == null || playerUuid == null) return false;
        if (playerUuid.toString().equalsIgnoreCase(z.ownerUuid)) return true;
        if (z.members != null && z.members.stream().anyMatch(m -> m.equalsIgnoreCase(playerName))) return true;
        if (z.ownerUuid != null && !"server".equalsIgnoreCase(z.ownerUuid)) {
            try {
                return COOP_MANAGER.areCoopMates(playerUuid, UUID.fromString(z.ownerUuid));
            } catch (IllegalArgumentException ignored) {
            }
        }
        return false;
    }

    private static ZoneEntry findExpandableZoneNearPlayer(UUID playerUuid, String playerName, int bx, int bz, int subSize, long now) {
        for (ZoneEntry z : config.zones) {
            if (!z.permanent || z.resolvedLevel() < 1) continue;
            if (z.polygon != null && z.polygon.size() >= 3) continue;
            if (!canManageZoneSubs(playerUuid, playerName, z)) continue;
            double originX = z.minBlockX() - subSize;
            double originZ = z.minBlockZ() - subSize;
            int col = (int) Math.floor((bx + 0.5 - originX) / subSize);
            int row = (int) Math.floor((bz + 0.5 - originZ) / subSize);
            if (col >= 0 && col <= 3 && row >= 0 && row <= 3 && !((col == 1 || col == 2) && (row == 1 || row == 2))) {
                return z;
            }
        }
        return null;
    }

    private static int changeOwnPurpose(ServerPlayer player, String rawPurpose) {
        ZoneEntry zone = findByOwner(player.getUUID());
        if (zone == null) {
            player.sendSystemMessage(Component.literal("◇ У тебе ще немає зони.").withColor(0xFF5555));
            return 0;
        }
        if (!checkEditCooldown(player, zone)) return 0;
        String matched = ZonePurpose.matchConfigured(rawPurpose, getConfiguredPurposes());
        if (matched == null) {
            player.sendSystemMessage(Component.literal("◇ Доступні призначення: " + String.join(", ", getConfiguredPurposes()) + " (або clear).").withColor(0xFF5555));
            return 0;
        }
        zone.purpose = matched.isEmpty() ? null : matched;
        zone.lastEditedAtMs = System.currentTimeMillis();
        saveConfig();
        syncBlueMap();
        String msg = zone.purpose == null
                ? ("◇ Призначення зони «" + zone.name + "» очищено.")
                : ("✦ Призначення зони «" + zone.name + "» змінено на: " + zone.purpose);
        player.sendSystemMessage(Component.literal(msg).withColor(0x00F5D4));
        return 1;
    }

    /**
     * Checks whether a temporary zone or sub-slot is eligible for self-renewal right now
     * (unexpired, {@code renewCount < maxRenews}, and remaining time within {@code [minDays, maxDays]}).
     */
    static boolean canRenewNow(long expiresAtMs, int renewCount, int maxRenews, int minDays, int maxDays, long nowMs) {
        if (expiresAtMs <= nowMs) return false;
        if (renewCount >= Math.max(1, maxRenews)) return false;
        long leftMs = expiresAtMs - nowMs;
        long maxMs = Math.max(1L, maxDays) * DAY_MS;
        long minMs = Math.max(0L, minDays) * DAY_MS;
        return leftMs <= maxMs && leftMs >= minMs;
    }

    private static int renewOwnZoneOrSub(ServerPlayer player, String optionalName) {
        long now = System.currentTimeMillis();
        String pUuid = player.getUUID().toString();
        String pName = player.getName().getString();

        // 1) If standing inside a temporary sub-slot of own/coop zone, renew that sub-slot!
        if (optionalName == null && player.level().dimension().equals(LhtrkAccessMod.MAYAK_DIM)) {
            int bx = player.getBlockX();
            int bz = player.getBlockZ();
            for (ZoneEntry z : config.zones) {
                if (z.subZones == null || !canManageZoneSubs(player.getUUID(), pName, z)) continue;
                for (SubZone s : z.subZones) {
                    if (!s.isPermanent() && s.containsBlock(bx, bz)) {
                        if (s.renewCount >= config.maxSelfRenews) {
                            player.sendSystemMessage(Component.literal("◇ Цей слот розширення вже продовжувався максимум (" + config.maxSelfRenews + ") раз.").withColor(0xFF5555));
                            return 0;
                        }
                        if (!canRenewNow(s.expiresAtMs, s.renewCount, config.maxSelfRenews, config.renewWindowMinDays, config.renewWindowMaxDays, now)) {
                            long leftDays = Math.max(1L, (s.expiresAtMs - now) / DAY_MS);
                            player.sendSystemMessage(Component.literal("◇ Продовжити слот можна, коли залишиться <= " + config.renewWindowMaxDays + " дн. (зараз залишилось ~" + leftDays + " дн.).").withColor(0xFEE440));
                            return 0;
                        }
                        s.expiresAtMs += (long) Math.max(1, config.renewAddDays) * DAY_MS;
                        s.renewCount++;
                        s.reminded48h = false;
                        saveConfig();
                        syncBlueMap();
                        player.sendSystemMessage(Component.literal("✦ Слот розширення у «" + z.name + "» продовжено на +" + config.renewAddDays + " дн. (до " + DATE_FMT.format(Instant.ofEpochMilli(s.expiresAtMs)) + ")!").withColor(0x00F5D4));
                        return 1;
                    }
                }
            }
        }

        // 2) Otherwise renew player's own temporary zone
        List<ZoneEntry> owned = findAllByOwner(player.getUUID());
        ZoneEntry target = null;
        for (ZoneEntry z : owned) {
            if (z.permanent) continue;
            if (optionalName == null || z.name.equalsIgnoreCase(optionalName)) {
                target = z;
                break;
            }
        }
        if (target == null) {
            player.sendSystemMessage(Component.literal("◇ У тебе немає тимчасової зони для продовження (або стань усередині тимчасового слоту розширення).").withColor(0xFF5555));
            return 0;
        }
        if (target.renewCount >= config.maxSelfRenews) {
            player.sendSystemMessage(Component.literal("◇ Зону «" + target.name + "» вже продовжували максимум (" + config.maxSelfRenews + ") раз. Щоб закріпити назавжди — подай заявку в ").withColor(0xFF5555).append(discordLink()));
            return 0;
        }
        if (!canRenewNow(target.expiresAtMs, target.renewCount, config.maxSelfRenews, config.renewWindowMinDays, config.renewWindowMaxDays, now)) {
            long leftDays = Math.max(1L, (target.expiresAtMs - now) / DAY_MS);
            player.sendSystemMessage(Component.literal("◇ Самопродовження «" + target.name + "» доступне, коли залишиться <= " + config.renewWindowMaxDays + " дн. (зараз ~" + leftDays + " дн.).").withColor(0xFEE440));
            return 0;
        }
        target.expiresAtMs += (long) Math.max(1, config.renewAddDays) * DAY_MS;
        target.renewCount++;
        target.reminded48h = false;
        saveConfig();
        syncBlueMap();
        player.sendSystemMessage(Component.literal("✦ Зону «" + target.name + "» продовжено на +" + config.renewAddDays + " дн. (до " + DATE_FMT.format(Instant.ofEpochMilli(target.expiresAtMs)) + ")!").withColor(0x00F5D4));
        return 1;
    }

    // ==================== STAFF ADMIN COMMANDS (PROMOTE, LEVEL, SUBS, GRANTS) ====================

    private static int adminPromoteZone(net.minecraft.commands.CommandSourceStack src, String target) {
        ZoneEntry z = findByOwnerOrName(target);
        if (z == null) {
            src.sendFailure(Component.literal("◇ Зону '" + target + "' не знайдено."));
            return 0;
        }
        int nextLevel = Math.min(3, z.isGrant ? Math.max(1, z.resolvedLevel()) : (z.resolvedLevel() + 1));
        z.level = nextLevel;
        z.permanent = nextLevel >= 1;
        z.isGrant = false;
        z.expiresAtMs = 0L;
        saveConfig();
        syncBlueMap();
        src.sendSuccess(() -> Component.literal("✦ Зону «" + z.name + "» (" + z.ownerName + ") підвищено до Рівня " + z.level + " (" + levelDisplayName(z.level) + ", до " + maxSubSlotsForLevel(z.level) + " слотів)!").withColor(0x00F5D4), true);
        return 1;
    }

    private static int adminSetZoneLevel(net.minecraft.commands.CommandSourceStack src, String target, int level) {
        ZoneEntry z = findByOwnerOrName(target);
        if (z == null) {
            src.sendFailure(Component.literal("◇ Зону '" + target + "' не знайдено."));
            return 0;
        }
        int clamped = Math.max(0, Math.min(3, level));
        z.level = clamped;
        z.isGrant = false;
        if (clamped >= 1) {
            z.permanent = true;
            z.expiresAtMs = 0L;
        } else {
            z.permanent = false;
            z.expiresAtMs = System.currentTimeMillis() + (long) Math.max(1, config.tempDurationDays) * DAY_MS;
            z.reminded48h = false;
        }
        saveConfig();
        syncBlueMap();
        src.sendSuccess(() -> Component.literal("✦ Для зони «" + z.name + "» встановлено Рівень " + clamped + " (" + levelDisplayName(clamped) + ").").withColor(0x00F5D4), true);
        return 1;
    }

    private static int adminApproveSubs(net.minecraft.commands.CommandSourceStack src, String target) {
        ZoneEntry z = findByOwnerOrName(target);
        if (z == null) {
            src.sendFailure(Component.literal("◇ Зону '" + target + "' не знайдено."));
            return 0;
        }
        int count = 0;
        if (z.subZones != null) {
            for (SubZone s : z.subZones) {
                if (!s.isPermanent()) {
                    s.permanent = true;
                    s.expiresAtMs = 0L;
                    count++;
                }
            }
        }
        if (count == 0) {
            src.sendFailure(Component.literal("◇ У зони «" + z.name + "» немає тимчасових слотів для затвердження."));
            return 0;
        }
        saveConfig();
        syncBlueMap();
        final int approved = count;
        src.sendSuccess(() -> Component.literal("✦ Затверджено " + approved + " тимчасових слотів розширення у зоні «" + z.name + "»!").withColor(0x00F5D4), true);
        return 1;
    }

    private static int adminGrantZone(net.minecraft.commands.CommandSourceStack src, String playerName, int level, int days, String zoneName) {
        ServerPlayer targetPlayer = src.getServer().getPlayerList().getPlayerByName(playerName);
        if (targetPlayer == null) {
            src.sendFailure(Component.literal("◇ Гравець '" + playerName + "' має бути онлайн у світі Маяк, щоб видати грант на його координатах."));
            return 0;
        }
        if (!targetPlayer.level().dimension().equals(LhtrkAccessMod.MAYAK_DIM)) {
            src.sendFailure(Component.literal("◇ Гравець " + playerName + " має перебувати у світі Маяк."));
            return 0;
        }
        String cleanName = sanitizeZoneName(zoneName);
        if (cleanName.length() < 2 || cleanName.length() > 32) {
            src.sendFailure(Component.literal("◇ Назва зони має бути 2–32 символи."));
            return 0;
        }
        int clampedLvl = Math.max(2, Math.min(3, level));
        int validDays = Math.max(1, days > 0 ? days : config.grantDefaultDays);
        int bx = targetPlayer.getBlockX();
        int bz = targetPlayer.getBlockZ();
        int size = getDefaultSizeBlocks();
        long now = System.currentTimeMillis();

        ZoneEntry entry = new ZoneEntry();
        entry.id = UUID.randomUUID().toString().substring(0, 8);
        entry.ownerUuid = targetPlayer.getUUID().toString();
        entry.ownerName = targetPlayer.getName().getString();
        entry.name = cleanName;
        entry.style = ZoneStyle.MEDIEVAL.id;
        entry.level = clampedLvl;
        entry.isGrant = true;
        entry.permanent = false;
        entry.baseType = "private";
        entry.centerBlockX = bx;
        entry.centerBlockZ = bz;
        entry.sizeBlocks = size;
        entry.centerChunkX = Math.floorDiv(bx, 16);
        entry.centerChunkZ = Math.floorDiv(bz, 16);
        entry.sizeChunks = Math.max(1, size / 16);
        entry.markerY = (float) targetPlayer.getY();
        entry.createdAtMs = now;
        entry.expiresAtMs = now + (long) validDays * DAY_MS;
        entry.lastMovedAtMs = now;
        entry.lastEditedAtMs = now;
        entry.invalidateBounds();

        config.zones.add(entry);
        saveConfig();
        syncBlueMap();
        startPreviewForZone(targetPlayer, entry);
        targetPlayer.sendSystemMessage(Component.literal("✦ Тобі видано грант на проєкт «" + cleanName + "» (Рівень " + clampedLvl + ", " + validDays + " дн.)!").withColor(0xFEE440));
        src.sendSuccess(() -> Component.literal("✦ Видано грант «" + cleanName + "» гравцю " + entry.ownerName + " (Рівень " + clampedLvl + ", " + validDays + " дн.).").withColor(0x00F5D4), true);
        return 1;
    }

    private static int adminExtendZone(net.minecraft.commands.CommandSourceStack src, String target, int days) {
        ZoneEntry z = findByOwnerOrName(target);
        if (z == null) {
            src.sendFailure(Component.literal("◇ Зону '" + target + "' не знайдено."));
            return 0;
        }
        long addMs = (long) Math.max(1, days) * DAY_MS;
        int extendedSubs = 0;
        if (!z.permanent) {
            z.expiresAtMs = Math.max(System.currentTimeMillis(), z.expiresAtMs) + addMs;
            z.reminded48h = false;
        } else if (z.subZones != null) {
            for (SubZone s : z.subZones) {
                if (!s.isPermanent()) {
                    s.expiresAtMs = Math.max(System.currentTimeMillis(), s.expiresAtMs) + addMs;
                    s.reminded48h = false;
                    extendedSubs++;
                }
            }
            if (extendedSubs == 0) {
                src.sendFailure(Component.literal("◇ Зона «" + z.name + "» вже постійна і не має тимчасових слотів."));
                return 0;
            }
        }
        saveConfig();
        syncBlueMap();
        final int extSubs = extendedSubs;
        String msg = !z.permanent
                ? ("✦ Таймер зони «" + z.name + "» продовжено на +" + days + " дн. (до " + DATE_FMT.format(Instant.ofEpochMilli(z.expiresAtMs)) + ").")
                : ("✦ Продовжено " + extSubs + " тимчасових слотів у зоні «" + z.name + "» на +" + days + " дн.");
        src.sendSuccess(() -> Component.literal(msg).withColor(0x00F5D4), true);
        return 1;
    }

    // ==================== /coop COMMANDS ====================

    private static int showCoopInfo(ServerPlayer player) {
        long now = System.currentTimeMillis();
        COOP_MANAGER.cleanupExpired(now);
        CoopManager.CoopEntry coop = COOP_MANAGER.findByMember(player.getUUID());
        if (coop == null) {
            CoopManager.PendingInvite inv = COOP_MANAGER.getPendingInvite(player.getUUID(), now);
            player.sendSystemMessage(Component.literal("◇ Ти не перебуваєш у кооперативі. Створити: /coop invite <нік> <назва>").withColor(0xAAAAAA));
            if (inv != null) {
                player.sendSystemMessage(Component.literal("✦ У тебе є активне запрошення до «" + inv.coopName + "» від " + inv.inviterName + "! Прийняти: /coop accept").withColor(0x00F5D4));
            }
            return 1;
        }
        int effLvl = getEffectiveZoneLevel(player.getUUID());
        List<String> names = new ArrayList<>();
        for (String u : coop.memberUuids) {
            names.add(coop.displayNameOf(u));
        }
        player.sendSystemMessage(Component.literal("✦ Кооператив: " + coop.name + " (" + coop.memberUuids.size() + "/" + config.coopMaxMembers + ")").withColor(0xC77DFF));
        player.sendSystemMessage(Component.literal(" • Учасники (рівні права): " + String.join(", ", names)).withColor(0xE2E8F0));
        player.sendSystemMessage(Component.literal(" • Ефективний рівень зони: " + (effLvl < 0 ? "немає зон" : ("Рівень " + effLvl + " · " + levelDisplayName(effLvl)))).withColor(0x00F5D4));
        if (coop.activeVotes != null && !coop.activeVotes.isEmpty()) {
            for (CoopManager.CoopVote v : coop.activeVotes) {
                int req = "KICK".equals(v.type) ? (coop.memberUuids.size() - 1) : coop.memberUuids.size();
                String action = "INVITE".equals(v.type) ? ("запрошення " + v.targetName) : ("виключення " + v.targetName);
                player.sendSystemMessage(Component.literal(" • Активне голосування: " + action + " (" + v.yesVotes.size() + "/" + req + ") — /coop vote yes|no").withColor(0xFEE440));
            }
        }
        return 1;
    }

    private static int coopInvite(ServerPlayer inviter, String targetName, String coopName) {
        MinecraftServer server = inviter.level().getServer();
        ServerPlayer target = server.getPlayerList().getPlayerByName(targetName);
        if (target == null) {
            inviter.sendSystemMessage(Component.literal("◇ Гравець '" + targetName + "' має бути онлайн, щоб надіслати запрошення.").withColor(0xFF5555));
            return 0;
        }
        if (!LhtrkAccessMod.isFullPlayer(target)) {
            inviter.sendSystemMessage(Component.literal("◇ Запрошувати в кооператив можна лише повноправних гравців.").withColor(0xFF5555));
            return 0;
        }
        long now = System.currentTimeMillis();
        COOP_MANAGER.recordFirstSeen(target.getUUID(), target.getName().getString(), now, readProfileFirstJoinMs(target.getUUID()));
        int coopMaxLvl = getEffectiveZoneLevel(inviter.getUUID());
        CoopManager.ActionResult res = COOP_MANAGER.invite(
                inviter.getUUID(), inviter.getName().getString(),
                target.getUUID(), target.getName().getString(),
                coopName, config.coopMaxMembers, config.coopVoteHours, config.coopNewbieMinDays,
                coopMaxLvl, now
        );
        inviter.sendSystemMessage(Component.literal(res.message()).withColor(res.ok() ? 0x00F5D4 : 0xFF5555));
        if (res.ok() && res.invite() != null) {
            target.sendSystemMessage(Component.literal("✦ " + inviter.getName().getString() + " запрошує тебе в кооператив «" + res.invite().coopName + "»! Прийняти: /coop accept").withColor(0xC77DFF));
        } else if (res.ok() && res.coop() != null && res.vote() != null) {
            notifyCoopMembers(server, res.coop(), inviter.getUUID(),
                    "✦ " + inviter.getName().getString() + " запустив голосування за запрошення " + target.getName().getString() + " до «" + res.coop().name + "» — /coop vote yes|no");
        }
        return res.ok() ? 1 : 0;
    }

    private static int coopAccept(ServerPlayer player) {
        MinecraftServer server = player.level().getServer();
        long now = System.currentTimeMillis();
        CoopManager.PendingInvite inv = COOP_MANAGER.getPendingInvite(player.getUUID(), now);
        int coopMaxLvl = -1;
        if (inv != null) {
            if (inv.coopId != null) {
                CoopManager.CoopEntry existing = COOP_MANAGER.findById(inv.coopId);
                coopMaxLvl = getCoopMaxZoneLevel(existing);
            } else if (inv.inviterUuid != null) {
                try {
                    coopMaxLvl = getOwnMaxZoneLevel(UUID.fromString(inv.inviterUuid));
                } catch (IllegalArgumentException ignored) {
                }
            }
        }
        CoopManager.ActionResult res = COOP_MANAGER.acceptInvite(
                player.getUUID(), player.getName().getString(),
                config.coopMaxMembers, config.coopNewbieMinDays, coopMaxLvl, now
        );
        player.sendSystemMessage(Component.literal(res.message()).withColor(res.ok() ? 0x00F5D4 : 0xFF5555));
        if (res.ok() && res.coop() != null) {
            notifyCoopMembers(server, res.coop(), player.getUUID(),
                    "✦ " + player.getName().getString() + " приєднався до кооперативу «" + res.coop().name + "»!");
            syncBlueMap();
        }
        return res.ok() ? 1 : 0;
    }

    private static int coopKick(ServerPlayer initiator, String targetName) {
        MinecraftServer server = initiator.level().getServer();
        long now = System.currentTimeMillis();
        CoopManager.ActionResult res = COOP_MANAGER.startKickVote(initiator.getUUID(), targetName, config.coopVoteHours, now);
        initiator.sendSystemMessage(Component.literal(res.message()).withColor(res.ok() ? 0xFEE440 : 0xFF5555));
        if (res.ok() && res.coop() != null && res.vote() != null) {
            notifyCoopMembers(server, res.coop(), initiator.getUUID(),
                    "◇ Запущено голосування за виключення " + res.vote().targetName + " з «" + res.coop().name + "» — /coop vote yes|no");
        }
        return res.ok() ? 1 : 0;
    }

    private static int coopVote(ServerPlayer voter, String decisionRaw) {
        String d = decisionRaw == null ? "" : decisionRaw.trim().toLowerCase(Locale.ROOT);
        boolean approve;
        if (d.equals("yes") || d.equals("так") || d.equals("y")) {
            approve = true;
        } else if (d.equals("no") || d.equals("ні") || d.equals("n")) {
            approve = false;
        } else {
            voter.sendSystemMessage(Component.literal("◇ Використай /coop vote yes або /coop vote no.").withColor(0xFF5555));
            return 0;
        }
        MinecraftServer server = voter.level().getServer();
        long now = System.currentTimeMillis();
        CoopManager.ActionResult res = COOP_MANAGER.castVote(
                voter.getUUID(), approve, config.coopMaxMembers, config.coopLeaveCooldownDays, config.coopVoteHours, now,
                LhtrkZonesMod::getOwnMaxZoneLevel,
                u -> computeActivityScore(server, u)
        );
        voter.sendSystemMessage(Component.literal(res.message()).withColor(res.ok() ? 0x00F5D4 : 0xFF5555));
        if (res.ok() && res.invite() != null) {
            try {
                ServerPlayer target = server.getPlayerList().getPlayer(UUID.fromString(res.invite().targetUuid));
                if (target != null) {
                    target.sendSystemMessage(Component.literal("✦ Кооператив «" + res.invite().coopName + "» одноголосно запрошує тебе! Прийняти: /coop accept").withColor(0xC77DFF));
                }
            } catch (IllegalArgumentException ignored) {
            }
        }
        if (res.ok() && res.coop() != null) {
            syncBlueMap();
        }
        return res.ok() ? 1 : 0;
    }

    private static int coopLeave(ServerPlayer player) {
        MinecraftServer server = player.level().getServer();
        CoopManager.ActionResult res = COOP_MANAGER.leave(
                player.getUUID(), config.coopLeaveCooldownDays, System.currentTimeMillis(),
                LhtrkZonesMod::getOwnMaxZoneLevel,
                u -> computeActivityScore(server, u)
        );
        player.sendSystemMessage(Component.literal(res.message()).withColor(res.ok() ? 0xFEE440 : 0xFF5555));
        if (res.ok() && res.coop() != null) {
            notifyCoopMembers(server, res.coop(), player.getUUID(),
                    "◇ " + player.getName().getString() + " покинув кооператив «" + res.coop().name + "».");
            syncBlueMap();
        }
        return res.ok() ? 1 : 0;
    }

    private static void notifyCoopMembers(MinecraftServer server, CoopManager.CoopEntry coop, UUID excludeUuid, String msg) {
        if (server == null || coop == null || coop.memberUuids == null) return;
        for (String u : coop.memberUuids) {
            try {
                UUID id = UUID.fromString(u);
                if (id.equals(excludeUuid)) continue;
                ServerPlayer sp = server.getPlayerList().getPlayer(id);
                if (sp != null) {
                    sp.sendSystemMessage(Component.literal(msg).withColor(0xC77DFF));
                }
            } catch (IllegalArgumentException ignored) {
            }
        }
    }

    private static void notifyExpiringForPlayer(ServerPlayer player, long now, boolean onlyOnceFlag) {
        if (player == null) return;
        boolean changed = false;
        for (ZoneEntry z : findAllByOwner(player.getUUID())) {
            if (!z.permanent && z.expiresAtMs > now && (z.expiresAtMs - now) <= 2L * DAY_MS) {
                if (!onlyOnceFlag || !z.reminded48h) {
                    long hoursLeft = Math.max(1L, (z.expiresAtMs - now) / 3_600_000L);
                    Component msg = Component.literal("◇ Твоя зона «" + z.name + "» зникне через ~" + hoursLeft + " год! Продовжити: /zone renew або закріпити в ")
                            .withColor(0xFEE440)
                            .append(discordLink());
                    player.sendSystemMessage(msg);
                    if (!z.reminded48h) {
                        z.reminded48h = true;
                        changed = true;
                    }
                }
            }
            if (z.subZones != null) {
                for (SubZone s : z.subZones) {
                    if (!s.isPermanent() && s.expiresAtMs > now && (s.expiresAtMs - now) <= 2L * DAY_MS) {
                        if (!onlyOnceFlag || !s.reminded48h) {
                            long hoursLeft = Math.max(1L, (s.expiresAtMs - now) / 3_600_000L);
                            player.sendSystemMessage(Component.literal("◇ Тимчасовий слот розширення у «" + z.name + "» зникне через ~" + hoursLeft + " год! Стань у слоті й пропиши /zone renew.").withColor(0xFEE440));
                            if (!s.reminded48h) {
                                s.reminded48h = true;
                                changed = true;
                            }
                        }
                    }
                }
            }
        }
        if (changed) saveConfig();
    }

    private static long readProfileFirstJoinMs(UUID uuid) {
        if (serverDir == null || uuid == null) return 0L;
        Path p = serverDir.resolve("world").resolve("lhtrk_profiles").resolve(uuid + ".json");
        if (!Files.exists(p)) return 0L;
        try {
            String raw = Files.readString(p, StandardCharsets.UTF_8);
            int idx = raw.indexOf("\"firstJoinedMs\"");
            if (idx < 0) return 0L;
            int colon = raw.indexOf(':', idx);
            if (colon < 0) return 0L;
            int i = colon + 1;
            while (i < raw.length() && Character.isWhitespace(raw.charAt(i))) i++;
            int start = i;
            while (i < raw.length() && Character.isDigit(raw.charAt(i))) i++;
            if (i > start) return Long.parseLong(raw.substring(start, i));
        } catch (Exception ignored) {
        }
        return 0L;
    }

    // ==================== API HELPERS ====================

    public static int getOwnMaxZoneLevel(UUID playerUuid) {
        if (playerUuid == null) return -1;
        int max = -1;
        for (ZoneEntry z : findAllByOwner(playerUuid)) {
            max = Math.max(max, z.resolvedLevel());
        }
        return max;
    }

    private static int getCoopMaxZoneLevel(CoopManager.CoopEntry coop) {
        if (coop == null || coop.memberUuids == null) return -1;
        int max = -1;
        for (String u : coop.memberUuids) {
            try {
                max = Math.max(max, getOwnMaxZoneLevel(UUID.fromString(u)));
            } catch (IllegalArgumentException ignored) {
            }
        }
        return max;
    }

    public static int getEffectiveZoneLevel(UUID playerUuid) {
        if (playerUuid == null) return -1;
        int max = getOwnMaxZoneLevel(playerUuid);
        CoopManager.CoopEntry coop = COOP_MANAGER.findByMember(playerUuid);
        if (coop != null) {
            max = Math.max(max, getCoopMaxZoneLevel(coop));
        }
        return max;
    }

    public static MayakZonesAPI.PlayerRegionSummary getPlayerRegionSummary(UUID playerUuid, String playerName) {
        if (playerUuid == null) return null;
        CoopManager.CoopEntry coop = COOP_MANAGER.findByMember(playerUuid);
        String coopName = coop != null ? coop.name : null;
        int effLvl = getEffectiveZoneLevel(playerUuid);

        // Gather highest-level own zone, legacy member zone, and coop mates' zones.
        // Pick the strictly highest level overall; on equal level, prefer the player's OWN zone.
        ZoneEntry bestOwn = null;
        for (ZoneEntry z : findAllByOwner(playerUuid)) {
            if (bestOwn == null || z.resolvedLevel() > bestOwn.resolvedLevel()) {
                bestOwn = z;
            }
        }

        ZoneEntry bestOther = null;
        if (playerName != null && !playerName.isBlank()) {
            bestOther = findAnyZoneByMember(playerName);
        }
        if (coop != null && coop.memberUuids != null) {
            for (String u : coop.memberUuids) {
                try {
                    UUID memberUuid = UUID.fromString(u);
                    if (memberUuid.equals(playerUuid)) continue;
                    for (ZoneEntry z : findAllByOwner(memberUuid)) {
                        if (bestOther == null || z.resolvedLevel() > bestOther.resolvedLevel()) {
                            bestOther = z;
                        }
                    }
                } catch (IllegalArgumentException ignored) {
                }
            }
        }

        ZoneEntry chosen;
        boolean chosenIsOwner;
        if (bestOwn != null && (bestOther == null || bestOwn.resolvedLevel() >= bestOther.resolvedLevel())) {
            chosen = bestOwn;
            chosenIsOwner = true;
        } else if (bestOther != null) {
            chosen = bestOther;
            chosenIsOwner = false;
        } else {
            return coopName != null
                    ? new MayakZonesAPI.PlayerRegionSummary(null, null, -1, false, false, null, coopName, -1)
                    : null;
        }

        return new MayakZonesAPI.PlayerRegionSummary(
                chosen.id, chosen.name, chosen.resolvedLevel(), chosen.permanent,
                chosenIsOwner, chosen.purpose, coopName, Math.max(effLvl, chosen.resolvedLevel())
        );
    }

    private static ZoneEntry findByOwner(UUID ownerUuid) {
        String u = ownerUuid.toString();
        for (ZoneEntry z : config.zones) {
            if (u.equalsIgnoreCase(z.ownerUuid)) return z;
        }
        return null;
    }

    private static ZoneEntry findById(String id) {
        if (id == null) return null;
        for (ZoneEntry z : config.zones) {
            if (id.equals(z.id)) return z;
        }
        return null;
    }

    private static ZoneEntry findByOwnerOrName(String query) {
        for (ZoneEntry z : config.zones) {
            if (z.ownerName.equalsIgnoreCase(query) || z.name.equalsIgnoreCase(query) || z.id.equalsIgnoreCase(query)) {
                return z;
            }
        }
        return null;
    }

    private static ZoneEntry findZoneAt(int bx, int bz, long now) {
        for (ZoneEntry z : config.zones) {
            if (!z.permanent && z.expiresAtMs > 0 && z.expiresAtMs <= now) continue;
            if (z.containsBlock(bx, bz)) return z;
        }
        return null;
    }

    private static List<String> getZoneIdentifiers() {
        List<String> out = new ArrayList<>();
        for (ZoneEntry z : config.zones) {
            out.add(z.ownerName);
        }
        return out;
    }

    private static int addInfraPoi(ServerPlayer player, String typeRaw, String name) {
        String type = typeRaw.trim().toLowerCase(Locale.ROOT);
        if (!type.equals("bridge") && !type.equals("metro") && !type.equals("port")) {
            player.sendSystemMessage(Component.literal("◇ Тип мітки має бути: bridge, metro або port.").withColor(0xFF5555));
            return 0;
        }
        if (config.infraPois == null) config.infraPois = new ArrayList<>();
        InfraPoi poi = new InfraPoi();
        poi.id = "poi_" + UUID.randomUUID().toString().substring(0, 8);
        poi.type = type;
        poi.name = name;
        poi.x = Math.round(player.getX() * 10.0) / 10.0;
        poi.y = Math.round(player.getY() * 10.0) / 10.0;
        poi.z = Math.round(player.getZ() * 10.0) / 10.0;
        config.infraPois.add(poi);
        saveConfig();
        syncBlueMap();
        player.sendSystemMessage(Component.literal("✦ Додано мітку (" + type + "): «" + name + "» на BlueMap!").withColor(0x00F5D4));
        return 1;
    }

    private static int removeInfraPoi(net.minecraft.commands.CommandSourceStack src, String name) {
        if (config.infraPois == null || !config.infraPois.removeIf(p -> p.name.equalsIgnoreCase(name) || p.id.equalsIgnoreCase(name))) {
            src.sendFailure(Component.literal("◇ Мітку '" + name + "' не знайдено."));
            return 0;
        }
        saveConfig();
        syncBlueMap();
        src.sendSuccess(() -> Component.literal("◇ Мітку «" + name + "» видалено з BlueMap.").withColor(0xFF2A85), true);
        return 1;
    }

    public static int getDefaultSizeBlocks() {
        return Math.max(16, config.defaultSizeBlocks);
    }

    public static int getPlayerBufferBlocks() {
        return Math.max(0, config.playerBufferBlocks);
    }

    public static int getSubZoneBufferBlocks() {
        return Math.max(0, config.subZoneBufferBlocks);
    }

    public static String getMapId() {
        return config.blueMapId != null && !config.blueMapId.isBlank() ? config.blueMapId : "mayak";
    }

    public static List<ZoneEntry> getZonesSnapshot() {
        return List.copyOf(config.zones);
    }

    public static List<InfraPoi> getInfraSnapshot() {
        return config.infraPois != null ? List.copyOf(config.infraPois) : List.of();
    }

    public static int getTempDurationDays() {
        return Math.max(1, config.tempDurationDays);
    }

    static void syncBlueMap() {
        if (!blueMapAvailable) return;
        try {
            BlueMapBridge.syncAll(getMapId(), getZonesSnapshot(), getInfraSnapshot(), getPlayerBufferBlocks());
        } catch (Throwable t) {
            LOGGER.warn("Помилка синхронізації BlueMap: {}", t.getMessage());
        }
    }

    public static synchronized void reloadConfig() {
        if (configPath == null) return;
        if (!Files.exists(configPath)) {
            saveConfig();
            return;
        }
        try (Reader reader = Files.newBufferedReader(configPath, StandardCharsets.UTF_8)) {
            ZonesConfig loaded = GSON.fromJson(reader, ZonesConfig.class);
            if (loaded != null) {
                boolean migrated = migrateLoadedConfig(loaded);
                config = loaded;
                if (migrated) {
                    saveConfig();
                }
            }
        } catch (IOException | JsonParseException e) {
            LOGGER.error("Помилка читання config/lhtrk_zones.json", e);
        }
    }

    private static synchronized void saveConfig() {
        LhtrkJson.writeAtomic(configPath, config, GSON, LOGGER, "config/lhtrk_zones.json");
    }
}
