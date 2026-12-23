package lhtrk_sndct.access.mixin;

import lhtrk_sndct.access.LhtrkAccessMod;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Blocks Guest players from picking up dropped {@link ItemEntity} stacks.
 *
 * <p><b>Why it exists:</b> Guests cannot interact with the world economy or drop/place items;
 * letting them vacuum up dropped items would cause item loss for full players.
 *
 * <p><b>Target method:</b> {@code ItemEntity#playerTouch(Player)} at {@code HEAD}.
 *
 * <p><b>Invariant protected:</b> Guests never pick up items, without mutating the item's global
 * pickup delay so nearby full players can still collect it immediately.
 */
@Mixin(ItemEntity.class)
public abstract class ItemEntityMixin {
    /**
     * Cancels item pickup at {@code HEAD} when the touching player is a Guest.
     */
    @Inject(method = "playerTouch", at = @At("HEAD"), cancellable = true)
    private void lhtrk$preventGuestPickup(Player player, CallbackInfo ci) {
        if (player instanceof ServerPlayer serverPlayer && !LhtrkAccessMod.isFullPlayer(serverPlayer)) {
            ci.cancel();
        }
    }
}
