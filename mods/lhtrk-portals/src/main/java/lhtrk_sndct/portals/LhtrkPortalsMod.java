package lhtrk_sndct.portals;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import com.mojang.brigadier.arguments.BoolArgumentType;
import com.mojang.brigadier.arguments.DoubleArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.math.Transformation;
import lhtrk_sndct.access.ActionBarBus;
import lhtrk_sndct.access.LhtrkAccessMod;
import lhtrk_sndct.core.LhtrkJson;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.event.player.AttackBlockCallback;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.advancements.AdvancementHolder;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.particles.DustParticleOptions;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Brightness;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.TamableAnimal;
import net.minecraft.world.entity.boss.enderdragon.EnderDragon;
import net.minecraft.world.entity.boss.wither.WitherBoss;
import net.minecraft.world.entity.monster.Creeper;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.monster.warden.Warden;
import net.minecraft.world.entity.vehicle.VehicleEntity;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.BucketItem;
import net.minecraft.world.item.EndCrystalItem;
import net.minecraft.world.item.FireChargeItem;
import net.minecraft.world.item.FlintAndSteelItem;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.portal.TeleportTransition;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3f;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Custom AABB portal system supporting intra-server dimension portals and cross-server proxy
 * transfers, complete with animated {@link Display.ItemDisplay} surfaces, charge-up progress bars,
 * companion/entity teleportation, and grief protection.
 *
 * <p><b>Purpose:</b> Manages staff-defined portal volumes ({@code /portal}, {@code /pt}) that
 * teleport players (along with mounts, vehicles, leashed mobs, and following pets) between
 * dimensions or transfer players across Velocity/BungeeCord backend servers (e.g. Survival
 * {@code mayak} &harr; {@code creative}), while protecting a configurable radius around each
 * portal from block breaking, grief items, explosions, pistons, dispensers, fluids, and creepers.
 *
 * <p><b>Owned config file:</b> {@code config/lhtrk_portals.json} — localized messages, default
 * charge delay, entity cooldown, and the list of {@link PortalEntry} definitions.
 *
 * <p><b>Cross-module callers/dependencies:</b>
 * <ul>
 *   <li>Depends on {@link LhtrkAccessMod} for staff permissions, full-player checks, Creative
 *       transfer gating ({@link LhtrkAccessMod#canTransferToCreative}), proxy transfers
 *       ({@link LhtrkAccessMod#transferToProxyServer}), and Mayak spawn defaults.</li>
 *   <li>Publishes charge-up progress bars and arrival messages to {@link ActionBarBus}
 *       ({@link ActionBarBus#CH_PORTAL}) and protection alerts ({@link ActionBarBus#CH_ALERT}).</li>
 *   <li>Reloaded by {@code lhtrk-admin}'s {@code /lhtrkreload} command via {@link #reloadConfig()}.</li>
 *   <li>Backed by {@link PortalChunks} (chunk-span arithmetic) and mixins in
 *       {@code lhtrk_sndct.portals.mixin} ({@code DispenserBlockMixin}, {@code FlowingFluidMixin},
 *       {@code PistonStructureResolverMixin}, {@code ServerExplosionMixin}) calling
 *       {@link #isProtectedBlock(Level, BlockPos)}.</li>
 * </ul>
 *
 * <p><b>Key invariants:</b>
 * <ul>
 *   <li><b>Packet-free {@code setPosRaw} + deferred proxy transfer:</b> For cross-server portals
 *       ({@code targetProxyServer != null}), {@link #executePlayerTeleport} moves the player's
 *       server-side coordinates outside the portal box using {@code setPosRaw(...)} (without
 *       emitting a clientbound teleport packet) so their saved return position on disk is safely
 *       outside the trigger volume, then defers {@code LhtrkAccessMod.transferToProxyServer} to
 *       {@code server.execute(...)} on the next tick so no portal tick packets race the proxy
 *       switch.</li>
 *   <li><b>All-chunks-loaded visual sync:</b> {@link #syncPortalVisualsDetailed} checks
 *       {@link #allPortalChunksLoaded} (via {@link PortalChunks#chunkSpan}) before discarding and
 *       respawning {@code ItemDisplay} surface tiles, preventing duplicated tiles on portals that
 *       straddle chunk borders.</li>
 *   <li><b>Join grace cooldown:</b> Returning players receive a 2-second {@link #TELEPORT_COOLDOWNS}
 *       grace window on {@code JOIN} so rejoining near a portal never causes an immediate bounce.</li>
 * </ul>
 */
public class LhtrkPortalsMod implements ModInitializer {
    public static final String MOD_ID = "lhtrk_portals";
    public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    private static final long PORTAL_COOLDOWN_MS = 3000L;
    private static final long GUEST_MSG_COOLDOWN_MS = 2500L;

    private static Path configPath;
    private static PortalsConfig config = new PortalsConfig();

    private static final Map<UUID, Long> TELEPORT_COOLDOWNS = new HashMap<>();
    private static final Map<UUID, Long> ENTITY_COOLDOWNS = new HashMap<>();
    private static final Map<UUID, PortalChargeState> CHARGING_PLAYERS = new HashMap<>();
    private static final Map<UUID, Long> GUEST_DENY_COOLDOWNS = new HashMap<>();
    private static final Map<UUID, Long> PROTECT_MSG_COOLDOWNS = new HashMap<>();
    private static final Map<UUID, BlockPos> POS1_MAP = new HashMap<>();
    private static final Map<UUID, BlockPos> POS2_MAP = new HashMap<>();
    private static final Map<UUID, String> POS_DIM_MAP = new HashMap<>();
    private static final Map<UUID, long[]> ADV_COUNT_CACHE = new HashMap<>();
    private static final long ADV_CACHE_TTL_MS = 5000L;
    private static final Set<String> SYNCED_VISUAL_PORTALS = new HashSet<>();
    private static final String VISUAL_TAG_PREFIX = "lhtrk_portal_visual:";
    private static final Identifier PORTAL_ITEM_MODEL = Identifier.fromNamespaceAndPath("mayak", "mayak_portal");

    private static class PortalChargeState {
        final String portalName;
        int ticks;
        boolean appliedNausea;

        PortalChargeState(String portalName) {
            this.portalName = portalName;
            this.ticks = 0;
            this.appliedNausea = false;
        }
    }

    public static class PortalsConfig {
        public String msgTeleported = "✦ Переміщення через портал...";
        public String msgGuestDenied = "◇ Цей портал відкритий лише з доступом Гравця!";
        public String msgProtected = "◇ Територія навколо порталу захищена від змін!";
        public String msgAdvancementsDenied = "◇ Для входу в портал потрібно {required} досягнень (у тебе {current})!";
        public int defaultDelayTicks = 50;
        public long entityCooldownMs = 3000L;
        public List<PortalEntry> portals = new ArrayList<>();
    }

    /**
     * Per-portal configuration entry serialized to {@code config/lhtrk_portals.json}.
     * Transient fields cache the derived {@link AABB}, {@link ResourceKey}, RGB color, and
     * {@link DustParticleOptions} and must be invalidated whenever bounds, dimension, or color change.
     */
    public static class PortalEntry {
        public String name;
        public String sourceDim;
        public double minX;
        public double minY;
        public double minZ;
        public double maxX;
        public double maxY;
        public double maxZ;
        public String targetDim;
        public String targetProxyServer = null;
        public double targetX;
        public double targetY;
        public double targetZ;
        public float targetYaw;
        public float targetPitch;
        public String particleColor = "#00F5D4";
        public boolean requirePlayer = true;
        public boolean showParticles = true;
        public Integer protectRadius = 2;
        public int requiredAdvancements = 0;
        public Boolean allowEntities = true;
        public Integer delayTicks = null;
        public Boolean showSurface = true;
        public transient AABB cachedBox;
        public transient int cachedColorRgb = -1;
        public transient String cachedColorHex;
        public transient ResourceKey<Level> cachedSourceKey;
        public transient ResourceKey<Level> cachedTargetKey;
        public transient DustParticleOptions cachedDust;

        public void invalidateCache() {
            cachedBox = null;
            cachedColorRgb = -1;
            cachedColorHex = null;
            cachedSourceKey = null;
            cachedTargetKey = null;
            cachedDust = null;
        }

        public AABB getBox() {
            if (cachedBox == null) {
                cachedBox = new AABB(minX, minY, minZ, maxX, maxY, maxZ);
            }
            return cachedBox;
        }

        public ResourceKey<Level> getSourceKey() {
            if (cachedSourceKey == null) {
                cachedSourceKey = dimensionKey(sourceDim);
            }
            return cachedSourceKey;
        }

        public ResourceKey<Level> getTargetKey() {
            if (cachedTargetKey == null) {
                cachedTargetKey = dimensionKey(targetDim);
            }
            return cachedTargetKey;
        }

        public DustParticleOptions getDust() {
            if (cachedDust == null) {
                cachedDust = new DustParticleOptions(parseHexColor(particleColor), 1.25F);
            }
            return cachedDust;
        }

        private static ResourceKey<Level> dimensionKey(String dim) {
            Identifier id = Identifier.tryParse(dim);
            return id == null ? null : ResourceKey.create(Registries.DIMENSION, id);
        }
    }

    @Override
    public void onInitialize() {
        ServerLifecycleEvents.SERVER_STARTING.register(server -> {
            configPath = server.getServerDirectory().resolve("config").resolve("lhtrk_portals.json");
            reloadConfig();
            CHARGING_PLAYERS.clear();
            ENTITY_COOLDOWNS.clear();
            SYNCED_VISUAL_PORTALS.clear();
        });

        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
            // Brief grace cooldown on join so players returning from Creative never immediately re-trigger a portal
            TELEPORT_COOLDOWNS.put(handler.getPlayer().getUUID(), System.currentTimeMillis() + 2000L);
        });

        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
            ServerPlayer player = handler.getPlayer();
            UUID u = player.getUUID();
            PortalChargeState state = CHARGING_PLAYERS.remove(u);
            if (state != null && state.appliedNausea) {
                player.removeEffect(MobEffects.NAUSEA);
            }
            TELEPORT_COOLDOWNS.remove(u);
            GUEST_DENY_COOLDOWNS.remove(u);
            PROTECT_MSG_COOLDOWNS.remove(u);
            POS1_MAP.remove(u);
            POS2_MAP.remove(u);
            POS_DIM_MAP.remove(u);
            ADV_COUNT_CACHE.remove(u);
        });

        ServerTickEvents.END_SERVER_TICK.register(this::onServerTick);

        // Auto-clean orphaned portal visual displays when their chunk loads (e.g. deleted from another dimension)
        ServerEntityEvents.ENTITY_LOAD.register((entity, world) -> {
            if (entity instanceof Display.ItemDisplay && entity.entityTags().contains("lhtrk_portal_visual")) {
                if (isOrphanPortalVisual(entity)) {
                    world.getServer().execute(() -> {
                        if (!entity.isRemoved()) {
                            entity.discard();
                        }
                    });
                }
            }
        });

        PlayerBlockBreakEvents.BEFORE.register((world, player, pos, state, blockEntity) -> {
            if (!world.isClientSide() && player instanceof ServerPlayer sp && isProtectedFrom(sp, pos)) {
                sendProtectedWarning(sp);
                return false;
            }
            return true;
        });

        AttackBlockCallback.EVENT.register((player, world, hand, pos, direction) -> {
            if (!world.isClientSide() && player instanceof ServerPlayer sp && isProtectedFrom(sp, pos)) {
                return InteractionResult.FAIL;
            }
            return InteractionResult.PASS;
        });

        UseBlockCallback.EVENT.register((player, world, hand, hitResult) -> {
            if (!world.isClientSide() && player instanceof ServerPlayer sp) {
                ItemStack stack = player.getItemInHand(hand);
                if (isGriefItem(stack)) {
                    BlockPos hitPos = hitResult.getBlockPos();
                    BlockPos placePos = hitPos.relative(hitResult.getDirection());
                    if (isProtectedFrom(sp, hitPos) || isProtectedFrom(sp, placePos)) {
                        sendProtectedWarning(sp);
                        return InteractionResult.FAIL;
                    }
                }
            }
            return InteractionResult.PASS;
        });

        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) -> {
            for (String cmd : new String[]{"portal", "pt"}) {
                dispatcher.register(Commands.literal(cmd)
                    .requires(LhtrkAccessMod::hasStaffAccess)
                    .then(Commands.literal("pos1")
                            .executes(ctx -> setCornerPos(ctx.getSource().getPlayerOrException(), true, ctx.getSource()::sendSuccess)))
                    .then(Commands.literal("pos2")
                            .executes(ctx -> setCornerPos(ctx.getSource().getPlayerOrException(), false, ctx.getSource()::sendSuccess)))
                    .then(Commands.literal("box")
                            .then(Commands.argument("name", StringArgumentType.word())
                                    .executes(ctx -> createBoxPortal(ctx.getSource().getPlayerOrException(), StringArgumentType.getString(ctx, "name"), ctx.getSource()::sendSuccess, ctx.getSource()::sendFailure))))
                    .then(Commands.literal("setbox")
                            .then(Commands.argument("name", StringArgumentType.word())
                                    .suggests((ctx, builder) -> SharedSuggestionProvider.suggest(getPortalNames(), builder))
                                    .executes(ctx -> resizeBoxPortal(ctx.getSource().getPlayerOrException(), StringArgumentType.getString(ctx, "name"), ctx.getSource()::sendSuccess, ctx.getSource()::sendFailure))))
                    .then(Commands.literal("create")
                            .then(Commands.argument("name", StringArgumentType.word())
                                    .executes(ctx -> createPortal(ctx.getSource().getPlayerOrException(), StringArgumentType.getString(ctx, "name"), 1.25, ctx.getSource()::sendSuccess, ctx.getSource()::sendFailure))
                                    .then(Commands.argument("radius", DoubleArgumentType.doubleArg(0.5, 10.0))
                                            .executes(ctx -> createPortal(ctx.getSource().getPlayerOrException(), StringArgumentType.getString(ctx, "name"), DoubleArgumentType.getDouble(ctx, "radius"), ctx.getSource()::sendSuccess, ctx.getSource()::sendFailure)))))
                    .then(Commands.literal("target")
                            .then(Commands.argument("name", StringArgumentType.word())
                                    .suggests((ctx, builder) -> SharedSuggestionProvider.suggest(getPortalNames(), builder))
                                    .executes(ctx -> setPortalTarget(ctx.getSource().getPlayerOrException(), StringArgumentType.getString(ctx, "name"), ctx.getSource()::sendSuccess, ctx.getSource()::sendFailure))))
                    .then(Commands.literal("server")
                            .then(Commands.argument("name", StringArgumentType.word())
                                    .suggests((ctx, builder) -> SharedSuggestionProvider.suggest(getPortalNames(), builder))
                                    .then(Commands.argument("serverId", StringArgumentType.word())
                                            .suggests((ctx, builder) -> SharedSuggestionProvider.suggest(List.of("creative", "mayak", "clear"), builder))
                                            .executes(ctx -> setPortalProxyServer(StringArgumentType.getString(ctx, "name"), StringArgumentType.getString(ctx, "serverId"), ctx.getSource()::sendSuccess, ctx.getSource()::sendFailure)))))
                    .then(Commands.literal("color")
                            .then(Commands.argument("name", StringArgumentType.word())
                                    .suggests((ctx, builder) -> SharedSuggestionProvider.suggest(getPortalNames(), builder))
                                    .then(Commands.argument("hex", StringArgumentType.greedyString())
                                            .executes(ctx -> setPortalColor(StringArgumentType.getString(ctx, "name"), StringArgumentType.getString(ctx, "hex").trim(), ctx.getSource()::sendSuccess, ctx.getSource()::sendFailure)))))
                    .then(Commands.literal("guest")
                            .then(Commands.argument("name", StringArgumentType.word())
                                    .suggests((ctx, builder) -> SharedSuggestionProvider.suggest(getPortalNames(), builder))
                                    .then(Commands.argument("allowed", BoolArgumentType.bool())
                                            .executes(ctx -> setPortalGuest(StringArgumentType.getString(ctx, "name"), BoolArgumentType.getBool(ctx, "allowed"), ctx.getSource()::sendSuccess, ctx.getSource()::sendFailure)))))
                    .then(Commands.literal("protect")
                            .then(Commands.argument("name", StringArgumentType.word())
                                    .suggests((ctx, builder) -> SharedSuggestionProvider.suggest(getPortalNames(), builder))
                                    .then(Commands.argument("radius", IntegerArgumentType.integer(0, 16))
                                            .executes(ctx -> setPortalProtect(StringArgumentType.getString(ctx, "name"), IntegerArgumentType.getInteger(ctx, "radius"), ctx.getSource()::sendSuccess, ctx.getSource()::sendFailure)))))
                    .then(Commands.literal("req")
                            .then(Commands.argument("name", StringArgumentType.word())
                                    .suggests((ctx, builder) -> SharedSuggestionProvider.suggest(getPortalNames(), builder))
                                    .then(Commands.argument("count", IntegerArgumentType.integer(0, 10000))
                                            .executes(ctx -> setPortalReq(StringArgumentType.getString(ctx, "name"), IntegerArgumentType.getInteger(ctx, "count"), ctx.getSource()::sendSuccess, ctx.getSource()::sendFailure)))))
                    .then(Commands.literal("entities")
                            .then(Commands.argument("name", StringArgumentType.word())
                                    .suggests((ctx, builder) -> SharedSuggestionProvider.suggest(getPortalNames(), builder))
                                    .then(Commands.argument("allowed", BoolArgumentType.bool())
                                            .executes(ctx -> setPortalEntities(StringArgumentType.getString(ctx, "name"), BoolArgumentType.getBool(ctx, "allowed"), ctx.getSource()::sendSuccess, ctx.getSource()::sendFailure)))))
                    .then(Commands.literal("delay")
                            .then(Commands.argument("name", StringArgumentType.word())
                                    .suggests((ctx, builder) -> SharedSuggestionProvider.suggest(getPortalNames(), builder))
                                    .then(Commands.argument("seconds", DoubleArgumentType.doubleArg(0.0, 10.0))
                                            .executes(ctx -> setPortalDelay(StringArgumentType.getString(ctx, "name"), DoubleArgumentType.getDouble(ctx, "seconds"), ctx.getSource()::sendSuccess, ctx.getSource()::sendFailure)))))
                    .then(Commands.literal("surface")
                            .then(Commands.argument("name", StringArgumentType.word())
                                    .suggests((ctx, builder) -> SharedSuggestionProvider.suggest(getPortalNames(), builder))
                                    .then(Commands.argument("enabled", BoolArgumentType.bool())
                                            .executes(ctx -> setPortalSurface(ctx.getSource().getServer(), StringArgumentType.getString(ctx, "name"), BoolArgumentType.getBool(ctx, "enabled"), ctx.getSource()::sendSuccess, ctx.getSource()::sendFailure)))))
                    .then(Commands.literal("sync")
                            .executes(ctx -> {
                                SYNCED_VISUAL_PORTALS.clear();
                                int count = 0;
                                int removedTotal = 0;
                                int spawnedTotal = 0;
                                for (PortalEntry p : config.portals) {
                                    ServerLevel lvl = resolveLevel(ctx.getSource().getServer(), p.sourceDim);
                                    int[] res = lvl == null ? null : syncPortalVisualsDetailed(lvl, p);
                                    if (res != null) {
                                        count++;
                                        removedTotal += res[0];
                                        spawnedTotal += res[1];
                                    }
                                }
                                int finalCount = count;
                                int finalRemoved = removedTotal;
                                int finalSpawned = spawnedTotal;
                                ctx.getSource().sendSuccess(() -> Component.literal("✦ Текстури порталів оновлено (" + finalCount + " порталів): прибрано старих тайлів " + finalRemoved + ", створено нових " + finalSpawned + ".").withColor(0x00F5D4), true);
                                return 1;
                            }))
                    .then(Commands.literal("remove")
                            .then(Commands.argument("name", StringArgumentType.word())
                                    .suggests((ctx, builder) -> SharedSuggestionProvider.suggest(getPortalNames(), builder))
                                    .executes(ctx -> removePortal(ctx.getSource().getServer(), StringArgumentType.getString(ctx, "name"), ctx.getSource()::sendSuccess, ctx.getSource()::sendFailure))))
                    .then(Commands.literal("cleanup")
                            .executes(ctx -> cleanupOrphanVisuals(ctx.getSource().getPlayerOrException(), 32, ctx.getSource()::sendSuccess))
                            .then(Commands.argument("radius", IntegerArgumentType.integer(4, 128))
                                    .executes(ctx -> cleanupOrphanVisuals(ctx.getSource().getPlayerOrException(), IntegerArgumentType.getInteger(ctx, "radius"), ctx.getSource()::sendSuccess))))
                    .then(Commands.literal("list")
                            .executes(ctx -> {
                                if (config.portals.isEmpty()) {
                                    ctx.getSource().sendSuccess(() -> Component.literal("◇ Порталів ще не створено."), false);
                                } else {
                                    ctx.getSource().sendSuccess(() -> Component.literal("✦ Портали (" + config.portals.size() + "):").withColor(0x00F5D4), false);
                                    for (PortalEntry p : config.portals) {
                                        String dest = (p.targetProxyServer != null && !p.targetProxyServer.isBlank())
                                                ? ("server:" + p.targetProxyServer)
                                                : p.targetDim;
                                        String info = String.format(" • %s (%s -> %s)", p.name, p.sourceDim, dest);
                                        ctx.getSource().sendSuccess(() -> Component.literal(info), false);
                                    }
                                }
                                return 1;
                            }))
                    .then(Commands.literal("reload")
                            .executes(ctx -> {
                                reloadConfig();
                                ctx.getSource().sendSuccess(() -> Component.literal("✦ Конфіг порталів перезавантажено (" + config.portals.size() + ").").withColor(0x00F5D4), true);
                                return 1;
                            })));
            }
        });

        LOGGER.info("Модуль LHTRK sndct Portals завантажено!");
    }

    /**
     * Main portal tick handler: checks player intersections every 2 ticks (10 Hz) and spawns
     * particles, syncs visual tiles, teleports non-player entities, and defuses nearby creepers
     * every 4 ticks (5 Hz).
     */
    private void onServerTick(MinecraftServer server) {
        if (config.portals.isEmpty()) return;

        int tick = server.getTickCount();
        boolean checkTeleport = (tick % 2 == 0);
        boolean spawnParticles = (tick % 4 == 0);
        if (!checkTeleport && !spawnParticles) return;

        long now = System.currentTimeMillis();
        Set<UUID> stillCharging = checkTeleport ? new HashSet<>() : null;

        for (PortalEntry portal : List.copyOf(config.portals)) {
            ServerLevel sourceLevel = portal.getSourceKey() != null
                    ? server.getLevel(portal.getSourceKey())
                    : resolveLevel(server, portal.sourceDim);
            if (sourceLevel == null || sourceLevel.players().isEmpty()) continue;

            AABB box = portal.getBox();
            boolean playerNearby = false;

            for (ServerPlayer player : List.copyOf(sourceLevel.players())) {
                double distSq = player.distanceToSqr((portal.minX + portal.maxX) * 0.5, (portal.minY + portal.maxY) * 0.5, (portal.minZ + portal.maxZ) * 0.5);
                if (distSq <= 1024.0) { // 32 блоки
                    playerNearby = true;
                }

                if (!checkTeleport) continue;
                if (!player.getBoundingBox().intersects(box)) continue;

                long lastTp = TELEPORT_COOLDOWNS.getOrDefault(player.getUUID(), 0L);
                if (now - lastTp < PORTAL_COOLDOWN_MS) continue;

                if (portal.requirePlayer && !LhtrkAccessMod.isFullPlayer(player)) {
                    handleGuestDeny(player, portal, now);
                    continue;
                }

                if (portal.requiredAdvancements > 0 && LhtrkAccessMod.shouldCheckPortalLevel(player)) {
                    int done = LhtrkAccessMod.isInTestMode(player)
                            ? LhtrkAccessMod.getEffectiveAdvancementsCount(server, player)
                            : getCachedAdvancements(server, player, now);
                    if (done < portal.requiredAdvancements) {
                        handleAdvancementsDeny(player, portal.requiredAdvancements, done, now);
                        continue;
                    }
                }

                boolean isProxyPortal = portal.targetProxyServer != null && !portal.targetProxyServer.isBlank();
                if (isProxyPortal) {
                    if ("creative".equalsIgnoreCase(portal.targetProxyServer)
                            && !LhtrkAccessMod.canTransferToCreative(player, false)) {
                        long lastWarn = GUEST_DENY_COOLDOWNS.getOrDefault(player.getUUID(), 0L);
                        if (now - lastWarn >= GUEST_MSG_COOLDOWN_MS) {
                            GUEST_DENY_COOLDOWNS.put(player.getUUID(), now);
                            LhtrkAccessMod.canTransferToCreative(player, true);
                        }
                        continue;
                    }
                    stillCharging.add(player.getUUID());
                    handlePlayerPortalCharge(sourceLevel, null, player, portal, tick, now);
                    continue;
                }

                ServerLevel targetLevel = portal.getTargetKey() != null
                        ? server.getLevel(portal.getTargetKey())
                        : resolveLevel(server, portal.targetDim);
                if (targetLevel == null) continue;

                stillCharging.add(player.getUUID());
                handlePlayerPortalCharge(sourceLevel, targetLevel, player, portal, tick, now);
            }

            if (spawnParticles && portal.showParticles && playerNearby) {
                spawnPortalParticles(sourceLevel, portal, tick);
            }

            if (spawnParticles && playerNearby) {
                String visualKey = portal.name.toLowerCase(Locale.ROOT);
                if (!SYNCED_VISUAL_PORTALS.contains(visualKey)) {
                    syncPortalVisuals(sourceLevel, portal);
                }
            }

            if (spawnParticles && playerNearby && isEntitiesAllowed(portal)
                    && (portal.targetProxyServer == null || portal.targetProxyServer.isBlank())) {
                ServerLevel targetLevel = portal.getTargetKey() != null
                        ? server.getLevel(portal.getTargetKey())
                        : resolveLevel(server, portal.targetDim);
                if (targetLevel != null) {
                    teleportEntitiesInPortal(sourceLevel, targetLevel, portal, box, now);
                }
            }

            int prot = portal.protectRadius != null ? portal.protectRadius : 2;
            if (spawnParticles && prot > 0 && playerNearby) {
                AABB creeperBox = box.inflate(prot + 4.0);
                for (Creeper creeper : sourceLevel.getEntitiesOfClass(Creeper.class, creeperBox)) {
                    if (creeper.getSwellDir() > 0) {
                        creeper.setTarget(null);
                        creeper.setSwellDir(-1);
                    }
                }
            }
        }

        if (checkTeleport && !CHARGING_PLAYERS.isEmpty()) {
            var it = CHARGING_PLAYERS.entrySet().iterator();
            while (it.hasNext()) {
                var entry = it.next();
                if (stillCharging.contains(entry.getKey())) continue;
                ServerPlayer player = server.getPlayerList().getPlayer(entry.getKey());
                if (player != null) {
                    if (entry.getValue().appliedNausea) {
                        player.removeEffect(MobEffects.NAUSEA);
                    }
                    ActionBarBus.clear(player, ActionBarBus.CH_PORTAL);
                }
                it.remove();
            }
        }

        if (tick % 200 == 0 && !ENTITY_COOLDOWNS.isEmpty()) {
            long cd = Math.max(1000L, config.entityCooldownMs);
            ENTITY_COOLDOWNS.entrySet().removeIf(e -> now - e.getValue() > cd * 2L);
        }
    }

    /**
     * Advances a player's portal charge-up timer, rendering an {@link ActionBarBus} progress bar
     * (and optional Nausea effect for non-proxy portals) before calling {@link #executePlayerTeleport}.
     */
    private static void handlePlayerPortalCharge(ServerLevel sourceLevel, ServerLevel targetLevel,
                                                 ServerPlayer player, PortalEntry portal, int tick, long now) {
        UUID uuid = player.getUUID();
        int delayTicks = getPortalDelayTicks(portal);
        PortalChargeState state = CHARGING_PLAYERS.get(uuid);

        if (state == null || !state.portalName.equalsIgnoreCase(portal.name)) {
            if (state != null && state.appliedNausea) {
                player.removeEffect(MobEffects.NAUSEA);
            }
            state = new PortalChargeState(portal.name);
            CHARGING_PLAYERS.put(uuid, state);

            if (delayTicks > 0) {
                boolean isProxy = portal.targetProxyServer != null && !portal.targetProxyServer.isBlank();
                player.connection.send(new ClientboundSoundPacket(
                        BuiltInRegistries.SOUND_EVENT.wrapAsHolder(SoundEvents.PORTAL_TRIGGER),
                        SoundSource.BLOCKS,
                        player.getX(), player.getY(), player.getZ(),
                        0.45F, 0.9F,
                        sourceLevel.getRandom().nextLong()
                ));
                if (!isProxy && !player.hasEffect(MobEffects.NAUSEA)) {
                    player.addEffect(new MobEffectInstance(MobEffects.NAUSEA, delayTicks + 40, 0, true, false, false));
                    state.appliedNausea = true;
                }
            }
        }

        if (delayTicks > 0 && state.ticks < delayTicks) {
            state.ticks += 2;

            if (tick % 4 == 0) {
                if (portal.cachedColorRgb < 0 || !java.util.Objects.equals(portal.cachedColorHex, portal.particleColor)) {
                    portal.cachedColorHex = portal.particleColor;
                    portal.cachedColorRgb = parseHexColor(portal.particleColor);
                }
                DustParticleOptions dust = new DustParticleOptions(portal.cachedColorRgb, 1.1F);
                sourceLevel.sendParticles(ParticleTypes.PORTAL, player.getX(), player.getY() + 1.0, player.getZ(), 10, 0.4, 0.65, 0.4, 0.15);
                sourceLevel.sendParticles(dust, player.getX(), player.getY() + 1.0, player.getZ(), 5, 0.45, 0.6, 0.45, 0.02);
            }

            int totalBars = 10;
            int filled = Math.min(totalBars, (int) Math.round((state.ticks / (double) delayTicks) * totalBars));
            double secLeft = Math.max(0.0, (delayTicks - state.ticks) / 20.0);
            String bar = "█".repeat(filled) + "░".repeat(totalBars - filled);
            String msg = String.format(Locale.ROOT, "✦ %s  %.1fс", bar, secLeft);
            ActionBarBus.set(player, ActionBarBus.CH_PORTAL, ActionBarBus.PRIO_PORTAL,
                    Component.literal(msg).withColor(parseHexColor(portal.particleColor)), 2_500L);

            if (state.ticks < delayTicks) {
                return;
            }
        }

        CHARGING_PLAYERS.remove(uuid);
        if (state.appliedNausea) {
            player.removeEffect(MobEffects.NAUSEA);
        }

        executePlayerTeleport(sourceLevel, targetLevel, player, portal, now);
    }

    /**
     * Executes the completed portal transition.
     *
     * <p>For proxy portals, updates server-side coordinates outside the portal box via
     * {@code setPosRaw} (packet-free so the client sees no pre-transfer snap) and schedules the
     * Velocity/BungeeCord switch via {@code server.execute(...)} on the next tick.
     * For local dimension portals, teleports the player (or their allowed mount/vehicle) along
     * with nearby leashed mobs and non-sitting owned pets.
     */
    private static void executePlayerTeleport(ServerLevel sourceLevel, ServerLevel targetLevel,
                                              ServerPlayer player, PortalEntry portal, long now) {
        UUID playerUuid = player.getUUID();
        TELEPORT_COOLDOWNS.put(playerUuid, now);

        if (portal.targetProxyServer != null && !portal.targetProxyServer.isBlank()) {
            TELEPORT_COOLDOWNS.put(playerUuid, now + 3000L);
            if ("creative".equalsIgnoreCase(portal.targetProxyServer)
                    && !LhtrkAccessMod.canTransferToCreative(player, true)) {
                return;
            }
            ActionBarBus.clear(player, ActionBarBus.CH_PORTAL);
            // Update player's server-side coordinates OUTSIDE the portal box WITHOUT sending teleport packets
            AABB pBox = portal.getBox();
            if (portal.targetDim != null && portal.targetDim.equalsIgnoreCase(portal.sourceDim)
                    && !pBox.contains(portal.targetX, portal.targetY + 0.5, portal.targetZ)) {
                player.setPosRaw(portal.targetX, portal.targetY, portal.targetZ);
                player.setYRot(portal.targetYaw);
                player.setXRot(portal.targetPitch);
            } else {
                double cx = (portal.minX + portal.maxX) * 0.5;
                double cz = (portal.minZ + portal.maxZ) * 0.5;
                double sizeX = portal.maxX - portal.minX;
                double sizeZ = portal.maxZ - portal.minZ;
                double outX = player.getX();
                double outZ = player.getZ();
                if (sizeX <= sizeZ) {
                    double dir = (player.getX() >= cx) ? 1.0 : -1.0;
                    outX = (dir > 0 ? portal.maxX : portal.minX) + dir * 2.5;
                } else {
                    double dir = (player.getZ() >= cz) ? 1.0 : -1.0;
                    outZ = (dir > 0 ? portal.maxZ : portal.minZ) + dir * 2.5;
                }
                player.setPosRaw(outX, portal.minY, outZ);
                player.setYRot(player.getYRot() + 180.0F);
                player.setXRot(0.0F);
            }
            // Defer proxy transfer to the start of the next server tick so no portal tick packets collide with proxy switch!
            String targetServer = portal.targetProxyServer;
            sourceLevel.getServer().execute(() -> {
                if (!player.hasDisconnected()) {
                    LhtrkAccessMod.transferToProxyServer(player, targetServer);
                }
            });
            return;
        }

        Vec3 targetPos = new Vec3(portal.targetX, portal.targetY, portal.targetZ);
        boolean allowMobs = isEntitiesAllowed(portal);

        List<Mob> leashedMobs = new ArrayList<>();
        List<TamableAnimal> followingPets = new ArrayList<>();
        if (allowMobs) {
            AABB companionBox = player.getBoundingBox().inflate(12.0);
            for (Mob mob : sourceLevel.getEntitiesOfClass(Mob.class, companionBox)) {
                if (mob.isRemoved() || mob.isPassenger()) continue;
                if (mob.isLeashed() && mob.getLeashHolder() == player && !isBossEntity(mob)) {
                    leashedMobs.add(mob);
                } else if (mob instanceof TamableAnimal pet
                        && pet.isTame()
                        && pet.isOwnedBy(player)
                        && !pet.isOrderedToSit()) {
                    followingPets.add(pet);
                }
            }
        }

        TeleportTransition playerTransition = new TeleportTransition(
                targetLevel,
                targetPos,
                Vec3.ZERO,
                portal.targetYaw,
                portal.targetPitch,
                TeleportTransition.PLAY_PORTAL_SOUND
        );

        ServerPlayer arrivedPlayer = player;
        Entity vehicle = player.getRootVehicle();
        if (allowMobs && vehicle != player && isAllowedVehicleOrMount(vehicle)) {
            markEntityTreeCooldown(vehicle, now);
            Entity movedVehicle = vehicle.teleport(playerTransition);
            if (movedVehicle != null) {
                markEntityTreeCooldown(movedVehicle, now);
            }
            ServerPlayer refreshed = targetLevel.getServer().getPlayerList().getPlayer(playerUuid);
            if (refreshed != null) {
                arrivedPlayer = refreshed;
            }
        } else {
            Entity moved = player.teleport(playerTransition);
            if (moved instanceof ServerPlayer sp) {
                arrivedPlayer = sp;
            }
        }

        if (allowMobs) {
            var rand = targetLevel.getRandom();
            for (Mob mob : leashedMobs) {
                if (mob.isRemoved()) continue;
                mob.removeLeash();
                double ox = (rand.nextDouble() - 0.5) * 1.2;
                double oz = (rand.nextDouble() - 0.5) * 1.2;
                Vec3 mobPos = new Vec3(portal.targetX + ox, portal.targetY, portal.targetZ + oz);
                ENTITY_COOLDOWNS.put(mob.getUUID(), now);
                Entity movedMob = mob.teleport(new TeleportTransition(
                        targetLevel, mobPos, Vec3.ZERO, portal.targetYaw, 0.0F, TeleportTransition.PLACE_PORTAL_TICKET));
                if (movedMob instanceof Mob newMob) {
                    ENTITY_COOLDOWNS.put(newMob.getUUID(), now);
                    newMob.setLeashedTo(arrivedPlayer, true);
                }
            }

            for (TamableAnimal pet : followingPets) {
                if (pet.isRemoved()) continue;
                double ox = (rand.nextDouble() - 0.5) * 1.6;
                double oz = (rand.nextDouble() - 0.5) * 1.6;
                Vec3 petPos = new Vec3(portal.targetX + ox, portal.targetY, portal.targetZ + oz);
                ENTITY_COOLDOWNS.put(pet.getUUID(), now);
                Entity movedPet = pet.teleport(new TeleportTransition(
                        targetLevel, petPos, Vec3.ZERO, portal.targetYaw, 0.0F, TeleportTransition.PLACE_PORTAL_TICKET));
                if (movedPet != null) {
                    ENTITY_COOLDOWNS.put(movedPet.getUUID(), now);
                }
            }
        }

        if (!config.msgTeleported.isEmpty()) {
            ActionBarBus.set(arrivedPlayer, ActionBarBus.CH_PORTAL, ActionBarBus.PRIO_PORTAL,
                    Component.literal(config.msgTeleported).withColor(0x00F5D4), 3_000L);
        }
        targetLevel.sendParticles(ParticleTypes.PORTAL, portal.targetX, portal.targetY + 1.0, portal.targetZ, 24, 0.45, 0.65, 0.45, 0.2);
        targetLevel.sendParticles(ParticleTypes.END_ROD, portal.targetX, portal.targetY + 1.0, portal.targetZ, 10, 0.35, 0.5, 0.35, 0.04);
    }

    private static void teleportEntitiesInPortal(ServerLevel sourceLevel, ServerLevel targetLevel,
                                                 PortalEntry portal, AABB box, long now) {
        long entityCd = Math.max(1000L, config.entityCooldownMs);
        List<Entity> candidates = sourceLevel.getEntities((Entity) null, box, entity -> {
            if (entity.isRemoved() || entity.isPassenger() || entity instanceof ServerPlayer) return false;
            if (now - ENTITY_COOLDOWNS.getOrDefault(entity.getUUID(), 0L) < entityCd) return false;
            if (hasPlayerPassenger(entity)) return false;
            if (entity instanceof VehicleEntity) {
                return !hasBossPassenger(entity);
            }
            return entity instanceof Mob mob && isAllowedMob(mob);
        });

        if (candidates.isEmpty()) return;

        Vec3 targetPos = new Vec3(portal.targetX, portal.targetY, portal.targetZ);
        for (Entity entity : candidates) {
            if (entity.isRemoved()) continue;
            double sx = entity.getX(), sy = entity.getY() + 0.6, sz = entity.getZ();
            markEntityTreeCooldown(entity, now);

            Entity moved = entity.teleport(new TeleportTransition(
                    targetLevel,
                    targetPos,
                    Vec3.ZERO,
                    portal.targetYaw,
                    0.0F,
                    TeleportTransition.PLACE_PORTAL_TICKET
            ));
            if (moved != null) {
                markEntityTreeCooldown(moved, now);
                sourceLevel.sendParticles(ParticleTypes.PORTAL, sx, sy, sz, 14, 0.35, 0.45, 0.35, 0.12);
                sourceLevel.playSound(null, sx, sy, sz, SoundEvents.ENDERMAN_TELEPORT, SoundSource.NEUTRAL, 0.45F, 1.25F);
                targetLevel.sendParticles(ParticleTypes.PORTAL, portal.targetX, portal.targetY + 0.8, portal.targetZ, 14, 0.35, 0.45, 0.35, 0.12);
            }
        }
    }

    private static void markEntityTreeCooldown(Entity root, long now) {
        ENTITY_COOLDOWNS.put(root.getUUID(), now);
        for (Entity passenger : root.getPassengers()) {
            markEntityTreeCooldown(passenger, now);
        }
    }

    private static boolean hasPlayerPassenger(Entity entity) {
        for (Entity p : entity.getPassengers()) {
            if (p instanceof ServerPlayer || hasPlayerPassenger(p)) return true;
        }
        return false;
    }

    private static boolean isBossEntity(Entity entity) {
        return entity instanceof WitherBoss || entity instanceof EnderDragon || entity instanceof Warden;
    }

    private static boolean hasBossPassenger(Entity entity) {
        for (Entity p : entity.getPassengers()) {
            if (isBossEntity(p) || hasBossPassenger(p)) return true;
        }
        return false;
    }

    private static boolean isAllowedMob(Mob mob) {
        if (isBossEntity(mob)) return false;
        return !(mob instanceof Enemy) || mob instanceof TamableAnimal;
    }

    private static boolean isAllowedVehicleOrMount(Entity entity) {
        if (entity instanceof VehicleEntity) {
            return !hasBossPassenger(entity);
        }
        return entity instanceof Mob mob && isAllowedMob(mob);
    }

    private static boolean isEntitiesAllowed(PortalEntry portal) {
        return portal.allowEntities == null || portal.allowEntities;
    }

    private static int getPortalDelayTicks(PortalEntry portal) {
        int ticks = portal.delayTicks != null ? portal.delayTicks : config.defaultDelayTicks;
        return Math.max(0, ticks);
    }

    private static void handleGuestDeny(ServerPlayer player, PortalEntry portal, long now) {
        long lastMsg = GUEST_DENY_COOLDOWNS.getOrDefault(player.getUUID(), 0L);
        if (now - lastMsg >= GUEST_MSG_COOLDOWN_MS) {
            GUEST_DENY_COOLDOWNS.put(player.getUUID(), now);
            player.sendSystemMessage(Component.literal(config.msgGuestDenied).withColor(0xFF2A85));
            player.connection.send(new ClientboundSoundPacket(
                    SoundEvents.NOTE_BLOCK_BASS,
                    SoundSource.BLOCKS,
                    player.getX(), player.getY(), player.getZ(),
                    0.8F, 0.5F,
                    player.level().getRandom().nextLong()
            ));
        }
    }

    private static void spawnPortalParticles(ServerLevel level, PortalEntry portal, int tick) {
        DustParticleOptions dust = portal.getDust();
        var rand = level.getRandom();

        double dx = Math.max(0.2, portal.maxX - portal.minX);
        double dy = Math.max(0.5, portal.maxY - portal.minY);
        double dz = Math.max(0.2, portal.maxZ - portal.minZ);
        int count = Math.max(3, Math.min(14, (int) Math.round(dx * dy * dz * 0.7)));

        for (int i = 0; i < count; i++) {
            double x = portal.minX + rand.nextDouble() * dx;
            double y = portal.minY + rand.nextDouble() * dy;
            double z = portal.minZ + rand.nextDouble() * dz;
            level.sendParticles(dust, x, y, z, 1, 0.0, 0.0, 0.0, 0.0);
        }

        if (tick % 12 == 0) {
            double cx = (portal.minX + portal.maxX) * 0.5;
            double cy = (portal.minY + portal.maxY) * 0.5;
            double cz = (portal.minZ + portal.maxZ) * 0.5;
            level.sendParticles(ParticleTypes.END_ROD, cx, cy, cz, 1, 0.35, 0.5, 0.35, 0.01);
        }
    }

    private static int setCornerPos(ServerPlayer player, boolean first,
                                    java.util.function.BiConsumer<java.util.function.Supplier<Component>, Boolean> ok) {
        UUID uuid = player.getUUID();
        String dim = player.level().dimension().identifier().toString();
        String prevDim = POS_DIM_MAP.get(uuid);
        if (prevDim != null && !prevDim.equals(dim)) {
            POS1_MAP.remove(uuid);
            POS2_MAP.remove(uuid);
        }
        POS_DIM_MAP.put(uuid, dim);

        BlockPos pos = player.blockPosition();
        if (first) {
            POS1_MAP.put(uuid, pos);
        } else {
            POS2_MAP.put(uuid, pos);
        }
        String label = first ? "pos1" : "pos2";
        String coords = pos.getX() + ", " + pos.getY() + ", " + pos.getZ();
        ok.accept(() -> Component.literal("✦ Точку " + label + " встановлено: " + coords + " (" + dim + ")")
                .withColor(0x00F5D4), false);
        return 1;
    }

    private static int createBoxPortal(ServerPlayer player, String name,
                                       java.util.function.BiConsumer<java.util.function.Supplier<Component>, Boolean> ok,
                                       java.util.function.Consumer<Component> err) {
        if (findPortal(name) != null) {
            err.accept(Component.literal("◇ Портал '" + name + "' вже існує."));
            return 0;
        }
        UUID uuid = player.getUUID();
        BlockPos p1 = POS1_MAP.get(uuid);
        BlockPos p2 = POS2_MAP.get(uuid);
        String dim = POS_DIM_MAP.get(uuid);
        if (p1 == null || p2 == null || dim == null) {
            err.accept(Component.literal("◇ Спочатку задай обидва кути: /pt pos1 і /pt pos2."));
            return 0;
        }
        PortalEntry entry = new PortalEntry();
        entry.name = name;
        entry.sourceDim = dim;
        applyBoxBounds(entry, p1, p2);
        applyDefaultTarget(player, dim, entry);

        config.portals.add(entry);
        saveConfig();
        syncPortalVisuals(player.level(), entry);
        ok.accept(() -> Component.literal("✦ Рамковий портал '" + name + "' створено! Тепер стань у точці прибуття й пропиши /pt target " + name)
                .withColor(0x00F5D4), true);
        return 1;
    }

    private static int resizeBoxPortal(ServerPlayer player, String name,
                                       java.util.function.BiConsumer<java.util.function.Supplier<Component>, Boolean> ok,
                                       java.util.function.Consumer<Component> err) {
        PortalEntry entry = findPortal(name);
        if (entry == null) {
            err.accept(Component.literal("◇ Портал '" + name + "' не знайдено."));
            return 0;
        }
        UUID uuid = player.getUUID();
        BlockPos p1 = POS1_MAP.get(uuid);
        BlockPos p2 = POS2_MAP.get(uuid);
        String dim = POS_DIM_MAP.get(uuid);
        if (p1 == null || p2 == null || dim == null) {
            err.accept(Component.literal("◇ Спочатку задай обидва кути: /pt pos1 і /pt pos2."));
            return 0;
        }
        clearPortalVisuals(player.level().getServer(), entry);
        entry.sourceDim = dim;
        applyBoxBounds(entry, p1, p2);
        saveConfig();
        syncPortalVisuals(player.level(), entry);
        ok.accept(() -> Component.literal("✦ Межі порталу '" + name + "' оновлено за pos1/pos2 (" + dim + ").").withColor(0x00F5D4), true);
        return 1;
    }

    private static void applyBoxBounds(PortalEntry entry, BlockPos p1, BlockPos p2) {
        entry.minX = Math.min(p1.getX(), p2.getX());
        entry.minY = Math.min(p1.getY(), p2.getY());
        entry.minZ = Math.min(p1.getZ(), p2.getZ());
        entry.maxX = Math.max(p1.getX(), p2.getX()) + 1.0;
        entry.maxY = Math.max(p1.getY(), p2.getY()) + 1.0;
        entry.maxZ = Math.max(p1.getZ(), p2.getZ()) + 1.0;
        entry.invalidateCache();
    }

    private static void applyDefaultTarget(ServerPlayer player, String srcDim, PortalEntry entry) {
        if (srcDim.equals("mayak:mayak")) {
            entry.targetDim = "minecraft:overworld";
            ServerLevel ow = player.level().getServer().getLevel(Level.OVERWORLD);
            if (ow != null) {
                var pos = ow.getLevelData().getRespawnData().pos();
                entry.targetX = pos.getX() + 0.5;
                entry.targetY = pos.getY();
                entry.targetZ = pos.getZ() + 0.5;
            }
        } else {
            entry.targetDim = "mayak:mayak";
            entry.targetX = LhtrkAccessMod.getMayakSpawnX();
            entry.targetY = LhtrkAccessMod.getMayakSpawnY();
            entry.targetZ = LhtrkAccessMod.getMayakSpawnZ();
        }
    }

    private static int createPortal(ServerPlayer player, String name, double radius,
                                    java.util.function.BiConsumer<java.util.function.Supplier<Component>, Boolean> ok,
                                    java.util.function.Consumer<Component> err) {
        if (findPortal(name) != null) {
            err.accept(Component.literal("◇ Портал '" + name + "' вже існує."));
            return 0;
        }
        String srcDim = player.level().dimension().identifier().toString();
        PortalEntry entry = new PortalEntry();
        entry.name = name;
        entry.sourceDim = srcDim;
        entry.minX = Math.round((player.getX() - radius) * 100.0) / 100.0;
        entry.minY = Math.round((player.getY() - 0.2) * 100.0) / 100.0;
        entry.minZ = Math.round((player.getZ() - radius) * 100.0) / 100.0;
        entry.maxX = Math.round((player.getX() + radius) * 100.0) / 100.0;
        entry.maxY = Math.round((player.getY() + 2.8) * 100.0) / 100.0;
        entry.maxZ = Math.round((player.getZ() + radius) * 100.0) / 100.0;
        applyDefaultTarget(player, srcDim, entry);

        config.portals.add(entry);
        saveConfig();
        syncPortalVisuals(player.level(), entry);
        ok.accept(() -> Component.literal("✦ Портал '" + name + "' створено! Тепер стань у точці прибуття й пропиши /portal target " + name)
                .withColor(0x00F5D4), true);
        return 1;
    }

    private static int setPortalTarget(ServerPlayer player, String name,
                                       java.util.function.BiConsumer<java.util.function.Supplier<Component>, Boolean> ok,
                                       java.util.function.Consumer<Component> err) {
        PortalEntry entry = findPortal(name);
        if (entry == null) {
            err.accept(Component.literal("◇ Портал '" + name + "' не знайдено."));
            return 0;
        }
        entry.targetDim = player.level().dimension().identifier().toString();
        entry.targetX = Math.round(player.getX() * 100.0) / 100.0;
        entry.targetY = Math.round(player.getY() * 100.0) / 100.0;
        entry.targetZ = Math.round(player.getZ() * 100.0) / 100.0;
        entry.targetYaw = player.getYRot();
        entry.targetPitch = player.getXRot();
        entry.invalidateCache();
        saveConfig();
        String msg = (entry.targetProxyServer != null && !entry.targetProxyServer.isBlank())
                ? ("✦ Точку повернення для кроссерверного порталу '" + name + "' збережено!")
                : ("✦ Точку прибуття для '" + name + "' оновлено (" + entry.targetDim + ").");
        ok.accept(() -> Component.literal(msg).withColor(0x00F5D4), true);
        return 1;
    }

    private static int setPortalProxyServer(String name, String serverIdRaw,
                                            java.util.function.BiConsumer<java.util.function.Supplier<Component>, Boolean> ok,
                                            java.util.function.Consumer<Component> err) {
        PortalEntry entry = findPortal(name);
        if (entry == null) {
            err.accept(Component.literal("◇ Портал '" + name + "' не знайдено."));
            return 0;
        }
        String sid = serverIdRaw == null ? "" : serverIdRaw.trim();
        if (sid.isEmpty() || sid.equalsIgnoreCase("clear") || sid.equalsIgnoreCase("none")) {
            entry.targetProxyServer = null;
            saveConfig();
            ok.accept(() -> Component.literal("◇ Кроссерверний перехід для '" + name + "' вимкнено.").withColor(0xFEE440), true);
            return 1;
        }
        entry.targetProxyServer = sid;
        entry.allowEntities = false;
        saveConfig();
        ok.accept(() -> Component.literal("✦ Портал '" + name + "' тепер перекидає на сервер '" + sid + "'!").withColor(0xFFD166), true);
        return 1;
    }

    private static int setPortalColor(String name, String hex,
                                      java.util.function.BiConsumer<java.util.function.Supplier<Component>, Boolean> ok,
                                      java.util.function.Consumer<Component> err) {
        PortalEntry entry = findPortal(name);
        if (entry == null) {
            err.accept(Component.literal("◇ Портал '" + name + "' не знайдено."));
            return 0;
        }
        entry.particleColor = hex.startsWith("#") ? hex : ("#" + hex);
        entry.invalidateCache();
        saveConfig();
        ok.accept(() -> Component.literal("✦ Колір порталу '" + name + "' змінено на " + entry.particleColor).withColor(0x00F5D4), true);
        return 1;
    }

    private static boolean isGriefItem(ItemStack stack) {
        if (stack.isEmpty()) return false;
        var item = stack.getItem();
        return item instanceof BlockItem
                || item instanceof BucketItem
                || item instanceof FlintAndSteelItem
                || item instanceof FireChargeItem
                || item instanceof EndCrystalItem;
    }

    /**
     * Returns {@code true} if {@code pos} falls within any portal's configured {@code protectRadius}
     * in the same dimension. Queried by both Fabric block callbacks and the portal protection mixins.
     */
    public static boolean isProtectedBlock(Level level, BlockPos pos) {
        if (level == null || pos == null) return false;
        String dim = level.dimension().identifier().toString();
        double bx = pos.getX() + 0.5;
        double by = pos.getY() + 0.5;
        double bz = pos.getZ() + 0.5;
        for (PortalEntry p : config.portals) {
            int r = p.protectRadius != null ? p.protectRadius : 2;
            if (r <= 0 || !dim.equals(p.sourceDim)) continue;
            if (bx >= p.minX - r && bx <= p.maxX + r
                    && by >= p.minY - r && by <= p.maxY + r
                    && bz >= p.minZ - r && bz <= p.maxZ + r) {
                return true;
            }
        }
        return false;
    }

    private static boolean isProtectedFrom(ServerPlayer player, BlockPos pos) {
        MinecraftServer server = player.level().getServer();
        if ((server != null && server.getPlayerList().isOp(player.nameAndId())) || LhtrkAccessMod.isModer(player)) {
            return false;
        }
        return isProtectedBlock(player.level(), pos);
    }

    private static void sendProtectedWarning(ServerPlayer player) {
        long now = System.currentTimeMillis();
        long last = PROTECT_MSG_COOLDOWNS.getOrDefault(player.getUUID(), 0L);
        if (now - last >= GUEST_MSG_COOLDOWN_MS) {
            PROTECT_MSG_COOLDOWNS.put(player.getUUID(), now);
            ActionBarBus.set(player, ActionBarBus.CH_ALERT, ActionBarBus.PRIO_ALERT,
                    Component.literal(config.msgProtected).withColor(0xFF2A85), 3_000L);
            player.connection.send(new ClientboundSoundPacket(
                    SoundEvents.NOTE_BLOCK_BASS,
                    SoundSource.BLOCKS,
                    player.getX(), player.getY(), player.getZ(),
                    0.7F, 0.5F,
                    player.level().getRandom().nextLong()
            ));
        }
    }

    /**
     * Clears portal teleport, guest-deny, charging, and advancement-cache cooldowns for a player.
     */
    public static void clearCooldown(UUID uuid) {
        if (uuid == null) return;
        TELEPORT_COOLDOWNS.remove(uuid);
        GUEST_DENY_COOLDOWNS.remove(uuid);
        CHARGING_PLAYERS.remove(uuid);
        ADV_COUNT_CACHE.remove(uuid);
    }

    private static int getCachedAdvancements(MinecraftServer server, ServerPlayer player, long now) {
        long[] cached = ADV_COUNT_CACHE.get(player.getUUID());
        if (cached != null && now - cached[1] < ADV_CACHE_TTL_MS) {
            return (int) cached[0];
        }
        int done = countDoneAdvancements(server, player);
        ADV_COUNT_CACHE.put(player.getUUID(), new long[]{done, now});
        return done;
    }

    private static int countDoneAdvancements(MinecraftServer server, ServerPlayer player) {
        int done = 0;
        for (AdvancementHolder holder : server.getAdvancements().getAllAdvancements()) {
            if (holder.value().display().isPresent() && player.getAdvancements().getOrStartProgress(holder).isDone()) {
                done++;
            }
        }
        return done;
    }

    private static void handleAdvancementsDeny(ServerPlayer player, int required, int current, long now) {
        long lastMsg = GUEST_DENY_COOLDOWNS.getOrDefault(player.getUUID(), 0L);
        if (now - lastMsg >= GUEST_MSG_COOLDOWN_MS) {
            GUEST_DENY_COOLDOWNS.put(player.getUUID(), now);
            String msg = config.msgAdvancementsDenied
                    .replace("{required}", String.valueOf(required))
                    .replace("{current}", String.valueOf(current));
            player.sendSystemMessage(Component.literal(msg).withColor(0xFF2A85));
            player.connection.send(new ClientboundSoundPacket(
                    SoundEvents.NOTE_BLOCK_BASS,
                    SoundSource.BLOCKS,
                    player.getX(), player.getY(), player.getZ(),
                    0.8F, 0.5F,
                    player.level().getRandom().nextLong()
            ));
        }
    }

    private static int setPortalReq(String name, int count,
                                    java.util.function.BiConsumer<java.util.function.Supplier<Component>, Boolean> ok,
                                    java.util.function.Consumer<Component> err) {
        PortalEntry entry = findPortal(name);
        if (entry == null) {
            err.accept(Component.literal("◇ Портал '" + name + "' не знайдено."));
            return 0;
        }
        entry.requiredAdvancements = count;
        saveConfig();
        if (count == 0) {
            ok.accept(() -> Component.literal("◇ Вимогу досягнень для '" + name + "' знято.").withColor(0xFF2A85), true);
        } else {
            ok.accept(() -> Component.literal("✦ Для входу в '" + name + "' тепер потрібно " + count + " досягнень.").withColor(0x00F5D4), true);
        }
        return 1;
    }

    private static int setPortalProtect(String name, int radius,
                                        java.util.function.BiConsumer<java.util.function.Supplier<Component>, Boolean> ok,
                                        java.util.function.Consumer<Component> err) {
        PortalEntry entry = findPortal(name);
        if (entry == null) {
            err.accept(Component.literal("◇ Портал '" + name + "' не знайдено."));
            return 0;
        }
        entry.protectRadius = radius;
        saveConfig();
        if (radius == 0) {
            ok.accept(() -> Component.literal("◇ Захист порталу '" + name + "' вимкнено.").withColor(0xFF2A85), true);
        } else {
            ok.accept(() -> Component.literal("✦ Захист порталу '" + name + "' встановлено: " + radius + " бл.").withColor(0x00F5D4), true);
        }
        return 1;
    }

    private static int setPortalEntities(String name, boolean allowed,
                                         java.util.function.BiConsumer<java.util.function.Supplier<Component>, Boolean> ok,
                                         java.util.function.Consumer<Component> err) {
        PortalEntry entry = findPortal(name);
        if (entry == null) {
            err.accept(Component.literal("◇ Портал '" + name + "' не знайдено."));
            return 0;
        }
        entry.allowEntities = allowed;
        saveConfig();
        ok.accept(() -> Component.literal("✦ Переміщення мобів/жителів/транспорту для '" + name + "': " + (allowed ? "увімкнено" : "вимкнено")).withColor(0x00F5D4), true);
        return 1;
    }

    private static int setPortalDelay(String name, double seconds,
                                      java.util.function.BiConsumer<java.util.function.Supplier<Component>, Boolean> ok,
                                      java.util.function.Consumer<Component> err) {
        PortalEntry entry = findPortal(name);
        if (entry == null) {
            err.accept(Component.literal("◇ Портал '" + name + "' не знайдено."));
            return 0;
        }
        int ticks = (int) Math.round(seconds * 20.0);
        entry.delayTicks = ticks;
        saveConfig();
        String label = ticks == 0 ? "миттєво (0с)" : String.format(Locale.ROOT, "%.1fс (%d тіків)", ticks / 20.0, ticks);
        ok.accept(() -> Component.literal("✦ Затримка порталу '" + name + "': " + label).withColor(0x00F5D4), true);
        return 1;
    }

    private static int setPortalGuest(String name, boolean allowed,
                                      java.util.function.BiConsumer<java.util.function.Supplier<Component>, Boolean> ok,
                                      java.util.function.Consumer<Component> err) {
        PortalEntry entry = findPortal(name);
        if (entry == null) {
            err.accept(Component.literal("◇ Портал '" + name + "' не знайдено."));
            return 0;
        }
        entry.requirePlayer = !allowed;
        saveConfig();
        ok.accept(() -> Component.literal("✦ Доступ Гостей для '" + name + "': " + (allowed ? "дозволено" : "заборонено")).withColor(0x00F5D4), true);
        return 1;
    }

    private static int setPortalSurface(MinecraftServer server, String name, boolean enabled,
                                        java.util.function.BiConsumer<java.util.function.Supplier<Component>, Boolean> ok,
                                        java.util.function.Consumer<Component> err) {
        PortalEntry entry = findPortal(name);
        if (entry == null) {
            err.accept(Component.literal("◇ Портал '" + name + "' не знайдено."));
            return 0;
        }
        entry.showSurface = enabled;
        saveConfig();
        ServerLevel lvl = resolveLevel(server, entry.sourceDim);
        if (lvl != null) {
            syncPortalVisuals(lvl, entry);
        } else {
            SYNCED_VISUAL_PORTALS.remove(entry.name.toLowerCase(Locale.ROOT));
        }
        ok.accept(() -> Component.literal("✦ Бірюзова текстура порталу '" + name + "': " + (enabled ? "увімкнено" : "вимкнено")).withColor(0x00F5D4), true);
        return 1;
    }

    private static boolean isSurfaceEnabled(PortalEntry portal) {
        return portal.showSurface == null || portal.showSurface;
    }

    private static boolean isOrphanPortalVisual(Entity entity) {
        if (entity == null || !entity.entityTags().contains("lhtrk_portal_visual")) return false;
        for (String tag : entity.entityTags()) {
            if (tag.startsWith(VISUAL_TAG_PREFIX)) {
                String portalKey = tag.substring(VISUAL_TAG_PREFIX.length());
                for (PortalEntry p : config.portals) {
                    if (p.name != null && p.name.equalsIgnoreCase(portalKey)) {
                        return false;
                    }
                }
                return true;
            }
        }
        return true;
    }

    private static int cleanupOrphanVisuals(ServerPlayer player, int radius,
                                            java.util.function.BiConsumer<java.util.function.Supplier<Component>, Boolean> ok) {
        ServerLevel level = player.level();
        AABB box = player.getBoundingBox().inflate(radius);
        int removed = 0;
        for (Display.ItemDisplay d : level.getEntitiesOfClass(Display.ItemDisplay.class, box, LhtrkPortalsMod::isOrphanPortalVisual)) {
            d.discard();
            removed++;
        }
        int finalRemoved = removed;
        ok.accept(() -> Component.literal("✦ Прибрано завислих рамок порталів у радіусі " + radius + " бл.: " + finalRemoved).withColor(0x00F5D4), true);
        return finalRemoved;
    }

    private static void clearPortalVisuals(MinecraftServer server, PortalEntry portal) {
        if (server == null || portal == null) return;
        ServerLevel level = resolveLevel(server, portal.sourceDim);
        if (level == null) return;
        // Force-load portal chunks so cross-dimension /portal remove always discards visuals
        int minCx = ((int) Math.floor(portal.minX) - 4) >> 4;
        int maxCx = ((int) Math.floor(portal.maxX) + 4) >> 4;
        int minCz = ((int) Math.floor(portal.minZ) - 4) >> 4;
        int maxCz = ((int) Math.floor(portal.maxZ) + 4) >> 4;
        for (int cx = minCx; cx <= maxCx; cx++) {
            for (int cz = minCz; cz <= maxCz; cz++) {
                level.getChunk(cx, cz);
            }
        }
        String tag = VISUAL_TAG_PREFIX + portal.name.toLowerCase(Locale.ROOT);
        AABB search = new AABB(portal.minX, portal.minY, portal.minZ, portal.maxX, portal.maxY, portal.maxZ).inflate(4.0);
        for (Display.ItemDisplay d : level.getEntitiesOfClass(Display.ItemDisplay.class, search, e -> e.entityTags().contains(tag))) {
            d.discard();
        }
        // Orphan cleanup: tiles left behind by a renamed/resized/recreated
        // portal carry the generic tag but a different (old) name.
        AABB inside = new AABB(portal.minX, portal.minY, portal.minZ, portal.maxX, portal.maxY, portal.maxZ).inflate(0.5);
        for (Display.ItemDisplay d : level.getEntitiesOfClass(Display.ItemDisplay.class, inside, e -> e.entityTags().contains("lhtrk_portal_visual"))) {
            d.discard();
        }
        SYNCED_VISUAL_PORTALS.remove(portal.name.toLowerCase(Locale.ROOT));
    }

    private static boolean syncPortalVisuals(ServerLevel level, PortalEntry portal) {
        return syncPortalVisualsDetailed(level, portal) != null;
    }

    /**
     * All chunks overlapped by {@code search} must be loaded before any
     * cleanup/spawn: portals straddling chunk borders (e.g. mayak across
     * X=64) otherwise duplicate tiles in the not-yet-loaded neighbour.
     */
    private static boolean allPortalChunksLoaded(ServerLevel level, AABB search) {
        int[] span = PortalChunks.chunkSpan(search.minX, search.maxX, search.minZ, search.maxZ);
        for (int chunkX = span[0]; chunkX <= span[1]; chunkX++) {
            for (int chunkZ = span[2]; chunkZ <= span[3]; chunkZ++) {
                if (!level.isLoaded(BlockPos.containing(chunkX << 4, 64, chunkZ << 4))) {
                    return false;
                }
            }
        }
        return true;
    }

    /**
     * @return {@code {removedTiles, spawnedTiles}}, or {@code null} when
     *         any overlapped chunk is not loaded yet (caller must retry
     *         later and must not mark the portal as visually synced).
     */
    private static int[] syncPortalVisualsDetailed(ServerLevel level, PortalEntry portal) {
        if (level == null || portal == null) return null;
        double cx = (portal.minX + portal.maxX) * 0.5;
        double cy = (portal.minY + portal.maxY) * 0.5;
        double cz = (portal.minZ + portal.maxZ) * 0.5;

        String key = portal.name.toLowerCase(Locale.ROOT);
        String tag = VISUAL_TAG_PREFIX + key;
        AABB search = new AABB(portal.minX, portal.minY, portal.minZ, portal.maxX, portal.maxY, portal.maxZ).inflate(4.0);
        if (!allPortalChunksLoaded(level, search)) {
            return null;
        }

        int removed = 0;
        java.util.Set<java.util.UUID> discarded = new HashSet<>();
        for (Display.ItemDisplay d : level.getEntitiesOfClass(Display.ItemDisplay.class, search, e -> e.entityTags().contains(tag))) {
            if (discarded.add(d.getUUID())) {
                d.discard();
                removed++;
            }
        }
        // Orphan cleanup: tiles from a renamed/resized/recreated portal
        // carry the generic tag but not this portal's name tag.
        AABB inside = new AABB(portal.minX, portal.minY, portal.minZ, portal.maxX, portal.maxY, portal.maxZ).inflate(0.5);
        for (Display.ItemDisplay d : level.getEntitiesOfClass(Display.ItemDisplay.class, inside, e -> e.entityTags().contains("lhtrk_portal_visual"))) {
            if (discarded.add(d.getUUID())) {
                d.discard();
                removed++;
            }
        }

        SYNCED_VISUAL_PORTALS.add(key);
        if (!isSurfaceEnabled(portal)) {
            return new int[]{removed, 0};
        }

        ItemStack stack = new ItemStack(Items.STAINED_GLASS_PANE.cyan());
        stack.set(DataComponents.ITEM_MODEL, PORTAL_ITEM_MODEL);
        int spawned = 0;

        double dx = Math.max(0.2, portal.maxX - portal.minX);
        double dy = Math.max(0.2, portal.maxY - portal.minY);
        double dz = Math.max(0.2, portal.maxZ - portal.minZ);

        if (dy < 0.8 && dy < dx && dy < dz) {
            int cols = Math.max(1, Math.min(12, (int) Math.round(dx)));
            int rows = Math.max(1, Math.min(12, (int) Math.round(dz)));
            float tileW = (float) (dx / cols);
            float tileH = (float) (dz / rows);
            for (int c = 0; c < cols; c++) {
                for (int r = 0; r < rows; r++) {
                    double tx = portal.minX + (c + 0.5) * tileW;
                    double tz = portal.minZ + (r + 0.5) * tileH;
                    if (spawnPortalTile(level, stack, tag, tx, cy, tz, 0.0F, 90.0F, tileW, tileH)) spawned++;
                }
            }
        } else if (dx >= dz) {
            int cols = Math.max(1, Math.min(12, (int) Math.round(dx)));
            int rows = Math.max(1, Math.min(12, (int) Math.round(dy)));
            float tileW = (float) (dx / cols);
            float tileH = (float) (dy / rows);
            for (int c = 0; c < cols; c++) {
                for (int r = 0; r < rows; r++) {
                    double tx = portal.minX + (c + 0.5) * tileW;
                    double ty = portal.minY + (r + 0.5) * tileH;
                    if (spawnPortalTile(level, stack, tag, tx, ty, cz, 0.0F, 0.0F, tileW, tileH)) spawned++;
                }
            }
        } else {
            int cols = Math.max(1, Math.min(12, (int) Math.round(dz)));
            int rows = Math.max(1, Math.min(12, (int) Math.round(dy)));
            float tileW = (float) (dz / cols);
            float tileH = (float) (dy / rows);
            for (int c = 0; c < cols; c++) {
                for (int r = 0; r < rows; r++) {
                    double tz = portal.minZ + (c + 0.5) * tileW;
                    double ty = portal.minY + (r + 0.5) * tileH;
                    if (spawnPortalTile(level, stack, tag, cx, ty, tz, 90.0F, 0.0F, tileW, tileH)) spawned++;
                }
            }
        }
        return new int[]{removed, spawned};
    }

    private static boolean spawnPortalTile(ServerLevel level, ItemStack template, String portalTag,
                                           double x, double y, double z, float yaw, float pitch,
                                           float scaleX, float scaleY) {
        Display.ItemDisplay display = EntityTypes.ITEM_DISPLAY.create(level, EntitySpawnReason.COMMAND);
        if (display == null) return false;
        display.setPos(x, y, z);
        display.setYRot(yaw);
        display.setXRot(pitch);
        display.setItemStack(template.copy());
        display.setItemTransform(ItemDisplayContext.NONE);
        display.setBrightnessOverride(Brightness.FULL_BRIGHT);
        display.setBillboardConstraints(Display.BillboardConstraints.FIXED);
        display.setTransformation(new Transformation(null, null, new Vector3f(scaleX, scaleY, 1.0F), null));
        display.setViewRange(1.5F);
        display.setShadowRadius(0.0F);
        display.setShadowStrength(0.0F);
        display.setWidth(Math.max(scaleX, 1.0F));
        display.setHeight(Math.max(scaleY, 1.0F));
        display.addTag("lhtrk_portal_visual");
        display.addTag(portalTag);
        level.addFreshEntity(display);
        return true;
    }

    private static int removePortal(MinecraftServer server, String name,
                                    java.util.function.BiConsumer<java.util.function.Supplier<Component>, Boolean> ok,
                                    java.util.function.Consumer<Component> err) {
        PortalEntry existing = findPortal(name);
        if (existing == null) {
            err.accept(Component.literal("◇ Портал '" + name + "' не знайдено."));
            return 0;
        }
        clearPortalVisuals(server, existing);
        config.portals.remove(existing);
        saveConfig();
        ok.accept(() -> Component.literal("◇ Портал '" + name + "' видалено.").withColor(0xFF2A85), true);
        return 1;
    }

    private static PortalEntry findPortal(String name) {
        for (PortalEntry p : config.portals) {
            if (p.name.equalsIgnoreCase(name)) return p;
        }
        return null;
    }

    private static List<String> getPortalNames() {
        return config.portals.stream().map(p -> p.name).toList();
    }

    private static ServerLevel resolveLevel(MinecraftServer server, String dimId) {
        Identifier id = Identifier.tryParse(dimId);
        if (id == null) return null;
        return server.getLevel(ResourceKey.create(Registries.DIMENSION, id));
    }

    private static int parseHexColor(String hex) {
        try {
            String clean = hex.startsWith("#") ? hex.substring(1) : hex;
            return Integer.parseInt(clean, 16) & 0xFFFFFF;
        } catch (Exception e) {
            return 0x00F5D4;
        }
    }

    public static synchronized void reloadConfig() {
        if (configPath == null) return;
        if (!Files.exists(configPath)) {
            saveConfig();
            return;
        }
        try (Reader reader = Files.newBufferedReader(configPath, StandardCharsets.UTF_8)) {
            PortalsConfig loaded = GSON.fromJson(reader, PortalsConfig.class);
            if (loaded != null) {
                if (loaded.portals == null) loaded.portals = new ArrayList<>();
                config = loaded;
                for (PortalEntry portal : config.portals) {
                    portal.invalidateCache();
                }
                SYNCED_VISUAL_PORTALS.clear();
            }
        } catch (IOException | JsonParseException e) {
            LOGGER.error("Помилка читання config/lhtrk_portals.json", e);
        }
    }

    private static synchronized void saveConfig() {
        LhtrkJson.writeAtomic(configPath, config, GSON, LOGGER, "config/lhtrk_portals.json");
    }
}
