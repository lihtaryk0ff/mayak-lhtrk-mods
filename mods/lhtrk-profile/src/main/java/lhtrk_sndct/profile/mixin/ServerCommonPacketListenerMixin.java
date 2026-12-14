package lhtrk_sndct.profile.mixin;

import lhtrk_sndct.profile.ProfileDialog;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.protocol.PacketUtils;
import net.minecraft.network.protocol.common.ServerboundCustomClickActionPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerCommonPacketListenerImpl;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ServerCommonPacketListenerImpl.class)
public abstract class ServerCommonPacketListenerMixin {

    @Shadow
    @Final
    protected MinecraftServer server;

    @Inject(method = "handleCustomClickAction", at = @At("HEAD"), cancellable = true)
    private void lhtrk$handleProfileDialogAction(ServerboundCustomClickActionPacket packet, CallbackInfo ci) {
        if (!"lhtrk_profile".equals(packet.id().getNamespace())) return;
        if ((Object) this instanceof ServerGamePacketListenerImpl gameListener) {
            PacketUtils.ensureRunningOnSameThread(packet, gameListener, this.server.packetProcessor());
            CompoundTag tag = packet.payload()
                    .filter(t -> t instanceof CompoundTag)
                    .map(t -> (CompoundTag) t)
                    .orElseGet(CompoundTag::new);
            ProfileDialog.handleAction(gameListener.player, packet.id().getPath(), tag);
            ci.cancel();
        }
    }
}
