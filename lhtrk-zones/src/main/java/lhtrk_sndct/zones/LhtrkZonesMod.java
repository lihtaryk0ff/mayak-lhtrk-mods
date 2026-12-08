package lhtrk_sndct.zones;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.mojang.brigadier.arguments.BoolArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import lhtrk_sndct.access.LhtrkAccessMod;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.core.particles.DustParticleOptions;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.Style;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

public class LhtrkZonesMod implements ModInitializer {
    public static final String MOD_ID = "lhtrk_zones";
    public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    private static final DateTimeFormatter DATE_FMT =
            DateTimeFormatter.ofPattern("dd.MM.yyyy").withZone(ZoneId.of("Europe/Kyiv"));
    private static final long DAY_MS = 86_400_000L;
    private static final long NOTIFY_COOLDOWN_MS = 10L * 60_000L; // 10 хвилин антиспам
    private static final int PREVIEW_PARTICLE_RED = 0xFF3344;

    private static Path configPath;
    private static ZonesConfig config = new ZonesConfig();
    private static boolean blueMapAvailable = false;

    private static final Map<UUID, String> PLAYER_CURRENT_ZONE = new HashMap<>();
    private static final Map<String, Long> PLAYER_ZONE_LAST_NOTIFY_MS = new HashMap<>();
    private static final Map<UUID, BorderPreview> ACTIVE_PREVIEWS = new HashMap<>();

    private static class BorderPreview {
        final int centerChunkX;
        final int centerChunkZ;
        final int sizeChunks;
        final int colorRgb;
        final double y;
        long expiresAtMs;

        BorderPreview(int cx, int cz, int sizeChunks, int colorRgb, double y, long expiresAtMs) {
            this.centerChunkX = cx;
            this.centerChunkZ = cz;
            this.sizeChunks = sizeChunks;
            this.colorRgb = colorRgb;
            this.y = y;
            this.expiresAtMs = expiresAtMs;
        }
    }

    public static class ZonesConfig {
        public String blueMapId = "mayak";
        public int defaultSizeChunks = 4;
        public int playerBufferChunks = 2;
        public int tempDurationDays = 14;
        public int moveCooldownHours = 24;
        public int editCooldownMinutes = 10;
        public int spawnProtectChunks = 2;
        public String discordUrl = "https://discord.gg/gxEgpubfqa";
        public List<ZoneEntry> zones = new ArrayList<>();
        public List<InfraPoi> infraPois = new ArrayList<>();
    }

    public static class InfraPoi {
        public String id;
        public String type; // bridge, metro, port
        public String name;
        public double x;
        public double y;
        public double z;
    }

    public static class ZoneEntry {
        public String id;
        public String ownerUuid;
        public String ownerName;
        public String name;
        public String style = "medieval";
        public boolean openToNeighbors = false;
        public String baseType = null; // private, open, proposals
        public int centerChunkX;
        public int centerChunkZ;
        public int sizeChunks = 4;

        public String resolvedBaseType() {
            if (baseType != null && !baseType.isBlank()) return baseType;
            return openToNeighbors ? "open" : "private";
        }
        public float markerY = 70.0f;
        public boolean permanent = false;
        public long createdAtMs;
        public long expiresAtMs;
        public long lastMovedAtMs;
        public long lastEditedAtMs;
        public List<String> members = new ArrayList<>();
        public List<double[]> polygon = null;
        public String customBadge = null;
        public String customNote = null;
        public String customColorHex = null;

        public int minChunkX() {
            if (polygon != null && polygon.size() >= 3) {
                double min = Double.POSITIVE_INFINITY;
                for (double[] p : polygon) if (p != null && p.length >= 2) min = Math.min(min, p[0]);
                return Math.floorDiv((int) Math.floor(min), 16);
            }
            return centerChunkX - (sizeChunks / 2);
        }

        public int maxChunkX() {
            if (polygon != null && polygon.size() >= 3) {
                double max = Double.NEGATIVE_INFINITY;
                for (double[] p : polygon) if (p != null && p.length >= 2) max = Math.max(max, p[0]);
                return Math.floorDiv((int) Math.floor(max), 16);
            }
            return minChunkX() + sizeChunks - 1;
        }

