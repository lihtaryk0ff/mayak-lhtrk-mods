package lhtrk_sndct.access.mixin;

import lhtrk_sndct.access.LhtrkAccessMod;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.FarmlandBlock;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Prevents Guest players from trampling farmland into dirt.
 *
 * <p><b>Why it exists:</b> Adventure mode and Fabric block-break callbacks do not prevent
 * {@link FarmlandBlock} from reverting to dirt when an entity jumps or falls onto it.
 *
 * <p><b>Target method:</b> {@code FarmlandBlock#fallOn(Level, BlockState, BlockPos, Entity, double)}
 * at {@code HEAD}.
 *
 * <p><b>Invariant protected:</b> Server-side farmland blocks cannot be griefed by Guests
 * jumping on crops.
 */
@Mixin(FarmlandBlock.class)
public abstract class FarmlandBlockMixin {
    /**
     * Cancels farmland trampling on the server when the falling entity is a Guest.
     */
    @Inject(method = "fallOn", at = @At("HEAD"), cancellable = true)
    private void lhtrk$preventGuestTrample(Level level, BlockState state, BlockPos pos, Entity entity, double fallDistance, CallbackInfo ci) {
        if (!level.isClientSide() && entity instanceof ServerPlayer serverPlayer && !LhtrkAccessMod.isFullPlayer(serverPlayer)) {
            ci.cancel();
        }
    }
}
