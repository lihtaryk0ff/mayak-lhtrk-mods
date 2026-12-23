package lhtrk_sndct.afk.mixin;

import lhtrk_sndct.afk.LhtrkAfkMod;
import net.minecraft.advancements.AdvancementHolder;
import net.minecraft.server.PlayerAdvancements;
import net.minecraft.server.level.ServerPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Mixin into {@link PlayerAdvancements} that blocks advancement criteria from completing while AFK.
 *
 * <p><b>Why it exists:</b> Prevents players from passively farming advancements (e.g. proximity,
 * mob-farm, or timed criteria) while standing AFK.
 *
 * <p><b>Target method:</b> {@code PlayerAdvancements#award(AdvancementHolder, String)} at
 * {@code HEAD} (cancellable).
 *
 * <p><b>Invariant protected:</b> No advancement criterion can be granted to an AFK player; the
 * method short-circuits with {@code false} without mutating advancement progress.
 */
@Mixin(PlayerAdvancements.class)
public abstract class PlayerAdvancementsMixin {
    @Shadow
    private ServerPlayer player;

    /**
     * Short-circuits {@code award} to {@code false} whenever the owning player is currently AFK.
     */
    @Inject(method = "award", at = @At("HEAD"), cancellable = true)
    private void lhtrk$blockAdvancementsWhenAfk(AdvancementHolder holder, String criterion, CallbackInfoReturnable<Boolean> cir) {
        if (this.player != null && LhtrkAfkMod.isAfk(this.player)) {
            cir.setReturnValue(false);
        }
    }
}
