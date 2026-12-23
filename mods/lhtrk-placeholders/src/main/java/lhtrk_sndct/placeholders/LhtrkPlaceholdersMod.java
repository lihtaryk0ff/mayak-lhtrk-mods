package lhtrk_sndct.placeholders;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import eu.pb4.placeholders.api.PlaceholderResult;
import eu.pb4.placeholders.api.Placeholders;
import lhtrk_sndct.access.LhtrkAccessMod;
import lhtrk_sndct.access.MediaStreamTracker;
import lhtrk_sndct.access.ProxyBridge;
import lhtrk_sndct.afk.LhtrkAfkMod;
import lhtrk_sndct.core.LhtrkJson;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.stats.Stats;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Registers all {@code lhtrk:*} server placeholders (via Patbox Placeholder API) for StyledChat,
 * StyledPlayerList (TAB), and HUD overlays, and initializes {@link CrossServerTabManager}.
 *
 * <p><b>Config/Data files owned:</b>
 * <ul>
 *   <li>{@code config/lhtrk_placeholders.json} — role badges, role hover labels, AFK/test badges,
 *       world names/icons, and playtime unit labels.</li>
 * </ul>
 *
 * <p><b>Cross-module callers/dependencies:</b>
 * <ul>
 *   <li>Depends on {@code lhtrk-core} ({@link LhtrkJson}), {@code lhtrk-access}
 *       ({@link LhtrkAccessMod}, {@link MediaStreamTracker}, {@link ProxyBridge}), and
 *       {@code lhtrk-afk} ({@link LhtrkAfkMod}).</li>
 *   <li>Optionally reflects into {@code lhtrk_sndct.admin.TestModeManager#isInTestMode} for
 *       {@code lhtrk:test_badge} and red test-mode TAB nicknames.</li>
 *   <li>Called by {@code lhtrk-admin} ({@link #reloadConfig}) and {@link CrossServerTabManager}
 *       ({@link #getConfig()}, {@link #getCachedAdvancements}, {@link #isInTestModePublic}).</li>
 * </ul>
 *
 * <p><b>Key invariants:</b>
 * <ul>
 *   <li>Registered placeholders: {@code lhtrk:playtime_ua}, {@code lhtrk:sub_badge},
 *       {@code lhtrk:role_hover}, {@code lhtrk:world_ua}, {@code lhtrk:world_icon},
 *       {@code lhtrk:advancements}, {@code lhtrk:afk_badge}, {@code lhtrk:test_badge},
 *       {@code lhtrk:tab_name}, {@code lhtrk:tab_advancements}, {@code lhtrk:advancements_badge},
 *       {@code lhtrk:total_online}, and {@code lhtrk:online_players}.</li>
 *   <li>Playtime combines local ticks with cross-server ticks cached in {@link ProxyBridge}
 *       (Survival + Creative).</li>
 *   <li>Badge/icon components intentionally use pure white ({@code 0xFFFFFF}) so custom resource-pack
 *       glyph textures are not tinted by Minecraft's font renderer.</li>
 * </ul>
 */
public class LhtrkPlaceholdersMod implements ModInitializer {
    public static final String MOD_ID = "lhtrk_placeholders";
    public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    private static Path configPath;
    private static PlaceholdersConfig config = new PlaceholdersConfig();

    /** Serializable configuration persisted to {@code config/lhtrk_placeholders.json}. */
    public static class PlaceholdersConfig {
        public String moderBadge = "❖";
        public String playerBadge = "✦";
        public String playerBioBadge = "\u2736";
        public String mediaBadge = "▶";
        public String mediaLiveBadge = "\u25C9";
        public String guestBadge = "◇";
        public String moderRoleText = "❖ Модер";
        public String playerRoleText = "✦ Гравець";
        public String mediaRoleText = "▶ Медіа";
        public String mediaLiveRoleText = "\u25C9 Медіа • LIVE";
        public String guestRoleText = "◇ Гість";
        public String afkBadgeText = "\u263E";
        public String testBadgeText = "\u26A0";
        public String worldMayak = "Маяк";
        public String worldOverworld = "Великі Землі";
        public String worldNether = "Незер";
        public String worldEnd = "Енд";
        public String worldCreative = "Креатив";
        public String worldIconMayak = "☀";
        public String worldIconOverworld = "☘";
        public String worldIconNether = "♨";
        public String worldIconEnd = "✧";
        public String worldIconCreative = "\u270E";
        public String worldIconOther = "•";
        public String hourLabel = "год";
        public String minuteLabel = "хв";
    }

    @Override
    public void onInitialize() {
        ServerLifecycleEvents.SERVER_STARTING.register(server -> {
            configPath = server.getServerDirectory().resolve("config").resolve("lhtrk_placeholders.json");
            reloadConfig();
        });

        // Combined cross-server playtime (local + peer server cached via ProxyBridge) in Ukrainian "X год Y хв".
        Placeholders.registerServer(Identifier.fromNamespaceAndPath("lhtrk", "playtime_ua"), (ctx, arg) -> {
            if (!(ctx.player() instanceof ServerPlayer player)) {
                return PlaceholderResult.invalid("No player");
            }
            int localTicks = player.getStats().getValue(Stats.CUSTOM.get(Stats.PLAY_TIME));
            boolean isCreative = LhtrkAccessMod.isCreativeServerMode();
            ProxyBridge.recordLocalPlaytime(player.getUUID(), localTicks, isCreative);
            long otherTicks = isCreative
                    ? ProxyBridge.getSurvivalPlaytimeTicks(player.getUUID())
                    : ProxyBridge.getCreativePlaytimeTicks(player.getUUID());
            long totalMinutes = (localTicks + otherTicks) / 1200L;
            long hours = totalMinutes / 60L;
            long minutes = totalMinutes % 60L;
            String formatted = hours > 0
                    ? (hours + " " + config.hourLabel + " " + minutes + " " + config.minuteLabel)
                    : (minutes + " " + config.minuteLabel);
            return PlaceholderResult.value(formatted);
        });

        // Role/status prefix badge (white color preserves custom resource-pack icon colors; guest is gray).
        Placeholders.registerServer(Identifier.fromNamespaceAndPath("lhtrk", "sub_badge"), (ctx, arg) -> {
            if (!(ctx.player() instanceof ServerPlayer player)) {
                return PlaceholderResult.invalid("No player");
            }
            if (LhtrkAccessMod.isModer(player)) {
                return PlaceholderResult.value(Component.literal(config.moderBadge).withColor(0xFFFFFF));
            }
            if (LhtrkAccessMod.isMedia(player)) {
                String badge = MediaStreamTracker.isStreaming(player.getUUID())
                        ? config.mediaLiveBadge
                        : config.mediaBadge;
                return PlaceholderResult.value(Component.literal(badge).withColor(0xFFFFFF));
            }
            if (LhtrkAccessMod.isFullPlayer(player)) {
                String badge = ProxyBridge.hasCustomBio(player.getUUID())
                        ? (config.playerBioBadge != null && !config.playerBioBadge.isEmpty() ? config.playerBioBadge : "\u2736")
                        : config.playerBadge;
                return PlaceholderResult.value(Component.literal(badge).withColor(0xFFFFFF));
            }
            return PlaceholderResult.value(Component.literal(config.guestBadge).withColor(0x888888));
        });

        Placeholders.registerServer(Identifier.fromNamespaceAndPath("lhtrk", "role_hover"), (ctx, arg) -> {
            if (!(ctx.player() instanceof ServerPlayer player)) {
                return PlaceholderResult.invalid("No player");
            }
            if (LhtrkAccessMod.isModer(player)) {
                return PlaceholderResult.value(Component.literal(config.moderRoleText).withColor(0xFF5555));
            }
            if (LhtrkAccessMod.isMedia(player)) {
                if (MediaStreamTracker.isStreaming(player.getUUID())) {
                    return PlaceholderResult.value(Component.literal(config.mediaLiveRoleText).withColor(0xFF4D6D));
                }
                return PlaceholderResult.value(Component.literal(config.mediaRoleText).withColor(0xC77DFF));
            }
            return LhtrkAccessMod.isFullPlayer(player)
                    ? PlaceholderResult.value(Component.literal(config.playerRoleText).withColor(0x00F5D4))
                    : PlaceholderResult.value(Component.literal(config.guestRoleText).withColor(0xAAAAAA));
        });

        Placeholders.registerServer(Identifier.fromNamespaceAndPath("lhtrk", "world_ua"), (ctx, arg) -> {
            if (!(ctx.player() instanceof ServerPlayer player)) {
                return PlaceholderResult.invalid("No player");
            }
            if (LhtrkAccessMod.isCreativeServerMode()) {
                return PlaceholderResult.value(Component.literal(config.worldCreative).withColor(0xFFD166));
            }
            String dim = player.level().dimension().identifier().toString();
            return switch (dim) {
                case "mayak:mayak" -> PlaceholderResult.value(Component.literal(config.worldMayak).withColor(0x00F5D4));
                case "minecraft:overworld" -> PlaceholderResult.value(Component.literal(config.worldOverworld).withColor(0x55FF55));
                case "minecraft:the_nether" -> PlaceholderResult.value(Component.literal(config.worldNether).withColor(0xFF5555));
                case "minecraft:the_end" -> PlaceholderResult.value(Component.literal(config.worldEnd).withColor(0xAA00AA));
                default -> PlaceholderResult.value(dim);
            };
        });

        Placeholders.registerServer(Identifier.fromNamespaceAndPath("lhtrk", "world_icon"), (ctx, arg) -> {
            if (!(ctx.player() instanceof ServerPlayer player)) {
                return PlaceholderResult.invalid("No player");
            }
            if (LhtrkAccessMod.isCreativeServerMode()) {
                return PlaceholderResult.value(Component.literal(config.worldIconCreative).withColor(0xFFFFFF));
            }
            String dim = player.level().dimension().identifier().toString();
            return switch (dim) {
                case "mayak:mayak" -> PlaceholderResult.value(Component.literal(config.worldIconMayak).withColor(0xFFFFFF));
                case "minecraft:overworld" -> PlaceholderResult.value(Component.literal(config.worldIconOverworld).withColor(0xFFFFFF));
                case "minecraft:the_nether" -> PlaceholderResult.value(Component.literal(config.worldIconNether).withColor(0xFFFFFF));
                case "minecraft:the_end" -> PlaceholderResult.value(Component.literal(config.worldIconEnd).withColor(0xFFFFFF));
                default -> PlaceholderResult.value(Component.literal(config.worldIconOther).withColor(0xAAAAAA));
            };
        });

        Placeholders.registerServer(Identifier.fromNamespaceAndPath("lhtrk", "advancements"), (ctx, arg) -> {
            if (!(ctx.player() instanceof ServerPlayer player)) {
                return PlaceholderResult.invalid("No player");
            }
            // Спільний кеш LhtrkAccessMod; scoreboard objective тут не використовується.
            long done = getCachedAdvancements(player);
            return PlaceholderResult.value(String.valueOf(done));
        });

        Placeholders.registerServer(Identifier.fromNamespaceAndPath("lhtrk", "afk_badge"), (ctx, arg) -> {
            if (!(ctx.player() instanceof ServerPlayer player)) {
                return PlaceholderResult.invalid("No player");
            }
            return LhtrkAfkMod.isAfk(player)
                    ? PlaceholderResult.value(Component.literal(config.afkBadgeText).withColor(0xFFFFFF))
                    : PlaceholderResult.value(Component.empty());
        });

        Placeholders.registerServer(Identifier.fromNamespaceAndPath("lhtrk", "test_badge"), (ctx, arg) -> {
            if (!(ctx.player() instanceof ServerPlayer player)) {
                return PlaceholderResult.invalid("No player");
            }
            return isInTestMode(player)
                    ? PlaceholderResult.value(Component.literal(config.testBadgeText).withColor(0xFFFFFF))
                    : PlaceholderResult.value(Component.empty());
        });

        // StyledPlayerList nickname formatting with priority: AFK gray > TestMode red > Creative gold gradient > default.
        Placeholders.registerServer(Identifier.fromNamespaceAndPath("lhtrk", "tab_name"), (ctx, arg) -> {
            if (!(ctx.player() instanceof ServerPlayer player)) {
                return PlaceholderResult.invalid("No player");
            }
            if (LhtrkAfkMod.getConfig().grayTabName && LhtrkAfkMod.isAfk(player)) {
                return PlaceholderResult.value(Component.literal(player.getDisplayName().getString()).withStyle(ChatFormatting.GRAY));
            }
            if (isInTestMode(player)) {
                return PlaceholderResult.value(Component.literal(player.getDisplayName().getString()).withStyle(ChatFormatting.RED));
            }
            if (LhtrkAccessMod.isCreativeServerMode()) {
                return PlaceholderResult.value(CrossServerTabManager.formatCreativeNick(player.getDisplayName().getString()));
            }
            return PlaceholderResult.value(player.getDisplayName());
        });

        // Безпечна заміна scoreboard-objective у TAB: на Креативі без синхронізованої кількості — порожньо, без "[Invalid objective!]".
        Placeholders.registerServer(Identifier.fromNamespaceAndPath("lhtrk", "tab_advancements"), (ctx, arg) -> {
            if (!(ctx.player() instanceof ServerPlayer player)) {
                return PlaceholderResult.invalid("No player");
            }
            return PlaceholderResult.value(tabAdvancements(player));
        });

        Placeholders.registerServer(Identifier.fromNamespaceAndPath("lhtrk", "advancements_badge"), (ctx, arg) -> {
            if (!(ctx.player() instanceof ServerPlayer player)) {
                return PlaceholderResult.invalid("No player");
            }
            return PlaceholderResult.value(tabAdvancements(player));
        });

        Placeholders.registerServer(Identifier.fromNamespaceAndPath("lhtrk", "total_online"), (ctx, arg) -> {
            MinecraftServer server = ctx.server();
            if (server == null) {
                return PlaceholderResult.value("0");
            }
            return PlaceholderResult.value(String.valueOf(ProxyBridge.getTotalOnlineCount(server)));
        });

        Placeholders.registerServer(Identifier.fromNamespaceAndPath("lhtrk", "online_players"), (ctx, arg) -> {
            MinecraftServer server = ctx.server();
            if (server == null) {
                return PlaceholderResult.value("0");
            }
            long count = server.getPlayerList().getPlayers().stream()
                    .filter(LhtrkAccessMod::isFullPlayer)
                    .count();
            return PlaceholderResult.value(String.valueOf(count));
        });

        CrossServerTabManager.init();

        LOGGER.info("Модуль LHTRK sndct Placeholders завантажено!");
    }

    /** Reloads {@code config/lhtrk_placeholders.json} from disk, or writes defaults if missing. */
    public static synchronized void reloadConfig() {
        if (configPath == null) return;
        if (!Files.exists(configPath)) {
            saveConfig();
            return;
        }
        try (Reader reader = Files.newBufferedReader(configPath, StandardCharsets.UTF_8)) {
            PlaceholdersConfig loaded = GSON.fromJson(reader, PlaceholdersConfig.class);
            if (loaded != null) {
                config = loaded;
            }
        } catch (IOException | JsonParseException e) {
            LOGGER.error("Помилка читання config/lhtrk_placeholders.json", e);
        }
    }

    private static void saveConfig() {
        LhtrkJson.writeAtomic(configPath, config, GSON, LOGGER, "config/lhtrk_placeholders.json");
    }

    // Cached reflection handle for optional lhtrk-admin TestModeManager dependency.
    private static volatile java.lang.reflect.Method testModeMethod;
    private static volatile boolean testModeLookupDone;

    /** Returns the active in-memory {@link PlaceholdersConfig}. */
    public static PlaceholdersConfig getConfig() {
        return config;
    }

    /**
     * Builds the {@code [★ N]} advancement badge shown in TAB. On Creative, omits the badge when
     * no positive synced Survival advancement count is available; on Survival, always shows {@code [★ N]}.
     * Package-private for unit testing.
     */
    static Component tabAdvancementsComponent(boolean creative, Integer syncedAdvancements, int localAdvancements) {
        if (creative) {
            int n = syncedAdvancements != null ? syncedAdvancements : 0;
            if (n <= 0) {
                return Component.empty();
            }
            return Component.empty()
                    .append(Component.literal("[").withStyle(ChatFormatting.DARK_GRAY))
                    .append(Component.literal("\u2605 " + n).withColor(0xFEE440))
                    .append(Component.literal("]").withStyle(ChatFormatting.DARK_GRAY));
        }
        int n = Math.max(0, localAdvancements);
        return Component.empty()
                .append(Component.literal("[").withStyle(ChatFormatting.DARK_GRAY))
                .append(Component.literal("\u2605 " + n).withColor(0xFEE440))
                .append(Component.literal("]").withStyle(ChatFormatting.DARK_GRAY));
    }

    private static Component tabAdvancements(ServerPlayer player) {
        boolean creative = LhtrkAccessMod.isCreativeServerMode();
        MinecraftServer server = player.level().getServer();
        Integer synced = creative ? ProxyBridge.getRemoteAdvancements(server, player.getUUID()) : null;
        int local = (creative || !LhtrkAccessMod.isFullPlayer(player))
                ? 0
                : (server != null ? LhtrkAccessMod.getDoneAdvancementsCount(server, player) : 0);
        return tabAdvancementsComponent(creative, synced, local);
    }

    /** Returns the cached completed-advancement count from {@link LhtrkAccessMod} (0 if server/player is null). */
    public static long getCachedAdvancements(ServerPlayer player) {
        if (player == null) return 0;
        MinecraftServer server = player.level().getServer();
        return server != null ? LhtrkAccessMod.getDoneAdvancementsCount(server, player) : 0;
    }

    /** Public bridge to {@link #isInTestMode(ServerPlayer)} for {@link CrossServerTabManager}. */
    public static boolean isInTestModePublic(ServerPlayer player) {
        return isInTestMode(player);
    }

    private static boolean isInTestMode(ServerPlayer player) {
        if (!testModeLookupDone) {
            try {
                Class<?> cls = Class.forName("lhtrk_sndct.admin.TestModeManager");
                testModeMethod = cls.getMethod("isInTestMode", ServerPlayer.class);
            } catch (Throwable ignored) {
                testModeMethod = null;
            }
            testModeLookupDone = true;
        }
        if (testModeMethod == null) return false;
        try {
            return Boolean.TRUE.equals(testModeMethod.invoke(null, player));
        } catch (Throwable ignored) {
            return false;
        }
    }
}