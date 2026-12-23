package lhtrk_sndct.access.mixin;

import lhtrk_sndct.access.LhtrkAccessMod;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Hides Guest players from mob enemy-detection sensors.
 *
 * <p><b>Why it exists:</b> Goal-based and Brain-based mob targeting both consult
 * {@code LivingEntity#canBeSeenAsEnemy()} (the same gate vanilla uses for Creative/Spectator
 * players). Returning {@code false} prevents mobs from ever noticing Guests in the first place,
 * complementing {@link MobTargetMixin}.
 *
 * <p><b>Target method:</b> {@code Player#canBeSeenAsEnemy()} at {@code HEAD}.
 *
 * <p><b>Invariant protected:</b> Guests are invisible to hostile mob aggro sensors.
 */
@Mixin(Player.class)
public abstract class PlayerTargetMixin {
    /**
     * Returns {@code false} for Guests so mob targeting AI ignores them like creative/spectator players.
     */
    @Inject(method = "canBeSeenAsEnemy", at = @At("HEAD"), cancellable = true)
    private void lhtrk$hideGuestFromMobs(CallbackInfoReturnable<Boolean> cir) {
        if ((Object) this instanceof ServerPlayer serverPlayer && !LhtrkAccessMod.isFullPlayer(serverPlayer)) {
            cir.setReturnValue(false);
        }
    }
}
