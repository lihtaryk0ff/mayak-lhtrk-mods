package lhtrk_sndct.admin;

import lhtrk_sndct.core.LhtrkPerms;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import lhtrk_sndct.access.LhtrkAccessMod;
import lhtrk_sndct.afk.LhtrkAfkMod;
import lhtrk_sndct.core.LhtrkJson;
import lhtrk_sndct.milestones.LhtrkMilestonesMod;
import lhtrk_sndct.placeholders.LhtrkPlaceholdersMod;
import lhtrk_sndct.portals.LhtrkPortalsMod;
import lhtrk_sndct.rofl.LhtrkRoflMod;
import lhtrk_sndct.sleep.LhtrkNightSkipperMod;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerChunkEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.message.v1.ServerMessageEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import lhtrk_sndct.core.LhtrkSuggest;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.boss.wither.WitherBoss;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;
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
import java.util.EnumSet;
import java.util.Locale;
import java.util.Set;

/**
 * Server administration, operational safety, chat filtering/logging, and staff tooling module.
 *
 * <p><b>Purpose:</b> Centralizes operational admin features for LHTRK:
 * <ul>
 *   <li>Staff dimension teleports ({@code /mayak}, {@code /overworld}) and hub spawn management
 *       ({@code /setmayakspawn}).</li>
 *   <li>Unified config hot-reload ({@code /lhtrkreload}, {@code /lr}) across all LHTRK modules.</li>
 *   <li>Scheduled daily &amp; on-demand technical restarts via {@link RestartScheduler}
 *       ({@code /techrestart}, {@code /tr}).</li>
 *   <li>Isolated OP sandbox testing via {@link TestModeManager} ({@code /testmode}, {@code /tm}).</li>
 *   <li>Daily append-only chat/join/leave audit logs via {@link ChatLogger}.</li>
 *   <li>Private Use Area (PUA) chat glyph filter preventing players from spoofing HUD/role icons.</li>
 *   <li>Mayak world integrity: automatic stale heightmap repair on chunk load, batched
 *       {@code /fixmayakmap} heightmap recalculation, and Wither Boss prevention/cleanup on Mayak.</li>
 * </ul>
 *
 * <p><b>Owned config &amp; data files:</b>
 * <ul>
 *   <li>{@code config/lhtrk_admin.json} — world display names, reload/teleport messages, and
 *       blocked PUA chat glyph settings.</li>
 *   <li>{@code config/lhtrk_restart.json} — managed by {@link RestartScheduler}.</li>
 *   <li>{@code config/lhtrk_testmode/} — managed by {@link TestModeManager}.</li>
 *   <li>{@code logs/chat/YYYY-MM-DD.log} — managed by {@link ChatLogger}.</li>
 * </ul>
 *
 * <p><b>Cross-module callers/dependencies:</b>
 * <ul>
 *   <li>Depends on {@link LhtrkAccessMod} for staff permission checks, {@link LhtrkAccessMod#MAYAK_DIM},
 *       Mayak spawn coordinates, and registers {@link TestModeManager#isInTestMode} via
 *       {@link LhtrkAccessMod#setTestModeCheck}.</li>
 *   <li>Invokes {@code reloadConfig()} across peer LHTRK modules on {@code /lhtrkreload}.</li>
 *   <li>Backed by 3 mixins in {@code lhtrk_sndct.admin.mixin}: {@code DistanceManagerMixin},
 *       {@code PlayerAdvancementsMixin}, and {@code WitherSkullBlockMixin}.</li>
 * </ul>
 *
 * <p><b>Key invariants:</b>
 * <ul>
 *   <li>Chat and command messages containing Private Use Area codepoints ({@code U+E000..U+F8FF})
 *       or configured {@code blockedChatChars} are cancelled before broadcast.</li>
 *   <li>{@code /fixmayakmap} processes at most 16 chunks per server tick via {@link #HEIGHTMAP_QUEUE}
 *       to avoid server watchdog stalls.</li>
 *   <li>Any {@link WitherBoss} loaded in {@code mayak:mayak} is immediately discarded (paired with
 *       {@code WitherSkullBlockMixin} blocking new spawns).</li>
 * </ul>
 */
