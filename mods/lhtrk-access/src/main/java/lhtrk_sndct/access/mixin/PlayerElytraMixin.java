package lhtrk_sndct.access.mixin;

import lhtrk_sndct.access.LhtrkAccessMod;
import net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Disables Elytra gliding inside the {@code mayak:mayak} hub dimension for non-creative/spectator
 * players.
 *
 * <p><b>Why it exists:</b> Stopping fall-flying only in a server tick loop still allows brief
 * launch bursts and client/server desync; intercepting both glide-eligibility and fall-fly start
 * prevents elytra flight cleanly at the source (paired with the firework-boost check and tick
 * fallback in {@link LhtrkAccessMod}).
 *
 * <p><b>Target methods:</b> {@code Player#canGlide()} and {@code Player#tryToStartFallFlying()}
 * at {@code HEAD}.
 *
 * <p><b>Invariant protected:</b> Survival/Adventure players on {@link LhtrkAccessMod#MAYAK_DIM}
 * cannot start or sustain elytra gliding; attempting to start immediately resyncs motion and
 * sends an {@code ActionBarBus} alert.
 */
@Mixin(Player.class)
public abstract class PlayerElytraMixin {

    /**
     * Returns {@code false} from {@code canGlide} for non-creative/spectator players on Mayak.
     */
    @Inject(method = "canGlide", at = @At("HEAD"), cancellable = true)
    private void lhtrk$disableElytraGlideOnMayak(CallbackInfoReturnable<Boolean> cir) {
        if ((Object) this instanceof ServerPlayer sp
                && sp.level().dimension().equals(LhtrkAccessMod.MAYAK_DIM)
                && !sp.isCreative()
                && !sp.isSpectator()) {
            cir.setReturnValue(false);
        }
    }

    /**
     * Blocks {@code tryToStartFallFlying} on Mayak, resets client motion to prevent rubber-banding,
     * and notifies the player via {@link LhtrkAccessMod#sendElytraWarning}.
     */
    @Inject(method = "tryToStartFallFlying", at = @At("HEAD"), cancellable = true)
    private void lhtrk$blockStartFallFlyingOnMayak(CallbackInfoReturnable<Boolean> cir) {
        if ((Object) this instanceof ServerPlayer sp
                && sp.level().dimension().equals(LhtrkAccessMod.MAYAK_DIM)
                && !sp.isCreative()
                && !sp.isSpectator()) {
            sp.stopFallFlying();
            sp.connection.send(new ClientboundSetEntityMotionPacket(sp));
            LhtrkAccessMod.sendElytraWarning(sp);
            cir.setReturnValue(false);
        }
    }
}
