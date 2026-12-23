package lhtrk_sndct.portals.mixin;

import lhtrk_sndct.portals.LhtrkPortalsMod;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.DispenserBlock;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Prevents dispensers from firing into or inside protected portal zones.
 *
 * <p><b>Why it exists:</b> Redstone dispensers placed just outside a portal's protected radius
 * could otherwise dispense water/lava buckets, flint-and-steel, TNT, or fire charges into the
 * portal frame, bypassing player {@code UseBlockCallback} checks.
 *
 * <p><b>Target method:</b> {@code DispenserBlock#dispenseFrom(ServerLevel, BlockState, BlockPos)}
 * at {@code HEAD}.
 *
 * <p><b>Invariant protected:</b> A dispenser cannot activate if either the dispenser itself or the
 * block directly in front of its facing direction is inside {@link LhtrkPortalsMod#isProtectedBlock}.
 */
@Mixin(DispenserBlock.class)
public abstract class DispenserBlockMixin {
    /**
     * Cancels dispensing when the dispenser block or its front target block is portal-protected.
     */
    @Inject(method = "dispenseFrom", at = @At("HEAD"), cancellable = true)
    private void lhtrk$protectPortalsFromDispensers(ServerLevel level, BlockState state, BlockPos pos, CallbackInfo ci) {
        Direction facing = state.getValue(DispenserBlock.FACING);
        if (LhtrkPortalsMod.isProtectedBlock(level, pos)
                || LhtrkPortalsMod.isProtectedBlock(level, pos.relative(facing))) {
            ci.cancel();
        }
    }
}
