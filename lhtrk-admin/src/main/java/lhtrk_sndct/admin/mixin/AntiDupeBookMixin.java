package lhtrk_sndct.admin.mixin;

import lhtrk_sndct.admin.LhtrkAdminMod;
import net.minecraft.network.protocol.game.ServerboundEditBookPacket;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.nio.charset.StandardCharsets;

@Mixin(ServerGamePacketListenerImpl.class)
public abstract class AntiDupeBookMixin {

    @Unique
    private static final int MAX_BOOK_TOTAL_BYTES = 32_768;
    @Unique
    private static final int MAX_BOOK_PAGE_BYTES = 1_024;

    @Inject(method = "handleEditBook", at = @At("HEAD"), cancellable = true)
    private void lhtrk$blockOversizedBookDupe(ServerboundEditBookPacket packet, CallbackInfo ci) {
        if (!LhtrkAdminMod.isBlockOversizedBookDupe()) return;

        int totalBytes = 0;
        if (packet.title().isPresent()) {
            totalBytes += packet.title().get().getBytes(StandardCharsets.UTF_8).length;
        }
        for (String page : packet.pages()) {
            int pageBytes = page.getBytes(StandardCharsets.UTF_8).length;
            if (pageBytes > MAX_BOOK_PAGE_BYTES) {
                ci.cancel();
                return;
            }
            totalBytes += pageBytes;
            if (totalBytes > MAX_BOOK_TOTAL_BYTES) {
                ci.cancel();
                return;
            }
        }
    }
}
