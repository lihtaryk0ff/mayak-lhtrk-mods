package lhtrk_sndct.access.mixin;

import lhtrk_sndct.access.LhtrkAccessMod;
import net.minecraft.advancements.AdvancementHolder;
import net.minecraft.server.PlayerAdvancements;
import net.minecraft.server.level.ServerPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Prevents Guest players from earning progression advancements while still allowing root tabs.
 *
 * <p><b>Why it exists:</b> Guests explore the Mayak hub before receiving full-player access;
 * awarding real advancements during guest exploration would pollute their survival progression
 * and distort advancement-gated checks ({@code mayakMinAdvancements}, {@code creativeMinAdvancements}).
 *
 * <p><b>Target method:</b> {@code PlayerAdvancements#award(AdvancementHolder, String)} at {@code HEAD}.
 *
 * <p><b>Invariant protected:</b> Non-full players can only be awarded displayable root-tab
 * advancements (so the {@code L} Advancements UI remains browsable); all other criteria return
 * {@code false}.
 */
@Mixin(PlayerAdvancements.class)
public abstract class GuestAdvancementsMixin {
    @Shadow
    private ServerPlayer player;

    /**
     * Short-circuits {@code award} with {@code false} for Guests on any non-root advancement.
     */
    @Inject(method = "award", at = @At("HEAD"), cancellable = true)
    private void lhtrk$blockAdvancementsForGuests(AdvancementHolder holder, String criterion, CallbackInfoReturnable<Boolean> cir) {
        if (this.player != null && !LhtrkAccessMod.isFullPlayer(this.player)) {
            // Allow root tab advancements so Guests can open the L Advancements screen and browse available advancements
            if (holder != null && holder.value().parent().isEmpty() && holder.value().display().isPresent()) {
                return;
            }
            cir.setReturnValue(false);
        }
    }
}
