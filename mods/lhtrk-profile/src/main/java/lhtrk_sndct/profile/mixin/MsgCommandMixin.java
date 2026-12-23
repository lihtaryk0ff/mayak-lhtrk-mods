package lhtrk_sndct.profile.mixin;

import lhtrk_sndct.profile.ProfileDialog;
import lhtrk_sndct.profile.ProfileStorage;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.PlayerChatMessage;
import net.minecraft.server.commands.MsgCommand;
import net.minecraft.server.level.ServerPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Collection;

/**
 * Mixin into vanilla {@link MsgCommand} ({@code /msg}, {@code /tell}, {@code /w}) that:
 * <ul>
 *   <li>Enforces mutual friendship ({@link ProfileStorage#isMutualFriend}) before allowing
 *       player-to-player whispers. Console and command blocks bypass this check.</li>
 *   <li>Prompts the sender with a clickable {@code /профіль <target>} link when a target
 *       is not a mutual friend, cancelling the vanilla whisper.</li>
 *   <li>Mirrors every delivered whisper into the Profile DM history and live-refreshes
 *       the recipient's open DM dialog via {@link ProfileDialog#mirrorChatMsgToDm}.</li>
 * </ul>
 */
@Mixin(MsgCommand.class)
public abstract class MsgCommandMixin {

    /**
     * Intercepts {@code MsgCommand#sendMessage} at HEAD to validate mutual friendship
     * across all non-self targets and mirror permitted whispers to Profile DMs.
     */
    @Inject(method = "sendMessage", at = @At("HEAD"), cancellable = true)
    private static void lhtrk$enforceFriendsAndMirrorDm(
            CommandSourceStack source,
            Collection<ServerPlayer> targets,
            PlayerChatMessage message,
            CallbackInfo ci
    ) {
        if (!(source.getEntity() instanceof ServerPlayer sender)) {
            return; // Console / command blocks unaffected
        }

        String rawText = message.signedContent();
        boolean blockedAny = false;

        for (ServerPlayer target : targets) {
            if (target == null || target.getUUID().equals(sender.getUUID())) {
                continue;
            }
            if (!ProfileStorage.isMutualFriend(sender.getUUID(), target.getUUID())) {
                blockedAny = true;
                String targetName = target.getName().getString();
                MutableComponent warn = Component.literal("◇ Писати в /msg гравцю ")
                        .withColor(0xFF5555)
                        .append(Component.literal(targetName).withStyle(s -> s.withColor(0xEF7FAA).withBold(true)))
                        .append(Component.literal(" можна лише якщо ви взаємні друзі!  ").withColor(0xFF5555))
                        .append(Component.literal("[Відкрити профіль]").withStyle(s -> s
                                .withColor(0xFEE440)
                                .withBold(true)
                                .withUnderlined(true)
                                .withClickEvent(new ClickEvent.RunCommand("/профіль " + targetName))
                                .withHoverEvent(new HoverEvent.ShowText(
                                        Component.literal("Відкрити профіль " + targetName + ", щоб додати в друзі")))));
                sender.sendSystemMessage(warn);
            }
        }

        if (blockedAny) {
            ci.cancel();
            return;
        }

        // Mutual friends confirmed -> mirror each message into Profile DM history & live-refresh open DM chats!
        for (ServerPlayer target : targets) {
            if (target == null || target.getUUID().equals(sender.getUUID())) {
                continue;
            }
            ProfileDialog.mirrorChatMsgToDm(sender, target, rawText);
        }
    }
}
