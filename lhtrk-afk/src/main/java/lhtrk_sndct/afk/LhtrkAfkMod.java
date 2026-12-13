package lhtrk_sndct.afk;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import lhtrk_sndct.access.LhtrkAccessMod;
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

public class LhtrkAfkMod implements ModInitializer {
    public static final String MOD_ID = "lhtrk_afk";
    public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    private static final DustParticleOptions AFK_ORBIT_DUST = new DustParticleOptions(0x9EA7B3, 0.8F);

    private static Path configPath;
    private static AfkConfig config = new AfkConfig();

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

    private static final Map<UUID, Long> LAST_ACTIVITY_MS = new HashMap<>();
    private static final Map<UUID, PlayerPose> LAST_POSES = new HashMap<>();
    private static final Set<UUID> AFK_PLAYERS = new HashSet<>();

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

        ServerMessageEvents.CHAT_MESSAGE.register((message, sender, params) -> markActive(sender));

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
                                .requires(LhtrkAccessMod::hasStaffAccess)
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

    public static boolean isAfk(ServerPlayer player) {
        return AFK_PLAYERS.contains(player.getUUID());
    }

    public static AfkConfig getConfig() {
        return config;
    }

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
        if (configPath == null) return;
        try {
            Files.createDirectories(configPath.getParent());
            Path tmp = configPath.resolveSibling(configPath.getFileName() + ".tmp");
            try (Writer writer = Files.newBufferedWriter(tmp, StandardCharsets.UTF_8)) {
                GSON.toJson(config, writer);
            }
            try {
                Files.move(tmp, configPath, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, configPath, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            LOGGER.error("Помилка запису config/lhtrk_afk.json", e);
        }
    }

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

    private static void markActive(ServerPlayer player) {
        markActive(player, System.currentTimeMillis());
    }

    private static void markActive(ServerPlayer player, long now) {
        LAST_ACTIVITY_MS.put(player.getUUID(), now);
        if (AFK_PLAYERS.contains(player.getUUID())) {
            setAfkState(player, false);
        }
    }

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

    private static boolean hasLooked(PlayerPose prev, PlayerPose curr) {
        return Math.abs(prev.yRot() - curr.yRot()) > 0.1F || Math.abs(prev.xRot() - curr.xRot()) > 0.1F;
    }

    private static boolean hasClientInput(ServerPlayer player) {
        Input input = player.getLastClientInput();
        return input.forward() || input.backward() || input.left() || input.right() || input.jump() || input.shift();
    }
}
