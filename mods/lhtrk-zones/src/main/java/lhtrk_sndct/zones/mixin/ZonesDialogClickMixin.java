package lhtrk_sndct.zones.mixin;

import lhtrk_sndct.zones.CoopDialog;
import lhtrk_sndct.zones.RegionDialog;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.protocol.PacketUtils;
import net.minecraft.network.protocol.common.ServerboundCustomClickActionPacket;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerCommonPacketListenerImpl;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Intercepts {@link ServerboundCustomClickActionPacket} actions in the {@code lhtrk_zones}
 * namespace emitted by native Vanilla Dialog UI buttons in {@link RegionDialog}, marshals them
 * onto the server thread, and cancels further handling so vanilla does not log unknown actions.
 */
@Mixin(ServerCommonPacketListenerImpl.class)
public abstract class ZonesDialogClickMixin {

    @Inject(method = "handleCustomClickAction", at = @At("HEAD"), cancellable = true)
    private void lhtrkZones$onCustomClickAction(ServerboundCustomClickActionPacket packet, CallbackInfo ci) {
        Identifier id = packet.id();
        String ns = id.getNamespace();
        if (!"lhtrk_zones".equals(ns) && !"lhtrk_coop".equals(ns)) {
            return;
        }
        if ((Object) this instanceof ServerGamePacketListenerImpl gameListener) {
            ServerPlayer player = gameListener.player;
            PacketUtils.ensureRunningOnSameThread(packet, gameListener, player.level().getServer().packetProcessor());
            CompoundTag tag = packet.payload()
                    .flatMap(t -> t instanceof CompoundTag ct ? java.util.Optional.of(ct) : java.util.Optional.empty())
                    .orElseGet(CompoundTag::new);
            if ("lhtrk_coop".equals(ns)) {
                CoopDialog.handleAction(player, id.getPath(), tag);
            } else {
                RegionDialog.handleAction(player, id.getPath(), tag);
            }
            ci.cancel();
        }
    }
}
