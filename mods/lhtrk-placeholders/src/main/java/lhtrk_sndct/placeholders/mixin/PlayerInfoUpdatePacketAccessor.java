package lhtrk_sndct.placeholders.mixin;

import net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.List;

/**
 * Mixin accessor for {@link ClientboundPlayerInfoUpdatePacket}'s private final {@code entries} field.
 *
 * <p><b>Why it exists:</b> Vanilla constructors of {@link ClientboundPlayerInfoUpdatePacket} only
 * accept live {@code ServerPlayer} instances, whereas {@link lhtrk_sndct.placeholders.CrossServerTabManager}
 * needs to transmit synthetic {@code Entry} records representing remote players on peer servers.
 *
 * <p><b>Target field:</b> {@code ClientboundPlayerInfoUpdatePacket#entries} ({@code @Mutable @Accessor}).
 *
 * <p><b>Invariant protected:</b> Allows constructing an empty packet with the exact {@code EnumSet}
 * of actions and replacing {@code entries} cleanly before sending, without instantiating fake
 * {@code ServerPlayer} entities.
 */
@Mixin(ClientboundPlayerInfoUpdatePacket.class)
public interface PlayerInfoUpdatePacketAccessor {
    /** Replaces the packet's entry list with synthetic cross-server ghost entries prior to sending. */
    @Accessor("entries")
    @Mutable
    void lhtrk$setEntries(List<ClientboundPlayerInfoUpdatePacket.Entry> entries);
}
