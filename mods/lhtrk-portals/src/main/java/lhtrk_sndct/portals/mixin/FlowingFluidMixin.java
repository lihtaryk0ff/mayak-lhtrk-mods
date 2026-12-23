package lhtrk_sndct.portals.mixin;

import lhtrk_sndct.portals.LhtrkPortalsMod;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FlowingFluid;
import net.minecraft.world.level.material.FluidState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Prevents water and lava from flowing into protected portal zones.
 *
 * <p><b>Why it exists:</b> Players could otherwise place water or lava outside a portal's
 * {@code protectRadius} and let it flow into the portal volume to flood or grief it.
 *
 * <p><b>Target method:</b>
 * {@code FlowingFluid#spreadTo(LevelAccessor, BlockPos, BlockState, Direction, FluidState)} at {@code HEAD}.
 *
 * <p><b>Invariant protected:</b> Fluids never spread into any block matched by
 * {@link LhtrkPortalsMod#isProtectedBlock(Level, BlockPos)}.
 */
@Mixin(FlowingFluid.class)
public abstract class FlowingFluidMixin {
    /**
     * Cancels fluid spread at {@code HEAD} when the destination block is inside a protected portal zone.
     */
    @Inject(method = "spreadTo", at = @At("HEAD"), cancellable = true)
    private void lhtrk$protectPortalsFromFluids(LevelAccessor level, BlockPos pos, BlockState state,
                                                Direction direction, FluidState fluidState, CallbackInfo ci) {
        if (level instanceof Level lvl && LhtrkPortalsMod.isProtectedBlock(lvl, pos)) {
            ci.cancel();
        }
    }
}
