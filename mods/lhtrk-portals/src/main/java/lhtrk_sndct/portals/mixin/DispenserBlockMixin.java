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

@Mixin(DispenserBlock.class)
public abstract class DispenserBlockMixin {
    @Inject(method = "dispenseFrom", at = @At("HEAD"), cancellable = true)
    private void lhtrk$protectPortalsFromDispensers(ServerLevel level, BlockState state, BlockPos pos, CallbackInfo ci) {
        Direction facing = state.getValue(DispenserBlock.FACING);
        if (LhtrkPortalsMod.isProtectedBlock(level, pos)
                || LhtrkPortalsMod.isProtectedBlock(level, pos.relative(facing))) {
            ci.cancel();
        }
    }
}
