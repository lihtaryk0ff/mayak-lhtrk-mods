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

@Mixin(PlayerAdvancements.class)
public abstract class GuestAdvancementsMixin {
    @Shadow
    private ServerPlayer player;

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
