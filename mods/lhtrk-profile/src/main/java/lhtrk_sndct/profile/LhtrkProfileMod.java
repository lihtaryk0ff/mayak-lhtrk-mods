package lhtrk_sndct.profile;

import lhtrk_sndct.core.LhtrkPerms;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import lhtrk_sndct.access.LhtrkAccessMod;
import lhtrk_sndct.afk.LhtrkAfkMod;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import lhtrk_sndct.core.LhtrkSuggest;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Fabric entrypoint for the {@code lhtrk_profile} module.
 *
 * <p>Registers lifecycle hooks, join/disconnect listeners, and Brigadier commands for the
 * server-side player profile system:
 * <ul>
 *   <li><b>Data owned (via {@link ProfileStorage}):</b> {@code config/lhtrk_profiles/<uuid>.json},
 *       {@code config/lhtrk_profiles/<uuid>.rgb}, {@code config/lhtrk_profiles/index.json},
 *       {@code config/lhtrk_profiles/dms/<uuidA>_<uuidB>.json}, and
 *       {@code config/lhtrk_profile_badges.json}.</li>
 *   <li><b>Commands:</b> {@code /профіль} / {@code /п} / {@code /profile} / {@code /p}
 *       (with optional extended subcommands gated by {@code ProfileData.extendedCommands}),
 *       standalone {@code /друзі} / {@code /friends}, {@code /вітрини}, {@code /пп} / {@code /повідомлення},
 *       and staff-only {@code /badge} / {@code /бейдж}.</li>
 *   <li><b>Cross-module integrations:</b> {@link LhtrkAccessMod} (role/staff checks & whitelist lookup),
 *       {@link LhtrkAfkMod} (activity notification on DM send), and optional {@link ZonesBridge}
 *       (used by {@link ProfileDialog}).</li>
 *   <li><b>Rate limits:</b> 5 s cooldown on bio edits ({@code BIO_COOLDOWNS}) and 15 s cooldown
 *       on custom avatar URL downloads ({@code AVATAR_COOLDOWNS}), cleared on disconnect.</li>
 * </ul>
 */
