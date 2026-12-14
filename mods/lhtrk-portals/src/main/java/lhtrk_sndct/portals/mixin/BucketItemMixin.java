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

@Mixin(BucketItem.class)
public abstract class BucketItemMixin {
    /**
     * Не дає вилити воду/лаву з відра (гравцем або роздавачем) у захищену зону порталу.
     */
    @Inject(method = "emptyContents", at = @At("HEAD"), cancellable = true)
    private void lhtrk$blockBucketIntoPortal(LivingEntity entity, Level level, BlockPos pos,
                                             BlockHitResult hitResult, CallbackInfoReturnable<Boolean> cir) {
        if (LhtrkPortalsMod.isProtectedBlock(level, pos)) {
            cir.setReturnValue(false);
        }
    }
}
