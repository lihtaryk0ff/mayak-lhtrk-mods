package lhtrk_sndct.afk.mixin;

import lhtrk_sndct.afk.LhtrkAfkMod;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.stats.Stat;
import net.minecraft.stats.Stats;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Mixin into {@link ServerPlayer} that freezes time-based player statistics while AFK.
 *
 * <p><b>Why it exists:</b> Vanilla increments {@code PLAY_TIME}, {@code TOTAL_WORLD_TIME},
 * {@code TIME_SINCE_REST} (phantom spawn timer), and {@code TIME_SINCE_DEATH} every tick via
 * {@code ServerPlayer#awardStat}. Freezing these while AFK ensures idle players neither inflate
 * playtime leaderboards/placeholders nor get attacked by phantoms for standing AFK.
 *
 * <p><b>Target method:</b> {@code ServerPlayer#awardStat(Stat, int)} at {@code HEAD} (cancellable).
 *
 * <p><b>Invariant protected:</b> When {@code LhtrkAfkMod.getConfig().pausePlayTime} is enabled and
 * the player is AFK, none of the four time-accumulation stats can advance.
 */
@Mixin(ServerPlayer.class)
public abstract class ServerPlayerMixin {
    /**
     * Cancels time-stat increments ({@code PLAY_TIME}, {@code TOTAL_WORLD_TIME},
     * {@code TIME_SINCE_REST}, {@code TIME_SINCE_DEATH}) while the player is AFK.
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
