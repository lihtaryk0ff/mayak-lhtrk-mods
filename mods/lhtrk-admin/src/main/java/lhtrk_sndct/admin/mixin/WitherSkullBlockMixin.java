package lhtrk_sndct.admin.mixin;

import lhtrk_sndct.access.ActionBarBus;
import lhtrk_sndct.access.LhtrkAccessMod;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.WitherSkullBlock;
import net.minecraft.world.level.block.entity.SkullBlockEntity;
import net.minecraft.world.phys.AABB;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Prevents Wither Boss summoning inside the {@code mayak:mayak} hub dimension.
 *
 * <p><b>Why it exists:</b> A Wither spawned in the shared Mayak hub would cause massive griefing
 * before entity-load cleanup could discard it. Intercepting both manual placement and dispenser
 * placement stops the summon before soul sand / skulls are consumed or explosions occur.
 *
 * <p><b>Target methods:</b>
 * <ul>
 *   <li>{@code WitherSkullBlock#checkSpawn(Level, BlockPos, SkullBlockEntity)} at {@code HEAD} —
 *       blocks player-placed Wither builds and notifies nearby players via {@link ActionBarBus}.</li>
 *   <li>{@code WitherSkullBlock#canSpawnMob(Level, BlockPos, ItemStack)} at {@code HEAD} —
 *       blocks dispenser-driven Wither summoning.</li>
 * </ul>
 *
 * <p><b>Invariant protected:</b> No Wither Boss can be constructed on {@link LhtrkAccessMod#MAYAK_DIM}
 * (complemented by {@code ENTITY_LOAD} Wither discard in {@link LhtrkAdminMod}).
 */
@Mixin(WitherSkullBlock.class)
public abstract class WitherSkullBlockMixin {

    /**
     * Cancels manual Wither summon checks on Mayak and alerts players within 8 blocks if the
     * skull was placed on a valid Wither base block.
     */
    @Inject(method = "checkSpawn(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/entity/SkullBlockEntity;)V",
            at = @At("HEAD"), cancellable = true)
    private static void lhtrk$blockWitherOnMayak(Level level, BlockPos pos, SkullBlockEntity placedSkull, CallbackInfo ci) {
        if (!level.isClientSide() && level.dimension().equals(LhtrkAccessMod.MAYAK_DIM)) {
            if (level instanceof ServerLevel sl && sl.getBlockState(pos.below()).is(BlockTags.WITHER_SUMMON_BASE_BLOCKS)) {
                AABB area = new AABB(pos).inflate(8.0);
                for (ServerPlayer player : sl.getEntitiesOfClass(ServerPlayer.class, area)) {
                    ActionBarBus.set(player, ActionBarBus.CH_ALERT, ActionBarBus.PRIO_ALERT,
                            Component.literal("◇ У світі Маяк не можна спавнити Візера!").withColor(0xFF5555), 3_000L);
                }
            }
            ci.cancel();
        }
    }

    /**
     * Returns {@code false} from {@code canSpawnMob} on Mayak to block dispenser Wither summoning.
     */
    @Inject(method = "canSpawnMob", at = @At("HEAD"), cancellable = true)
    private static void lhtrk$blockDispenserWitherOnMayak(Level level, BlockPos pos, ItemStack stack, CallbackInfoReturnable<Boolean> cir) {
        if (!level.isClientSide() && level.dimension().equals(LhtrkAccessMod.MAYAK_DIM)) {
            cir.setReturnValue(false);
        }
    }
}
