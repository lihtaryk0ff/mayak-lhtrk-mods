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

@Mixin(DistanceManager.class)
public abstract class DistanceManagerMixin {
    @Shadow
    @Final
    private Long2ObjectMap<ObjectSet<ServerPlayer>> playersPerChunk;

    /**
     * Prevents NullPointerException when a disconnecting player's chunk entry is already absent.
     */
    @Inject(method = "removePlayer", at = @At("HEAD"), cancellable = true)
    private void lhtrk$guardNullChunkPlayers(SectionPos pos, ServerPlayer player, CallbackInfo ci) {
        if (pos == null || this.playersPerChunk.get(pos.chunk().pack()) == null) {
            ci.cancel();
        }
    }
}