public class LhtrkProfileMod implements ModInitializer {
    public static final String MOD_ID = "lhtrk_profile";
    public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);
    private static final Map<UUID, Long> BIO_COOLDOWNS = new java.util.concurrent.ConcurrentHashMap<>();
    private static final long BIO_COOLDOWN_MS = 5000L;
    private static final Map<UUID, Long> AVATAR_COOLDOWNS = new java.util.concurrent.ConcurrentHashMap<>();
    private static final long AVATAR_COOLDOWN_MS = 15_000L;

    @Override
    public void onInitialize() {
        ServerLifecycleEvents.SERVER_STARTING.register(server -> ProfileStorage.init(server, LOGGER));
        ServerLifecycleEvents.SERVER_STOPPING.register(server -> ProfileStorage.flushAndShutdown());

        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
            ServerPlayer sp = handler.getPlayer();
            ProfileStorage.updateSnapshot(sp);
            ProfileStorage.ProfileData myData = ProfileStorage.getOrCreate(sp.getUUID(), sp.getName().getString());
            AvatarManager.ensureSkinAvatarAsync(myData, sp);

            // Check unread Private Messages (ПП): notify ONLY if unread > 0; completely silent if 0!
            Map<UUID, Integer> unreadBySender = ProfileStorage.getUnreadDmCountsBySender(sp.getUUID());
            if (!unreadBySender.isEmpty()) {
                server.execute(() -> {
                    if (sp.hasDisconnected()) return;
                    int totalUnread = 0;
                    List<String> parts = new ArrayList<>();
                    UUID singleSenderUuid = null;
                    for (var entry : unreadBySender.entrySet()) {
                        totalUnread += entry.getValue();
                        ProfileStorage.ProfileData sProf = ProfileStorage.findByUuid(entry.getKey());
                        String sName = (sProf != null && sProf.name != null && !sProf.name.isBlank()) ? sProf.name : "Друг";
                        if (unreadBySender.size() == 1) {
                            singleSenderUuid = entry.getKey();
                        }
                        parts.add(sName + " (" + entry.getValue() + ")");
                    }
                    ClickEvent openDmEvent = (singleSenderUuid != null)
                            ? ProfileDialog.dmChatClickEvent(singleSenderUuid)
                            : ProfileDialog.dmInboxClickEvent();
                    MutableComponent msg = Component.literal("✉ У тебе " + totalUnread + " непрочитаних повідомлень у ПП від: ")
                            .withColor(0x00F5D4)
                            .append(Component.literal(String.join(", ", parts)).withStyle(s -> s.withColor(0xEF7FAA).withBold(true)))
                            .append(Component.literal("  "))
                            .append(Component.literal("[Відкрити ПП]").withStyle(s -> s.withColor(0xFEE440).withBold(true)
                                    .withClickEvent(openDmEvent)
                                    .withHoverEvent(new HoverEvent.ShowText(Component.literal("Натисни, щоб прочитати повідомлення")))));
                    sp.sendSystemMessage(msg);
                    ProfileDialog.playPrivateChime(sp, 0.6f, 1.2f);
                });
            }
        });

        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
            ServerPlayer sp = handler.getPlayer();
            ProfileDialog.clearActiveDmViewer(sp.getUUID());
            BIO_COOLDOWNS.remove(sp.getUUID());
            AVATAR_COOLDOWNS.remove(sp.getUUID());
            ProfileStorage.updateSnapshot(sp, true);
            ProfileStorage.onDisconnect(sp.getUUID());
        });

        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) -> {
            // Main profile commands: Ukrainian (/профіль, /п) + English (/profile, /p)
            for (String cmd : new String[]{"профіль", "п", "profile", "p"}) {
                dispatcher.register(buildProfileRootCommand(cmd));
            }

            // Standalone Ukrainian & English Friends commands: /друзі, /friends (extended commands only)
            for (String fCmd : new String[]{"друзі", "friends"}) {
                dispatcher.register(Commands.literal(fCmd)
                        .requires(LhtrkPerms.req(LhtrkProfileMod::hasExtendedCommands))
                        .executes(ctx -> {
                            ServerPlayer player = ctx.getSource().getPlayerOrException();
                            ProfileStorage.updateSnapshot(player);
                            ProfileStorage.ProfileData me = ProfileStorage.getOrCreate(player.getUUID(), player.getName().getString());
                            ProfileDialog.openFriendsDialog(player, me, 0, false);
                            return 1;
                        }));
            }

            // Standalone Ukrainian Showcases command: /вітрини (extended commands only)
            dispatcher.register(Commands.literal("вітрини")
                    .requires(LhtrkPerms.req(LhtrkProfileMod::hasExtendedCommands))
                    .executes(ctx -> {
                        ServerPlayer player = ctx.getSource().getPlayerOrException();
                        ProfileStorage.updateSnapshot(player);
                        ProfileStorage.ProfileData me = ProfileStorage.getOrCreate(player.getUUID(), player.getName().getString());
                        ProfileDialog.openShowcasesEditor(player, me);
                        return 1;
                    }));

            // Standalone Ukrainian Private Message commands: /пп, /повідомлення (extended commands only)
            for (String dmCmd : new String[]{"пп", "повідомлення"}) {
                dispatcher.register(buildDmCommand(dmCmd).requires(LhtrkPerms.req(LhtrkProfileMod::hasExtendedCommands)));
            }

            // Staff Badge commands: /badge, /бейдж
            for (String bCmd : new String[]{"badge", "бейдж"}) {
                dispatcher.register(buildBadgeCommand(bCmd));
            }

            // OP-only UI Tour command for automated live screenshot QA: /uitour <player> <theme> <screen>
            dispatcher.register(Commands.literal("uitour")
                    .requires(LhtrkPerms.req(LhtrkAccessMod::isConsoleOrOp))
                    .then(Commands.argument("player", StringArgumentType.word())
                            .then(Commands.argument("theme", StringArgumentType.word())
                                    .then(Commands.argument("screen", StringArgumentType.word())
                                            .executes(ctx -> {
                                                String pName = StringArgumentType.getString(ctx, "player");
                                                String themeId = StringArgumentType.getString(ctx, "theme");
                                                String screen = StringArgumentType.getString(ctx, "screen");
                                                ServerPlayer target = ctx.getSource().getServer().getPlayerList().getPlayerByName(pName);
                                                if (target == null) {
                                                    ctx.getSource().sendFailure(Component.literal("Player not online: " + pName));
                                                    return 0;
                                                }
                                                boolean ok = ProfileDialog.openTourScreen(target, themeId, screen);
                                                if (!ok) {
                                                    ctx.getSource().sendFailure(Component.literal("Unknown screen: " + screen));
                                                    return 0;
                                                }
                                                ctx.getSource().sendSuccess(() -> Component.literal("Opened " + themeId + "/" + screen + " for " + pName), false);
                                                return 1;
                                            })))));
        });

        LOGGER.info("Модуль LHTRK sndct Profile завантажено!");
    }

    /**
     * Checks whether the command source has opted into extended profile CLI commands
     * (toggled inside the Profile Settings dialog; console/non-player sources always pass).
     */
    private static boolean hasExtendedCommands(CommandSourceStack src) {
        if (LhtrkAccessMod.isConsoleOrOp(src)) return true;
        ServerPlayer sp = src.getPlayer();
        if (sp == null) return true;
        ProfileStorage.ProfileData d = ProfileStorage.getOrCreate(sp.getUUID(), sp.getName().getString());
        return d.extendedCommands;
    }

    /**
     * Builds the main {@code /профіль} / {@code /profile} Brigadier command tree including
     * avatar, theme, bio, wall, showcases, friends, DM, staff moderation, and target lookup.
     */
    private static LiteralArgumentBuilder<CommandSourceStack> buildProfileRootCommand(String rootLiteral) {
        LiteralArgumentBuilder<CommandSourceStack> root = Commands.literal(rootLiteral)
                .executes(ctx -> {
                    ServerPlayer player = ctx.getSource().getPlayerOrException();
                    ProfileStorage.updateSnapshot(player);
                    ProfileDialog.openProfile(player, ProfileStorage.getOrCreate(player.getUUID(), player.getName().getString()));
                    return 1;
                });

        // avatar / аватар (extended commands only)
        for (String avLit : new String[]{"avatar", "аватар"}) {
            LiteralArgumentBuilder<CommandSourceStack> avNode = Commands.literal(avLit)
                    .requires(LhtrkPerms.req(LhtrkProfileMod::hasExtendedCommands));
            for (String clrLit : new String[]{"clear", "очистити", "скинути"}) {
                avNode.then(Commands.literal(clrLit)
                        .executes(ctx -> {
                            ServerPlayer player = ctx.getSource().getPlayerOrException();
                            MinecraftServer server = ctx.getSource().getServer();
                            ProfileStorage.ProfileData data = ProfileStorage.getOrCreate(player.getUUID(), player.getName().getString());
                            AvatarManager.setCustomAvatarFromUrlAsync(data, "clear", () -> {
                                AvatarManager.ensureSkinAvatarAsync(data, player);
                                server.execute(() -> {
                                    if (player.hasDisconnected()) return;
                                    player.sendSystemMessage(Component.literal("✦ Кастомну аватарку скинуто до твого скіна.").withColor(0x00F5D4));
                                });
                            }, err -> server.execute(() -> {
                                if (player.hasDisconnected()) return;
                                player.sendSystemMessage(Component.literal("◇ " + err).withColor(0xFF5555));
                            }));
                            return 1;
                        }));
            }
            avNode.then(Commands.argument("url", StringArgumentType.greedyString())
                    .executes(ctx -> {
                        ServerPlayer player = ctx.getSource().getPlayerOrException();
                        MinecraftServer server = ctx.getSource().getServer();
                        if (!LhtrkAccessMod.isFullPlayer(player)) {
                            ctx.getSource().sendFailure(Component.literal("◇ Змінювати аватарку можуть лише гравці з доступом Гравця."));
                            return 0;
                        }
                        long now = System.currentTimeMillis();
                        long last = AVATAR_COOLDOWNS.getOrDefault(player.getUUID(), 0L);
                        if (now - last < AVATAR_COOLDOWN_MS) {
                            long left = (AVATAR_COOLDOWN_MS - (now - last)) / 1000L + 1;
                            ctx.getSource().sendFailure(Component.literal("◇ Зачекай ще " + left + " сек перед наступним завантаженням аватарки."));
                            return 0;
                        }
                        AVATAR_COOLDOWNS.put(player.getUUID(), now);

                        String url = StringArgumentType.getString(ctx, "url").trim();
                        ProfileStorage.ProfileData data = ProfileStorage.getOrCreate(player.getUUID(), player.getName().getString());
                        player.sendSystemMessage(Component.literal("⏳ Завантажую картинку аватарки...").withColor(0x94A3B8));
                        AvatarManager.setCustomAvatarFromUrlAsync(data, url,
                                () -> server.execute(() -> {
                                    if (player.hasDisconnected()) return;
                                    player.sendSystemMessage(Component.literal("✦ Аватарку профілю оновлено! Відкрий /профіль").withColor(0xEF7FAA));
                                }),
                                err -> server.execute(() -> {
                                    if (player.hasDisconnected()) return;
                                    player.sendSystemMessage(Component.literal("◇ " + err).withColor(0xFF5555));
                                }));
                        return 1;
                    }));
            root.then(avNode);
        }

        // theme / тема (extended commands only)
        for (String thLit : new String[]{"theme", "тема"}) {
            root.then(Commands.literal(thLit)
                    .requires(LhtrkPerms.req(LhtrkProfileMod::hasExtendedCommands))
                    .then(Commands.argument("style", StringArgumentType.word())
                            .suggests((ctx, builder) -> LhtrkSuggest.suggest(
                                    List.of("mono_dark", "mayak_light", "book", "grimoire", "темна", "світла", "сувій", "аметист"), builder))
                            .executes(ctx -> {
                                ServerPlayer player = ctx.getSource().getPlayerOrException();
                                String raw = StringArgumentType.getString(ctx, "style").trim().toLowerCase(Locale.ROOT);
                                String st = normalizeThemeAlias(raw);
                                if (st == null) {
                                    ctx.getSource().sendFailure(Component.literal("◇ Доступні теми: темна (mono_dark), світла (mayak_light), сувій (book), аметист (grimoire)."));
                                    return 0;
                                }
                                ProfileStorage.ProfileData data = ProfileStorage.getOrCreate(player.getUUID(), player.getName().getString());
                                data.theme = st;
                                ProfileStorage.save(data);
                                player.sendSystemMessage(Component.literal("✦ Тему профілю змінено на: " + st).withColor(0xEF7FAA));
                                ProfileDialog.openProfile(player, data);
                                return 1;
                            })));
        }

        // bio / біо (extended commands only)
        for (String bioLit : new String[]{"bio", "біо"}) {
            LiteralArgumentBuilder<CommandSourceStack> bioNode = Commands.literal(bioLit)
                    .requires(LhtrkPerms.req(LhtrkProfileMod::hasExtendedCommands));
            for (String clrLit : new String[]{"clear", "очистити"}) {
                bioNode.then(Commands.literal(clrLit)
                        .executes(ctx -> {
                            ServerPlayer player = ctx.getSource().getPlayerOrException();
                            ProfileStorage.ProfileData data = ProfileStorage.getOrCreate(player.getUUID(), player.getName().getString());
                            data.bio = "";
                            ProfileStorage.save(data);
                            player.sendSystemMessage(Component.literal("✦ Твоє біо очищено.").withColor(0x00F5D4));
                            return 1;
                        }));
            }
            bioNode.then(Commands.argument("text", StringArgumentType.greedyString())
                    .executes(ctx -> {
                        ServerPlayer player = ctx.getSource().getPlayerOrException();
                        if (!LhtrkAccessMod.isFullPlayer(player)) {
                            ctx.getSource().sendFailure(Component.literal("◇ Змінювати біо можуть лише гравці з доступом Гравця."));
                            return 0;
                        }
                        long now = System.currentTimeMillis();
                        long last = BIO_COOLDOWNS.getOrDefault(player.getUUID(), 0L);
                        if (now - last < BIO_COOLDOWN_MS) {
                            ctx.getSource().sendFailure(Component.literal("◇ Зачекай кілька секунд перед наступною зміною біо."));
                            return 0;
                        }
                        BIO_COOLDOWNS.put(player.getUUID(), now);
                        String text = ProfileDialog.sanitizePua(StringArgumentType.getString(ctx, "text")).trim();
                        if (text.length() > 300) {
                            text = text.substring(0, 300);
                        }
                        ProfileStorage.ProfileData data = ProfileStorage.getOrCreate(player.getUUID(), player.getName().getString());
                        data.bio = text;
                        ProfileStorage.save(data);
                        player.sendSystemMessage(Component.literal("✦ Біо оновлено: ").withColor(0x00F5D4)
                                .append(Component.literal(text).withColor(0xE2E8F0)));
                        return 1;
                    }));
            root.then(bioNode);
        }

        // wall / стіна (extended commands only)
        for (String wallLit : new String[]{"wall", "стіна"}) {
            root.then(Commands.literal(wallLit)
                    .requires(LhtrkPerms.req(LhtrkProfileMod::hasExtendedCommands))
                    .then(Commands.argument("target", StringArgumentType.word())
                            .suggests((ctx, builder) -> LhtrkSuggest.suggest(
                                    getSuggestedPlayerNames(ctx.getSource().getServer()), builder))
                            .then(Commands.argument("text", StringArgumentType.greedyString())
                                    .executes(ctx -> {
                                        ServerPlayer author = ctx.getSource().getPlayerOrException();
                                        if (!LhtrkAccessMod.isFullPlayer(author)) {
                                            ctx.getSource().sendFailure(Component.literal("◇ Залишати записи на стіні можуть лише гравці з доступом Гравця."));
                                            return 0;
                                        }
                                        String targetName = StringArgumentType.getString(ctx, "target");
                                        String text = ProfileDialog.sanitizePua(StringArgumentType.getString(ctx, "text")).trim();
                                        if (text.length() > 160) {
                                            text = text.substring(0, 160);
                                        }
                                        ProfileStorage.ProfileData target = resolveTarget(ctx.getSource().getServer(), targetName);
                                        if (target == null) {
                                            ctx.getSource().sendFailure(Component.literal("◇ Гравця '" + targetName + "' не знайдено."));
                                            return 0;
                                        }
                                        long rem = ProfileStorage.getRemainingWallCooldownMs(target, author.getUUID());
                                        if (rem > 0L) {
                                            ctx.getSource().sendFailure(Component.literal("◇ Залишати запис на стіні " + target.name + " можна раз на 24 год (залишилось: " + ProfileStorage.formatCooldown(rem) + ")."));
                                            return 0;
                                        }
                                        if (text.isEmpty()) {
                                            ctx.getSource().sendFailure(Component.literal("◇ Текст коментаря не може бути порожнім."));
                                            return 0;
                                        }
                                        ProfileStorage.addWallComment(target, author, text);
                                        author.sendSystemMessage(Component.literal("✦ Коментар додано на стіну " + target.name + "!").withColor(0x00F5D4));
                                        return 1;
                                    }))));
        }

        // showcases / вітрини (extended commands only)
        for (String shLit : new String[]{"showcases", "вітрини"}) {
            root.then(Commands.literal(shLit)
                    .requires(LhtrkPerms.req(LhtrkProfileMod::hasExtendedCommands))
                    .executes(ctx -> {
                        ServerPlayer player = ctx.getSource().getPlayerOrException();
                        ProfileStorage.updateSnapshot(player);
                        ProfileDialog.openShowcasesEditor(player, ProfileStorage.getOrCreate(player.getUUID(), player.getName().getString()));
                        return 1;
                    }));
        }

        // friends / друзі (extended commands only)
        for (String frLit : new String[]{"friends", "друзі"}) {
            root.then(Commands.literal(frLit)
                    .requires(LhtrkPerms.req(LhtrkProfileMod::hasExtendedCommands))
                    .executes(ctx -> {
                        ServerPlayer player = ctx.getSource().getPlayerOrException();
                        ProfileStorage.updateSnapshot(player);
                        ProfileDialog.openFriendsDialog(player, ProfileStorage.getOrCreate(player.getUUID(), player.getName().getString()), 0, false);
                        return 1;
                    }));
        }

        // dm / пп (extended commands only)
        for (String dmLit : new String[]{"dm", "пп"}) {
            root.then(buildDmCommand(dmLit).requires(LhtrkPerms.req(LhtrkProfileMod::hasExtendedCommands)));
        }

        // Staff: title / титул
        for (String titLit : new String[]{"title", "титул"}) {
            root.then(Commands.literal(titLit)
                    .requires(LhtrkPerms.req(LhtrkAccessMod::hasStaffAccess))
                    .then(Commands.argument("target", StringArgumentType.word())
                            .suggests((ctx, builder) -> LhtrkSuggest.suggest(
                                    getSuggestedPlayerNames(ctx.getSource().getServer()), builder))
                            .then(Commands.argument("text", StringArgumentType.greedyString())
                                    .executes(ctx -> {
                                        String targetName = StringArgumentType.getString(ctx, "target");
                                        String text = ProfileDialog.sanitizePua(StringArgumentType.getString(ctx, "text")).trim();
                                        ProfileStorage.ProfileData target = resolveTarget(ctx.getSource().getServer(), targetName);
                                        if (target == null) {
                                            ctx.getSource().sendFailure(Component.literal("◇ Гравця '" + targetName + "' не знайдено."));
                                            return 0;
                                        }
                                        if (text.equalsIgnoreCase("clear") || text.equalsIgnoreCase("очистити")) {
                                            target.title = "";
                                            ProfileStorage.save(target);
                                            ctx.getSource().sendSuccess(() -> Component.literal("◇ Титул для " + target.name + " знято.").withColor(0xFF2A85), true);
                                        } else {
                                            target.title = text.length() > 40 ? text.substring(0, 40) : text;
                                            ProfileStorage.save(target);
                                            ctx.getSource().sendSuccess(() -> Component.literal("✦ Для " + target.name + " встановлено титул: " + target.title).withColor(0xFEE440), true);
                                        }
                                        return 1;
                                    }))));
        }

        // Staff: clearbio / очиститибіо
        for (String cbLit : new String[]{"clearbio", "очиститибіо"}) {
            root.then(Commands.literal(cbLit)
                    .requires(LhtrkPerms.req(LhtrkAccessMod::hasStaffAccess))
                    .then(Commands.argument("target", StringArgumentType.word())
                            .suggests((ctx, builder) -> LhtrkSuggest.suggest(
                                    getSuggestedPlayerNames(ctx.getSource().getServer()), builder))
                            .executes(ctx -> {
                                String targetName = StringArgumentType.getString(ctx, "target");
                                ProfileStorage.ProfileData target = resolveTarget(ctx.getSource().getServer(), targetName);
                                if (target == null) {
                                    ctx.getSource().sendFailure(Component.literal("◇ Гравця '" + targetName + "' не знайдено."));
                                    return 0;
                                }
                                target.bio = "";
                                ProfileStorage.save(target);
                                ctx.getSource().sendSuccess(() -> Component.literal("✦ Біо гравця " + target.name + " очищено.").withColor(0x00F5D4), true);
                                return 1;
                            })));
        }

        // Target player profile: /профіль <нік>
        root.then(Commands.argument("target", StringArgumentType.word())
                .suggests((ctx, builder) -> LhtrkSuggest.suggest(
                        getSuggestedPlayerNames(ctx.getSource().getServer()), builder))
                .executes(ctx -> {
                    ServerPlayer viewer = ctx.getSource().getPlayerOrException();
                    String targetName = StringArgumentType.getString(ctx, "target");
                    ProfileStorage.ProfileData target = resolveTarget(ctx.getSource().getServer(), targetName);
                    if (target == null) {
                        ctx.getSource().sendFailure(Component.literal("◇ Профіль гравця '" + targetName + "' не знайдено."));
                        return 0;
                    }
                    ProfileDialog.openProfile(viewer, target);
                    return 1;
                }));

        return root;
    }

    /**
     * Builds the {@code /пп} / {@code /повідомлення} / {@code dm} command tree for opening
     * the DM inbox, opening a 1-on-1 chat dialog, or sending a direct message inline.
     */
    private static LiteralArgumentBuilder<CommandSourceStack> buildDmCommand(String literal) {
        return Commands.literal(literal)
                .executes(ctx -> {
                    ServerPlayer player = ctx.getSource().getPlayerOrException();
                    ProfileStorage.ProfileData me = ProfileStorage.getOrCreate(player.getUUID(), player.getName().getString());
                    ProfileDialog.openDmInboxDialog(player, me, 0);
                    return 1;
                })
                .then(Commands.argument("target", StringArgumentType.word())
                        .suggests((ctx, builder) -> LhtrkSuggest.suggest(
                                getSuggestedPlayerNames(ctx.getSource().getServer()), builder))
                        .executes(ctx -> {
                            ServerPlayer player = ctx.getSource().getPlayerOrException();
                            String targetName = StringArgumentType.getString(ctx, "target");
                            ProfileStorage.ProfileData target = resolveTarget(ctx.getSource().getServer(), targetName);
                            if (target == null) {
                                ctx.getSource().sendFailure(Component.literal("◇ Гравця '" + targetName + "' не знайдено."));
                                return 0;
                            }
                            if (player.getUUID().toString().equals(target.uuid)) {
                                ProfileDialog.openDmInboxDialog(player, target, 0);
                                return 1;
                            }
                            ProfileDialog.openDmChatDialog(player, target, 0);
                            return 1;
                        })
                        .then(Commands.argument("text", StringArgumentType.greedyString())
                                .executes(ctx -> {
                                    ServerPlayer sender = ctx.getSource().getPlayerOrException();
                                    String targetName = StringArgumentType.getString(ctx, "target");
                                    String text = StringArgumentType.getString(ctx, "text").trim();
                                    ProfileStorage.ProfileData target = resolveTarget(ctx.getSource().getServer(), targetName);
                                    if (target == null) {
                                        ctx.getSource().sendFailure(Component.literal("◇ Гравця '" + targetName + "' не знайдено."));
                                        return 0;
                                    }
                                    if (sender.getUUID().toString().equals(target.uuid)) {
                                        ctx.getSource().sendFailure(Component.literal("◇ Не можна писати в ПП самому собі."));
                                        return 0;
                                    }
                                    LhtrkAfkMod.notifyActivity(sender);
                                    return ProfileDialog.sendAndNotifyDm(sender, target, text, true) ? 1 : 0;
                                })));
    }

    /**
     * Builds the staff-only {@code /badge} / {@code /бейдж} command tree
     * ({@code list}, {@code reload}, {@code give}, {@code take}).
     */
    private static LiteralArgumentBuilder<CommandSourceStack> buildBadgeCommand(String literal) {
        return Commands.literal(literal)
                .requires(LhtrkPerms.req(LhtrkAccessMod::hasStaffAccess))
                .then(Commands.literal("list")
                        .executes(ctx -> {
                            var badges = ProfileStorage.getBadges();
                            String list = String.join(", ", badges.keySet());
                            ctx.getSource().sendSuccess(() -> Component.literal("✦ Бейджі (" + badges.size() + "): " + list).withColor(0xFEE440), false);
                            return 1;
                        }))
                .then(Commands.literal("reload")
                        .executes(ctx -> {
                            ProfileStorage.reloadBadges(LOGGER);
                            ctx.getSource().sendSuccess(() -> Component.literal("✦ Бейджі перезавантажено з config/lhtrk_profile_badges.json.").withColor(0x00F5D4), true);
                            return 1;
                        }))
                .then(Commands.literal("give")
                        .then(Commands.argument("target", StringArgumentType.word())
                                .suggests((ctx, builder) -> LhtrkSuggest.suggest(
                                        getSuggestedPlayerNames(ctx.getSource().getServer()), builder))
                                .then(Commands.argument("badgeId", StringArgumentType.word())
                                        .suggests((ctx, builder) -> LhtrkSuggest.suggest(
                                                ProfileStorage.getBadges().keySet(), builder))
                                        .executes(ctx -> {
                                            String targetName = StringArgumentType.getString(ctx, "target");
                                            String badgeId = StringArgumentType.getString(ctx, "badgeId");
                                            ProfileStorage.ProfileData target = resolveTarget(ctx.getSource().getServer(), targetName);
                                            if (target == null) {
                                                ctx.getSource().sendFailure(Component.literal("◇ Гравця '" + targetName + "' не знайдено."));
                                                return 0;
                                            }
                                            ProfileStorage.BadgeDef def = ProfileStorage.getBadge(badgeId);
                                            if (def == null) {
                                                ctx.getSource().sendFailure(Component.literal("◇ Бейдж '" + badgeId + "' не знайдено. Список: /badge list"));
                                                return 0;
                                            }
                                            if (!target.customBadges.contains(badgeId)) {
                                                target.customBadges.add(badgeId);
                                                ProfileStorage.putIntoFirstEmptySlot(target.showcaseBadges, badgeId);
                                                ProfileStorage.save(target);
                                            }
                                            ctx.getSource().sendSuccess(() -> Component.literal("✦ Гравцю " + target.name + " видано бейдж: " + def.name).withColor(0xFEE440), true);
                                            return 1;
                                        }))))
                .then(Commands.literal("take")
                        .then(Commands.argument("target", StringArgumentType.word())
                                .suggests((ctx, builder) -> LhtrkSuggest.suggest(
                                        getSuggestedPlayerNames(ctx.getSource().getServer()), builder))
                                .then(Commands.argument("badgeId", StringArgumentType.word())
                                        .suggests((ctx, builder) -> LhtrkSuggest.suggest(
                                                ProfileStorage.getBadges().keySet(), builder))
                                        .executes(ctx -> {
                                            String targetName = StringArgumentType.getString(ctx, "target");
                                            String badgeId = StringArgumentType.getString(ctx, "badgeId");
                                            ProfileStorage.ProfileData target = resolveTarget(ctx.getSource().getServer(), targetName);
                                            if (target == null) {
                                                ctx.getSource().sendFailure(Component.literal("◇ Гравця '" + targetName + "' не знайдено."));
                                                return 0;
                                            }
                                            target.customBadges.remove(badgeId);
                                            ProfileStorage.clearValueFromSlots(target.showcaseBadges, badgeId);
                                            if (badgeId.equals(target.pinnedBadge)) {
                                                target.pinnedBadge = "";
                                            }
                                            ProfileStorage.save(target);
                                            ctx.getSource().sendSuccess(() -> Component.literal("◇ Бейдж '" + badgeId + "' знято з " + target.name + ".").withColor(0xFF2A85), true);
                                            return 1;
                                        }))));
    }

    private static String normalizeThemeAlias(String raw) {
        return switch (raw) {
            case "mono_dark", "dark", "темна", "графіт" -> "mono_dark";
            case "mayak_light", "light", "світла", "шовк" -> "mayak_light";
            case "book", "сувій", "книга" -> "book";
            case "grimoire", "гримуар", "аметист" -> "grimoire";
            default -> null;
        };
    }

    private static List<String> getSuggestedPlayerNames(MinecraftServer server) {
        Map<String, String> names = new LinkedHashMap<>();
        for (String n : LhtrkAccessMod.getAllWhitelistedNames()) {
            names.putIfAbsent(n.toLowerCase(Locale.ROOT), n);
        }
        for (String n : ProfileStorage.getKnownNames()) {
            names.putIfAbsent(n.toLowerCase(Locale.ROOT), n);
        }
        if (server != null) {
            for (ServerPlayer sp : server.getPlayerList().getPlayers()) {
                String n = sp.getName().getString();
                names.putIfAbsent(n.toLowerCase(Locale.ROOT), n);
            }
        }
        List<String> sorted = new ArrayList<>(names.values());
        sorted.sort(String.CASE_INSENSITIVE_ORDER);
        return sorted;
    }

    /**
     * Resolves a player profile by username, checking online players first, then the local
     * profile index, and finally provisioning a stub profile from {@link LhtrkAccessMod} whitelist data.
     */
    private static ProfileStorage.ProfileData resolveTarget(MinecraftServer server, String name) {
        ServerPlayer online = server.getPlayerList().getPlayerByName(name);
        if (online != null) {
            ProfileStorage.updateSnapshot(online);
            return ProfileStorage.getOrCreate(online.getUUID(), online.getName().getString());
        }
        ProfileStorage.ProfileData existing = ProfileStorage.findByName(name);
        if (existing != null) {
            return existing;
        }
        LhtrkAccessMod.SubscriberEntry sub = LhtrkAccessMod.findWhitelistedByName(name);
        if (sub != null && sub.uuid != null && !sub.uuid.isBlank()) {
            try {
                UUID uuid = UUID.fromString(sub.uuid.trim());
                ProfileStorage.ProfileData created = ProfileStorage.getOrCreate(uuid, sub.name);
                created.stats.role = LhtrkAccessMod.getRoleForUuidOrName(uuid, sub.name);
                ProfileStorage.save(created);
                return created;
            } catch (IllegalArgumentException ignored) {
            }
        }
        return null;
    }
}
