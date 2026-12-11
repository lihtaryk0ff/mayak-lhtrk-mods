package lhtrk_sndct.profile;

import com.mojang.brigadier.arguments.StringArgumentType;
import lhtrk_sndct.access.LhtrkAccessMod;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class LhtrkProfileMod implements ModInitializer {
    public static final String MOD_ID = "lhtrk_profile";
    public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

    @Override
    public void onInitialize() {
        ServerLifecycleEvents.SERVER_STARTING.register(server -> ProfileStorage.init(server, LOGGER));

        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
            ServerPlayer sp = handler.getPlayer();
            ProfileStorage.updateSnapshot(sp);
            AvatarManager.ensureSkinAvatarAsync(ProfileStorage.getOrCreate(sp.getUUID(), sp.getName().getString()), sp);
        });

        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) ->
                ProfileStorage.updateSnapshot(handler.getPlayer()));

        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) -> {
            for (String cmd : new String[]{"profile", "p"}) {
                dispatcher.register(Commands.literal(cmd)
                        .executes(ctx -> {
                            ServerPlayer player = ctx.getSource().getPlayerOrException();
                            ProfileStorage.updateSnapshot(player);
                            ProfileDialog.openProfile(player, ProfileStorage.getOrCreate(player.getUUID(), player.getName().getString()));
                            return 1;
                        })
                        .then(Commands.literal("avatar")
                                .then(Commands.literal("clear")
                                        .executes(ctx -> {
                                            ServerPlayer player = ctx.getSource().getPlayerOrException();
                                            ProfileStorage.ProfileData data = ProfileStorage.getOrCreate(player.getUUID(), player.getName().getString());
                                            AvatarManager.setCustomAvatarFromUrlAsync(data, "clear", () -> {
                                                AvatarManager.ensureSkinAvatarAsync(data, player);
                                                player.sendSystemMessage(Component.literal("✦ Кастомну аватарку скинуто до твого скіна.").withColor(0x00F5D4));
                                            }, err -> player.sendSystemMessage(Component.literal("◇ " + err).withColor(0xFF5555)));
                                            return 1;
                                        }))
                                .then(Commands.argument("url", StringArgumentType.greedyString())
                                        .executes(ctx -> {
                                            ServerPlayer player = ctx.getSource().getPlayerOrException();
                                            String url = StringArgumentType.getString(ctx, "url").trim();
                                            ProfileStorage.ProfileData data = ProfileStorage.getOrCreate(player.getUUID(), player.getName().getString());
                                            player.sendSystemMessage(Component.literal("⏳ Завантажую картинку аватарки...").withColor(0x94A3B8));
                                            AvatarManager.setCustomAvatarFromUrlAsync(data, url,
                                                    () -> player.sendSystemMessage(Component.literal("✦ Аватарку профілю оновлено (256×256 HD)! Відкрий /p").withColor(0xEF7FAA)),
                                                    err -> player.sendSystemMessage(Component.literal("◇ " + err).withColor(0xFF5555)));
                                            return 1;
                                        })))
                        .then(Commands.literal("theme")
                                .then(Commands.argument("style", StringArgumentType.word())
                                        .suggests((ctx, builder) -> SharedSuggestionProvider.suggest(
                                                java.util.List.of("dark", "light", "midnight", "book", "grimoire"), builder))
                                        .executes(ctx -> {
                                            ServerPlayer player = ctx.getSource().getPlayerOrException();
                                            String st = StringArgumentType.getString(ctx, "style").trim().toLowerCase();
                                            if (!st.equals("light") && !st.equals("dark") && !st.equals("midnight")
                                                    && !st.equals("book") && !st.equals("grimoire")) {
                                                ctx.getSource().sendFailure(Component.literal("◇ Доступні стилі профілю: dark, light, midnight, book, grimoire."));
                                                return 0;
                                            }
                                            ProfileStorage.ProfileData data = ProfileStorage.getOrCreate(player.getUUID(), player.getName().getString());
                                            data.theme = st;
                                            ProfileStorage.save(data);
                                            player.sendSystemMessage(Component.literal("✦ Тему профілю змінено на: " + st).withColor(0xEF7FAA));
                                            ProfileDialog.openProfile(player, data);
                                            return 1;
                                        })))
                        .then(Commands.literal("bio")
                                .then(Commands.literal("clear")
                                        .executes(ctx -> {
                                            ServerPlayer player = ctx.getSource().getPlayerOrException();
                                            ProfileStorage.ProfileData data = ProfileStorage.getOrCreate(player.getUUID(), player.getName().getString());
                                            data.bio = "";
                                            ProfileStorage.save(data);
                                            player.sendSystemMessage(Component.literal("✦ Твоє біо очищено.").withColor(0x00F5D4));
                                            return 1;
                                        }))
                                .then(Commands.argument("text", StringArgumentType.greedyString())
                                        .executes(ctx -> {
                                            ServerPlayer player = ctx.getSource().getPlayerOrException();
                                            String text = StringArgumentType.getString(ctx, "text").trim();
                                            if (text.length() > 200) {
                                                text = text.substring(0, 200);
                                            }
                                            ProfileStorage.ProfileData data = ProfileStorage.getOrCreate(player.getUUID(), player.getName().getString());
                                            data.bio = text;
                                            ProfileStorage.save(data);
                                            player.sendSystemMessage(Component.literal("✦ Біо оновлено: ").withColor(0x00F5D4)
                                                    .append(Component.literal(text).withColor(0xE2E8F0)));
                                            return 1;
                                        })))
                        .then(Commands.literal("wall")
                                .then(Commands.argument("target", StringArgumentType.word())
                                        .suggests((ctx, builder) -> SharedSuggestionProvider.suggest(
                                                getSuggestedPlayerNames(ctx.getSource().getServer()), builder))
                                        .then(Commands.argument("text", StringArgumentType.greedyString())
                                                .executes(ctx -> {
                                                    ServerPlayer author = ctx.getSource().getPlayerOrException();
                                                    String targetName = StringArgumentType.getString(ctx, "target");
                                                    String text = StringArgumentType.getString(ctx, "text").trim();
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
                                                }))))
                        .then(Commands.literal("title")
                                .requires(LhtrkAccessMod::hasStaffAccess)
                                .then(Commands.argument("target", StringArgumentType.word())
                                        .suggests((ctx, builder) -> SharedSuggestionProvider.suggest(
                                                getSuggestedPlayerNames(ctx.getSource().getServer()), builder))
                                        .then(Commands.argument("text", StringArgumentType.greedyString())
                                                .executes(ctx -> {
                                                    String targetName = StringArgumentType.getString(ctx, "target");
                                                    String text = StringArgumentType.getString(ctx, "text").trim();
                                                    ProfileStorage.ProfileData target = resolveTarget(ctx.getSource().getServer(), targetName);
                                                    if (target == null) {
                                                        ctx.getSource().sendFailure(Component.literal("◇ Гравця '" + targetName + "' не знайдено."));
                                                        return 0;
                                                    }
                                                    if (text.equalsIgnoreCase("clear")) {
                                                        target.title = "";
                                                        ProfileStorage.save(target);
                                                        ctx.getSource().sendSuccess(() -> Component.literal("◇ Титул для " + target.name + " знято.").withColor(0xFF2A85), true);
                                                    } else {
                                                        target.title = text.length() > 40 ? text.substring(0, 40) : text;
                                                        ProfileStorage.save(target);
                                                        ctx.getSource().sendSuccess(() -> Component.literal("✦ Для " + target.name + " встановлено титул: " + target.title).withColor(0xFEE440), true);
                                                    }
                                                    return 1;
                                                }))))
                        .then(Commands.literal("clearbio")
                                .requires(LhtrkAccessMod::hasStaffAccess)
                                .then(Commands.argument("target", StringArgumentType.word())
                                        .suggests((ctx, builder) -> SharedSuggestionProvider.suggest(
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
                                        })))
                        .then(Commands.argument("target", StringArgumentType.word())
                                .suggests((ctx, builder) -> SharedSuggestionProvider.suggest(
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
                                })));
            }

            dispatcher.register(Commands.literal("badge")
                    .requires(LhtrkAccessMod::hasStaffAccess)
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
                                    .suggests((ctx, builder) -> SharedSuggestionProvider.suggest(
                                            getSuggestedPlayerNames(ctx.getSource().getServer()), builder))
                                    .then(Commands.argument("badgeId", StringArgumentType.word())
                                            .suggests((ctx, builder) -> SharedSuggestionProvider.suggest(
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
                                                    if (target.showcaseBadges.size() < 5 && !target.showcaseBadges.contains(badgeId)) {
                                                        target.showcaseBadges.add(badgeId);
                                                    }
                                                    ProfileStorage.save(target);
                                                }
                                                ctx.getSource().sendSuccess(() -> Component.literal("✦ Гравцю " + target.name + " видано бейдж: " + def.name).withColor(0xFEE440), true);
                                                return 1;
                                            }))))
                    .then(Commands.literal("take")
                            .then(Commands.argument("target", StringArgumentType.word())
                                    .suggests((ctx, builder) -> SharedSuggestionProvider.suggest(
                                            getSuggestedPlayerNames(ctx.getSource().getServer()), builder))
                                    .then(Commands.argument("badgeId", StringArgumentType.word())
                                            .suggests((ctx, builder) -> SharedSuggestionProvider.suggest(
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
                                                target.showcaseBadges.remove(badgeId);
                                                if (badgeId.equals(target.pinnedBadge)) {
                                                    target.pinnedBadge = "";
                                                }
                                                ProfileStorage.save(target);
                                                ctx.getSource().sendSuccess(() -> Component.literal("◇ Бейдж '" + badgeId + "' знято з " + target.name + ".").withColor(0xFF2A85), true);
                                                return 1;
                                            })))));
        });

        LOGGER.info("Модуль LHTRK sndct Profile завантажено!");
    }

    private static java.util.List<String> getSuggestedPlayerNames(MinecraftServer server) {
        java.util.Map<String, String> names = new java.util.LinkedHashMap<>();
        for (String n : LhtrkAccessMod.getAllWhitelistedNames()) {
            names.putIfAbsent(n.toLowerCase(java.util.Locale.ROOT), n);
        }
        for (String n : ProfileStorage.getKnownNames()) {
            names.putIfAbsent(n.toLowerCase(java.util.Locale.ROOT), n);
        }
        if (server != null) {
            for (ServerPlayer sp : server.getPlayerList().getPlayers()) {
                String n = sp.getName().getString();
                names.putIfAbsent(n.toLowerCase(java.util.Locale.ROOT), n);
            }
        }
        java.util.List<String> sorted = new java.util.ArrayList<>(names.values());
        sorted.sort(String.CASE_INSENSITIVE_ORDER);
        return sorted;
    }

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
                java.util.UUID uuid = java.util.UUID.fromString(sub.uuid.trim());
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
