package lhtrk_sndct.access.mixin;

import lhtrk_sndct.access.LhtrkAccessMod;
import net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(Player.class)
public abstract class PlayerElytraMixin {

    @Inject(method = "canGlide", at = @At("HEAD"), cancellable = true)
    private void lhtrk$disableElytraGlideOnMayak(CallbackInfoReturnable<Boolean> cir) {
        if ((Object) this instanceof ServerPlayer sp
                && sp.level().dimension().equals(LhtrkAccessMod.MAYAK_DIM)
                && !sp.isCreative()
                && !sp.isSpectator()) {
            cir.setReturnValue(false);
        }
    }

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
