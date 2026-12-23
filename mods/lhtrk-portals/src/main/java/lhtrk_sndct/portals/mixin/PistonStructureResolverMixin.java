package lhtrk_sndct.portals.mixin;

import lhtrk_sndct.portals.LhtrkPortalsMod;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.piston.PistonStructureResolver;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.List;

/**
 * Prevents pistons from pushing blocks into, out of, or destroying blocks inside protected portal zones.
 *
 * <p><b>Why it exists:</b> Pistons placed outside a portal's {@code protectRadius} could otherwise
 * push blocks into the portal volume or pull/break the portal frame without triggering player
 * block-break callbacks.
 *
 * <p><b>Target method:</b> {@code PistonStructureResolver#resolve()} at {@code RETURN}.
 *
 * <p><b>Invariant protected:</b> Any piston movement whose resolved {@code toPush} blocks, their
 * pushed destinations ({@code pos.relative(pushDirection)}), or {@code toDestroy} blocks intersect
 * {@link LhtrkPortalsMod#isProtectedBlock} fails resolution ({@code false}).
 */
@Mixin(PistonStructureResolver.class)
public abstract class PistonStructureResolverMixin {
    @Shadow @Final private Level level;
    @Shadow @Final private Direction pushDirection;
    @Shadow @Final private List<BlockPos> toPush;
    @Shadow @Final private List<BlockPos> toDestroy;

    /**
     * Overrides a successful piston resolution to {@code false} if any affected block or
     * destination position lies inside a protected portal zone.
     */
    @Inject(method = "resolve", at = @At("RETURN"), cancellable = true)
    private void lhtrk$protectPortalsFromPistons(CallbackInfoReturnable<Boolean> cir) {
        if (!cir.getReturnValue()) return;
        for (BlockPos pos : this.toPush) {
            if (LhtrkPortalsMod.isProtectedBlock(this.level, pos)
                    || LhtrkPortalsMod.isProtectedBlock(this.level, pos.relative(this.pushDirection))) {
                cir.setReturnValue(false);
                return;
            }
        }
        for (BlockPos pos : this.toDestroy) {
            if (LhtrkPortalsMod.isProtectedBlock(this.level, pos)) {
                cir.setReturnValue(false);
                return;
            }
        }
    }
}
