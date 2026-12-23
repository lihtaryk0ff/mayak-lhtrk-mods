package lhtrk_sndct.admin.mixin;

import lhtrk_sndct.admin.TestModeManager;
import net.minecraft.advancements.AdvancementHolder;
import net.minecraft.server.PlayerAdvancements;
import net.minecraft.server.level.ServerPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Suppresses all advancement awards while an admin is in {@link TestModeManager} test mode.
 *
 * <p><b>Why it exists:</b> Entering test mode temporarily replaces the admin's advancement file
 * with an empty JSON; without blocking {@code award}, picking up items or flying around in
 * Creative test mode would re-trigger advancement toasts, chat broadcasts, and datapack rewards.
 *
 * <p><b>Target method:</b> {@code PlayerAdvancements#award(AdvancementHolder, String)} at {@code HEAD}.
 *
 * <p><b>Invariant protected:</b> No advancement criterion can be granted to a player while
 * {@link TestModeManager#isInTestMode(ServerPlayer)} is {@code true}.
 */
@Mixin(PlayerAdvancements.class)
public abstract class PlayerAdvancementsMixin {
    @Shadow
    private ServerPlayer player;

    /**
     * Short-circuits {@code award} with {@code false} for players currently in test mode.
     */
    @Inject(method = "award", at = @At("HEAD"), cancellable = true)
    private void lhtrk$blockAdvancementsInTestMode(AdvancementHolder holder, String criterion, CallbackInfoReturnable<Boolean> cir) {
        if (this.player != null && TestModeManager.isInTestMode(this.player)) {
            cir.setReturnValue(false);
        }
    }
}
