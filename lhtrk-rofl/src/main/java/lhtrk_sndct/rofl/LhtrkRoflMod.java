package lhtrk_sndct.rofl;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import com.mojang.brigadier.arguments.StringArgumentType;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundSetSubtitleTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetTitleTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetTitlesAnimationPacket;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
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
import java.util.List;
import java.util.Map;
import java.util.UUID;

public class LhtrkRoflMod implements ModInitializer {
    public static final String MOD_ID = "lhtrk_rofl";
    public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    private static Path configPath;
    private static RoflConfig config = new RoflConfig();

    private static final Map<UUID, PlayerLookState> LOOK_STATES = new HashMap<>();
    private static final Map<UUID, Long> COOLDOWNS = new HashMap<>();

    public static class RoflConfig {
        public boolean enabled = true;
        public int rainLookUpSeconds = 30;
        public int lingerAfterMoveSeconds = 3;
        public float minLookUpPitch = -65.0F;
        public int cooldownSeconds = 300;
        public String titleText = "хулі єбало задер";
        public String subtitleText = "ти шо, під солями?";
        public List<String> peacemodeTargets = new ArrayList<>(List.of("AnarchByte"));
    }

    private static class PlayerLookState {
        double x, y, z;
        float yaw, pitch;
        int seconds;
        boolean triggered;
        long lastRefreshMs;

        PlayerLookState(double x, double y, double z, float yaw, float pitch) {
            this.x = x;
            this.y = y;
            this.z = z;
            this.yaw = yaw;
            this.pitch = pitch;
            this.seconds = 0;
            this.triggered = false;
            this.lastRefreshMs = 0L;
        }
    }

