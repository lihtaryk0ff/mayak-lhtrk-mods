package lhtrk_sndct.admin.mixin;

import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.objects.ObjectSet;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.DistanceManager;
import net.minecraft.server.level.ServerPlayer;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Defensive null-guard around {@link DistanceManager#removePlayer} during chunk tracking teardown.
 *
 * <p><b>Why it exists:</b> Rapid dimension switches, proxy transfers, or mid-transfer disconnects
 * can invoke {@code removePlayer} for a {@link SectionPos} whose chunk bucket in
 * {@code playersPerChunk} was already removed, causing an uncaught {@link NullPointerException}
 * in vanilla's chunk tracker.
 *
 * <p><b>Target method:</b> {@code DistanceManager#removePlayer(SectionPos, ServerPlayer)} at {@code HEAD}.
 *
 * <p><b>Invariant protected:</b> {@code removePlayer} exits cleanly instead of crashing the server
 * tick/disconnect path when {@code pos} is null or the chunk entry is already absent.
 */
@Mixin(DistanceManager.class)
public abstract class DistanceManagerMixin {
    @Shadow
    @Final
    private Long2ObjectMap<ObjectSet<ServerPlayer>> playersPerChunk;

    /**
     * Cancels {@code removePlayer} when {@code pos} is null or has no entry in {@code playersPerChunk}.
     */
    @Inject(method = "removePlayer", at = @At("HEAD"), cancellable = true)
    private void lhtrk$guardNullChunkPlayers(SectionPos pos, ServerPlayer player, CallbackInfo ci) {
        if (pos == null || this.playersPerChunk.get(pos.chunk().pack()) == null) {
            ci.cancel();
        }
    }
}