public class LhtrkAdminMod implements ModInitializer {
    public static final String MOD_ID = "lhtrk_admin";
    public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    private static Path adminConfigPath;
    private static AdminConfig adminConfig = new AdminConfig();
    // Chunk coordinate queue ([chunkX, chunkZ]) drained at 16 chunks/tick by /fixmayakmap.
    private static final java.util.ArrayDeque<long[]> HEIGHTMAP_QUEUE = new java.util.ArrayDeque<>();
    private static java.util.function.BiConsumer<java.util.function.Supplier<Component>, Boolean> heightmapReply;
    private static int heightmapDoneCount = 0;
    private static int heightmapTotalCount = 0;
    private static final EnumSet<Heightmap.Types> ALL_HEIGHTMAP_TYPES = EnumSet.allOf(Heightmap.Types.class);

    public static class AdminConfig {
        public String mayakWorldName = "Маяк";
        public String overworldName = "Великі Землі";
        public String teleportPrefix = "✦ Телепортовано у світ: ";
        public String reloadSuccess = "✦ Конфіги всіх модів LHTRK перезавантажено!";
        public boolean blockPrivateUseChatGlyphs = true;
        public String blockedChatChars = "\uE001\uE002\uE003\uE004";
        public String blockedChatMessage = "◇ Це повідомлення містить заборонені символи інтерфейсу!";
    }

