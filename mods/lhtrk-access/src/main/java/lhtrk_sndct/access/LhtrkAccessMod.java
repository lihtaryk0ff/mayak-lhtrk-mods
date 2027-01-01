package lhtrk_sndct.access;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import com.google.gson.reflect.TypeToken;
import com.mojang.brigadier.arguments.StringArgumentType;
import lhtrk_sndct.core.LhtrkJson;
import lhtrk_sndct.core.LhtrkPerms;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.entity.event.v1.ServerEntityLevelChangeEvents;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.event.player.AttackBlockCallback;
import net.fabricmc.fabric.api.event.player.AttackEntityCallback;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.event.player.UseEntityCallback;
import net.fabricmc.fabric.api.event.player.UseItemCallback;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.advancements.AdvancementHolder;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import lhtrk_sndct.core.LhtrkSuggest;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.server.permissions.Permissions;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.DustParticleOptions;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.Style;
import net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.damagesource.DamageTypes;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.monster.Creeper;
import net.minecraft.world.food.FoodData;
import net.minecraft.world.item.FireworkRocketItem;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.lang.reflect.Type;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Core access-control, role hierarchy, guest sandbox, and cross-server proxy coordinator for LHTRK.
 *
 * <p><b>Purpose:</b> Enforces the 4-tier player role model (Guest &lt; Player/Subscriber &lt;
 * Media &lt; Moder + OP/Console), sandboxes Guests inside the {@code mayak:mayak} hub dimension
 * (adventure mode, hidden Mining Fatigue V, invulnerability, mob pacification, blocked world/item
 * interactions), restricts elytra flight on Mayak, gates Creative and Mayak access by advancement
 * thresholds, manages Twitch/YouTube stream tracking, and relays cross-server chat/ACL/metadata
 * through {@link ProxyBridge}.
 *
 * <p><b>Owned config &amp; data files:</b>
 * <ul>
 *   <li>{@code subscribers.json} — full Player whitelist.</li>
 *   <li>{@code media.json} — Media whitelist with optional Twitch/YouTube handles.</li>
 *   <li>{@code moder.json} — Moderator whitelist (staff commands, subordinate to OP/Console).</li>
 *   <li>{@code config/lhtrk_access.json} — runtime configuration (messages, cooldowns, thresholds,
 *       Creative server mode flag, {@code proxySyncSecret}, stream polling).</li>
 *   <li>{@code config/lhtrk_mayak.json} — persisted Mayak hub spawn coordinates.</li>
 *   <li>{@code config/lhtrk_sync_cache.json} — managed via {@link ProxyBridge}.</li>
 * </ul>
 *
 * <p><b>Cross-module callers/dependencies:</b>
 * <ul>
 *   <li>Foundational dependency for {@code lhtrk-admin}, {@code lhtrk-portals}, and other LHTRK
 *       modules via role predicates ({@link #isFullPlayer}, {@link #isModer}, {@link #hasStaffAccess}),
 *       {@link #MAYAK_DIM}, {@link #canTransferToCreative}, {@link #transferToProxyServer}, and
 *       hooks ({@link #setCreativeAccessZoneCheck}, {@link #setTestModeCheck}).</li>
 *   <li>Backed by 7 mixins in {@code lhtrk_sndct.access.mixin} to block guest item/XP pickup,
 *       farmland trampling, non-root advancements, mob aggro, and Mayak elytra gliding.</li>
 * </ul>
 *
 * <p><b>Key invariants:</b>
 * <ul>
 *   <li><b>Event-only {@code mayakMinAdvancements=100} enforcement:</b> Full players (non-staff)
 *       with fewer than {@code mayakMinAdvancements} completed display advancements are redirected
 *       out of {@code mayak:mayak} to Overworld spawn ONLY on discrete entry events (JOIN,
 *       dimension change, respawn, and {@code /sub} promotion), never in the per-tick loop.</li>
 *   <li><b>Cache invalidation before kick:</b> {@link #enforceMayakMinAdvancements} checks the
 *       15-second {@link #ADVANCEMENT_COUNT_CACHE}; if the cached count is below the threshold, it
 *       invalidates the cache entry and recounts live before teleporting the player away, avoiding
 *       false kicks right after a player earns their 100th advancement.</li>
 *   <li><b>UUID-pinned whitelist lookups:</b> Once a whitelist entry binds a UUID on first join,
 *       it matches strictly by UUID so username changes can never hijack another player's role.
 *       Lookups run against lock-free immutable snapshot sets rebuilt on every mutation.</li>
 *   <li><b>Combat-only Creative transfer cooldown:</b> {@link #LAST_DAMAGE_MS} is updated only by
 *       combat damage types ({@link #isCombatDamage}) so environmental damage does not block
 *       Creative transfers.</li>
 * </ul>
 */
public class LhtrkAccessMod implements ModInitializer {
    public static final String MOD_ID = "lhtrk_access";
    public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

    public static final ResourceKey<Level> MAYAK_DIM = ResourceKey.create(
            Registries.DIMENSION, Identifier.fromNamespaceAndPath("mayak", "mayak")
    );
    private static final double DEFAULT_MAYAK_SPAWN_X = -37.33;
    private static final double DEFAULT_MAYAK_SPAWN_Y = 71.0;
    private static final double DEFAULT_MAYAK_SPAWN_Z = 34.94;

    private static final String DISCORD_URL = "https://discord.gg/gxEgpubfqa";
    private static final Map<UUID, Long> MESSAGE_COOLDOWNS = new HashMap<>();
    private static final Map<UUID, Long> ELYTRA_COOLDOWNS = new HashMap<>();
    private static final Map<UUID, Long> EFFECT_COOLDOWNS = new HashMap<>();
    private static final Map<UUID, Long> STUCK_COOLDOWNS = new HashMap<>();
    private static final Map<UUID, Integer> OUTSIDE_MAYAK_TICKS = new HashMap<>();
    private static final Map<UUID, Long> LAST_DAMAGE_MS = new java.util.concurrent.ConcurrentHashMap<>();
    private static volatile MinecraftServer proxyServer;
    // Cached display-advancement counts (15s TTL) to avoid iterating all advancements on every check.
    private record CachedAdvancements(int count, long timestampMs) {}
    private static final Map<UUID, CachedAdvancements> ADVANCEMENT_COUNT_CACHE = new java.util.concurrent.ConcurrentHashMap<>();
    private static final long ADVANCEMENT_CACHE_TTL_MS = 15_000L;
    // Temporary bypass set allowing staff /k to kill otherwise invulnerable Guest players.
    private static final Set<UUID> FORCE_KILL_BYPASS = new HashSet<>();

    private static final DustParticleOptions DENY_DUST = new DustParticleOptions(0xFF2A85, 1.3F);

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    private static final DateTimeFormatter DATE_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss Z");
    private static final List<SubscriberEntry> PLAYERS_WHITELIST = new ArrayList<>();
    private static final List<SubscriberEntry> MEDIA_WHITELIST = new ArrayList<>();
    private static final List<SubscriberEntry> MODER_WHITELIST = new ArrayList<>();

    // Lock-free O(1) role lookup snapshots (rebuilt whenever whitelists change)
    private static volatile Set<UUID> SUB_UUIDS = Set.of();
    private static volatile Set<String> SUB_UNBOUND_NAMES = Set.of();
    private static volatile Set<UUID> MEDIA_UUIDS = Set.of();
    private static volatile Set<String> MEDIA_UNBOUND_NAMES = Set.of();
    private static volatile Set<UUID> MODER_UUIDS = Set.of();
    private static volatile Set<String> MODER_UNBOUND_NAMES = Set.of();
    private static Path subscribersFilePath;
    private static Path mediaFilePath;
    private static Path moderFilePath;
    private static Path mayakSpawnConfigPath;
    private static Path accessConfigPath;
    private static AccessConfig accessConfig = new AccessConfig();
    private static MayakSpawnConfig mayakSpawnConfig = new MayakSpawnConfig(
            DEFAULT_MAYAK_SPAWN_X, DEFAULT_MAYAK_SPAWN_Y, DEFAULT_MAYAK_SPAWN_Z
    );

    public static class AccessConfig {
        public String discordUrl = "https://discord.gg/gxEgpubfqa";
        public int outsideMayakSeconds = 5;
        public int stuckCooldownSeconds = 600;
        public double mobPacifyRadius = 24.0;
        public double creeperPacifyRadius = 7.0;
        public String msgGuestWarningPrefix = "◇ У тебе доступ Гостя! Отримати доступ Гравця: ";
        public String msgDiscordLabel = "[Discord]";
        public String msgDiscordHover = "Натисни, щоб перейти в Discord та отримати доступ Гравця";
        public int guestReminderIntervalSeconds = 300;
        public String msgGuestReminderPrefix = "◇ Ти зараз у режимі Гостя. Подай анкету в Discord, щоб отримати повний доступ: ";
        public String msgGuestReminderLabel = "[Подати анкету в Discord]";
        public String msgOutsideMayak = "◇ Цей світ доступний лише з доступом Гравця! Повернення на МАЯК через 5 сек...";
        public String msgStuckSuccess = "✦ Тебе повернуто на точку спавну МАЯКА!";
        public String msgSubGranted = "✦ Тобі відкрито доступ Гравця! Дозволено будівництво та всі світи.";
        public String msgUnsubRevoked = "◇ Твій доступ змінено на Гостя. Відкритий лише МАЯК.";
        public String msgMediaGranted = "★ Тобі надано статус Медіа! Дозволено будівництво та всі світи.";
        public String msgMediaRevoked = "◇ Твій статус Медіа знято.";
        public String msgModerGranted = "❖ Тобі надано статус Модера! Доступні команди модерації.";
        public String msgModerRevoked = "◇ Твій статус Модера знято.";
        public String msgElytraDenied = "◇ Політ на елітрах на Маяку заборонено!";
        public boolean streamCheckEnabled = true;
        public int streamCheckIntervalSeconds = 60;
        public String twitchClientId = "";
        public String twitchClientSecret = "";
        public String msgStreamLivePrefix = "🔴 [LIVE] ";
        public String msgStreamLiveBody = "{player} зараз стрімить на {platform}! ";
        public String msgStreamOpenLabel = "[Дивитись стрім]";
        public boolean creativeServerMode = false;
        public String proxySyncSecret = "";
        public boolean crossServerChat = true;
        public String proxyServerName = "mayak";
        public String creativeTargetServer = "creative";
        public String survivalTargetServer = "mayak";
        public int creativeDamageCooldownSeconds = 60;
        public int creativeMinAdvancements = 150;
        public int mayakMinAdvancements = 100;
        public boolean creativeRequireZoneOrCoop = true;
        public String msgMayakAdvancementsRequired = "◇ Доступ на Маяк для гравців відкривається від {required} досягнень (у тебе {current}). Тебе переміщено на Великі Землі!";
        public String msgCreativeNoAccess = "◇ Креатив доступний лише гравцям із доступом Гравця! Отримати доступ: ";
        public String msgCreativeCombatWait = "◇ Ти нещодавно отримав урон! Зачекай ще {sec} сек. перед телепортацією на Креатив.";
        public String msgCreativeTeleport = "✎ Телепортація на Креатив...";
        public String msgSurvivalTeleport = "☀ Повернення на Маяк (основа)...";
        public String msgCreativeKickGuest = "◇ Креатив доступний лише гравцям із доступом Гравця!\nОтримати доступ: https://discord.gg/gxEgpubfqa";
    }

    // Cross-module hooks registered at startup by zone/coop and admin (test-mode) modules.
    private static volatile java.util.function.Predicate<ServerPlayer> creativeZoneCheck = null;
    private static volatile java.util.function.Predicate<ServerPlayer> testModeCheck = null;
    private static volatile java.util.function.Predicate<ServerPlayer> testModePortalCheck = null;
    private static volatile java.util.function.ToIntFunction<ServerPlayer> testModeAdvancementsOverride = null;
    private static volatile java.util.function.Function<ServerPlayer, String> testModeRoleOverride = null;

    /** Registers the predicate verifying whether a player owns a zone or belongs to a coop. */
    public static void setCreativeAccessZoneCheck(java.util.function.Predicate<ServerPlayer> check) {
        creativeZoneCheck = check;
    }

    /** Registers the predicate queried to check if a staff member is currently in admin test mode. */
    public static void setTestModeCheck(java.util.function.Predicate<ServerPlayer> check) {
        testModeCheck = check;
    }

    /** Registers the predicate deciding whether portal/advancement level checks are enforced in test mode. */
    public static void setTestModePortalCheckHook(java.util.function.Predicate<ServerPlayer> check) {
        testModePortalCheck = check;
    }

    /** Registers a hook returning a virtual advancement count while in test mode, or {@code -1} for no override. */
    public static void setTestModeAdvancementsOverride(java.util.function.ToIntFunction<ServerPlayer> fn) {
        testModeAdvancementsOverride = fn;
    }

    /** Registers a hook returning a simulated role ({@code none}, {@code guest}, {@code sub}, {@code media}, {@code moder}) in test mode. */
    public static void setTestModeRoleOverride(java.util.function.Function<ServerPlayer, String> fn) {
        testModeRoleOverride = fn;
    }

    /** Returns {@code true} if the player is currently in admin test mode (disables staff bypasses). */
    public static boolean isInTestMode(ServerPlayer player) {
        return player != null && testModeCheck != null && testModeCheck.test(player);
    }

    /**
     * Returns {@code true} if advancement/level requirements for portals and Mayak/Creative entry
     * should be enforced for {@code player}. In test mode this defaults to {@code false} until
     * toggled on in {@code /tm}; outside test mode OPs are never blocked.
     */
    public static boolean shouldCheckPortalLevel(ServerPlayer player) {
        if (player == null) return true;
        if (isInTestMode(player)) {
            return testModePortalCheck != null && testModePortalCheck.test(player);
        }
        if (isOp(player.level().getServer(), player)) {
            return false;
        }
        return true;
    }

    /**
     * Returns the player's effective display-advancement count, honoring any active test-mode
     * override ({@code >= 0}) before falling back to the cached real count.
     */
    public static int getEffectiveAdvancementsCount(MinecraftServer server, ServerPlayer player) {
        if (isInTestMode(player) && testModeAdvancementsOverride != null) {
            int override = testModeAdvancementsOverride.applyAsInt(player);
            if (override >= 0) return override;
        }
        return getDoneAdvancementsCount(server, player);
    }

    /**
     * Returns the normalized simulated role ({@code none}, {@code guest}, {@code sub},
     * {@code media}, {@code moder}) while in test mode, or {@code "none"} otherwise.
     */
    public static String getSimulatedRole(ServerPlayer player) {
        if (!isInTestMode(player) || testModeRoleOverride == null) return "none";
        String role = testModeRoleOverride.apply(player);
        return (role == null || role.isBlank()) ? "none" : role.toLowerCase(java.util.Locale.ROOT);
    }

    /** Clears combat damage and {@code /stuck} cooldowns for {@code uuid}. */
    public static void clearCombatCooldown(UUID uuid) {
        if (uuid == null) return;
        LAST_DAMAGE_MS.remove(uuid);
        STUCK_COOLDOWNS.remove(uuid);
    }

    /**
     * Checks whether {@code player} satisfies all Creative server entry requirements:
     * full-player role, minimum advancements, zone/coop ownership, and combat damage cooldown.
     * Staff bypass advancement/zone/combat checks unless currently in test mode.
     */
    public static boolean canTransferToCreative(ServerPlayer player, boolean sendReason) {
        if (player == null) return false;
        MinecraftServer server = player.level().getServer();
        if (server == null) return false;
        if (accessConfig.creativeServerMode) return false;
        boolean staffBypass = hasStaffAccess(player.createCommandSourceStack()) && !isInTestMode(player);
        if (!isFullPlayer(player)) {
            if (sendReason) {
                Component discordLink = Component.literal(accessConfig.msgDiscordLabel)
                        .setStyle(Style.EMPTY
                                .withColor(0x00F5D4)
                                .withUnderlined(true)
                                .withClickEvent(new ClickEvent.OpenUrl(URI.create(accessConfig.discordUrl)))
                                .withHoverEvent(new HoverEvent.ShowText(Component.literal(accessConfig.msgDiscordHover)))
                        );
                player.sendSystemMessage(Component.literal(accessConfig.msgCreativeNoAccess)
                        .withColor(0xFF2A85)
                        .append(discordLink));
            }
            return false;
        }
        if (!staffBypass) {
            boolean checkLevel = shouldCheckPortalLevel(player);
            int minAdv = Math.max(0, accessConfig.creativeMinAdvancements);
            int doneAdv = getEffectiveAdvancementsCount(server, player);
            boolean hasAdv = !checkLevel || doneAdv >= minAdv;
            boolean hasZone = !accessConfig.creativeRequireZoneOrCoop
                    || creativeZoneCheck == null
                    || creativeZoneCheck.test(player);
            if (!hasAdv || !hasZone) {
                if (sendReason) {
                    StringBuilder reason = new StringBuilder("◇ Для входу на Креатив потрібно:");
                    if (!hasAdv) {
                        reason.append("\n • щонайменше ").append(minAdv).append(" досягнень (у тебе: ").append(doneAdv).append("/").append(minAdv).append(")");
                    }
                    if (!hasZone) {
                        reason.append("\n • мати зону на карті (/zone create) або бути в кооперативі (/coop)");
                    }
                    player.sendSystemMessage(Component.literal(reason.toString()).withColor(0xFF5555));
                }
                return false;
            }
            long cooldownMs = Math.max(0, accessConfig.creativeDamageCooldownSeconds) * 1000L;
            if (cooldownMs > 0) {
                long lastDmg = LAST_DAMAGE_MS.getOrDefault(player.getUUID(), 0L);
                long elapsed = System.currentTimeMillis() - lastDmg;
                if (lastDmg > 0L && elapsed < cooldownMs) {
                    if (sendReason) {
                        long remainSec = (cooldownMs - elapsed + 999L) / 1000L;
                        String msg = accessConfig.msgCreativeCombatWait.replace("{sec}", String.valueOf(remainSec));
                        player.sendSystemMessage(Component.literal(msg).withColor(0xFF5555));
                    }
                    return false;
                }
            }
        }
        return true;
    }

    /**
     * Flushes the player's latest advancements and playtime over {@link ProxyBridge} and sends
     * a BungeeCord/Velocity {@code Connect} transfer packet to {@code targetServer}.
     */
    public static void transferToProxyServer(ServerPlayer player, String targetServer) {
        if (player == null || targetServer == null || targetServer.isBlank()) return;
        MinecraftServer server = player.level().getServer();
        if (server == null) return;
        boolean toCreative = targetServer.equalsIgnoreCase(accessConfig.creativeTargetServer) || "creative".equalsIgnoreCase(targetServer);
        if (!accessConfig.creativeServerMode) {
            ProxyBridge.recordLocalAdvancements(player.getUUID(), (int) getDoneAdvancementsCount(server, player));
            ProxyBridge.recordLocalPlaytime(player.getUUID(), player.getStats().getValue(net.minecraft.stats.Stats.CUSTOM.get(net.minecraft.stats.Stats.PLAY_TIME)), false);
            ProxyBridge.broadcastMetaSync(server, false);
        } else {
            ProxyBridge.recordLocalPlaytime(player.getUUID(), player.getStats().getValue(net.minecraft.stats.Stats.CUSTOM.get(net.minecraft.stats.Stats.PLAY_TIME)), true);
            ProxyBridge.broadcastMetaSync(server, true);
        }
        String msg = toCreative ? accessConfig.msgCreativeTeleport : accessConfig.msgSurvivalTeleport;
        player.sendSystemMessage(Component.literal(msg).withColor(toCreative ? 0xFFD166 : 0x00F5D4));
        ProxyBridge.sendConnect(player, targetServer.trim());
    }

    public static class MayakSpawnConfig {
        public double x;
        public double y;
        public double z;

        public MayakSpawnConfig(double x, double y, double z) {
            this.x = x;
            this.y = y;
            this.z = z;
        }
    }

    public static class SubscriberEntry {
        public String uuid;
        public String name;
        public String created;
        public String source;
        public String twitch = "";
        public String youtube = "";

        public SubscriberEntry(String uuid, String name, String created, String source) {
            this.uuid = uuid;
            this.name = name;
            this.created = created;
            this.source = source;
        }
    }

    @Override
    public void onInitialize() {
        ProxyBridge.init(LhtrkAccessMod::applyRemoteAclSync);
        ProxyBridge.setChatSyncListener(LhtrkAccessMod::broadcastRemoteChatPayload);

        // Кроссерверний глобальний чат: звичайні повідомлення (не команди й не ПП) — на інший сервер через Forward.
        net.fabricmc.fabric.api.message.v1.ServerMessageEvents.CHAT_MESSAGE.register((message, sender, params) -> {
            if (!accessConfig.crossServerChat || sender == null) return;
            ProxyBridge.ChatSyncPayload payload = new ProxyBridge.ChatSyncPayload();
            payload.server = getProxyServerName();
            payload.senderUuid = sender.getUUID().toString();
            payload.senderName = sender.getName().getString();
            payload.role = roleCode(sender);
            payload.dim = accessConfig.creativeServerMode
                    ? "creative"
                    : sender.level().dimension().identifier().toString();
            payload.message = message.signedContent();
            ProxyBridge.sendChatSync(sender.level().getServer(), payload);
        });

        ServerLifecycleEvents.SERVER_STARTING.register(server -> {
            proxyServer = server;
            ADVANCEMENT_COUNT_CACHE.clear();
            subscribersFilePath = server.getServerDirectory().resolve("subscribers.json");
            mediaFilePath = server.getServerDirectory().resolve("media.json");
            moderFilePath = server.getServerDirectory().resolve("moder.json");
            mayakSpawnConfigPath = server.getServerDirectory().resolve("config").resolve("lhtrk_mayak.json");
            accessConfigPath = server.getServerDirectory().resolve("config").resolve("lhtrk_access.json");
            LAST_DAMAGE_MS.clear();
            ProxyBridge.clearRemote();
            ProxyBridge.loadSyncCache(server.getServerDirectory().resolve("config").resolve("lhtrk_sync_cache.json"));
            reloadConfig();
        });

        ServerLifecycleEvents.SERVER_STOPPING.register(server -> ProxyBridge.saveSyncCacheIfDirty());

        ServerLifecycleEvents.SERVER_STOPPING.register(server -> {
            if (proxyServer == server) proxyServer = null;
        });

        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
            ServerPlayer player = handler.getPlayer();
            if (accessConfig.creativeServerMode) {
                if (!isFullPlayer(player)) {
                    player.connection.disconnect(Component.literal(accessConfig.msgCreativeKickGuest).withColor(0xFF5555));
                    return;
                }
                updateUuidAndNameOnJoin(player);
                player.removeEffect(MobEffects.MINING_FATIGUE);
                return;
            }
            if (isFullPlayer(player)) {
                updateUuidAndNameOnJoin(player);
                player.removeEffect(MobEffects.MINING_FATIGUE);
                if (player.gameMode.getGameModeForPlayer() == net.minecraft.world.level.GameType.ADVENTURE) {
                    player.setGameMode(net.minecraft.world.level.GameType.SURVIVAL);
                }
                if (isMedia(player)) {
                    MediaStreamTracker.checkOnJoin(server, player, accessConfig, getMediaEntry(player));
                }
                enforceMayakMinAdvancements(player, server);
            } else {
                player.removeTag("subscriber");
                enforceGuestAdventureMode(player);
                unlockRootAdvancementsForGuest(server, player);
                applyGuestFatigue(player);
                pacifyMobsAroundGuest(player);
                if (!player.level().dimension().equals(MAYAK_DIM)) {
                    teleportBackToMayak(player, server);
                }
            }
        });

        // Event-only Mayak advancement gate on dimension change; deferred 1 tick so the player is fully placed in destination.
        ServerEntityLevelChangeEvents.AFTER_PLAYER_CHANGE_LEVEL.register((player, origin, destination) -> {
            if (!accessConfig.creativeServerMode && destination.dimension().equals(MAYAK_DIM)) {
                MinecraftServer srv = destination.getServer();
                srv.execute(() -> {
                    if (!player.isRemoved()) {
                        enforceMayakMinAdvancements(player, srv);
                    }
                });
            }
        });

        ServerPlayerEvents.AFTER_RESPAWN.register((oldPlayer, newPlayer, alive) -> {
            if (accessConfig.creativeServerMode) return;
            if (!alive && !isFullPlayer(newPlayer)) {
                enforceGuestAdventureMode(newPlayer);
                applyGuestFatigue(newPlayer);
                if (!newPlayer.level().dimension().equals(MAYAK_DIM)) {
                    teleportBackToMayak(newPlayer, newPlayer.level().getServer());
                } else {
                    ServerLevel mayakLevel = newPlayer.level().getServer().getLevel(MAYAK_DIM);
                    if (mayakLevel != null) {
                        newPlayer.teleportTo(mayakLevel, getMayakSpawnX(), getMayakSpawnY(), getMayakSpawnZ(), Set.of(), newPlayer.getYRot(), newPlayer.getXRot(), true);
                    }
                }
            } else if (!alive) {
                enforceMayakMinAdvancements(newPlayer, newPlayer.level().getServer());
            }
        });

        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
            UUID u = handler.getPlayer().getUUID();
            ActionBarBus.onDisconnect(u);
            MediaStreamTracker.onDisconnect(u);
            MESSAGE_COOLDOWNS.remove(u);
            ELYTRA_COOLDOWNS.remove(u);
            EFFECT_COOLDOWNS.remove(u);
            STUCK_COOLDOWNS.remove(u);
            OUTSIDE_MAYAK_TICKS.remove(u);
            FORCE_KILL_BYPASS.remove(u);
            LAST_DAMAGE_MS.remove(u);
            ADVANCEMENT_COUNT_CACHE.remove(u);
        });

        AttackBlockCallback.EVENT.register((player, world, hand, pos, direction) -> {
            if (!world.isClientSide() && player instanceof ServerPlayer serverPlayer && !isFullPlayer(serverPlayer)) {
                spawnBlockDenyEffect(serverPlayer, pos);
                sendGuestWarning(serverPlayer);
                return InteractionResult.FAIL;
            }
            return InteractionResult.PASS;
        });

        PlayerBlockBreakEvents.BEFORE.register((world, player, pos, state, blockEntity) -> {
            if (!world.isClientSide() && player instanceof ServerPlayer serverPlayer && !isFullPlayer(serverPlayer)) {
                spawnBlockDenyEffect(serverPlayer, pos);
                sendGuestWarning(serverPlayer);
                serverPlayer.connection.send(new ClientboundBlockUpdatePacket(pos, state));
                return false;
            }
            return true;
        });

        UseBlockCallback.EVENT.register((player, world, hand, hitResult) -> {
            if (!world.isClientSide() && player instanceof ServerPlayer serverPlayer && !isFullPlayer(serverPlayer)) {
                BlockState state = world.getBlockState(hitResult.getBlockPos());
                if (state.is(BlockTags.DOORS)) {
                    return InteractionResult.PASS;
                }
                spawnBlockDenyEffect(serverPlayer, hitResult.getBlockPos());
                sendGuestWarning(serverPlayer);
                return InteractionResult.FAIL;
            }
            return InteractionResult.PASS;
        });

        // Block firework-rocket boosting while airborne with elytra on Mayak (pairs with PlayerElytraMixin).
        UseItemCallback.EVENT.register((player, world, hand) -> {
            if (!world.isClientSide() && player instanceof ServerPlayer serverPlayer && !isFullPlayer(serverPlayer)) {
                sendGuestWarning(serverPlayer);
                return InteractionResult.FAIL;
            }
            return InteractionResult.PASS;
        });

        AttackEntityCallback.EVENT.register((player, world, hand, entity, hitResult) -> {
            if (!world.isClientSide() && player instanceof ServerPlayer serverPlayer && !isFullPlayer(serverPlayer)) {
                sendGuestWarning(serverPlayer);
                return InteractionResult.FAIL;
            }
            return InteractionResult.PASS;
        });

        UseEntityCallback.EVENT.register((player, world, hand, entity, hitResult) -> {
            if (!world.isClientSide() && player instanceof ServerPlayer serverPlayer && !isFullPlayer(serverPlayer)) {
                sendGuestWarning(serverPlayer);
                return InteractionResult.FAIL;
            }
            return InteractionResult.PASS;
        });

        // Guests are invulnerable to all damage except /kill (GENERIC_KILL) and staff /k (FORCE_KILL_BYPASS).
        ServerLivingEntityEvents.ALLOW_DAMAGE.register((entity, source, amount) -> {
            if (entity instanceof ServerPlayer serverPlayer && !accessConfig.creativeServerMode && !isFullPlayer(serverPlayer)) {
                return FORCE_KILL_BYPASS.contains(serverPlayer.getUUID()) || source.is(DamageTypes.GENERIC_KILL);
            }
            return true;
        });

        // Track last combat hit timestamp to enforce the Creative transfer combat cooldown.
        ServerLivingEntityEvents.AFTER_DAMAGE.register((entity, source, baseDamageTaken, damageTaken, blocked) -> {
            if (entity instanceof ServerPlayer sp && damageTaken > 0.0f && !sp.isCreative() && !sp.isSpectator()
                    && isCombatDamage(source.typeHolder().unwrapKey().map(k -> k.identifier()).orElse(null))) {
                LAST_DAMAGE_MS.put(sp.getUUID(), System.currentTimeMillis());
            }
        });

        // Block firework-rocket boosting while airborne with elytra on Mayak (pairs with PlayerElytraMixin).
        UseItemCallback.EVENT.register((player, world, hand) -> {
            if (!world.isClientSide() && player instanceof ServerPlayer sp
                    && sp.level().dimension().equals(MAYAK_DIM)
                    && !sp.isCreative()
                    && !sp.isSpectator()
                    && !sp.onGround()
                    && sp.getItemInHand(hand).getItem() instanceof FireworkRocketItem
                    && sp.getItemBySlot(net.minecraft.world.entity.EquipmentSlot.CHEST).is(Items.ELYTRA)) {
                sendElytraWarning(sp);
                return InteractionResult.FAIL;
            }
            return InteractionResult.PASS;
        });

        ServerTickEvents.END_SERVER_TICK.register(server -> {
            ActionBarBus.tick(server);
            int tickCount = server.getTickCount();

            if (tickCount % 600 == 300) {
                ProxyBridge.saveSyncCacheIfDirty();
                ProxyBridge.broadcastMetaSync(server, accessConfig.creativeServerMode);
            }

            if (!accessConfig.creativeServerMode && tickCount % 1200 == 200) {
                broadcastAclSnapshot(server);
            }

            if (accessConfig.creativeServerMode) {
                return;
            }

            for (ServerPlayer player : server.getPlayerList().getPlayers()) {
                if (player.level().dimension().equals(MAYAK_DIM)
                        && player.isFallFlying()
                        && !player.isCreative()
                        && !player.isSpectator()) {
                    player.stopFallFlying();
                    sendElytraWarning(player);
                }

                if (isFullPlayer(player)) {
                    OUTSIDE_MAYAK_TICKS.remove(player.getUUID());
                    continue;
                }
                if (isInTestMode(player) && (player.isCreative() || player.isSpectator())) {
                    OUTSIDE_MAYAK_TICKS.remove(player.getUUID());
                    continue;
                }

                FoodData foodData = player.getFoodData();
                if (foodData.getFoodLevel() < 20) {
                    foodData.setFoodLevel(20);
                }
                if (foodData.getSaturationLevel() < 5.0F) {
                    foodData.setSaturation(5.0F);
                }
                if (player.getAirSupply() < player.getMaxAirSupply()) {
                    player.setAirSupply(player.getMaxAirSupply());
                }

                // Підтримуємо прихований ефект Втоми від копання (без іконки та частинок зілля)
                if (tickCount % 40 == 0) {
                    enforceGuestAdventureMode(player);
                    applyGuestFatigue(player);
                }

                // Періодичне нагадування Гостям із посиланням на анкету в Discord (кожні 5 хв)
                int reminderTicks = Math.max(60, accessConfig.guestReminderIntervalSeconds) * 20;
                if (tickCount > 0 && tickCount % reminderTicks == 0) {
                    sendGuestDiscordReminder(player);
                }

                if (tickCount % 10 == 0) {
                    pacifyMobsAroundGuest(player);
                }

                if (player.level().dimension().equals(MAYAK_DIM)) {
                    OUTSIDE_MAYAK_TICKS.remove(player.getUUID());
                } else {
                    int ticksOutside = OUTSIDE_MAYAK_TICKS.getOrDefault(player.getUUID(), 0) + 1;
                    if (ticksOutside == 1) {
                        player.sendSystemMessage(Component.literal(accessConfig.msgOutsideMayak)
                                .withColor(0xFF2A85));
                    }
                    if (ticksOutside >= Math.max(1, accessConfig.outsideMayakSeconds) * 20) {
                        OUTSIDE_MAYAK_TICKS.remove(player.getUUID());
                        teleportBackToMayak(player, server);
                    } else {
                        OUTSIDE_MAYAK_TICKS.put(player.getUUID(), ticksOutside);
                    }
                }
            }

            if (tickCount % 20 == 0) {
                MediaStreamTracker.tick(server, accessConfig, List.copyOf(MEDIA_WHITELIST));
            }
        });

        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) -> {
            for (String crCmd : new String[]{"creative", "креатив", "cr"}) {
                dispatcher.register(Commands.literal(crCmd)
                        .requires(LhtrkPerms.req(src -> src.getEntity() instanceof ServerPlayer sp
                                && (isConsoleOrOp(src) || isInTestMode(sp))))
                        .executes(ctx -> {
                            ServerPlayer player = ctx.getSource().getPlayerOrException();
                            boolean opDirect = isConsoleOrOp(ctx.getSource()) && !isInTestMode(player);
                            if (!opDirect && !isInTestMode(player)) {
                                player.sendSystemMessage(Component.literal("◇ Телепортація на Креатив доступна лише у тест-моді.").withColor(0xFF5555));
                                return 0;
                            }
                            if (accessConfig.creativeServerMode) {
                                player.sendSystemMessage(Component.literal("✎ Ти вже на Креативі! Повернутись на основу: ")
                                        .withColor(0xFFD166)
                                        .append(Component.literal("/основа").withColor(0x00F5D4)));
                                return 1;
                            }
                            if (!opDirect) {
                                if (!isFullPlayer(player)) {
                                    Component discordLink = Component.literal(accessConfig.msgDiscordLabel)
                                            .setStyle(Style.EMPTY
                                                    .withColor(0x00F5D4)
                                                    .withUnderlined(true)
                                                    .withClickEvent(new ClickEvent.OpenUrl(URI.create(accessConfig.discordUrl)))
                                                    .withHoverEvent(new HoverEvent.ShowText(Component.literal(accessConfig.msgDiscordHover)))
                                            );
                                    player.sendSystemMessage(Component.literal(accessConfig.msgCreativeNoAccess)
                                            .withColor(0xFF2A85)
                                            .append(discordLink));
                                    return 0;
                                }
                                if (shouldCheckPortalLevel(player)) {
                                    int minAdv = Math.max(0, accessConfig.creativeMinAdvancements);
                                    int doneAdv = getEffectiveAdvancementsCount(ctx.getSource().getServer(), player);
                                    boolean hasAdv = doneAdv >= minAdv;
                                    boolean hasZone = !accessConfig.creativeRequireZoneOrCoop
                                            || creativeZoneCheck == null
                                            || creativeZoneCheck.test(player);
                                    if (!hasAdv || !hasZone) {
                                        StringBuilder reason = new StringBuilder("◇ Для входу на Креатив потрібно:");
                                        if (!hasAdv) {
                                            reason.append("\n • щонайменше ").append(minAdv).append(" досягнень (у тебе: ").append(doneAdv).append("/").append(minAdv).append(")");
                                        }
                                        if (!hasZone) {
                                            reason.append("\n • мати зону на карті (/zone create) або бути в кооперативі (/coop)");
                                        }
                                        player.sendSystemMessage(Component.literal(reason.toString()).withColor(0xFF5555));
                                        return 0;
                                    }
                                }
                                long cooldownMs = Math.max(0, accessConfig.creativeDamageCooldownSeconds) * 1000L;
                                if (cooldownMs > 0) {
                                    long lastDmg = LAST_DAMAGE_MS.getOrDefault(player.getUUID(), 0L);
                                    long elapsed = System.currentTimeMillis() - lastDmg;
                                    if (lastDmg > 0L && elapsed < cooldownMs) {
                                        long remainSec = (cooldownMs - elapsed + 999L) / 1000L;
                                        String msg = accessConfig.msgCreativeCombatWait.replace("{sec}", String.valueOf(remainSec));
                                        player.sendSystemMessage(Component.literal(msg).withColor(0xFF5555));
                                        return 0;
                                    }
                                }
                            }
                            // Flush player's latest survival stats & advancements to Creative before switching
                            ProxyBridge.recordLocalAdvancements(player.getUUID(), (int) getDoneAdvancementsCount(ctx.getSource().getServer(), player));
                            ProxyBridge.recordLocalPlaytime(player.getUUID(), player.getStats().getValue(net.minecraft.stats.Stats.CUSTOM.get(net.minecraft.stats.Stats.PLAY_TIME)), false);
                            ProxyBridge.broadcastMetaSync(ctx.getSource().getServer(), false);
                            player.sendSystemMessage(Component.literal(accessConfig.msgCreativeTeleport).withColor(0xFFD166));
                            ProxyBridge.sendConnect(player, accessConfig.creativeTargetServer);
                            return 1;
                        }));
            }

            for (String svCmd : new String[]{"survival", "основа", "маяк", "hub", "виживання", "назад"}) {
                dispatcher.register(Commands.literal(svCmd)
                        .requires(LhtrkPerms.req(src -> accessConfig.creativeServerMode
                                || isConsoleOrOp(src)
                                || (src.getEntity() instanceof ServerPlayer sp && isInTestMode(sp))))
                        .executes(ctx -> {
                            ServerPlayer player = ctx.getSource().getPlayerOrException();
                            if (!accessConfig.creativeServerMode) {
                                player.sendSystemMessage(Component.literal("☀ Ти вже на основному сервері! Перейти на Креатив: ")
                                        .withColor(0x00F5D4)
                                        .append(Component.literal("/креатив").withColor(0xFFD166)));
                                return 1;
                            }
                            ProxyBridge.recordLocalPlaytime(player.getUUID(), player.getStats().getValue(net.minecraft.stats.Stats.CUSTOM.get(net.minecraft.stats.Stats.PLAY_TIME)), true);
                            ProxyBridge.broadcastMetaSync(ctx.getSource().getServer(), true);
                            player.sendSystemMessage(Component.literal(accessConfig.msgSurvivalTeleport).withColor(0x00F5D4));
                            ProxyBridge.sendConnect(player, accessConfig.survivalTargetServer);
                            return 1;
                        }));
            }

            dispatcher.register(Commands.literal("sub")
                    .requires(LhtrkPerms.req(LhtrkAccessMod::hasStaffAccess))
                    .then(Commands.argument("player", StringArgumentType.word())
                            .suggests((ctx, builder) -> LhtrkSuggest.suggest(
                                    ctx.getSource().getServer().getPlayerNames(), builder))
                            .executes(ctx -> {
                                String targetName = StringArgumentType.getString(ctx, "player");
                                MinecraftServer server = ctx.getSource().getServer();
                                ServerPlayer onlinePlayer = server.getPlayerList().getPlayerByName(targetName);

                                String uuidStr = onlinePlayer != null ? onlinePlayer.getUUID().toString() : "";
                                String exactName = onlinePlayer != null ? onlinePlayer.getName().getString() : targetName;
                                String adminName = ctx.getSource().getTextName();

                                if (addPlayerEntry(uuidStr, exactName, adminName)) {
                                    if (onlinePlayer != null) {
                                        onlinePlayer.addTag("subscriber");
                                        onlinePlayer.removeEffect(MobEffects.MINING_FATIGUE);
                                        if (onlinePlayer.gameMode.getGameModeForPlayer() == net.minecraft.world.level.GameType.ADVENTURE) {
                                            onlinePlayer.setGameMode(net.minecraft.world.level.GameType.SURVIVAL);
                                        }
                                        onlinePlayer.sendSystemMessage(Component.literal(accessConfig.msgSubGranted)
                                                .withColor(0x00F5D4));
                                        if (countDoneAdvancements(server, onlinePlayer) < Math.max(0, accessConfig.mayakMinAdvancements)) {
                                            teleportToOverworldSpawn(onlinePlayer, server);
                                        }
                                    }
                                    ctx.getSource().sendSuccess(() -> Component.literal("✦ ")
                                            .append(Component.literal(exactName).withColor(0x00F5D4))
                                            .append(" отримав доступ Гравця (додано у subscribers.json)."), true);
                                    broadcastAclSnapshot(server);
                                } else {
                                    ctx.getSource().sendFailure(Component.literal(exactName + " вже має доступ Гравця."));
                                }
                                return 1;
                            })));

            dispatcher.register(Commands.literal("unsub")
                    .requires(LhtrkPerms.req(LhtrkAccessMod::hasStaffAccess))
                    .then(Commands.argument("player", StringArgumentType.word())
                            .suggests((ctx, builder) -> {
                                List<String> names = new ArrayList<>();
                                PLAYERS_WHITELIST.forEach(s -> names.add(s.name));
                                MEDIA_WHITELIST.forEach(s -> names.add(s.name));
                                MODER_WHITELIST.forEach(s -> names.add(s.name));
                                return LhtrkSuggest.suggest(names, builder);
                            })
                            .executes(ctx -> {
                                String targetName = StringArgumentType.getString(ctx, "player");
                                MinecraftServer server = ctx.getSource().getServer();
                                ServerPlayer onlinePlayer = server.getPlayerList().getPlayerByName(targetName);
                                String uuid = onlinePlayer != null ? onlinePlayer.getUUID().toString() : "";

                                boolean callerIsAdmin = isConsoleOrOp(ctx.getSource());
                                boolean targetIsModer = isModerByIdOrName(uuid, targetName);
                                if (targetIsModer && !callerIsAdmin) {
                                    ctx.getSource().sendFailure(Component.literal("◇ Лише адмін (OP/консоль) може знімати статус Модера."));
                                    return 0;
                                }

                                boolean removedSub = removePlayerEntry(targetName, uuid);
                                boolean removedMedia = removeMediaEntry(targetName, uuid);
                                boolean removedModer = callerIsAdmin && removeModerEntry(targetName, uuid);
                                if (removedSub || removedMedia || removedModer) {
                                    if (onlinePlayer != null) {
                                        onlinePlayer.removeTag("subscriber");
                                        applyGuestFatigue(onlinePlayer);
                                        enforceGuestAdventureMode(onlinePlayer);
                                        pacifyMobsAroundGuest(onlinePlayer);
                                        server.getCommands().sendCommands(onlinePlayer);
                                        onlinePlayer.sendSystemMessage(Component.literal(accessConfig.msgUnsubRevoked)
                                                .withColor(0xFF2A85));
                                    }
                                    ctx.getSource().sendSuccess(() -> Component.literal("◇ ")
                                            .append(Component.literal(targetName).withColor(0xFF2A85))
                                            .append(" переведено на доступ Гостя (видалено зі subscribers.json/media.json)."), true);
                                    broadcastAclSnapshot(server);
                                } else {
                                    ctx.getSource().sendFailure(Component.literal(targetName + " не знайдено у списку Гравців чи Медіа."));
                                }
                                return 1;
                            })));

            var sublistNode = dispatcher.register(Commands.literal("sublist")
                    .requires(LhtrkPerms.req(LhtrkAccessMod::hasStaffAccess))
                    .executes(ctx -> {
                        if (PLAYERS_WHITELIST.isEmpty()) {
                            ctx.getSource().sendSuccess(() -> Component.literal("◇ Список Гравців (subscribers.json) порожній."), false);
                        } else {
                            String names = String.join(", ", PLAYERS_WHITELIST.stream().map(s -> s.name).toList());
                            ctx.getSource().sendSuccess(() -> Component.literal("✦ Гравці (" + PLAYERS_WHITELIST.size() + "): ")
                                    .append(Component.literal(names).withColor(0x00F5D4)), false);
                        }
                        return 1;
                    }));
            dispatcher.register(Commands.literal("sl")
                    .requires(LhtrkPerms.req(LhtrkAccessMod::hasStaffAccess))
                    .executes(sublistNode.getCommand()));

            var subreloadNode = dispatcher.register(Commands.literal("subreload")
                    .requires(LhtrkPerms.req(LhtrkAccessMod::hasStaffAccess))
                    .executes(ctx -> {
                        loadSubscribers();
                        loadMedia();
                        loadModer();
                        for (ServerPlayer online : ctx.getSource().getServer().getPlayerList().getPlayers()) {
                            if (isFullPlayer(online)) {
                                online.removeEffect(MobEffects.MINING_FATIGUE);
                            } else {
                                applyGuestFatigue(online);
                            }
                            ctx.getSource().getServer().getCommands().sendCommands(online);
                        }
                        ctx.getSource().sendSuccess(() -> Component.literal("✦ Списки subscribers.json (" + PLAYERS_WHITELIST.size() + ") та media.json (" + MEDIA_WHITELIST.size() + ") перезавантажено."), true);
                        return 1;
                    }));
            dispatcher.register(Commands.literal("sr")
                    .requires(LhtrkPerms.req(LhtrkAccessMod::hasStaffAccess))
                    .executes(subreloadNode.getCommand()));

            for (String cmd : new String[]{"media", "md"}) {
                dispatcher.register(Commands.literal(cmd)
                        .requires(LhtrkPerms.req(LhtrkAccessMod::hasStaffAccess))
                        .then(Commands.literal("link")
                                .then(Commands.argument("player", StringArgumentType.word())
                                        .suggests((ctx, builder) -> LhtrkSuggest.suggest(
                                                MEDIA_WHITELIST.stream().map(s -> s.name).toList(), builder))
                                        .then(Commands.argument("platform", StringArgumentType.word())
                                                .suggests((ctx, builder) -> LhtrkSuggest.suggest(List.of("twitch", "youtube"), builder))
                                                .then(Commands.argument("channel", StringArgumentType.greedyString())
                                                        .executes(ctx -> {
                                                            String targetName = StringArgumentType.getString(ctx, "player");
                                                            String platform = StringArgumentType.getString(ctx, "platform");
                                                            String channel = StringArgumentType.getString(ctx, "channel");
                                                            return handleMediaLink(ctx.getSource().getServer(), targetName, platform, channel, ctx.getSource()::sendSuccess, ctx.getSource()::sendFailure);
                                                        })))))
                        .then(Commands.literal("unlink")
                                .then(Commands.argument("player", StringArgumentType.word())
                                        .suggests((ctx, builder) -> LhtrkSuggest.suggest(
                                                MEDIA_WHITELIST.stream().map(s -> s.name).toList(), builder))
                                        .then(Commands.argument("platform", StringArgumentType.word())
                                                .suggests((ctx, builder) -> LhtrkSuggest.suggest(List.of("twitch", "youtube"), builder))
                                                .executes(ctx -> {
                                                    String targetName = StringArgumentType.getString(ctx, "player");
                                                    String platform = StringArgumentType.getString(ctx, "platform");
                                                    return handleMediaLink(ctx.getSource().getServer(), targetName, platform, "", ctx.getSource()::sendSuccess, ctx.getSource()::sendFailure);
                                                }))))
                        .then(Commands.argument("player", StringArgumentType.word())
                                .suggests((ctx, builder) -> LhtrkSuggest.suggest(
                                        ctx.getSource().getServer().getPlayerNames(), builder))
                                .executes(ctx -> {
                                    String targetName = StringArgumentType.getString(ctx, "player");
                                    MinecraftServer server = ctx.getSource().getServer();
                                    ServerPlayer onlinePlayer = server.getPlayerList().getPlayerByName(targetName);

                                    String uuidStr = onlinePlayer != null ? onlinePlayer.getUUID().toString() : "";
                                    String exactName = onlinePlayer != null ? onlinePlayer.getName().getString() : targetName;
                                    String adminName = ctx.getSource().getTextName();

                                    if (addMediaEntry(uuidStr, exactName, adminName)) {
                                        if (onlinePlayer != null) {
                                            onlinePlayer.removeEffect(MobEffects.MINING_FATIGUE);
                                            server.getCommands().sendCommands(onlinePlayer);
                                            onlinePlayer.sendSystemMessage(Component.literal(accessConfig.msgMediaGranted)
                                                    .withColor(0xC77DFF));
                                        }
                                        ctx.getSource().sendSuccess(() -> Component.literal("★ ")
                                                .append(Component.literal(exactName).withColor(0xC77DFF))
                                                .append(" отримав статус Медіа (додано у media.json)."), true);
                                    } else {
                                        ctx.getSource().sendFailure(Component.literal(exactName + " вже має статус Медіа."));
                                    }
                                    return 1;
                                })));
            }

            dispatcher.register(Commands.literal("stream")
                    .requires(LhtrkPerms.req(source -> source.getEntity() instanceof ServerPlayer sp && (isMedia(sp) || isConsoleOrOp(source))))
                    .then(Commands.literal("off")
                            .then(Commands.argument("platform", StringArgumentType.word())
                                    .suggests((ctx, builder) -> LhtrkSuggest.suggest(List.of("twitch", "youtube"), builder))
                                    .executes(ctx -> {
                                        ServerPlayer self = ctx.getSource().getPlayerOrException();
                                        String platform = StringArgumentType.getString(ctx, "platform");
                                        return handleMediaLink(ctx.getSource().getServer(), self.getName().getString(), platform, "", ctx.getSource()::sendSuccess, ctx.getSource()::sendFailure);
                                    })))
                    .then(Commands.argument("platform", StringArgumentType.word())
                            .suggests((ctx, builder) -> LhtrkSuggest.suggest(List.of("twitch", "youtube"), builder))
                            .then(Commands.argument("channel", StringArgumentType.greedyString())
                                    .executes(ctx -> {
                                        ServerPlayer self = ctx.getSource().getPlayerOrException();
                                        String platform = StringArgumentType.getString(ctx, "platform");
                                        String channel = StringArgumentType.getString(ctx, "channel");
                                        return handleMediaLink(ctx.getSource().getServer(), self.getName().getString(), platform, channel, ctx.getSource()::sendSuccess, ctx.getSource()::sendFailure);
                                    }))));

            for (String cmd : new String[]{"unmedia", "unmd"}) {
                dispatcher.register(Commands.literal(cmd)
                        .requires(LhtrkPerms.req(LhtrkAccessMod::hasStaffAccess))
                        .then(Commands.argument("player", StringArgumentType.word())
                                .suggests((ctx, builder) -> LhtrkSuggest.suggest(
                                        MEDIA_WHITELIST.stream().map(s -> s.name).toList(), builder))
                                .executes(ctx -> {
                                    String targetName = StringArgumentType.getString(ctx, "player");
                                    MinecraftServer server = ctx.getSource().getServer();
                                    ServerPlayer onlinePlayer = server.getPlayerList().getPlayerByName(targetName);

                                    if (removeMediaEntry(targetName, onlinePlayer != null ? onlinePlayer.getUUID().toString() : "")) {
                                        if (onlinePlayer != null) {
                                            if (!isFullPlayer(onlinePlayer)) {
                                                applyGuestFatigue(onlinePlayer);
                                                enforceGuestAdventureMode(onlinePlayer);
                                        pacifyMobsAroundGuest(onlinePlayer);
                                            }
                                            server.getCommands().sendCommands(onlinePlayer);
                                            onlinePlayer.sendSystemMessage(Component.literal(accessConfig.msgMediaRevoked)
                                                    .withColor(0xFF2A85));
                                        }
                                        ctx.getSource().sendSuccess(() -> Component.literal("◇ ")
                                                .append(Component.literal(targetName).withColor(0xFF2A85))
                                                .append(" втратив статус Медіа (видалено з media.json)."), true);
                                    } else {
                                        ctx.getSource().sendFailure(Component.literal(targetName + " не знайдено у списку Медіа."));
                                    }
                                    return 1;
                                })));
            }

            var medialistNode = dispatcher.register(Commands.literal("medialist")
                    .requires(LhtrkPerms.req(LhtrkAccessMod::hasStaffAccess))
                    .executes(ctx -> {
                        if (MEDIA_WHITELIST.isEmpty()) {
                            ctx.getSource().sendSuccess(() -> Component.literal("◇ Список Медіа (media.json) порожній."), false);
                        } else {
                            String names = String.join(", ", MEDIA_WHITELIST.stream().map(s -> {
                                List<String> tags = new ArrayList<>();
                                if (s.twitch != null && !s.twitch.isEmpty()) tags.add("TTV:" + s.twitch);
                                if (s.youtube != null && !s.youtube.isEmpty()) tags.add("YT:" + s.youtube);
                                return tags.isEmpty() ? s.name : (s.name + " [" + String.join(", ", tags) + "]");
                            }).toList());
                            ctx.getSource().sendSuccess(() -> Component.literal("★ Медіа (" + MEDIA_WHITELIST.size() + "): ")
                                    .append(Component.literal(names).withColor(0xC77DFF)), false);
                        }
                        return 1;
                    }));
            dispatcher.register(Commands.literal("ml")
                    .requires(LhtrkPerms.req(LhtrkAccessMod::hasStaffAccess))
                    .executes(medialistNode.getCommand()));

            dispatcher.register(Commands.literal("stuck")
                    .executes(ctx -> {
                        ServerPlayer player = ctx.getSource().getPlayerOrException();
                        boolean isOpCaller = isConsoleOrOp(ctx.getSource());
                        if (isFullPlayer(player) && !isOpCaller) {
                            ctx.getSource().sendFailure(Component.literal("◇ Команда /stuck доступна лише Гостям."));
                            return 0;
                        }

                        if (!isOpCaller) {
                            long now = System.currentTimeMillis();
                            long lastUsed = STUCK_COOLDOWNS.getOrDefault(player.getUUID(), 0L);
                            long cooldownMs = Math.max(0, accessConfig.stuckCooldownSeconds) * 1000L;
                            if (now - lastUsed < cooldownMs) {
                                long totalSecLeft = (cooldownMs - (now - lastUsed)) / 1000L + 1;
                                long minLeft = totalSecLeft / 60;
                                long secLeft = totalSecLeft % 60;
                                ctx.getSource().sendFailure(Component.literal("◇ Зачекай ще " + minLeft + " хв " + secLeft + " сек перед повторним використанням /stuck."));
                                return 0;
                            }
                            STUCK_COOLDOWNS.put(player.getUUID(), now);
                        }

                        MinecraftServer server = player.level().getServer();
                        if (server != null) {
                            ServerLevel mayakLevel = server.getLevel(MAYAK_DIM);
                            if (mayakLevel != null) {
                                player.teleportTo(
                                        mayakLevel,
                                        getMayakSpawnX(),
                                        getMayakSpawnY(),
                                        getMayakSpawnZ(),
                                        Set.of(),
                                        player.getYRot(),
                                        player.getXRot(),
                                        true
                                );
                                player.sendSystemMessage(Component.literal(accessConfig.msgStuckSuccess)
                                        .withColor(0x00F5D4));
                            }
                        }
                        return 1;
                    }));

            for (String cmd : new String[]{"moder", "mod"}) {
                dispatcher.register(Commands.literal(cmd)
                        .requires(LhtrkPerms.req(LhtrkAccessMod::isConsoleOrOp))
                        .then(Commands.argument("player", StringArgumentType.word())
                                .suggests((ctx, builder) -> LhtrkSuggest.suggest(
                                        ctx.getSource().getServer().getPlayerNames(), builder))
                                .executes(ctx -> {
                                    String targetName = StringArgumentType.getString(ctx, "player");
                                    MinecraftServer server = ctx.getSource().getServer();
                                    ServerPlayer onlinePlayer = server.getPlayerList().getPlayerByName(targetName);

                                    String uuidStr = onlinePlayer != null ? onlinePlayer.getUUID().toString() : "";
                                    String exactName = onlinePlayer != null ? onlinePlayer.getName().getString() : targetName;
                                    String adminName = ctx.getSource().getTextName();

                                    if (addModerEntry(uuidStr, exactName, adminName)) {
                                        if (onlinePlayer != null) {
                                            onlinePlayer.removeEffect(MobEffects.MINING_FATIGUE);
                                            server.getCommands().sendCommands(onlinePlayer);
                                            onlinePlayer.sendSystemMessage(Component.literal(accessConfig.msgModerGranted)
                                                    .withColor(0xFF5555));
                                        }
                                        ctx.getSource().sendSuccess(() -> Component.literal("❖ ")
                                                .append(Component.literal(exactName).withColor(0xFF5555))
                                                .append(" отримав статус Модера (додано у moder.json)."), true);
                                    } else {
                                        ctx.getSource().sendFailure(Component.literal(exactName + " вже має статус Модера."));
                                    }
                                    return 1;
                                })));
            }

            for (String cmd : new String[]{"unmoder", "unmod"}) {
                dispatcher.register(Commands.literal(cmd)
                        .requires(LhtrkPerms.req(LhtrkAccessMod::isConsoleOrOp))
                        .then(Commands.argument("player", StringArgumentType.word())
                                .suggests((ctx, builder) -> LhtrkSuggest.suggest(
                                        MODER_WHITELIST.stream().map(s -> s.name).toList(), builder))
                                .executes(ctx -> {
                                    String targetName = StringArgumentType.getString(ctx, "player");
                                    MinecraftServer server = ctx.getSource().getServer();
                                    ServerPlayer onlinePlayer = server.getPlayerList().getPlayerByName(targetName);

                                    if (removeModerEntry(targetName, onlinePlayer != null ? onlinePlayer.getUUID().toString() : "")) {
                                        if (onlinePlayer != null) {
                                            if (!isFullPlayer(onlinePlayer)) {
                                                applyGuestFatigue(onlinePlayer);
                                                enforceGuestAdventureMode(onlinePlayer);
                                        pacifyMobsAroundGuest(onlinePlayer);
                                            }
                                            server.getCommands().sendCommands(onlinePlayer);
                                            onlinePlayer.sendSystemMessage(Component.literal(accessConfig.msgModerRevoked)
                                                    .withColor(0xFF2A85));
                                        }
                                        ctx.getSource().sendSuccess(() -> Component.literal("◇ ")
                                                .append(Component.literal(targetName).withColor(0xFF2A85))
                                                .append(" втратив статус Модера (видалено з moder.json)."), true);
                                    } else {
                                        ctx.getSource().sendFailure(Component.literal(targetName + " не знайдено у списку Модерів."));
                                    }
                                    return 1;
                                })));
            }

            var moderlistNode = dispatcher.register(Commands.literal("moderlist")
                    .requires(LhtrkPerms.req(LhtrkAccessMod::isConsoleOrOp))
                    .executes(ctx -> {
                        if (MODER_WHITELIST.isEmpty()) {
                            ctx.getSource().sendSuccess(() -> Component.literal("◇ Список Модерів (moder.json) порожній."), false);
                        } else {
                            String names = String.join(", ", MODER_WHITELIST.stream().map(s -> s.name).toList());
                            ctx.getSource().sendSuccess(() -> Component.literal("❖ Модери (" + MODER_WHITELIST.size() + "): ")
                                    .append(Component.literal(names).withColor(0xFF5555)), false);
                        }
                        return 1;
                    }));
            dispatcher.register(Commands.literal("modlist")
                    .requires(LhtrkPerms.req(LhtrkAccessMod::isConsoleOrOp))
                    .executes(moderlistNode.getCommand()));

            dispatcher.register(Commands.literal("k")
                    .requires(LhtrkPerms.req(LhtrkAccessMod::hasStaffAccess))
                    .then(Commands.argument("target", EntityArgument.player())
                            .executes(ctx -> {
                                ServerPlayer target = EntityArgument.getPlayer(ctx, "target");
                                FORCE_KILL_BYPASS.add(target.getUUID());
                                try {
                                    target.getAbilities().invulnerable = false;
                                    target.onUpdateAbilities();
                                    target.setHealth(0.0F);
                                    target.kill(target.level());
                                } finally {
                                    FORCE_KILL_BYPASS.remove(target.getUUID());
                                }
                                ctx.getSource().sendSuccess(() -> Component.literal("☠ ")
                                        .append(Component.literal(target.getName().getString()).withColor(0xFF2A85))
                                        .append(" було вбито."), true);
                                return 1;
                            })));
        });

        LOGGER.info("Модуль LHTRK sndct Access завантажено!");
    }

    private static void applyGuestFatigue(ServerPlayer player) {
        player.addEffect(new MobEffectInstance(
                MobEffects.MINING_FATIGUE,
                100, // 5 секунд (оновлюється кожні 2 сек, тому ніколи не блимає)
                4,   // Рівень V — повністю зупиняє анімацію ламання блоків
                true,  // ambient
                false, // visible (без бульбашок зілля навколо гравця)
                false  // showIcon (без іконки в HUD та інвентарі)
        ));
    }

    private static void spawnBlockDenyEffect(ServerPlayer player, BlockPos pos) {
        long now = System.currentTimeMillis();
        long lastEffect = EFFECT_COOLDOWNS.getOrDefault(player.getUUID(), 0L);
        if (now - lastEffect < 350L) {
            return;
        }
        EFFECT_COOLDOWNS.put(player.getUUID(), now);

        ServerLevel level = player.level();
        double cx = pos.getX() + 0.5;
        double cy = pos.getY() + 0.5;
        double cz = pos.getZ() + 0.5;

        level.sendParticles(player, DENY_DUST, true, false, cx, cy, cz, 14, 0.38, 0.38, 0.38, 0.02);
        level.sendParticles(player, ParticleTypes.SMOKE, true, false, cx, cy, cz, 5, 0.3, 0.3, 0.3, 0.01);

        player.connection.send(new ClientboundSoundPacket(
                SoundEvents.NOTE_BLOCK_BASS,
                SoundSource.BLOCKS,
                cx, cy, cz,
                0.7F, 0.55F,
                level.getRandom().nextLong()
        ));
    }

    public static boolean isFullPlayer(ServerPlayer player) {
        if (player == null) return false;
        String sim = getSimulatedRole(player);
        if (!"none".equals(sim)) {
            return !"guest".equals(sim);
        }
        return isOp(player.level().getServer(), player)
                || isSubscriber(player)
                || isMedia(player)
                || isModer(player);
    }

    public static boolean isSubscriber(ServerPlayer player) {
        if (player == null) return false;
        String sim = getSimulatedRole(player);
        if (!"none".equals(sim)) return "sub".equals(sim);
        return matchesFast(SUB_UUIDS, SUB_UNBOUND_NAMES, player);
    }

    public static boolean isMedia(ServerPlayer player) {
        if (player == null) return false;
        String sim = getSimulatedRole(player);
        if (!"none".equals(sim)) return "media".equals(sim);
        return matchesFast(MEDIA_UUIDS, MEDIA_UNBOUND_NAMES, player);
    }

    public static boolean isModer(ServerPlayer player) {
        if (player == null) return false;
        String sim = getSimulatedRole(player);
        if (!"none".equals(sim)) return "moder".equals(sim);
        return matchesFast(MODER_UUIDS, MODER_UNBOUND_NAMES, player);
    }

    private static boolean matchesFast(Set<UUID> uuids, Set<String> unboundNames, ServerPlayer player) {
        if (player == null) return false;
        if (uuids.contains(player.getUUID())) return true;
        return !unboundNames.isEmpty() && unboundNames.contains(player.getName().getString().toLowerCase(java.util.Locale.ROOT));
    }

    public static boolean isConsoleOrOp(CommandSourceStack source) {
        return LhtrkPerms.isConsoleOrOp(source);
    }

    public static boolean isOp(MinecraftServer server, ServerPlayer player) {
        return LhtrkPerms.isOp(server, player);
    }

    public static boolean hasStaffAccess(CommandSourceStack source) {
        if (isConsoleOrOp(source)) return true;
        return source != null && source.getEntity() instanceof ServerPlayer sp && isModer(sp);
    }

    private static synchronized boolean isModerByIdOrName(String uuid, String name) {
        return matchesListById(MODER_WHITELIST, uuid, name);
    }

    public static synchronized List<String> getAllWhitelistedNames() {
        Map<String, String> unique = new java.util.LinkedHashMap<>();
        for (List<SubscriberEntry> list : List.of(PLAYERS_WHITELIST, MEDIA_WHITELIST, MODER_WHITELIST)) {
            for (SubscriberEntry entry : list) {
                if (entry != null && entry.name != null && !entry.name.isBlank()) {
                    unique.putIfAbsent(entry.name.toLowerCase(java.util.Locale.ROOT), entry.name);
                }
            }
        }
        return new ArrayList<>(unique.values());
    }

    public static synchronized SubscriberEntry findWhitelistedByName(String name) {
        if (name == null || name.isBlank()) return null;
        for (List<SubscriberEntry> list : List.of(MODER_WHITELIST, MEDIA_WHITELIST, PLAYERS_WHITELIST)) {
            for (SubscriberEntry entry : list) {
                if (entry != null && entry.name != null && entry.name.equalsIgnoreCase(name)) {
                    return entry;
                }
            }
        }
        return null;
    }

    public static synchronized String getRoleForUuidOrName(UUID uuid, String name) {
        String u = uuid != null ? uuid.toString() : "";
        if (matchesListById(MODER_WHITELIST, u, name)) return "moder";
        if (matchesListById(MEDIA_WHITELIST, u, name)) return "media";
        if (matchesListById(PLAYERS_WHITELIST, u, name)) return "player";
        return "guest";
    }

    private static boolean matchesListById(List<SubscriberEntry> list, String uuid, String name) {
        for (SubscriberEntry entry : list) {
            if (entry == null) continue;
            boolean hasBoundUuid = entry.uuid != null && !entry.uuid.isEmpty();
            if (hasBoundUuid) {
                if (uuid != null && !uuid.isEmpty() && uuid.equalsIgnoreCase(entry.uuid)) {
                    return true;
                }
            } else if (name != null && entry.name != null && name.equalsIgnoreCase(entry.name)) {
                return true;
            }
        }
        return false;
    }

    private static synchronized void rebuildRoleIndex() {
        Set<UUID> subU = new HashSet<>(), medU = new HashSet<>(), modU = new HashSet<>();
        Set<String> subN = new HashSet<>(), medN = new HashSet<>(), modN = new HashSet<>();
        indexList(PLAYERS_WHITELIST, subU, subN);
        indexList(MEDIA_WHITELIST, medU, medN);
        indexList(MODER_WHITELIST, modU, modN);
        SUB_UUIDS = Set.copyOf(subU);
        SUB_UNBOUND_NAMES = Set.copyOf(subN);
        MEDIA_UUIDS = Set.copyOf(medU);
        MEDIA_UNBOUND_NAMES = Set.copyOf(medN);
        MODER_UUIDS = Set.copyOf(modU);
        MODER_UNBOUND_NAMES = Set.copyOf(modN);
    }

    private static void indexList(List<SubscriberEntry> list, Set<UUID> uuids, Set<String> unboundNames) {
        for (SubscriberEntry e : list) {
            if (e == null) continue;
            if (e.uuid != null && !e.uuid.isEmpty()) {
                try {
                    uuids.add(UUID.fromString(e.uuid));
                    continue;
                } catch (IllegalArgumentException ignored) {
                }
            }
            if (e.name != null && !e.name.isBlank()) {
                unboundNames.add(e.name.toLowerCase(java.util.Locale.ROOT));
            }
        }
    }

    private static void pacifyMobsAroundGuest(ServerPlayer guest) {
        double mobRadius = accessConfig.mobPacifyRadius;
        double creeperDistSq = accessConfig.creeperPacifyRadius * accessConfig.creeperPacifyRadius;
        for (Mob mob : guest.level().getEntitiesOfClass(Mob.class, guest.getBoundingBox().inflate(mobRadius))) {
            if (mob.getTarget() == guest || mob.getLastHurtByMob() == guest) {
                mob.setTarget(null);
                mob.setLastHurtByMob(null);
                mob.setLastHurtMob(null);
                mob.setAggressive(false);
                mob.getNavigation().stop();
            }

            var brain = mob.getBrain();
            if (brain.hasMemoryValue(MemoryModuleType.ATTACK_TARGET)) {
                var memTarget = brain.getMemory(MemoryModuleType.ATTACK_TARGET);
                if (memTarget.isPresent() && memTarget.get() == guest) {
                    brain.eraseMemory(MemoryModuleType.ATTACK_TARGET);
                    mob.setAggressive(false);
                    mob.getNavigation().stop();
                }
            }

            if (mob instanceof Creeper creeper && creeper.getSwellDir() > 0 && creeper.distanceToSqr(guest) <= creeperDistSq) {
                if (creeper.getTarget() == null || creeper.getTarget() == guest) {
                    creeper.setTarget(null);
                    creeper.setSwellDir(-1);
                }
            }
        }
    }

    private static synchronized void loadSubscribers() {
        if (subscribersFilePath == null) return;
        PLAYERS_WHITELIST.clear();
        if (!Files.exists(subscribersFilePath)) {
            saveSubscribers();
            return;
        }
        try (Reader reader = Files.newBufferedReader(subscribersFilePath, StandardCharsets.UTF_8)) {
            Type listType = new TypeToken<List<SubscriberEntry>>() {}.getType();
            List<SubscriberEntry> loaded = GSON.fromJson(reader, listType);
            if (loaded != null) {
                PLAYERS_WHITELIST.addAll(loaded);
            }
        } catch (IOException | JsonParseException e) {
            LOGGER.error("Помилка читання subscribers.json", e);
        }
        rebuildRoleIndex();
    }

    private static synchronized void saveSubscribers() {
        writeJsonAtomic(subscribersFilePath, PLAYERS_WHITELIST, "subscribers.json");
    }

    private static synchronized boolean addPlayerEntry(String uuid, String name, String source) {
        for (SubscriberEntry entry : PLAYERS_WHITELIST) {
            if ((!uuid.isEmpty() && uuid.equalsIgnoreCase(entry.uuid)) || name.equalsIgnoreCase(entry.name)) {
                return false;
            }
        }
        String created = ZonedDateTime.now().format(DATE_FORMAT);
        PLAYERS_WHITELIST.add(new SubscriberEntry(uuid, name, created, source));
        saveSubscribers();
        rebuildRoleIndex();
        return true;
    }

    private static synchronized boolean removePlayerEntry(String name, String uuid) {
        boolean removed = PLAYERS_WHITELIST.removeIf(entry ->
                entry.name.equalsIgnoreCase(name) || (!uuid.isEmpty() && uuid.equalsIgnoreCase(entry.uuid))
        );
        if (removed) {
            saveSubscribers();
            rebuildRoleIndex();
        }
        return removed;
    }

    private static synchronized void updateUuidAndNameOnJoin(ServerPlayer player) {
        boolean any = false;
        if (syncListOnJoin(PLAYERS_WHITELIST, player)) {
            saveSubscribers();
            any = true;
        }
        if (syncListOnJoin(MEDIA_WHITELIST, player)) {
            saveMedia();
            any = true;
        }
        if (syncListOnJoin(MODER_WHITELIST, player)) {
            saveModer();
            any = true;
        }
        if (any) {
            rebuildRoleIndex();
        }
    }

    private static boolean syncListOnJoin(List<SubscriberEntry> list, ServerPlayer player) {
        String uuid = player.getUUID().toString();
        String name = player.getName().getString();
        boolean changed = false;
        for (SubscriberEntry entry : list) {
            if (entry == null) continue;
            boolean hasBoundUuid = entry.uuid != null && !entry.uuid.isEmpty();
            if (hasBoundUuid) {
                // Bound entry: match STRICTLY by UUID (never hijack another player's UUID on name change!)
                if (uuid.equalsIgnoreCase(entry.uuid) && !name.equals(entry.name)) {
                    entry.name = name;
                    changed = true;
                }
            } else if (entry.name != null && name.equalsIgnoreCase(entry.name)) {
                // Unbound offline entry: bind UUID once on first join
                entry.uuid = uuid;
                entry.name = name;
                changed = true;
            }
        }
        return changed;
    }

    private static synchronized SubscriberEntry getMediaEntry(ServerPlayer player) {
        String uuid = player.getUUID().toString();
        String name = player.getName().getString();
        for (SubscriberEntry entry : MEDIA_WHITELIST) {
            if (entry == null) continue;
            boolean hasBoundUuid = entry.uuid != null && !entry.uuid.isEmpty();
            if ((hasBoundUuid && uuid.equalsIgnoreCase(entry.uuid)) || (!hasBoundUuid && name.equalsIgnoreCase(entry.name))) {
                return entry;
            }
        }
        return null;
    }

    private static synchronized int handleMediaLink(MinecraftServer server, String targetName, String platform, String rawChannel,
                                                      java.util.function.BiConsumer<java.util.function.Supplier<Component>, Boolean> ok,
                                                      java.util.function.Consumer<Component> err) {
        String plat = platform.toLowerCase();
        if (!plat.equals("twitch") && !plat.equals("youtube")) {
            err.accept(Component.literal("◇ Платформа має бути twitch або youtube."));
            return 0;
        }
        ServerPlayer onlinePlayer = server.getPlayerList().getPlayerByName(targetName);
        String uuid = onlinePlayer != null ? onlinePlayer.getUUID().toString() : "";
        SubscriberEntry target = null;
        for (SubscriberEntry entry : MEDIA_WHITELIST) {
            if (entry.name.equalsIgnoreCase(targetName) || (!uuid.isEmpty() && uuid.equalsIgnoreCase(entry.uuid))) {
                target = entry;
                break;
            }
        }
        if (target == null && onlinePlayer != null && isOp(server, onlinePlayer)) {
            addMediaEntry(onlinePlayer.getUUID().toString(), onlinePlayer.getName().getString(), "op-stream");
            for (SubscriberEntry entry : MEDIA_WHITELIST) {
                if (entry.name.equalsIgnoreCase(targetName) || (!uuid.isEmpty() && uuid.equalsIgnoreCase(entry.uuid))) {
                    target = entry;
                    break;
                }
            }
        }
        if (target == null) {
            err.accept(Component.literal("◇ Гравця '" + targetName + "' не знайдено у списку Медіа."));
            return 0;
        }
        if (plat.equals("twitch")) {
            String normalized = MediaStreamTracker.normalizeTwitch(rawChannel);
            if (!rawChannel.trim().isEmpty() && normalized.isEmpty()) {
                err.accept(Component.literal("◇ Некоректний Twitch-канал (дозволені латинські літери, цифри та _)."));
                return 0;
            }
            target.twitch = normalized;
        } else {
            String normalized = MediaStreamTracker.normalizeYouTube(rawChannel);
            if (!rawChannel.trim().isEmpty() && normalized.isEmpty()) {
                err.accept(Component.literal("◇ Некоректний YouTube-канал (формат: @handle або UC...)."));
                return 0;
            }
            target.youtube = normalized;
        }
        saveMedia();

        String resolvedName = target.name;
        String val = plat.equals("twitch") ? target.twitch : target.youtube;
        String displayPlat = plat.equals("twitch") ? "Twitch" : "YouTube";
        if (val.isEmpty()) {
            ok.accept(() -> Component.literal("◇ Прив'язку " + displayPlat + " для " + resolvedName + " знято.").withColor(0xFF2A85), true);
        } else {
            ok.accept(() -> Component.literal("★ Для " + resolvedName + " прив'язано " + displayPlat + ": " + val).withColor(0xC77DFF), true);
            if (onlinePlayer != null) {
                MediaStreamTracker.checkOnJoin(server, onlinePlayer, accessConfig, target);
            }
        }
        return 1;
    }

    private static synchronized void loadModer() {
        loadWhitelist(moderFilePath, MODER_WHITELIST, "moder.json");
        rebuildRoleIndex();
    }

    private static synchronized void saveModer() {
        saveWhitelist(moderFilePath, MODER_WHITELIST, "moder.json");
    }

    private static synchronized boolean addModerEntry(String uuid, String name, String source) {
        for (SubscriberEntry entry : MODER_WHITELIST) {
            if ((!uuid.isEmpty() && uuid.equalsIgnoreCase(entry.uuid)) || name.equalsIgnoreCase(entry.name)) {
                return false;
            }
        }
        MODER_WHITELIST.add(new SubscriberEntry(uuid, name, ZonedDateTime.now().format(DATE_FORMAT), source));
        saveModer();
        rebuildRoleIndex();
        return true;
    }

    private static synchronized boolean removeModerEntry(String name, String uuid) {
        boolean removed = MODER_WHITELIST.removeIf(entry ->
                entry.name.equalsIgnoreCase(name) || (!uuid.isEmpty() && uuid.equalsIgnoreCase(entry.uuid))
        );
        if (removed) {
            saveModer();
            rebuildRoleIndex();
        }
        return removed;
    }

    private static synchronized void loadMedia() {
        loadWhitelist(mediaFilePath, MEDIA_WHITELIST, "media.json");
        rebuildRoleIndex();
    }

    private static synchronized void saveMedia() {
        saveWhitelist(mediaFilePath, MEDIA_WHITELIST, "media.json");
    }

    private static synchronized boolean addMediaEntry(String uuid, String name, String source) {
        for (SubscriberEntry entry : MEDIA_WHITELIST) {
            if ((!uuid.isEmpty() && uuid.equalsIgnoreCase(entry.uuid)) || name.equalsIgnoreCase(entry.name)) {
                return false;
            }
        }
        MEDIA_WHITELIST.add(new SubscriberEntry(uuid, name, ZonedDateTime.now().format(DATE_FORMAT), source));
        saveMedia();
        rebuildRoleIndex();
        return true;
    }

    private static synchronized boolean removeMediaEntry(String name, String uuid) {
        boolean removed = MEDIA_WHITELIST.removeIf(entry ->
                entry.name.equalsIgnoreCase(name) || (!uuid.isEmpty() && uuid.equalsIgnoreCase(entry.uuid))
        );
        if (removed) {
            saveMedia();
            rebuildRoleIndex();
        }
        return removed;
    }

    private static void loadWhitelist(Path path, List<SubscriberEntry> target, String label) {
        if (path == null) return;
        target.clear();
        if (!Files.exists(path)) {
            saveWhitelist(path, target, label);
            return;
        }
        try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            Type listType = new TypeToken<List<SubscriberEntry>>() {}.getType();
            List<SubscriberEntry> loaded = GSON.fromJson(reader, listType);
            if (loaded != null) {
                target.addAll(loaded);
            }
        } catch (IOException | JsonParseException e) {
            LOGGER.error("Помилка читання " + label, e);
        }
    }

    private static void saveWhitelist(Path path, List<SubscriberEntry> list, String label) {
        writeJsonAtomic(path, list, label);
    }

    private static int countDoneAdvancements(MinecraftServer server, ServerPlayer player) {
        return getDoneAdvancementsCount(server, player);
    }

    /**
     * Returns the count of completed display advancements for {@code player}, using a 15-second
     * per-UUID cache to avoid scanning the full advancement registry repeatedly.
     */
    public static int getDoneAdvancementsCount(MinecraftServer server, ServerPlayer player) {
        if (server == null || player == null) return 0;
        UUID uuid = player.getUUID();
        long now = System.currentTimeMillis();
        CachedAdvancements cached = ADVANCEMENT_COUNT_CACHE.get(uuid);
        if (cached != null && now - cached.timestampMs() < ADVANCEMENT_CACHE_TTL_MS) {
            return cached.count();
        }
        int done = 0;
        for (AdvancementHolder holder : server.getAdvancements().getAllAdvancements()) {
            if (holder.value().display().isPresent() && player.getAdvancements().getOrStartProgress(holder).isDone()) {
                done++;
            }
        }
        ADVANCEMENT_COUNT_CACHE.put(uuid, new CachedAdvancements(done, now));
        return done;
    }

    /**
     * Event-only enforcement of {@code mayakMinAdvancements} (default 100) for non-staff full
     * players entering or spawning on {@link #MAYAK_DIM}.
     *
     * <p>Invariant: before teleporting a player out of Mayak, any cached count below the threshold
     * is invalidated and recomputed live so a player who just unlocked their 100th advancement is
     * never falsely kicked.
     */
    private static boolean enforceMayakMinAdvancements(ServerPlayer player, MinecraftServer server) {
        if (player == null || server == null || accessConfig.creativeServerMode) return false;
        if (!shouldCheckPortalLevel(player)) return false;
        int minAdv = Math.max(0, accessConfig.mayakMinAdvancements);
        if (minAdv <= 0) return false;
        if (!player.level().dimension().equals(MAYAK_DIM)) return false;
        if (!isFullPlayer(player)) return false;
        if (isModer(player) || player.isCreative() || player.isSpectator()) return false;
        int done = getEffectiveAdvancementsCount(server, player);
        if (done < minAdv && !isInTestMode(player)) {
            // Invalidate stale cache before kicking so freshly earned advancements are respected.
            ADVANCEMENT_COUNT_CACHE.remove(player.getUUID());
            done = getEffectiveAdvancementsCount(server, player);
        }
        if (done >= minAdv) return false;
        teleportToOverworldSpawn(player, server);
        String msg = accessConfig.msgMayakAdvancementsRequired
                .replace("{required}", String.valueOf(minAdv))
                .replace("{current}", String.valueOf(done));
        player.sendSystemMessage(Component.literal(msg).withColor(0xFF2A85));
        return true;
    }

    private static void teleportToOverworldSpawn(ServerPlayer player, MinecraftServer server) {
        ServerLevel ow = server.getLevel(Level.OVERWORLD);
        if (ow != null) {
            var pos = ow.getLevelData().getRespawnData().pos();
            player.teleportTo(ow, pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5, Set.of(), player.getYRot(), player.getXRot(), true);
        }
    }

    private static void teleportBackToMayak(ServerPlayer player, MinecraftServer server) {
        ServerLevel mayakLevel = server.getLevel(MAYAK_DIM);
        if (mayakLevel != null) {
            player.teleportTo(mayakLevel, getMayakSpawnX(), getMayakSpawnY(), getMayakSpawnZ(), Set.of(), player.getYRot(), player.getXRot(), true);
            sendGuestWarning(player);
        }
    }

    public static synchronized double getMayakSpawnX() {
        return mayakSpawnConfig.x;
    }

    public static synchronized double getMayakSpawnY() {
        return mayakSpawnConfig.y;
    }

    public static synchronized double getMayakSpawnZ() {
        return mayakSpawnConfig.z;
    }

    public static synchronized void setMayakSpawn(double x, double y, double z) {
        mayakSpawnConfig = new MayakSpawnConfig(x, y, z);
        saveMayakSpawn();
    }

    private static synchronized void loadMayakSpawn() {
        if (mayakSpawnConfigPath == null) return;
        if (!Files.exists(mayakSpawnConfigPath)) {
            saveMayakSpawn();
            return;
        }
        try (Reader reader = Files.newBufferedReader(mayakSpawnConfigPath, StandardCharsets.UTF_8)) {
            MayakSpawnConfig loaded = GSON.fromJson(reader, MayakSpawnConfig.class);
            if (loaded != null) {
                mayakSpawnConfig = loaded;
            }
        } catch (IOException | JsonParseException e) {
            LOGGER.error("Помилка читання config/lhtrk_mayak.json", e);
        }
    }

    private static synchronized void saveMayakSpawn() {
        writeJsonAtomic(mayakSpawnConfigPath, mayakSpawnConfig, "config/lhtrk_mayak.json");
    }

    public static void sendElytraWarning(ServerPlayer player) {
        long now = System.currentTimeMillis();
        long lastSent = ELYTRA_COOLDOWNS.getOrDefault(player.getUUID(), 0L);
        if (now - lastSent < 2000L) {
            return;
        }
        ELYTRA_COOLDOWNS.put(player.getUUID(), now);
        ActionBarBus.set(player, ActionBarBus.CH_ALERT, ActionBarBus.PRIO_ALERT,
                Component.literal(accessConfig.msgElytraDenied).withColor(0xFF2A85), 3_000L);
        player.connection.send(new ClientboundSoundPacket(
                SoundEvents.NOTE_BLOCK_BASS,
                SoundSource.BLOCKS,
                player.getX(), player.getY(), player.getZ(),
                0.7F, 0.5F,
                player.level().getRandom().nextLong()
        ));
    }

    private static void enforceGuestAdventureMode(ServerPlayer player) {
        if (player == null || accessConfig.creativeServerMode) return;
        if (player.gameMode.getGameModeForPlayer() == net.minecraft.world.level.GameType.SURVIVAL) {
            player.setGameMode(net.minecraft.world.level.GameType.ADVENTURE);
        }
    }

    private static void unlockRootAdvancementsForGuest(MinecraftServer server, ServerPlayer player) {
        if (server == null || player == null) return;
        for (net.minecraft.advancements.AdvancementHolder holder : server.getAdvancements().getAllAdvancements()) {
            if (holder.value().parent().isEmpty() && holder.value().display().isPresent()) {
                var progress = player.getAdvancements().getOrStartProgress(holder);
                if (!progress.isDone()) {
                    for (String criterion : progress.getRemainingCriteria()) {
                        player.getAdvancements().award(holder, criterion);
                    }
                }
            }
        }
    }

    private static void sendGuestDiscordReminder(ServerPlayer player) {
        if (player == null) return;
        String url = (accessConfig.discordUrl != null && !accessConfig.discordUrl.isBlank())
                ? accessConfig.discordUrl
                : "https://discord.gg/gxEgpubfqa";
        String prefix = accessConfig.msgGuestReminderPrefix != null
                ? accessConfig.msgGuestReminderPrefix
                : "◇ Ти зараз у режимі Гостя. Подай анкету в Discord, щоб отримати повний доступ: ";
        String label = accessConfig.msgGuestReminderLabel != null
                ? accessConfig.msgGuestReminderLabel
                : "[Подати анкету в Discord]";
        Component msg = Component.literal(prefix).withColor(0xE2E8F0)
                .append(Component.literal(label).withStyle(style -> style
                        .withColor(0x00F5D4)
                        .withBold(true)
                        .withUnderlined(true)
                        .withClickEvent(new ClickEvent.OpenUrl(URI.create(url)))
                        .withHoverEvent(new HoverEvent.ShowText(Component.literal(accessConfig.msgDiscordHover)))));
        player.sendSystemMessage(msg);
    }

    private static void sendGuestWarning(ServerPlayer player) {
        long now = System.currentTimeMillis();
        long lastSent = MESSAGE_COOLDOWNS.getOrDefault(player.getUUID(), 0L);
        if (now - lastSent < 2000L) {
            return;
        }
        MESSAGE_COOLDOWNS.put(player.getUUID(), now);

        Component discordLink = Component.literal(accessConfig.msgDiscordLabel)
                .setStyle(Style.EMPTY
                        .withColor(0x00F5D4)
                        .withUnderlined(true)
                        .withClickEvent(new ClickEvent.OpenUrl(URI.create(accessConfig.discordUrl)))
                        .withHoverEvent(new HoverEvent.ShowText(Component.literal(accessConfig.msgDiscordHover)))
                );

        Component fullMessage = Component.literal(accessConfig.msgGuestWarningPrefix)
                .withColor(0xFF2A85)
                .append(discordLink);

        player.sendSystemMessage(fullMessage);
    }

    public static boolean isCreativeServerMode() {
        return accessConfig.creativeServerMode;
    }

    public static String getProxyServerName() {
        return accessConfig.proxyServerName != null && !accessConfig.proxyServerName.isBlank()
                ? accessConfig.proxyServerName
                : (accessConfig.creativeServerMode ? "creative" : "mayak");
    }

    public static synchronized void broadcastAclSnapshot(MinecraftServer server) {
        if (accessConfig.creativeServerMode || server == null) return;
        ProxyBridge.broadcastAclSync(server, PLAYERS_WHITELIST, MEDIA_WHITELIST, MODER_WHITELIST);
    }

    private static synchronized void applyRemoteAclSync(ProxyBridge.AclSyncPayload msg) {
        if (!accessConfig.creativeServerMode || msg == null) return;
        if (msg.subscribers != null) {
            PLAYERS_WHITELIST.clear();
            PLAYERS_WHITELIST.addAll(msg.subscribers);
            saveSubscribers();
        }
        if (msg.media != null) {
            MEDIA_WHITELIST.clear();
            MEDIA_WHITELIST.addAll(msg.media);
            saveMedia();
        }
        if (msg.moders != null) {
            MODER_WHITELIST.clear();
            MODER_WHITELIST.addAll(msg.moders);
            saveModer();
        }
        rebuildRoleIndex();
    }

    public static synchronized void reloadConfig() {
        loadSubscribers();
        loadMedia();
        loadModer();
        loadMayakSpawn();
        loadAccessConfig();
    }

    private static synchronized void loadAccessConfig() {
        if (accessConfigPath == null) return;
        if (!Files.exists(accessConfigPath)) {
            saveAccessConfig();
            applyProxySecretSettings();
            return;
        }
        try (Reader reader = Files.newBufferedReader(accessConfigPath, StandardCharsets.UTF_8)) {
            AccessConfig loaded = GSON.fromJson(reader, AccessConfig.class);
            if (loaded != null) {
                accessConfig = loaded;
            }
        } catch (IOException | JsonParseException e) {
            LOGGER.error("Помилка читання config/lhtrk_access.json", e);
        }
        applyProxySecretSettings();
    }

    private static void applyProxySecretSettings() {
        String secret = accessConfig.proxySyncSecret != null ? accessConfig.proxySyncSecret : "";
        ProxyBridge.setProxySecret(secret);
        if (secret.isBlank()) {
            LOGGER.warn("proxySyncSecret у config/lhtrk_access.json порожній: підробні bungeecord:main sync-пакети від клієнтів НЕ відхиляються. Задайте однаковий секрет на Основі та Креативі.");
        }
    }

    /**
     * Encodes a player's highest role into the numeric wire code used by {@link ProxyBridge}:
     * {@code 0=guest, 1=player, 2=media, 3=media_live, 4=moder}.
     */
    static int roleCode(ServerPlayer player) {
        if (player == null) return 0;
        if (isModer(player)) return 4;
        if (isMedia(player)) return MediaStreamTracker.isStreaming(player.getUUID()) ? 3 : 2;
        return isFullPlayer(player) ? 1 : 0;
    }

    /**
     * Returns {@code true} only for combat-related damage types (player/mob attacks, projectiles,
     * magic, wither, sonic boom) so environmental damage does not trigger the Creative transfer cooldown.
     */
    static boolean isCombatDamage(Identifier typeId) {
        if (typeId == null) return false;
        return switch (typeId.getPath()) {
            case "player_attack", "mob_attack", "mob_attack_no_aggro", "arrow", "trident",
                 "fireball", "unattributed_fireball", "wither_skull", "sonic_boom", "thorns",
                 "wither", "dragon_breath", "magic", "indirect_magic" -> true;
            default -> false;
        };
    }

    private static void broadcastRemoteChatPayload(ProxyBridge.ChatSyncPayload payload) {
        MinecraftServer server = proxyServer;
        if (server == null || payload == null) return;
        // Anti-loop: ProxyBridge already drops own-server payloads; received chat is never forwarded back.
        server.getPlayerList().broadcastSystemMessage(formatRemoteChat(payload), false);
    }

    private static Component formatRemoteChat(ProxyBridge.ChatSyncPayload payload) {
        boolean creative = "creative".equalsIgnoreCase(payload.dim) || "creative".equalsIgnoreCase(payload.server);
        String worldIcon = creative ? "\u270E" : switch (payload.dim != null ? payload.dim : "") {
            case "mayak:mayak" -> "\u2600";
            case "minecraft:overworld" -> "\u2618";
            case "minecraft:the_nether" -> "\u2668";
            case "minecraft:the_end" -> "\u2727";
            default -> "\u2022";
        };
        String serverLabel = creative ? "Креатив" : "Маяк \u2022 " + dimLabel(payload.dim);
        Component hover = Component.literal("\u0421\u0435\u0440\u0432\u0435\u0440: " + serverLabel);
        Component iconPart = Component.literal(worldIcon)
                .setStyle(Style.EMPTY.withColor(0xFFFFFF).withHoverEvent(new HoverEvent.ShowText(hover)));
        String roleIcon = switch (payload.role) {
            case 4 -> "\u2756";
            case 3 -> "\u25C9";
            case 2 -> "\u25B6";
            case 1 -> "\u2726";
            default -> "\u25C7";
        };
        // Role icons in icons_hud.png are already colored bitmap sprites: white tint keeps their colors pure.
        int roleColor = payload.role == 0 ? 0x888888 : 0xFFFFFF;
        Component namePart;
        if (payload.role == 0) {
            namePart = Component.literal(payload.senderName).withColor(0xAAAAAA);
        } else {
            // Matches styled-chat.json <gradient:#00f5d4:#9b5de5> on both servers
            namePart = gradientName(payload.senderName, 0x00F5D4, 0x9B5DE5);
        }
        namePart = namePart.copy().withStyle(style -> style.withHoverEvent(new HoverEvent.ShowText(hover)));
        return Component.empty()
                .append(iconPart)
                .append(Component.literal(roleIcon)
                        .setStyle(Style.EMPTY.withColor(roleColor).withHoverEvent(new HoverEvent.ShowText(hover))))
                .append(Component.literal(" "))
                .append(namePart)
                .append(Component.literal(" \u00BB ").withColor(0xFF2A85))
                .append(Component.literal(payload.message).withColor(0xFFFFFF));
    }

    private static String dimLabel(String dim) {
        if (dim == null) return "невідомий світ";
        return switch (dim) {
            case "mayak:mayak" -> "Маяк";
            case "minecraft:overworld" -> "Великі Землі";
            case "minecraft:the_nether" -> "Незер";
            case "minecraft:the_end" -> "Енд";
            case "creative" -> "Креатив";
            default -> dim;
        };
    }

    private static Component gradientName(String name, int startRgb, int endRgb) {
        if (name == null || name.isEmpty()) return Component.empty();
        int r1 = (startRgb >> 16) & 0xFF, g1 = (startRgb >> 8) & 0xFF, b1 = startRgb & 0xFF;
        int r2 = (endRgb >> 16) & 0xFF, g2 = (endRgb >> 8) & 0xFF, b2 = endRgb & 0xFF;
        var out = Component.empty();
        int len = name.length();
        for (int i = 0; i < len; i++) {
            float t = len == 1 ? 0f : (float) i / (float) (len - 1);
            int r = Math.round(r1 + (r2 - r1) * t);
            int g = Math.round(g1 + (g2 - g1) * t);
            int b = Math.round(b1 + (b2 - b1) * t);
            out.append(Component.literal(String.valueOf(name.charAt(i))).withColor((r << 16) | (g << 8) | b));
        }
        return out;
    }

    private static synchronized void saveAccessConfig() {
        writeJsonAtomic(accessConfigPath, accessConfig, "config/lhtrk_access.json");
    }

    private static void writeJsonAtomic(Path path, Object data, String label) {
        LhtrkJson.writeAtomic(path, data, GSON, LOGGER, label);
    }
}