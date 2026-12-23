package lhtrk_sndct.portals.mixin;

import lhtrk_sndct.portals.LhtrkPortalsMod;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ServerExplosion;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.List;

/**
 * Protects portal frames and surrounding blocks from explosion damage (TNT, creepers, end
 * crystals, beds, respawn anchors, etc.).
 *
 * <p><b>Why it exists:</b> Explosions triggered outside a portal's {@code protectRadius} can still
 * reach and destroy blocks inside the protected area; filtering the explosion's target list keeps
 * portal structures intact while letting explosions outside behave normally.
 *
 * <p><b>Target method:</b> {@code ServerExplosion#interactWithBlocks(List)} at {@code HEAD}.
 *
 * <p><b>Invariant protected:</b> Every {@link BlockPos} matched by
 * {@link LhtrkPortalsMod#isProtectedBlock} is stripped from {@code targetBlocks} before blocks are
 * broken or dropped.
 */
@Mixin(ServerExplosion.class)
public abstract class ServerExplosionMixin {
    @Shadow @Final private ServerLevel level;

    /**
     * Removes portal-protected block positions from {@code targetBlocks} before explosion damage applies.
     */
    @Inject(method = "interactWithBlocks", at = @At("HEAD"))
    private void lhtrk$protectPortalsFromExplosion(List<BlockPos> targetBlocks, CallbackInfo ci) {
        if (targetBlocks == null || targetBlocks.isEmpty()) return;
        targetBlocks.removeIf(pos -> LhtrkPortalsMod.isProtectedBlock(this.level, pos));
    }
}
