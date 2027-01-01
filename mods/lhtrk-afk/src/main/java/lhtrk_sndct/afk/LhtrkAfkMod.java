package lhtrk_sndct.afk;

import lhtrk_sndct.core.LhtrkPerms;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import lhtrk_sndct.access.LhtrkAccessMod;
import lhtrk_sndct.core.LhtrkJson;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.event.player.AttackBlockCallback;
import net.fabricmc.fabric.api.event.player.AttackEntityCallback;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.event.player.UseEntityCallback;
import net.fabricmc.fabric.api.event.player.UseItemCallback;
import net.fabricmc.fabric.api.message.v1.ServerMessageEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.core.particles.DustParticleOptions;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Input;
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
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Tracks player AFK (Away From Keyboard) state with anti-push input detection, orbiting visual
 * particles, TAB name graying, and playtime/advancement pausing.
 *
 * <p><b>Config/Data files owned:</b>
 * <ul>
 *   <li>{@code config/lhtrk_afk.json} — timeout threshold, particle/TAB/playtime toggles, and
 *       localized status messages.</li>
 * </ul>
 *
 * <p><b>Cross-module callers/dependencies:</b>
 * <ul>
 *   <li>Depends on {@code lhtrk-core} ({@link LhtrkJson}) and {@code lhtrk-access}
 *       ({@link LhtrkAccessMod#hasStaffAccess} for {@code /afk <target>}).</li>
 *   <li>Queried by {@code lhtrk-night-skipper} (to exclude AFK players from sleep quorum),
 *       {@code lhtrk-placeholders} ({@code lhtrk:afk_badge}, {@code lhtrk:tab_name}, and
 *       {@code CrossServerTabManager} ghost snapshots), {@code lhtrk-profile} (to show AFK status
 *       and report dialog activity via {@link #notifyActivity}), {@code lhtrk-admin} (config reload
 *       via {@link #reloadConfig}), and this module's own mixins ({@code ServerPlayerMixin},
 *       {@code PlayerAdvancementsMixin}).</li>
 * </ul>
 *
 * <p><b>Key invariants:</b>
 * <ul>
 *   <li><b>Anti-push activity detection:</b> position deltas alone (e.g. water streams, pistons,
 *       minecarts, mob/player nudging) do NOT count as activity. Only explicit client movement
 *       inputs ({@link ServerPlayer#getLastClientInput()}), camera rotation ({@code yRot}/{@code xRot}),
 *       chat/commands, or block/item/entity interactions reset the AFK timer.</li>
 *   <li>All per-player maps ({@code LAST_ACTIVITY_MS}, {@code LAST_POSES}, {@code AFK_PLAYERS})
 *       are populated on join and cleaned up on disconnect to prevent memory leaks.</li>
 *   <li>State transitions broadcast {@code UPDATE_DISPLAY_NAME} so TAB immediately reflects
 *       the AFK badge and gray nickname.</li>
 * </ul>
 */
public class LhtrkAfkMod implements ModInitializer {
    public static final String MOD_ID = "lhtrk_afk";
    public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    private static final DustParticleOptions AFK_ORBIT_DUST = new DustParticleOptions(0x9EA7B3, 0.8F);

    private static Path configPath;
    private static AfkConfig config = new AfkConfig();

    /** Serializable configuration persisted to {@code config/lhtrk_afk.json}. */
    public static class AfkConfig {
        public int afkTimeoutSeconds = 300;
        public boolean showParticles = true;
        public boolean grayTabName = true;
        public boolean pausePlayTime = true;
        public String msgEnterAfk = "◇ Ти перейшов у режим AFK (час гри не рахується).";
        public String msgLeaveAfk = "✦ Ти повернувся з режиму AFK.";
        public String msgForceEnter = "◇ Гравця {player} примусово переведено в режим AFK.";
        public String msgForceLeave = "✦ Гравця {player} виведено з режиму AFK.";
    }

    // Per-player runtime state (server-thread only; cleaned up on DISCONNECT)
    private static final Map<UUID, Long> LAST_ACTIVITY_MS = new HashMap<>();
    private static final Map<UUID, PlayerPose> LAST_POSES = new HashMap<>();
    private static final Set<UUID> AFK_PLAYERS = new HashSet<>();

    /** Snapshot of horizontal position and view angles; only yRot/xRot are used for activity checks. */
    private record PlayerPose(double x, double z, float yRot, float xRot) {}

    @Override
    public void onInitialize() {
        ServerLifecycleEvents.SERVER_STARTING.register(server -> {
            configPath = server.getServerDirectory().resolve("config").resolve("lhtrk_afk.json");
            reloadConfig();
        });
        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
            ServerPlayer player = handler.getPlayer();
            UUID uuid = player.getUUID();
            LAST_ACTIVITY_MS.put(uuid, System.currentTimeMillis());
            LAST_POSES.put(uuid, capturePose(player));
            AFK_PLAYERS.remove(uuid);
        });

        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
            UUID uuid = handler.getPlayer().getUUID();
            LAST_ACTIVITY_MS.remove(uuid);
            LAST_POSES.remove(uuid);
            AFK_PLAYERS.remove(uuid);
        });

        // Register all intentional player interaction callbacks so mining, placing, fighting,
        // or chatting immediately resets the AFK timer (even if the player hasn't moved).
        ServerMessageEvents.CHAT_MESSAGE.register((message, sender, params) -> markActive(sender));
        ServerMessageEvents.COMMAND_MESSAGE.register((message, source, params) -> {
            if (source.getEntity() instanceof ServerPlayer sp) {
                markActive(sp);
            }
        });

        AttackBlockCallback.EVENT.register((player, world, hand, pos, direction) -> {
            if (!world.isClientSide() && player instanceof ServerPlayer sp) markActive(sp);
            return InteractionResult.PASS;
        });

        PlayerBlockBreakEvents.BEFORE.register((world, player, pos, state, blockEntity) -> {
            if (!world.isClientSide() && player instanceof ServerPlayer sp) markActive(sp);
            return true;
        });

        UseBlockCallback.EVENT.register((player, world, hand, hitResult) -> {
            if (!world.isClientSide() && player instanceof ServerPlayer sp) markActive(sp);
            return InteractionResult.PASS;
        });

        UseItemCallback.EVENT.register((player, world, hand) -> {
            if (!world.isClientSide() && player instanceof ServerPlayer sp) markActive(sp);
            return InteractionResult.PASS;
        });

        AttackEntityCallback.EVENT.register((player, world, hand, entity, hitResult) -> {
            if (!world.isClientSide() && player instanceof ServerPlayer sp) markActive(sp);
            return InteractionResult.PASS;
        });

        UseEntityCallback.EVENT.register((player, world, hand, entity, hitResult) -> {
            if (!world.isClientSide() && player instanceof ServerPlayer sp) markActive(sp);
            return InteractionResult.PASS;
        });

        // /afk toggles self AFK; /afk <target> lets staff force-toggle another player's AFK state.
        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) ->
                dispatcher.register(Commands.literal("afk")
                        .executes(ctx -> {
                            ServerPlayer player = ctx.getSource().getPlayerOrException();
                            if (isAfk(player)) {
                                markActive(player);
                            } else {
                                LAST_POSES.put(player.getUUID(), capturePose(player));
                                setAfkState(player, true);
                            }
                            return 1;
                        })
                        .then(Commands.argument("target", EntityArgument.player())
                                .requires(LhtrkPerms.req(LhtrkAccessMod::hasStaffAccess))
                                .executes(ctx -> {
                                    ServerPlayer target = EntityArgument.getPlayer(ctx, "target");
                                    if (isAfk(target)) {
                                        markActive(target);
                                        String msg = config.msgForceLeave.replace("{player}", target.getName().getString());
                                        ctx.getSource().sendSuccess(() -> Component.literal(msg).withColor(0x00F5D4), true);
                                    } else {
                                        LAST_POSES.put(target.getUUID(), capturePose(target));
                                        setAfkState(target, true);
                                        String msg = config.msgForceEnter.replace("{player}", target.getName().getString());
                                        ctx.getSource().sendSuccess(() -> Component.literal(msg).withColor(0xAAAAAA), true);
                                    }
                                    return 1;
                                }))));

        ServerTickEvents.END_SERVER_TICK.register(this::onServerTick);
        LOGGER.info("Модуль LHTRK sndct AFK завантажено!");
    }

    /** Returns {@code true} if {@code player} is currently marked AFK. */
    public static boolean isAfk(ServerPlayer player) {
        return AFK_PLAYERS.contains(player.getUUID());
    }

    /** Returns the active in-memory {@link AfkConfig}. */
    public static AfkConfig getConfig() {
        return config;
    }

    /**
     * Reloads {@code config/lhtrk_afk.json} from disk, or writes defaults if missing.
     * Invoked at server start and via {@code lhtrk-admin} reload commands.
     */
    public static synchronized void reloadConfig() {
        if (configPath == null) return;
        if (!Files.exists(configPath)) {
            saveConfig();
            return;
        }
        try (Reader reader = Files.newBufferedReader(configPath, StandardCharsets.UTF_8)) {
            AfkConfig loaded = GSON.fromJson(reader, AfkConfig.class);
            if (loaded != null) {
                config = loaded;
            }
        } catch (IOException | JsonParseException e) {
            LOGGER.error("Помилка читання config/lhtrk_afk.json", e);
        }
    }

    private static void saveConfig() {
        LhtrkJson.writeAtomic(configPath, config, GSON, LOGGER, "config/lhtrk_afk.json");
    }

    /**
     * Periodic tick handler:
     * <ul>
     *   <li>Every 5 ticks (0.25 s): polls client input and look rotation for every online player,
     *       transitioning idle players into AFK once {@code afkTimeoutSeconds} elapses (floored at 10 s).</li>
     *   <li>Every 4 ticks (0.20 s): renders the orbiting dust/end-rod indicator above AFK players.</li>
     * </ul>
     */
    private void onServerTick(MinecraftServer server) {
        int tickCount = server.getTickCount();
        long now = System.currentTimeMillis();

        boolean checkActivity = (tickCount % 5 == 0);
        boolean spawnParticles = (tickCount % 4 == 0);
        if (!checkActivity && !spawnParticles) {
            return;
        }

        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            UUID uuid = player.getUUID();

            if (checkActivity) {
                PlayerPose currentPose = capturePose(player);
                PlayerPose prevPose = LAST_POSES.put(uuid, currentPose);

                // Anti-push check: only intentional client key presses (WASD/jump/sneak) or
                // camera rotation count as activity; external displacement (water, pistons, mobs)
                // changes x/z without triggering either condition.
                if (hasClientInput(player) || (prevPose != null && hasLooked(prevPose, currentPose))) {
                    markActive(player, now);
                } else if (!AFK_PLAYERS.contains(uuid)) {
                    long lastActive = LAST_ACTIVITY_MS.getOrDefault(uuid, now);
                    long timeoutMs = Math.max(10, config.afkTimeoutSeconds) * 1000L;
                    if (now - lastActive >= timeoutMs) {
                        setAfkState(player, true);
                    }
                }
            }

            if (spawnParticles && config.showParticles && AFK_PLAYERS.contains(uuid)) {
                spawnAfkParticles(player, tickCount);
            }
        }
    }

    /**
     * External hook for other modules (e.g. {@code lhtrk-profile} UI interactions) to signal
     * that a player is actively interacting without moving or sending chat.
     */
    public static void notifyActivity(ServerPlayer player) {
        if (player != null) {
            markActive(player);
        }
    }

    private static void markActive(ServerPlayer player) {
        markActive(player, System.currentTimeMillis());
    }

    private static void markActive(ServerPlayer player, long now) {
        LAST_ACTIVITY_MS.put(player.getUUID(), now);
        if (AFK_PLAYERS.contains(player.getUUID())) {
            setAfkState(player, false);
        }
    }

    /**
     * Transitions {@code player} into or out of {@code AFK_PLAYERS}, notifies the player in chat,
     * and broadcasts a TAB display-name refresh so all clients update the AFK badge/color immediately.
     */
    private static void setAfkState(ServerPlayer player, boolean afk) {
        UUID uuid = player.getUUID();
        boolean changed = afk ? AFK_PLAYERS.add(uuid) : AFK_PLAYERS.remove(uuid);
        if (!changed) return;

        if (!afk) {
            LAST_ACTIVITY_MS.put(uuid, System.currentTimeMillis());
            if (!config.msgLeaveAfk.isEmpty()) {
                player.sendSystemMessage(Component.literal(config.msgLeaveAfk).withColor(0x00F5D4));
            }
        } else {
            if (!config.msgEnterAfk.isEmpty()) {
                player.sendSystemMessage(Component.literal(config.msgEnterAfk).withColor(0xAAAAAA));
            }
        }

        MinecraftServer server = player.level().getServer();
        if (server != null) {
            server.getPlayerList().broadcastAll(
                    new ClientboundPlayerInfoUpdatePacket(ClientboundPlayerInfoUpdatePacket.Action.UPDATE_DISPLAY_NAME, player)
            );
        }
    }

    /** Spawns two diametrically opposed orbiting dust particles above the player's head, plus a 1 Hz end-rod glint. */
    private static void spawnAfkParticles(ServerPlayer player, int tickCount) {
        ServerLevel level = player.level();
        double baseX = player.getX();
        double baseY = player.getY() + 2.15;
        double baseZ = player.getZ();

        double angle = (tickCount * 0.14) % (Math.PI * 2.0);
        double radius = 0.42;

        for (int i = 0; i < 2; i++) {
            double a = angle + i * Math.PI;
            double px = baseX + Math.cos(a) * radius;
            double pz = baseZ + Math.sin(a) * radius;
            double py = baseY + Math.sin(angle * 2.0 + i) * 0.06;
            level.sendParticles(AFK_ORBIT_DUST, px, py, pz, 1, 0.0, 0.0, 0.0, 0.0);
        }

        if (tickCount % 20 == 0) {
            level.sendParticles(ParticleTypes.END_ROD, baseX, baseY + 0.1, baseZ, 1, 0.18, 0.08, 0.18, 0.012);
        }
    }

    private static PlayerPose capturePose(ServerPlayer player) {
        return new PlayerPose(player.getX(), player.getZ(), player.getYRot(), player.getXRot());
    }

    // 0.1-degree deadzone avoids false wakeups from floating-point rounding or minor packet jitter.
    private static boolean hasLooked(PlayerPose prev, PlayerPose curr) {
        return Math.abs(prev.yRot() - curr.yRot()) > 0.1F || Math.abs(prev.xRot() - curr.xRot()) > 0.1F;
    }

    // Reads the latest ServerboundPlayerInputPacket state; unaffected by server-side velocity/pushing.
    private static boolean hasClientInput(ServerPlayer player) {
        Input input = player.getLastClientInput();
        return input.forward() || input.backward() || input.left() || input.right() || input.jump() || input.shift();
    }
}
