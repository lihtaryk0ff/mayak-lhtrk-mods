package lhtrk_sndct.admin.mixin;

import lhtrk_sndct.admin.LhtrkAdminMod;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.TntBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.piston.MovingPistonBlock;
import net.minecraft.world.level.block.piston.PistonBaseBlock;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(PistonBaseBlock.class)
public abstract class AntiDupePistonMixin {

    @Unique
    private static final ThreadLocal<Level> LHTRK_PISTON_LEVEL = new ThreadLocal<>();

    @Inject(method = "moveBlocks", at = @At("HEAD"))
    private void lhtrk$captureMoveLevel(Level level, BlockPos pistonPos, Direction direction, boolean extending, CallbackInfoReturnable<Boolean> cir) {
        LHTRK_PISTON_LEVEL.set(level);
    }

    @Inject(method = "moveBlocks", at = @At("RETURN"))
    private void lhtrk$clearMoveLevel(Level level, BlockPos pistonPos, Direction direction, boolean extending, CallbackInfoReturnable<Boolean> cir) {
        LHTRK_PISTON_LEVEL.remove();
    }

    /**
     * Silently blocks piston-based block duplication (carpets, rails, tripwire hooks, etc.)
     * while explicitly allowing TNT dupers (TntBlock) for farms.
     */
    @Redirect(
            method = "moveBlocks",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/world/level/block/piston/MovingPistonBlock;newMovingBlockEntity(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/core/Direction;ZZ)Lnet/minecraft/world/level/block/entity/BlockEntity;"
            )
    )
    private BlockEntity lhtrk$preventNonTntPistonDupe(
            BlockPos destPos,
            BlockState pistonState,
            BlockState movedState,
            Direction direction,
            boolean extending,
            boolean isSourcePiston
    ) {
        Level level = LHTRK_PISTON_LEVEL.get();
        if (!isSourcePiston
                && level != null
                && !level.isClientSide()
                && LhtrkAdminMod.isBlockPistonDupes()
                && !(movedState.getBlock() instanceof TntBlock)) {
            Direction pushDirection = extending ? direction : direction.getOpposite();
            BlockPos origPos = destPos.relative(pushDirection.getOpposite());
            BlockState currentAtOrig = level.getBlockState(origPos);
            if (!currentAtOrig.is(movedState.getBlock()) && !currentAtOrig.is(Blocks.MOVING_PISTON)) {
                movedState = Blocks.AIR.defaultBlockState();
            }
        }
        return MovingPistonBlock.newMovingBlockEntity(destPos, pistonState, movedState, direction, extending, isSourcePiston);
    }
}
