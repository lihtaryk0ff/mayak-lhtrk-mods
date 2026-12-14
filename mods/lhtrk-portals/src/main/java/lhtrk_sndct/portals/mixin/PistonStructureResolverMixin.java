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

@Mixin(PistonStructureResolver.class)
public abstract class PistonStructureResolverMixin {
    @Shadow @Final private Level level;
    @Shadow @Final private Direction pushDirection;
    @Shadow @Final private List<BlockPos> toPush;
    @Shadow @Final private List<BlockPos> toDestroy;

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