    @Override
    public void onInitialize() {
        ServerLifecycleEvents.SERVER_STARTING.register(server -> {
            configPath = server.getServerDirectory().resolve("config").resolve("lhtrk_rofl.json");
            reloadConfig();
            LOOK_STATES.clear();
            COOLDOWNS.clear();
        });

        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) ->
                enforcePeaceModeForPlayer(server, handler.getPlayer().getName().getString()));

        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
            UUID u = handler.getPlayer().getUUID();
            LOOK_STATES.remove(u);
            COOLDOWNS.remove(u);
        });

        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) -> {
            for (String cmd : new String[]{"peacemode", "pismod"}) {
                dispatcher.register(Commands.literal(cmd)
                        .requires(LhtrkRoflMod::isConsoleOrOp)
                        .then(Commands.literal("list")
                                .executes(ctx -> {
                                    String list = config.peacemodeTargets.isEmpty()
                                            ? "порожній"
                                            : String.join(", ", config.peacemodeTargets);
                                    ctx.getSource().sendSuccess(() -> Component.literal("🕊 PeaceMode: " + list).withColor(0x00F5D4), false);
                                    return 1;
                                }))
                        .then(Commands.literal("on")
                                .then(Commands.argument("player", StringArgumentType.word())
                                        .suggests((ctx, builder) -> SharedSuggestionProvider.suggest(
                                                ctx.getSource().getServer().getPlayerNames(), builder))
                                        .executes(ctx -> setPeaceMode(ctx.getSource(), StringArgumentType.getString(ctx, "player"), true))))
                        .then(Commands.literal("off")
                                .then(Commands.argument("player", StringArgumentType.word())
                                        .suggests((ctx, builder) -> SharedSuggestionProvider.suggest(
                                                config.peacemodeTargets, builder))
                                        .executes(ctx -> setPeaceMode(ctx.getSource(), StringArgumentType.getString(ctx, "player"), false))))
                        .then(Commands.argument("player", StringArgumentType.word())
                                .suggests((ctx, builder) -> SharedSuggestionProvider.suggest(
                                        ctx.getSource().getServer().getPlayerNames(), builder))
                                .executes(ctx -> {
                                    String name = StringArgumentType.getString(ctx, "player");
                                    boolean enable = !isPeaceModeTarget(name);
                                    return setPeaceMode(ctx.getSource(), name, enable);
                                })));
            }
        });

        ServerTickEvents.END_SERVER_TICK.register(this::onServerTick);
        LOGGER.info("Модуль LHTRK sndct Rofl завантажено!");
    }

    private void onServerTick(MinecraftServer server) {
        if (!config.enabled) return;

        int tick = server.getTickCount();
        long now = System.currentTimeMillis();

        if (tick % 20 == 0 && !config.peacemodeTargets.isEmpty()) {
            for (ServerPlayer player : server.getPlayerList().getPlayers()) {
                enforcePeaceModeForPlayer(server, player.getName().getString());
            }
        }

        // Швидка перевірка руху (раз на 0.5 сек) лише для тих, у кого вже висить напис
        if (tick % 10 == 0 && !LOOK_STATES.isEmpty()) {
            var it = LOOK_STATES.entrySet().iterator();
            while (it.hasNext()) {
                var entry = it.next();
                PlayerLookState state = entry.getValue();
                if (!state.triggered) continue;

                ServerPlayer player = server.getPlayerList().getPlayer(entry.getKey());
                if (player == null) {
                    it.remove();
                    continue;
                }

                if (!player.level().isRaining()) {
                    it.remove();
                    continue;
                }

                if (hasMovedOrRotated(player, state)) {
                    int lingerTicks = Math.max(1, config.lingerAfterMoveSeconds) * 20;
                    sendTitle(player, 0, lingerTicks, 20);
                    COOLDOWNS.put(player.getUUID(), now);
                    it.remove();
                } else if (now - state.lastRefreshMs >= 4000L) {
                    state.lastRefreshMs = now;
                    sendTitle(player, 0, 200, 0);
                }
            }
        }

        if (tick % 100 != 0) return;

        boolean anyRaining = false;
        for (ServerLevel lvl : server.getAllLevels()) {
            if (lvl.isRaining()) {
                anyRaining = true;
                break;
            }
        }
        if (!anyRaining) {
            LOOK_STATES.entrySet().removeIf(e -> !e.getValue().triggered);
            return;
        }

        long cooldownMs = Math.max(10, config.cooldownSeconds) * 1000L;

        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            UUID uuid = player.getUUID();
            PlayerLookState prev = LOOK_STATES.get(uuid);
            if (prev != null && prev.triggered) {
                continue;
            }

            if (player.getXRot() > config.minLookUpPitch) {
                LOOK_STATES.remove(uuid);
                continue;
            }

            ServerLevel level = player.level();
            if (!level.isRaining() || !level.isRainingAt(player.blockPosition().above())) {
                LOOK_STATES.remove(uuid);
                continue;
            }

            if (prev == null) {
                LOOK_STATES.put(uuid, new PlayerLookState(
                        player.getX(), player.getY(), player.getZ(), player.getYRot(), player.getXRot()));
                continue;
            }

            if (hasMovedOrRotated(player, prev)) {
                prev.x = player.getX();
                prev.y = player.getY();
                prev.z = player.getZ();
                prev.yaw = player.getYRot();
                prev.pitch = player.getXRot();
                prev.seconds = 0;
                continue;
            }

            prev.seconds += 5;
            if (prev.seconds >= Math.max(5, config.rainLookUpSeconds)) {
                long lastShown = COOLDOWNS.getOrDefault(uuid, 0L);
                if (now - lastShown >= cooldownMs) {
                    prev.triggered = true;
                    prev.lastRefreshMs = now;
                    sendTitle(player, 10, 200, 0);
                    player.connection.send(new ClientboundSoundPacket(
                            BuiltInRegistries.SOUND_EVENT.wrapAsHolder(SoundEvents.VILLAGER_NO),
                            SoundSource.PLAYERS,
                            player.getX(), player.getY(), player.getZ(),
                            0.85F, 0.85F,
                            level.getRandom().nextLong()
                    ));
                }
            }
        }
    }

    private static boolean hasMovedOrRotated(ServerPlayer player, PlayerLookState prev) {
        double dx = player.getX() - prev.x;
        double dy = player.getY() - prev.y;
        double dz = player.getZ() - prev.z;
        double movedSq = dx * dx + dy * dy + dz * dz;
        return movedSq > 0.01
                || Math.abs(player.getYRot() - prev.yaw) > 2.5F
                || Math.abs(player.getXRot() - prev.pitch) > 2.5F;
    }

    private static void sendTitle(ServerPlayer player, int fadeIn, int stay, int fadeOut) {
        player.connection.send(new ClientboundSetTitlesAnimationPacket(fadeIn, stay, fadeOut));
        player.connection.send(new ClientboundSetTitleTextPacket(
                Component.literal(config.titleText).withColor(0xFF2A85)));
        player.connection.send(new ClientboundSetSubtitleTextPacket(
                Component.literal(config.subtitleText).withColor(0xFEE440)));
    }

    public static synchronized void reloadConfig() {
        if (configPath == null) return;
        if (!Files.exists(configPath)) {
            saveConfig();
            return;
        }
        try (Reader reader = Files.newBufferedReader(configPath, StandardCharsets.UTF_8)) {
            RoflConfig loaded = GSON.fromJson(reader, RoflConfig.class);
            if (loaded != null) {
                config = loaded;
                if (config.peacemodeTargets == null) {
                    config.peacemodeTargets = new ArrayList<>(List.of("AnarchByte"));
                    saveConfig();
                }
            }
        } catch (IOException | JsonParseException e) {
            LOGGER.error("Помилка читання config/lhtrk_rofl.json", e);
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
            LOGGER.error("Помилка запису config/lhtrk_rofl.json", e);
        }
    }

    private static int setPeaceMode(net.minecraft.commands.CommandSourceStack source, String playerName, boolean enable) {
        MinecraftServer server = source.getServer();
        ServerPlayer online = server.getPlayerList().getPlayerByName(playerName);
        String exactName = online != null ? online.getName().getString() : playerName;

        if (enable) {
            if (!isPeaceModeTarget(exactName)) {
                config.peacemodeTargets.add(exactName);
                saveConfig();
            }
            boolean stripped = enforcePeaceModeForPlayer(server, exactName);
            if (online == null) {
                var silent = server.createCommandSourceStack().withSuppressedOutput();
                server.getCommands().performPrefixedCommand(silent, "unmoder " + exactName);
            }
            String extra = stripped ? " (опку/модера знято)" : "";
            source.sendSuccess(() -> Component.literal("🕊 PeaceMode УВІМКНЕНО для " + exactName + extra).withColor(0x00F5D4), true);
        } else {
            config.peacemodeTargets.removeIf(n -> n.equalsIgnoreCase(exactName));
            saveConfig();
            source.sendSuccess(() -> Component.literal("◇ PeaceMode ВИМКНЕНО для " + exactName).withColor(0xFF2A85), true);
        }
        return 1;
    }

    private static boolean isPeaceModeTarget(String name) {
        for (String t : config.peacemodeTargets) {
            if (t.equalsIgnoreCase(name)) return true;
        }
        return false;
    }

    private static final java.util.regex.Pattern VALID_MC_NAME = java.util.regex.Pattern.compile("^[A-Za-z0-9_]{1,16}$");

    private static boolean enforcePeaceModeForPlayer(MinecraftServer server, String name) {
        if (name == null || !VALID_MC_NAME.matcher(name).matches() || !isPeaceModeTarget(name)) {
            return false;
        }
        boolean changed = false;
        ServerPlayer online = server.getPlayerList().getPlayerByName(name);
        if (online != null) {
            if (server.getPlayerList().isOp(online.nameAndId())) {
                server.getPlayerList().deop(online.nameAndId());
                changed = true;
            }
            if (isModerViaReflection(online)) {
                var silent = server.createCommandSourceStack().withSuppressedOutput();
                server.getCommands().performPrefixedCommand(silent, "unmoder " + online.getName().getString());
                changed = true;
            }
        }
        return changed;
    }

    private static volatile java.lang.reflect.Method isModerMethod;
    private static volatile boolean isModerLookupDone;

    private static boolean isModerViaReflection(ServerPlayer player) {
        if (!isModerLookupDone) {
            try {
                Class<?> cls = Class.forName("lhtrk_sndct.access.LhtrkAccessMod");
                isModerMethod = cls.getMethod("isModer", ServerPlayer.class);
            } catch (Throwable ignored) {
                isModerMethod = null;
            }
            isModerLookupDone = true;
        }
        if (isModerMethod == null) return false;
        try {
            return Boolean.TRUE.equals(isModerMethod.invoke(null, player));
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean isConsoleOrOp(net.minecraft.commands.CommandSourceStack source) {
        if (source == null) return false;
        if (source.getEntity() instanceof ServerPlayer sp) {
            MinecraftServer srv = source.getServer();
            return srv != null && srv.getPlayerList().isOp(sp.nameAndId());
        }
        return source.getEntity() == null
                && source.permissions().hasPermission(net.minecraft.server.permissions.Permissions.COMMANDS_OWNER);
    }
}
