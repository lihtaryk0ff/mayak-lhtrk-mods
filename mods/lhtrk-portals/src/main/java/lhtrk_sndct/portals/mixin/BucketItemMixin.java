package lhtrk_sndct.portals.mixin;

import lhtrk_sndct.portals.LhtrkPortalsMod;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.BucketItem;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.BlockHitResult;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Blocks emptying water/lava buckets into protected portal zones.
 *
 * <p><b>Registration note:</b> Kept in source for reference, but intentionally <b>NOT registered</b>
 * in {@code lhtrk_portals.mixins.json} (player bucket placement is already blocked by
 * {@code UseBlockCallback} in {@link LhtrkPortalsMod}, dispenser placement by
 * {@link DispenserBlockMixin}, and fluid spread by {@link FlowingFluidMixin}).
 *
 * <p><b>Why it exists:</b> Originally designed to intercept direct {@link BucketItem#emptyContents}
 * calls from both players and dispensers in one place.
 *
 * <p><b>Target method:</b> {@code BucketItem#emptyContents(LivingEntity, Level, BlockPos, BlockHitResult)}
 * at {@code HEAD}.
 *
 * <p><b>Invariant protected (if registered):</b> No bucket can place fluid inside a portal's
 * protected radius ({@link LhtrkPortalsMod#isProtectedBlock}).
 */
@Mixin(BucketItem.class)
public abstract class BucketItemMixin {
    /**
     * Short-circuits {@code emptyContents} with {@code false} if {@code pos} is inside a protected portal zone.
     */
    @Inject(method = "emptyContents", at = @At("HEAD"), cancellable = true)
    private void lhtrk$blockBucketIntoPortal(LivingEntity entity, Level level, BlockPos pos,
                                             BlockHitResult hitResult, CallbackInfoReturnable<Boolean> cir) {
        if (LhtrkPortalsMod.isProtectedBlock(level, pos)) {
            cir.setReturnValue(false);
        }
    }
}
