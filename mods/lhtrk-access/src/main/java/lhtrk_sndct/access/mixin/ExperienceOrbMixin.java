package lhtrk_sndct.access.mixin;

import lhtrk_sndct.access.LhtrkAccessMod;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Blocks Guest players from collecting {@link ExperienceOrb} entities.
 *
 * <p><b>Why it exists:</b> Fabric has no XP-orb pickup event, and Guests wandering near farms or
 * combat on Mayak would otherwise absorb experience orbs belonging to full players.
 *
 * <p><b>Target method:</b> {@code ExperienceOrb#playerTouch(Player)} at {@code HEAD}.
 *
 * <p><b>Invariant protected:</b> Guests ({@code !LhtrkAccessMod.isFullPlayer}) never consume
 * world XP orbs; the orb remains untouched for nearby full players.
 */
@Mixin(ExperienceOrb.class)
public abstract class ExperienceOrbMixin {
    /**
     * Cancels XP orb pickup at {@code HEAD} when the touching player is a Guest.
     */
    @Inject(method = "playerTouch", at = @At("HEAD"), cancellable = true)
    private void lhtrk$preventGuestXpPickup(Player player, CallbackInfo ci) {
        if (player instanceof ServerPlayer serverPlayer && !LhtrkAccessMod.isFullPlayer(serverPlayer)) {
            ci.cancel();
        }
    }
}
