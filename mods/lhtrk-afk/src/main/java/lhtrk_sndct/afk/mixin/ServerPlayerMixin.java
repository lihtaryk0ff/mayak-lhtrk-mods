package lhtrk_sndct.afk.mixin;

import lhtrk_sndct.afk.LhtrkAfkMod;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.stats.Stat;
import net.minecraft.stats.Stats;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ServerPlayer.class)
public abstract class ServerPlayerMixin {
    /**
     * Prevents Stats.PLAY_TIME from incrementing while the player is AFK.
     */
    @Inject(method = "awardStat(Lnet/minecraft/stats/Stat;I)V", at = @At("HEAD"), cancellable = true)
    private void lhtrk$pausePlayTimeWhenAfk(Stat<?> stat, int increment, CallbackInfo ci) {
        ServerPlayer self = (ServerPlayer) (Object) this;
        if (LhtrkAfkMod.getConfig().pausePlayTime && LhtrkAfkMod.isAfk(self)
                && (Stats.PLAY_TIME.equals(stat.getValue())
                || Stats.TOTAL_WORLD_TIME.equals(stat.getValue())
                || Stats.TIME_SINCE_REST.equals(stat.getValue())
                || Stats.TIME_SINCE_DEATH.equals(stat.getValue()))) {
            ci.cancel();
        }
    }
}
