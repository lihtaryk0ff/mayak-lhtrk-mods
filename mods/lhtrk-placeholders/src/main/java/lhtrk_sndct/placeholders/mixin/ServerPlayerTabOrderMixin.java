package lhtrk_sndct.placeholders.mixin;

import lhtrk_sndct.placeholders.CrossServerTabManager;
import net.minecraft.server.level.ServerPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(ServerPlayer.class)
public abstract class ServerPlayerTabOrderMixin {
    @Inject(method = "getTabListOrder", at = @At("HEAD"), cancellable = true)
    private void lhtrk$getTabListOrder(CallbackInfoReturnable<Integer> cir) {
        cir.setReturnValue(CrossServerTabManager.computeListOrder((ServerPlayer) (Object) this));
    }
}
