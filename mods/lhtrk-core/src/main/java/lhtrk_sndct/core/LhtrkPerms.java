package lhtrk_sndct.core;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.Permissions;

public final class LhtrkPerms {
    private LhtrkPerms() {
    }

    public static boolean isOp(MinecraftServer server, ServerPlayer player) {
        return server != null && player != null && server.getPlayerList().isOp(player.nameAndId());
    }

    public static boolean isConsoleOrOp(CommandSourceStack source) {
        if (source == null) return false;
        if (source.getEntity() instanceof ServerPlayer sp) {
            return isOp(source.getServer(), sp);
        }
        return source.getEntity() == null
                && source.permissions().hasPermission(Permissions.COMMANDS_OWNER);
    }
}
