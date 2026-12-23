package lhtrk_sndct.placeholders.mixin;

import lhtrk_sndct.placeholders.CrossServerTabManager;
import net.minecraft.server.level.ServerPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Mixin into {@link ServerPlayer} that overrides TAB list sort order based on the player's
 * current dimension / server mode.
 *
 * <p><b>Why it exists:</b> Vanilla {@code ServerPlayer#getTabListOrder()} always returns {@code 0},
 * which causes all players to sort alphabetically regardless of dimension. Returning the priority
 * from {@link CrossServerTabManager#computeListOrder(ServerPlayer)} groups players in TAB by world
 * (Mayak &gt; Overworld &gt; Nether &gt; End &gt; Other &gt; Creative) consistently across both
 * vanilla packets and cross-server ghost entries.
 *
 * <p><b>Target method:</b> {@code ServerPlayer#getTabListOrder()} at {@code HEAD} (cancellable).
 *
 * <p><b>Invariant protected:</b> Every vanilla {@code ClientboundPlayerInfoUpdatePacket} built for
 * a local {@link ServerPlayer} automatically encodes the same dimension-priority {@code listOrder}
 * used by {@link CrossServerTabManager}.
 */
@Mixin(ServerPlayer.class)
public abstract class ServerPlayerTabOrderMixin {
    /** Returns the dimension-based TAB sort priority instead of vanilla's constant {@code 0}. */
    @Inject(method = "getTabListOrder", at = @At("HEAD"), cancellable = true)
    private void lhtrk$getTabListOrder(CallbackInfoReturnable<Integer> cir) {
        cir.setReturnValue(CrossServerTabManager.computeListOrder((ServerPlayer) (Object) this));
    }
}
