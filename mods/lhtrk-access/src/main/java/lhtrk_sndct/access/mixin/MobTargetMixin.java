package lhtrk_sndct.access.mixin;

import lhtrk_sndct.access.LhtrkAccessMod;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Prevents mobs from acquiring a Guest player as an attack target.
 *
 * <p><b>Why it exists:</b> Pairs with {@link PlayerTargetMixin} and periodic mob pacification in
 * {@link LhtrkAccessMod} to guarantee that Guests exploring Mayak never provoke hostile mobs or
 * creepers (which could otherwise explode near builds or chase Guests).
 *
 * <p><b>Target method:</b> {@code Mob#setTarget(LivingEntity)} at {@code HEAD}.
 *
 * <p><b>Invariant protected:</b> No {@link Mob} can assign a Guest {@link ServerPlayer} as its
 * target via standard AI or retaliation paths.
 */
@Mixin(Mob.class)
public abstract class MobTargetMixin {
    /**
     * Cancels {@code setTarget} at {@code HEAD} whenever the prospective target is a Guest.
     */
    @Inject(method = "setTarget", at = @At("HEAD"), cancellable = true)
    private void lhtrk$preventGuestTarget(LivingEntity target, CallbackInfo ci) {
        if (target instanceof ServerPlayer serverPlayer && !LhtrkAccessMod.isFullPlayer(serverPlayer)) {
            ci.cancel();
        }
    }
}