    @Override
    public void onInitialize() {
        ServerLifecycleEvents.SERVER_STARTING.register(server -> {
            HEIGHTMAP_QUEUE.clear();
            heightmapReply = null;
            heightmapDoneCount = 0;
            heightmapTotalCount = 0;
            adminConfigPath = server.getServerDirectory().resolve("config").resolve("lhtrk_admin.json");
            reloadAdminConfig();
            RestartScheduler.init(server, LOGGER);
            ChatLogger.init(server, LOGGER);
            TestModeManager.init(server);
            LhtrkAccessMod.setTestModeCheck(TestModeManager::isInTestMode);
            LhtrkAccessMod.setTestModePortalCheckHook(TestModeManager::isPortalLevelCheckEnabled);
            LhtrkAccessMod.setTestModeAdvancementsOverride(TestModeManager::getFakeAdvancementsOrMinusOne);
            LhtrkAccessMod.setTestModeRoleOverride(TestModeManager::getSimulatedRole);
        });
        ServerTickEvents.END_SERVER_TICK.register(server -> {
            RestartScheduler.onServerTick(server);
            tickHeightmapQueue(server);
        });

        ServerMessageEvents.ALLOW_CHAT_MESSAGE.register((message, sender, params) -> {
            if (containsBlockedUiGlyph(message.signedContent()) || containsBlockedUiGlyph(message.decoratedContent().getString())) {
                sender.sendSystemMessage(Component.literal(adminConfig.blockedChatMessage).withColor(0xFF5555));
                return false;
            }
            return true;
        });

        ServerMessageEvents.ALLOW_COMMAND_MESSAGE.register((message, source, params) -> {
            if (source.getEntity() instanceof ServerPlayer sender
                    && (containsBlockedUiGlyph(message.signedContent()) || containsBlockedUiGlyph(message.decoratedContent().getString()))) {
                sender.sendSystemMessage(Component.literal(adminConfig.blockedChatMessage).withColor(0xFF5555));
                return false;
            }
            return true;
        });

        ServerMessageEvents.CHAT_MESSAGE.register((message, sender, params) ->
                ChatLogger.logChat(sender.getName().getString(), message.signedContent()));

        ServerMessageEvents.COMMAND_MESSAGE.register((message, source, params) ->
                ChatLogger.logCommandMessage(source.getTextName(), message.signedContent()));

        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) ->
                ChatLogger.logJoin(handler.getPlayer().getName().getString()));

        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) ->
                ChatLogger.logLeave(handler.getPlayer().getName().getString()));

        ServerLivingEntityEvents.ALLOW_DAMAGE.register((entity, source, amount) -> {
            if (entity instanceof ServerPlayer player && TestModeManager.isPostExitInvulnerable(player)) {
                return false;
            }
            return true;
        });

        ServerChunkEvents.CHUNK_LOAD.register((world, chunk, newlyGenerated) -> {
            if (world.dimension().equals(LhtrkAccessMod.MAYAK_DIM) && hasStaleSurfaceHeightmap(chunk)) {
                Heightmap.primeHeightmaps(chunk, EnumSet.allOf(Heightmap.Types.class));
                chunk.markUnsaved();
            }
        });

        ServerEntityEvents.ENTITY_LOAD.register((entity, world) -> {
            if (world.dimension().equals(LhtrkAccessMod.MAYAK_DIM) && entity instanceof WitherBoss) {
                entity.discard();
            }
        });

        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) -> {
            for (String cmd : new String[]{"mayak", "mk"}) {
                dispatcher.register(Commands.literal(cmd)
                        .requires(LhtrkPerms.req(source -> source.getEntity() instanceof ServerPlayer && LhtrkAccessMod.hasStaffAccess(source)))
                        .executes(ctx -> {
                            ServerPlayer self = ctx.getSource().getPlayerOrException();
                            teleportToDimensionSpawn(self, LhtrkAccessMod.MAYAK_DIM, adminConfig.mayakWorldName, 0x00F5D4);
                            return 1;
                        })
                        .then(Commands.argument("target", EntityArgument.player())
                                .executes(ctx -> {
                                    ServerPlayer target = EntityArgument.getPlayer(ctx, "target");
                                    teleportToDimensionSpawn(target, LhtrkAccessMod.MAYAK_DIM, adminConfig.mayakWorldName, 0x00F5D4);
                                    ctx.getSource().sendSuccess(() -> Component.literal("✦ ")
                                            .append(Component.literal(target.getName().getString()).withColor(0x00F5D4))
                                            .append(" телепортовано у світ Маяк."), true);
                                    return 1;
                                })));
            }

            for (String cmd : new String[]{"overworld", "ow"}) {
                dispatcher.register(Commands.literal(cmd)
                        .requires(LhtrkPerms.req(source -> source.getEntity() instanceof ServerPlayer && LhtrkAccessMod.hasStaffAccess(source)))
                        .executes(ctx -> {
                            ServerPlayer self = ctx.getSource().getPlayerOrException();
                            teleportToDimensionSpawn(self, Level.OVERWORLD, adminConfig.overworldName, 0x55FF55);
                            return 1;
                        })
                        .then(Commands.argument("target", EntityArgument.player())
                                .executes(ctx -> {
                                    ServerPlayer target = EntityArgument.getPlayer(ctx, "target");
                                    teleportToDimensionSpawn(target, Level.OVERWORLD, adminConfig.overworldName, 0x55FF55);
                                    ctx.getSource().sendSuccess(() -> Component.literal("✦ ")
                                            .append(Component.literal(target.getName().getString()).withColor(0x55FF55))
                                            .append(" телепортовано у Великі Землі."), true);
                                    return 1;
                                })));
            }

            for (String cmd : new String[]{"setmayakspawn", "sms"}) {
                dispatcher.register(Commands.literal(cmd)
                        .requires(LhtrkPerms.req(source -> source.getEntity() instanceof ServerPlayer && LhtrkAccessMod.hasStaffAccess(source)))
                        .executes(ctx -> {
                            ServerPlayer self = ctx.getSource().getPlayerOrException();
                            LhtrkAccessMod.setMayakSpawn(self.getX(), self.getY(), self.getZ());
                            String coords = String.format(Locale.ROOT, "%.2f, %.2f, %.2f", self.getX(), self.getY(), self.getZ());
                            ctx.getSource().sendSuccess(() -> Component.literal("✦ Спавн Маяка оновлено: ")
                                    .append(Component.literal(coords).withColor(0x00F5D4)), true);
                            return 1;
                        }));
            }

            for (String cmdName : new String[]{"techrestart", "trestart", "tr"}) {
                dispatcher.register(Commands.literal(cmdName)
                        .requires(LhtrkPerms.req(LhtrkAccessMod::hasStaffAccess))
                        .executes(ctx -> {
                            RestartScheduler.startTechRestart(ctx.getSource().getServer(), RestartScheduler.getDefaultTechSeconds());
                            return 1;
                        })
                        .then(Commands.argument("seconds", IntegerArgumentType.integer(1, 3600))
                                .executes(ctx -> {
                                    int seconds = IntegerArgumentType.getInteger(ctx, "seconds");
                                    RestartScheduler.startTechRestart(ctx.getSource().getServer(), seconds);
                                    return 1;
                                }))
                        .then(Commands.literal("cancel")
                                .executes(ctx -> {
                                    if (!RestartScheduler.cancelRestart(ctx.getSource().getServer())) {
                                        ctx.getSource().sendFailure(Component.literal("◇ Немає активного перезавантаження для скасування."));
                                        return 0;
                                    }
                                    return 1;
                                })));
            }

            for (String cmd : new String[]{"lhtrkreload", "lr"}) {
                dispatcher.register(Commands.literal(cmd)
                        .requires(LhtrkPerms.req(LhtrkAccessMod::hasStaffAccess))
                        .executes(ctx -> {
                            reloadAllConfigs(ctx.getSource());
                            return 1;
                        }));
            }

            for (String cmd : new String[]{"fixmayakmap", "fmm"}) {
                dispatcher.register(Commands.literal(cmd)
                        .requires(LhtrkPerms.req(LhtrkAccessMod::hasStaffAccess))
                        .executes(ctx -> fixMayakHeightmaps(ctx.getSource().getServer(), ctx.getSource()::sendSuccess, 32))
                        .then(Commands.argument("radiusChunks", IntegerArgumentType.integer(1, 64))
                                .executes(ctx -> {
                                    int radius = IntegerArgumentType.getInteger(ctx, "radiusChunks");
                                    return fixMayakHeightmaps(ctx.getSource().getServer(), ctx.getSource()::sendSuccess, radius);
                                })));
            }

            for (String cmd : new String[]{"testmode", "tm"}) {
                dispatcher.register(Commands.literal(cmd)
                        .requires(LhtrkPerms.req(src -> LhtrkAccessMod.isConsoleOrOp(src)
                                || (src.getEntity() instanceof ServerPlayer sp && TestModeManager.isInTestMode(sp))))
                        .executes(ctx -> {
                            if (ctx.getSource().getEntity() instanceof ServerPlayer sp) {
                                TestModeGui.open(sp);
                                return 1;
                            }
                            return sendTestModeList(ctx.getSource());
                        })
                        .then(Commands.literal("gui")
                                .executes(ctx -> {
                                    TestModeGui.open(ctx.getSource().getPlayerOrException());
                                    return 1;
                                }))
                        .then(Commands.literal("menu")
                                .executes(ctx -> {
                                    TestModeGui.open(ctx.getSource().getPlayerOrException());
                                    return 1;
                                }))
                        .then(Commands.literal("players")
                                .requires(LhtrkPerms.req(LhtrkAccessMod::isConsoleOrOp))
                                .executes(ctx -> {
                                    TestModeGui.openPlayerPicker(ctx.getSource().getPlayerOrException());
                                    return 1;
                                }))
                        .then(Commands.literal("list")
                                .executes(ctx -> sendTestModeList(ctx.getSource())))
                        .then(Commands.literal("on")
                                .executes(ctx -> TestModeManager.enable(ctx.getSource().getPlayerOrException(), LOGGER))
                                .then(Commands.argument("target", EntityArgument.player())
                                        .requires(LhtrkPerms.req(LhtrkAccessMod::isConsoleOrOp))
                                        .executes(ctx -> TestModeManager.enableFor(ctx.getSource(), EntityArgument.getPlayer(ctx, "target"), LOGGER))))
                        .then(Commands.literal("off")
                                .executes(ctx -> TestModeManager.disable(ctx.getSource().getPlayerOrException(), LOGGER, false))
                                .then(Commands.literal("stay")
                                        .executes(ctx -> TestModeManager.disable(ctx.getSource().getPlayerOrException(), LOGGER, true)))
                                .then(Commands.argument("target", EntityArgument.player())
                                        .requires(LhtrkPerms.req(LhtrkAccessMod::isConsoleOrOp))
                                        .executes(ctx -> TestModeManager.disableFor(ctx.getSource(), EntityArgument.getPlayer(ctx, "target"), LOGGER, false))
                                        .then(Commands.literal("stay")
                                                .executes(ctx -> TestModeManager.disableFor(ctx.getSource(), EntityArgument.getPlayer(ctx, "target"), LOGGER, true)))))
                        .then(Commands.literal("stay")
                                .executes(ctx -> TestModeManager.disable(ctx.getSource().getPlayerOrException(), LOGGER, true)))
                        .then(Commands.literal("keep")
                                .executes(ctx -> TestModeManager.toggleSandbox(ctx.getSource().getPlayerOrException())))
                        .then(Commands.literal("sandbox")
                                .then(Commands.literal("on")
                                        .executes(ctx -> TestModeManager.setSandbox(ctx.getSource().getPlayerOrException(), true)))
                                .then(Commands.literal("off")
                                        .executes(ctx -> TestModeManager.setSandbox(ctx.getSource().getPlayerOrException(), false))))
                        .then(Commands.literal("clear")
                                .executes(ctx -> TestModeManager.clearTestInventory(ctx.getSource().getPlayerOrException(), LOGGER)))
                        .then(Commands.literal("reset")
                                .executes(ctx -> {
                                    TestModeManager.resetTestSettings(ctx.getSource().getPlayerOrException());
                                    return 1;
                                }))
                        .then(Commands.literal("portalcheck")
                                .then(Commands.literal("on")
                                        .executes(ctx -> {
                                            TestModeManager.setPortalLevelCheck(ctx.getSource().getPlayerOrException(), true);
                                            return 1;
                                        }))
                                .then(Commands.literal("off")
                                        .executes(ctx -> {
                                            TestModeManager.setPortalLevelCheck(ctx.getSource().getPlayerOrException(), false);
                                            return 1;
                                        })))
                        .then(Commands.literal("portal")
                                .then(Commands.literal("on")
                                        .executes(ctx -> {
                                            TestModeManager.setPortalLevelCheck(ctx.getSource().getPlayerOrException(), true);
                                            return 1;
                                        }))
                                .then(Commands.literal("off")
                                        .executes(ctx -> {
                                            TestModeManager.setPortalLevelCheck(ctx.getSource().getPlayerOrException(), false);
                                            return 1;
                                        })))
                        .then(Commands.literal("level")
                                .then(Commands.literal("reset")
                                        .executes(ctx -> {
                                            TestModeManager.setFakeAdvancements(ctx.getSource().getPlayerOrException(), null);
                                            return 1;
                                        }))
                                .then(Commands.argument("count", IntegerArgumentType.integer(0, 2000))
                                        .executes(ctx -> {
                                            TestModeManager.setFakeAdvancements(ctx.getSource().getPlayerOrException(), IntegerArgumentType.getInteger(ctx, "count"));
                                            return 1;
                                        })))
                        .then(Commands.literal("adv")
                                .then(Commands.literal("reset")
                                        .executes(ctx -> {
                                            TestModeManager.setFakeAdvancements(ctx.getSource().getPlayerOrException(), null);
                                            return 1;
                                        }))
                                .then(Commands.argument("count", IntegerArgumentType.integer(0, 2000))
                                        .executes(ctx -> {
                                            TestModeManager.setFakeAdvancements(ctx.getSource().getPlayerOrException(), IntegerArgumentType.getInteger(ctx, "count"));
                                            return 1;
                                        })))
                        .then(Commands.literal("xp")
                                .then(Commands.argument("level", IntegerArgumentType.integer(0, 1000))
                                        .executes(ctx -> {
                                            TestModeManager.setXpLevel(ctx.getSource().getPlayerOrException(), IntegerArgumentType.getInteger(ctx, "level"));
                                            return 1;
                                        })))
                        .then(Commands.literal("role")
                                .then(Commands.argument("role", StringArgumentType.word())
                                        .suggests((ctx, builder) -> LhtrkSuggest.suggest(
                                                java.util.List.of("none", "guest", "sub", "media", "moder"), builder))
                                        .executes(ctx -> {
                                            TestModeManager.setSimulatedRole(ctx.getSource().getPlayerOrException(), StringArgumentType.getString(ctx, "role"));
                                            return 1;
                                        }))));
            }
        });

        LOGGER.info("Модуль LHTRK sndct Admin завантажено!");
    }

    /**
     * Heuristic check for imported/edited Mayak chunks whose {@code WORLD_SURFACE} heightmap was
     * left stale (below Y=64) even though the chunk has non-empty sections at Y &gt;= 64.
     */
    private static boolean hasStaleSurfaceHeightmap(LevelChunk chunk) {
        int secIdx = chunk.getHighestFilledSectionIndex();
        if (secIdx < 0) return false;
        int secY = chunk.getSectionYFromSectionIndex(secIdx);
        if (secY < 4) return false; // Тільки для чанків із блоками на Y >= 64

        for (int x = 0; x < 16; x += 4) {
            for (int z = 0; z < 16; z += 4) {
                if (chunk.getHeight(Heightmap.Types.WORLD_SURFACE, x, z) > 64) {
                    return false;
                }
            }
        }
        return true;
    }

    /**
     * Enqueues a square grid of chunks centered on Mayak spawn for incremental heightmap repair.
     */
    private static int fixMayakHeightmaps(MinecraftServer server, java.util.function.BiConsumer<java.util.function.Supplier<Component>, Boolean> reply, int radius) {
        ServerLevel mayak = server.getLevel(LhtrkAccessMod.MAYAK_DIM);
        if (mayak == null) return 0;
        if (!HEIGHTMAP_QUEUE.isEmpty()) {
            reply.accept(() -> Component.literal("◇ Перерахунок висот уже виконується. Зачекай завершення.").withColor(0xFF2A85), false);
            return 0;
        }

        int centerCx = ((int) Math.floor(LhtrkAccessMod.getMayakSpawnX())) >> 4;
        int centerCz = ((int) Math.floor(LhtrkAccessMod.getMayakSpawnZ())) >> 4;
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                HEIGHTMAP_QUEUE.addLast(new long[]{centerCx + dx, centerCz + dz});
            }
        }
        heightmapDoneCount = 0;
        heightmapTotalCount = HEIGHTMAP_QUEUE.size();
        heightmapReply = reply;
        reply.accept(() -> Component.literal("⏳ Запущено поступовий перерахунок висот у " + heightmapTotalCount + " чанках Маяка (16/тік)...").withColor(0x00F5D4), true);
        return 1;
    }

    /**
     * Drains up to 16 queued chunks per tick, priming all heightmap types and marking them dirty.
     */
    private static void tickHeightmapQueue(MinecraftServer server) {
        if (HEIGHTMAP_QUEUE.isEmpty()) return;
        ServerLevel mayak = server.getLevel(LhtrkAccessMod.MAYAK_DIM);
        if (mayak == null) {
            HEIGHTMAP_QUEUE.clear();
            heightmapReply = null;
            return;
        }
        int processed = 0;
        while (processed < 16 && !HEIGHTMAP_QUEUE.isEmpty()) {
            long[] coords = HEIGHTMAP_QUEUE.pollFirst();
            LevelChunk chunk = mayak.getChunk((int) coords[0], (int) coords[1]);
            Heightmap.primeHeightmaps(chunk, ALL_HEIGHTMAP_TYPES);
            chunk.markUnsaved();
            heightmapDoneCount++;
            processed++;
        }
        if (HEIGHTMAP_QUEUE.isEmpty()) {
            int total = heightmapDoneCount;
            LOGGER.info("Перераховано висоти (Heightmaps) у {} чанках Маяка!", total);
            var reply = heightmapReply;
            heightmapReply = null;
            heightmapDoneCount = 0;
            heightmapTotalCount = 0;
            if (reply != null) {
                try {
                    reply.accept(() -> Component.literal("✦ Перераховано висоти (Heightmaps) у " + total + " чанках Маяка!").withColor(0x00F5D4), true);
                } catch (Exception e) {
                    LOGGER.warn("Не вдалося надіслати повідомлення про завершення /fixmayakmap: {}", e.getMessage());
                }
            }
        }
    }

    static void reloadAllConfigs(CommandSourceStack source) {
        LhtrkAccessMod.reloadConfig();
        LhtrkAfkMod.reloadConfig();
        LhtrkNightSkipperMod.reloadConfig();
        LhtrkPlaceholdersMod.reloadConfig();
        LhtrkPortalsMod.reloadConfig();
        LhtrkMilestonesMod.reloadConfig();
        LhtrkRoflMod.reloadConfig();
        reloadAdminConfig();
        RestartScheduler.reloadConfig(LOGGER);
        source.sendSuccess(() -> Component.literal(adminConfig.reloadSuccess).withColor(0x00F5D4), true);
    }

    private static int sendTestModeList(CommandSourceStack source) {
        var list = TestModeManager.getOnlineTestModePlayers(source.getServer());
        if (list.isEmpty()) {
            source.sendSuccess(() -> Component.literal("◇ Зараз ніхто не перебуває у тест-моді.").withColor(0xAAAAAA), false);
            return 1;
        }
        String names = String.join(", ", list.stream().map(p -> p.getName().getString()).toList());
        source.sendSuccess(() -> Component.literal("✦ У тест-моді онлайн (" + list.size() + "): " + names).withColor(0xFEE440), false);
        return 1;
    }

    static void teleportToDimensionSpawn(ServerPlayer player, ResourceKey<Level> targetDim, String worldNameUa, int color) {
        MinecraftServer server = player.level().getServer();
        if (server == null) return;
        ServerLevel destination = server.getLevel(targetDim);
        if (destination != null) {
            double x, y, z;
            if (targetDim.equals(LhtrkAccessMod.MAYAK_DIM)) {
                x = LhtrkAccessMod.getMayakSpawnX();
                y = LhtrkAccessMod.getMayakSpawnY();
                z = LhtrkAccessMod.getMayakSpawnZ();
            } else {
                var spawnPos = destination.getLevelData().getRespawnData().pos();
                x = spawnPos.getX() + 0.5;
                y = spawnPos.getY();
                z = spawnPos.getZ() + 0.5;
            }
            player.teleportTo(destination, x, y, z, Set.of(), player.getYRot(), player.getXRot(), true);
            player.sendSystemMessage(Component.literal(adminConfig.teleportPrefix)
                    .append(Component.literal(worldNameUa).withColor(color)));
        }
    }

    public static synchronized void reloadAdminConfig() {
        if (adminConfigPath == null) return;
        if (!Files.exists(adminConfigPath)) {
            saveAdminConfig();
            return;
        }
        try (Reader reader = Files.newBufferedReader(adminConfigPath, StandardCharsets.UTF_8)) {
            AdminConfig loaded = GSON.fromJson(reader, AdminConfig.class);
            if (loaded != null) {
                adminConfig = loaded;
            }
        } catch (IOException | JsonParseException e) {
            LOGGER.error("Помилка читання config/lhtrk_admin.json", e);
        }
    }

    private static void saveAdminConfig() {
        LhtrkJson.writeAtomic(adminConfigPath, adminConfig, GSON, LOGGER, "config/lhtrk_admin.json");
    }

    /**
     * Returns {@code true} if {@code text} contains any Unicode Private Use Area glyph
     * ({@code U+E000..U+F8FF}) or explicitly configured blocked UI character.
     */
    private static boolean containsBlockedUiGlyph(String text) {
        if (text == null || text.isEmpty()) return false;
        String extra = adminConfig.blockedChatChars != null ? adminConfig.blockedChatChars : "";
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (adminConfig.blockPrivateUseChatGlyphs && c >= '\uE000' && c <= '\uF8FF') {
                return true;
            }
            if (!extra.isEmpty() && extra.indexOf(c) >= 0) {
                return true;
            }
        }
        return false;
    }

}