        public int minChunkZ() {
            if (polygon != null && polygon.size() >= 3) {
                double min = Double.POSITIVE_INFINITY;
                for (double[] p : polygon) if (p != null && p.length >= 2) min = Math.min(min, p[1]);
                return Math.floorDiv((int) Math.floor(min), 16);
            }
            return centerChunkZ - (sizeChunks / 2);
        }

        public int maxChunkZ() {
            if (polygon != null && polygon.size() >= 3) {
                double max = Double.NEGATIVE_INFINITY;
                for (double[] p : polygon) if (p != null && p.length >= 2) max = Math.max(max, p[1]);
                return Math.floorDiv((int) Math.floor(max), 16);
            }
            return minChunkZ() + sizeChunks - 1;
        }

        public double minBlockX() {
            return minChunkX() * 16.0;
        }

        public double maxBlockX() {
            return (maxChunkX() + 1) * 16.0;
        }

        public double minBlockZ() {
            return minChunkZ() * 16.0;
        }

        public double maxBlockZ() {
            return (maxChunkZ() + 1) * 16.0;
        }

        public boolean containsBlock(int bx, int bz) {
            if (polygon != null && polygon.size() >= 3) {
                return pointInPolygon(bx + 0.5, bz + 0.5, polygon);
            }
            int cx = Math.floorDiv(bx, 16);
            int cz = Math.floorDiv(bz, 16);
            return cx >= minChunkX() && cx <= maxChunkX() && cz >= minChunkZ() && cz <= maxChunkZ();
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

    @Override
    public void onInitialize() {
        blueMapAvailable = FabricLoader.getInstance().isModLoaded("bluemap");

        ServerLifecycleEvents.SERVER_STARTING.register(server -> {
            configPath = server.getServerDirectory().resolve("config").resolve("lhtrk_zones.json");
            reloadConfig();
            ensureDefaultPermanentZones();
            PLAYER_CURRENT_ZONE.clear();
            PLAYER_ZONE_LAST_NOTIFY_MS.clear();
            ACTIVE_PREVIEWS.clear();
            cleanupExpiredZones();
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
            if (!LhtrkAccessMod.isFullPlayer(player)) return;
            ZoneEntry own = findByOwner(player.getUUID());
            if (own != null && !own.permanent) {
                long leftMs = own.expiresAtMs - System.currentTimeMillis();
                if (leftMs > 0 && leftMs <= 2L * DAY_MS) {
                    long hoursLeft = Math.max(1L, leftMs / 3_600_000L);
                    Component msg = Component.literal("◇ Твоя зона «" + own.name + "» зникне через ~" + hoursLeft + " год. Закріпити назавжди: ")
                            .withColor(0xFEE440)
                            .append(discordLink());
                    player.sendSystemMessage(msg);
                }
            }
        });

        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
            UUID id = handler.getPlayer().getUUID();
            PLAYER_CURRENT_ZONE.remove(id);
            String prefix = id.toString() + ":";
            PLAYER_ZONE_LAST_NOTIFY_MS.entrySet().removeIf(e -> e.getKey().startsWith(prefix));
            ACTIVE_PREVIEWS.remove(id);
        });

        ServerTickEvents.END_SERVER_TICK.register(this::onServerTick);
        registerCommands();
        LOGGER.info("Модуль LHTRK sndct Zones завантажено! (BlueMap={})", blueMapAvailable);
    }

    private void onServerTick(MinecraftServer server) {
        int tick = server.getTickCount();
        long now = System.currentTimeMillis();

        // Очищення прострочених зон раз на 5 хвилин
        if (tick % 6000 == 0 && cleanupExpiredZones()) {
            syncBlueMap();
        }

        // Підсвітка меж частинками (раз на 10 тіків)
        if (tick % 10 == 0 && !ACTIVE_PREVIEWS.isEmpty()) {
            ServerLevel mayak = server.getLevel(LhtrkAccessMod.MAYAK_DIM);
            var it = ACTIVE_PREVIEWS.entrySet().iterator();
            while (it.hasNext()) {
                var e = it.next();
                if (now >= e.getValue().expiresAtMs) {
                    it.remove();
                    continue;
                }
                ServerPlayer player = server.getPlayerList().getPlayer(e.getKey());
                if (player == null || mayak == null || !player.level().dimension().equals(LhtrkAccessMod.MAYAK_DIM)) {
                    it.remove();
                    continue;
                }
                spawnChunkBorderParticles(mayak, player, e.getValue());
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
                            player.sendSystemMessage(
                                    Component.literal("◇ Ви вийшли з регіону: " + prevZone.name).withColor(0xAAAAAA),
                                    true
                            );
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
                        Component enterMsg = Component.literal((current.permanent ? "✦ " : "⏳ ") + current.name)
                                .withColor(enterColor)
                                .append(Component.literal(" • " + badgeLabel).withColor(0xE2E8F0));
                        if (current.ownerUuid != null && !current.ownerUuid.isBlank() && !"server".equalsIgnoreCase(current.ownerUuid)) {
                            enterMsg = enterMsg.copy().append(Component.literal(" (" + current.ownerName + ")").withColor(0x94A3B8));
                        }
                        player.sendSystemMessage(enterMsg, true);
                    }
                }
            }
        }
    }

    private void registerCommands() {
        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) -> {
            for (String root : new String[]{"zone", "zn"}) {
                dispatcher.register(Commands.literal(root)
                        .requires(src -> src.getEntity() == null
                                || (src.getEntity() instanceof ServerPlayer sp && LhtrkAccessMod.isFullPlayer(sp)))
                        .executes(ctx -> {
                            ServerPlayer player = ctx.getSource().getPlayerOrException();
                            return showZoneInfo(player);
                        })
                        .then(Commands.literal("create")
                                .then(Commands.argument("name", StringArgumentType.greedyString())
                                        .executes(ctx -> {
                                            ServerPlayer player = ctx.getSource().getPlayerOrException();
                                            String name = StringArgumentType.getString(ctx, "name").trim();
                                            if (!validateCreatePreconditions(player, name)) return 0;
                                            ZoneMenuGui.openCreateMenu(player, name);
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
                        .then(Commands.literal("reload")
                                .requires(LhtrkAccessMod::hasStaffAccess)
                                .executes(ctx -> {
                                    reloadConfig();
                                    cleanupExpiredZones();
                                    syncBlueMap();
                                    ctx.getSource().sendSuccess(() -> Component.literal("✦ Конфіг зон перезавантажено (" + config.zones.size() + ") і синхронізовано з BlueMap.").withColor(0x00F5D4), true);
                                    return 1;
                                })));
            }
        });
    }

    private static boolean validateCreatePreconditions(ServerPlayer player, String name) {
        if (!player.level().dimension().equals(LhtrkAccessMod.MAYAK_DIM)) {
            player.sendSystemMessage(Component.literal("◇ Зони забудови можна створювати лише у світі Маяк!").withColor(0xFF5555));
            return false;
        }
        if (name.length() < 2 || name.length() > 32) {
            player.sendSystemMessage(Component.literal("◇ Назва регіону має бути від 2 до 32 символів.").withColor(0xFF5555));
            return false;
        }
        ZoneEntry existing = findByOwner(player.getUUID());
        if (existing != null) {
            player.sendSystemMessage(Component.literal("◇ У тебе вже є зона «" + existing.name + "». Використай /zone move, /zone rename або /zone delete.").withColor(0xFF5555));
            return false;
        }
        int cx = Math.floorDiv(player.getBlockX(), 16);
        int cz = Math.floorDiv(player.getBlockZ(), 16);
        return checkPlacementAllowed(player, cx, cz, config.defaultSizeChunks, null);
    }

    public static void createZoneFromGui(ServerPlayer player, String name, ZoneStyle style, String baseType) {
        if (!validateCreatePreconditions(player, name)) return;

        long now = System.currentTimeMillis();
        int cx = Math.floorDiv(player.getBlockX(), 16);
        int cz = Math.floorDiv(player.getBlockZ(), 16);

        ZoneEntry entry = new ZoneEntry();
        entry.id = UUID.randomUUID().toString().substring(0, 8);
        entry.ownerUuid = player.getUUID().toString();
        entry.ownerName = player.getName().getString();
        entry.name = name;
        entry.style = style.id;
        entry.baseType = baseType;
        entry.openToNeighbors = "open".equalsIgnoreCase(baseType);
        entry.centerChunkX = cx;
        entry.centerChunkZ = cz;
        entry.sizeChunks = Math.max(1, config.defaultSizeChunks);
        entry.markerY = (float) player.getY();
        entry.permanent = false;
        entry.createdAtMs = now;
        entry.expiresAtMs = now + (long) Math.max(1, config.tempDurationDays) * DAY_MS;
        entry.lastMovedAtMs = now;
        entry.lastEditedAtMs = now;

        config.zones.add(entry);
        saveConfig();
        syncBlueMap();
        startPreview(player, cx, cz, entry.sizeChunks);

        player.sendSystemMessage(Component.literal("✦ Зону «" + name + "» (" + entry.sizeChunks + "×" + entry.sizeChunks + " чанки, стиль: " + style.displayName + ") позначено на BlueMap на " + config.tempDurationDays + " днів!").withColor(0x00F5D4));
        player.sendSystemMessage(Component.literal("◇ Щоб закріпити зону назавжди або розширити — подай заявку в ").withColor(0xAAAAAA).append(discordLink()));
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
        if (elapsed < cdMs) {
            long remMin = Math.max(1L, (cdMs - elapsed) / 60_000L);
            long h = remMin / 60L;
            long m = remMin % 60L;
            player.sendSystemMessage(Component.literal("◇ Змінювати місце зони можна раз на " + config.moveCooldownHours + " год. Залишилось: " + h + " год " + m + " хв.").withColor(0xFF5555));
            return 0;
        }

        int cx = Math.floorDiv(player.getBlockX(), 16);
        int cz = Math.floorDiv(player.getBlockZ(), 16);
        if (!checkPlacementAllowed(player, cx, cz, zone.sizeChunks, zone.id)) return 0;

        zone.centerChunkX = cx;
        zone.centerChunkZ = cz;
        zone.markerY = (float) player.getY();
        zone.lastMovedAtMs = now;
        saveConfig();
        syncBlueMap();
        startPreview(player, cx, cz, zone.sizeChunks);
        player.sendSystemMessage(Component.literal("✦ Зону «" + zone.name + "» перенесено на поточні " + zone.sizeChunks + "×" + zone.sizeChunks + " чанки!").withColor(0x00F5D4));
        return 1;
    }

    private static int renameOwnZone(ServerPlayer player, String newName) {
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
        ZoneEntry zone = findByOwner(player.getUUID());
        if (zone == null) {
            player.sendSystemMessage(Component.literal("◇ У тебе ще немає зони.").withColor(0xFF5555));
            return 0;
        }
        if (zone.members == null) zone.members = new ArrayList<>();
        if (add) {
            if (memberName.equalsIgnoreCase(zone.ownerName)) {
                player.sendSystemMessage(Component.literal("◇ Ти вже власник цієї зони.").withColor(0xAAAAAA));
                return 0;
            }
            if (zone.members.stream().anyMatch(m -> m.equalsIgnoreCase(memberName))) {
                player.sendSystemMessage(Component.literal("◇ Гравець " + memberName + " вже в списку учасників.").withColor(0xAAAAAA));
                return 0;
            }
            if (zone.members.size() >= 10) {
                player.sendSystemMessage(Component.literal("◇ Максимум 10 учасників у зоні.").withColor(0xFF5555));
                return 0;
            }
            zone.members.add(memberName);
            saveConfig();
            syncBlueMap();
            player.sendSystemMessage(Component.literal("✦ Гравця " + memberName + " додано до зони «" + zone.name + "».").withColor(0x00F5D4));
        } else {
            boolean removed = zone.members.removeIf(m -> m.equalsIgnoreCase(memberName));
            if (!removed) {
                player.sendSystemMessage(Component.literal("◇ Гравця " + memberName + " немає у списку учасників.").withColor(0xFF5555));
                return 0;
            }
            saveConfig();
            syncBlueMap();
            player.sendSystemMessage(Component.literal("◇ Гравця " + memberName + " видалено із зони «" + zone.name + "».").withColor(0xFEE440));
        }
        return 1;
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
            startPreviewForPlayer(player);
            return 1;
        }
        startPreview(player, zone.centerChunkX, zone.centerChunkZ, zone.sizeChunks);
        player.sendSystemMessage(Component.literal("✦ Межі зони «" + zone.name + "» (" + zone.sizeChunks + "×" + zone.sizeChunks + " чанки) підсвічено червоним на 15 сек.").withColor(0xFF5555));
        return 1;
    }

    public static void startPreviewForPlayer(ServerPlayer player) {
        int cx = Math.floorDiv(player.getBlockX(), 16);
        int cz = Math.floorDiv(player.getBlockZ(), 16);
        startPreview(player, cx, cz, config.defaultSizeChunks);
        player.sendSystemMessage(Component.literal("✦ Прев'ю меж " + config.defaultSizeChunks + "×" + config.defaultSizeChunks + " чанки підсвічено червоним на 15 сек.").withColor(0xFF5555));
    }

    private static void startPreview(ServerPlayer player, int cx, int cz, int sizeChunks) {
        ACTIVE_PREVIEWS.put(player.getUUID(), new BorderPreview(cx, cz, sizeChunks, PREVIEW_PARTICLE_RED, player.getY() + 1.0, System.currentTimeMillis() + 15_000L));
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
        String status = z.permanent
                ? "✦ Постійний регіон"
                : ("⏳ Тимчасова до " + DATE_FMT.format(Instant.ofEpochMilli(z.expiresAtMs)));
        player.sendSystemMessage(Component.literal("✦ Регіон: " + z.name).withColor(style.colorRgb));
        player.sendSystemMessage(Component.literal(" • Власник: " + z.ownerName + " | Стиль: " + style.displayName + " | Розмір: " + z.sizeChunks + "×" + z.sizeChunks + " чанки").withColor(0xE2E8F0));
        String baseTypeLabel = switch (z.resolvedBaseType()) {
            case "open" -> "Відкритий для сусідів";
            case "proposals" -> "Відкритий до пропозицій";
            default -> "Особиста база";
        };
        player.sendSystemMessage(Component.literal(" • Статус: " + status + " | " + baseTypeLabel).withColor(0xAAAAAA));
        if (z.members != null && !z.members.isEmpty()) {
            player.sendSystemMessage(Component.literal(" • Учасники: " + String.join(", ", z.members)).withColor(0xCBD5E1));
        }
        if (!z.permanent) {
            player.sendSystemMessage(Component.literal(" • Постійна зона / розширення — через заявку в ").withColor(0x94A3B8).append(discordLink()));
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
        if (newSize != null && newSize >= 3) {
            z.sizeChunks = newSize;
        }
        if (!permanent) {
            z.expiresAtMs = System.currentTimeMillis() + (long) Math.max(1, config.tempDurationDays) * DAY_MS;
        }
        saveConfig();
        syncBlueMap();
        String msg = permanent
                ? ("✦ Зону «" + z.name + "» (" + z.ownerName + ") закріплено назавжди (" + z.sizeChunks + "×" + z.sizeChunks + " чанки)!")
                : ("◇ Зону «" + z.name + "» повернено у тимчасові (" + config.tempDurationDays + " днів).");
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

    private static boolean checkEditCooldown(ServerPlayer player, ZoneEntry zone) {
        long now = System.currentTimeMillis();
        long cdMs = Math.max(0, config.editCooldownMinutes) * 60_000L;
        if (now - zone.lastEditedAtMs < cdMs) {
            long remSec = Math.max(1L, (cdMs - (now - zone.lastEditedAtMs)) / 1000L);
            player.sendSystemMessage(Component.literal("◇ Зачекай ще " + remSec + " сек перед наступним редагуванням.").withColor(0xFF5555));
            return false;
        }
        return true;
    }

    private static boolean checkPlacementAllowed(ServerPlayer player, int cx, int cz, int sizeChunks, String ignoreZoneId) {
        int half = sizeChunks / 2;
        int minX = cx - half;
        int maxX = minX + sizeChunks - 1;
        int minZ = cz - half;
        int maxZ = minZ + sizeChunks - 1;

        int spawnCx = Math.floorDiv((int) Math.floor(LhtrkAccessMod.getMayakSpawnX()), 16);
        int spawnCz = Math.floorDiv((int) Math.floor(LhtrkAccessMod.getMayakSpawnZ()), 16);
        int sp = Math.max(0, config.spawnProtectChunks);
        if (sp > 0 && rangesOverlap(minX, maxX, spawnCx - sp, spawnCx + sp) && rangesOverlap(minZ, maxZ, spawnCz - sp, spawnCz + sp)) {
            player.sendSystemMessage(Component.literal("◇ Не можна ставити зону надто близько до спавну Маяка!").withColor(0xFF5555));
            return false;
        }

        long now = System.currentTimeMillis();
        int playerBuf = Math.max(0, config.playerBufferChunks);
        for (ZoneEntry other : config.zones) {
            if (ignoreZoneId != null && ignoreZoneId.equals(other.id)) continue;
            if (!other.permanent && other.expiresAtMs > 0 && other.expiresAtMs <= now) continue;
            boolean isSystem = other.ownerUuid == null || other.ownerUuid.isBlank() || "server".equalsIgnoreCase(other.ownerUuid);
            int buf = isSystem ? 0 : playerBuf;
            if (rangesOverlap(minX, maxX, other.minChunkX() - buf, other.maxChunkX() + buf)
                    && rangesOverlap(minZ, maxZ, other.minChunkZ() - buf, other.maxChunkZ() + buf)) {
                String reason = buf > 0
                        ? ("◇ Занадто близько до зони «" + other.name + "» (" + other.ownerName + ") — потрібна буферна відстань " + buf + " чанки!")
                        : ("◇ Територія перетинається із зоною «" + other.name + "»!");
                player.sendSystemMessage(Component.literal(reason).withColor(0xFF5555));
                return false;
            }
        }
        return true;
    }

    private static boolean rangesOverlap(int aMin, int aMax, int bMin, int bMax) {
        return aMin <= bMax && bMin <= aMax;
    }

    private static void spawnChunkBorderParticles(ServerLevel level, ServerPlayer player, BorderPreview p) {
        int half = p.sizeChunks / 2;
        double minX = (p.centerChunkX - half) * 16.0;
        double maxX = (p.centerChunkX - half + p.sizeChunks) * 16.0;
        double minZ = (p.centerChunkZ - half) * 16.0;
        double maxZ = (p.centerChunkZ - half + p.sizeChunks) * 16.0;
        double y = player.getY() + 1.2;

        DustParticleOptions dust = new DustParticleOptions(p.colorRgb, 1.4F);
        for (double x = minX; x <= maxX; x += 2.0) {
            level.sendParticles(player, dust, true, false, x, y, minZ, 1, 0, 0.25, 0, 0);
            level.sendParticles(player, dust, true, false, x, y, maxZ, 1, 0, 0.25, 0, 0);
        }
        for (double z = minZ; z <= maxZ; z += 2.0) {
            level.sendParticles(player, dust, true, false, minX, y, z, 1, 0, 0.25, 0, 0);
            level.sendParticles(player, dust, true, false, maxX, y, z, 1, 0, 0.25, 0, 0);
        }
    }

    private static Component discordLink() {
        return Component.literal("[Discord]")
                .setStyle(Style.EMPTY
                        .withColor(0x00F5D4)
                        .withUnderlined(true)
                        .withClickEvent(new ClickEvent.OpenUrl(URI.create(config.discordUrl)))
                        .withHoverEvent(new HoverEvent.ShowText(Component.literal("Подати заявку на постійну зону / розширення"))));
    }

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
            mayak.polygon = new ArrayList<>(List.of(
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
                    new double[]{-87, -68},
                    new double[]{-97, -64},
                    new double[]{-108, -65},
                    new double[]{-118, -71},
                    new double[]{-130, -68},
                    new double[]{-140, -56},
                    new double[]{-150, -46},
                    new double[]{-160, -40},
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
            ));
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
            pub.polygon = new ArrayList<>(List.of(
                    new double[]{-161, -40},
                    new double[]{-146, -43},
                    new double[]{-133, -45},
                    new double[]{-122, -45},
                    new double[]{-114, -40},
                    new double[]{-108, -31},
                    new double[]{-110, -20},
                    new double[]{-119, -6},
                    new double[]{-119, 6},
                    new double[]{-111, 17},
                    new double[]{-98, 23},
                    new double[]{-81, 23},
                    new double[]{-64, 18},
                    new double[]{-49, 7},
                    new double[]{-38, -4},
                    new double[]{-33, -18},
                    new double[]{-30, -32},
                    new double[]{-30, -49},
                    new double[]{-25, -64},
                    new double[]{-14, -76},
                    new double[]{-2, -86},
                    new double[]{13, -90},
                    new double[]{25, -88},
                    new double[]{35, -77},
                    new double[]{42, -62},
                    new double[]{44, -44},
                    new double[]{49, -26},
                    new double[]{55, -12},
                    new double[]{53, 4},
                    new double[]{42, 21},
                    new double[]{32, 38},
                    new double[]{20, 54},
                    new double[]{10, 72},
                    new double[]{-2, 88},
                    new double[]{-16, 104},
                    new double[]{-34, 117},
                    new double[]{-54, 129},
                    new double[]{-76, 140},
                    new double[]{-96, 149},
                    new double[]{-114, 158},
                    new double[]{-127, 174},
                    new double[]{-135, 200},
                    new double[]{-143, 200},
                    new double[]{-152, 178},
                    new double[]{-162, 162},
                    new double[]{-175, 155},
                    new double[]{-187, 154},
                    new double[]{-200, 159},
                    new double[]{-211, 168},
                    new double[]{-221, 179},
                    new double[]{-233, 187},
                    new double[]{-248, 191},
                    new double[]{-261, 190},
                    new double[]{-273, 182},
                    new double[]{-281, 168},
                    new double[]{-284, 145},
                    new double[]{-288, 122},
                    new double[]{-293, 100},
                    new double[]{-297, 78},
                    new double[]{-301, 58},
                    new double[]{-313, 46},
                    new double[]{-332, 40},
                    new double[]{-334, 33},
                    new double[]{-320, 24},
                    new double[]{-303, 13},
                    new double[]{-286, 1},
                    new double[]{-268, -10},
                    new double[]{-252, -19},
                    new double[]{-233, -26},
                    new double[]{-213, -30},
                    new double[]{-194, -34},
                    new double[]{-177, -36}
            ));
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
        boolean removed = config.zones.removeIf(z -> !z.permanent && z.expiresAtMs > 0 && z.expiresAtMs <= now);
        if (removed) {
            saveConfig();
        }
        return removed;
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

    public static int getDefaultSizeChunks() {
        return Math.max(1, config.defaultSizeChunks);
    }

    public static int getPlayerBufferChunks() {
        return Math.max(0, config.playerBufferChunks);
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

    private static void syncBlueMap() {
        if (!blueMapAvailable) return;
        try {
            BlueMapBridge.syncAll(getMapId(), getZonesSnapshot(), getInfraSnapshot(), getPlayerBufferChunks());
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
                if (loaded.zones == null) loaded.zones = new ArrayList<>();
                if (loaded.infraPois == null) loaded.infraPois = new ArrayList<>();
                config = loaded;
            }
        } catch (IOException e) {
            LOGGER.error("Помилка читання config/lhtrk_zones.json", e);
        }
    }

    private static synchronized void saveConfig() {
        if (configPath == null) return;
        try {
            Files.createDirectories(configPath.getParent());
            try (Writer writer = Files.newBufferedWriter(configPath, StandardCharsets.UTF_8)) {
                GSON.toJson(config, writer);
            }
        } catch (IOException e) {
            LOGGER.error("Помилка запису config/lhtrk_zones.json", e);
        }
    }
}
