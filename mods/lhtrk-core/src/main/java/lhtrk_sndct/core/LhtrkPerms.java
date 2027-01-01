package lhtrk_sndct.core;

import net.fabricmc.fabric.api.permission.v1.PermissionContext;
import net.fabricmc.fabric.api.permission.v1.PermissionPredicates;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.Permissions;

import java.util.function.Predicate;

/**
 * Shared server operator and command-source privilege checks for LHTRK modules.
 *
 * <p><b>Config/Data files owned:</b> None; delegates to vanilla Minecraft's op list and permission API.
 *
 * <p><b>Cross-module callers/dependencies:</b> Leaf utility in {@code lhtrk-core}. Called by
 * {@code lhtrk-access} ({@code LhtrkAccessMod}) and {@code lhtrk-zones} ({@code LhtrkZonesMod}).
 *
 * <p><b>Key invariants:</b>
 * <ul>
 *   <li>Null-safe for both server and player arguments.</li>
 *   <li>Non-player command sources (e.g. console, RCON, command blocks) are accepted by
 *       {@link #isConsoleOrOp} only when they hold {@link Permissions#COMMANDS_OWNER}, preventing
 *       unprivileged entity/function execution from bypassing op checks.</li>
 * </ul>
 */
public final class LhtrkPerms {
    private LhtrkPerms() {
    }

    /**
     * Returns {@code true} if {@code player} is currently listed as an operator on {@code server}.
     */
    public static boolean isOp(MinecraftServer server, ServerPlayer player) {
        return server != null && player != null && server.getPlayerList().isOp(player.nameAndId());
    }

    /**
     * Returns {@code true} if {@code source} is either an opped {@link ServerPlayer} (or holds
     * gamemaster-level permissions) or a non-entity owner-level source (dedicated server console / RCON).
     */
    public static boolean isConsoleOrOp(CommandSourceStack source) {
        if (source == null) return false;
        if (source.getEntity() instanceof ServerPlayer sp) {
            return isOp(source.getServer(), sp)
                    || source.permissions().hasPermission(Permissions.COMMANDS_GAMEMASTER);
        }
        return source.getEntity() == null
                && source.permissions().hasPermission(Permissions.COMMANDS_OWNER);
    }

    /**
     * Wraps a {@link CommandSourceStack} predicate in Fabric 26.4+'s {@link PermissionPredicates#custom}
     * so Brigadier {@code .requires(...)} passes {@code CommandBox.convertNodePermissionCheck}.
     */
    public static Predicate<CommandSourceStack> req(Predicate<CommandSourceStack> check) {
        return PermissionPredicates.custom(ctx -> {
            CommandSourceStack src = ctx.get(PermissionContext.COMMAND_SOURCE_STACK);
            if (src != null) {
                return check.test(src);
            }
            var entity = ctx.get(PermissionContext.ENTITY);
            if (entity instanceof ServerPlayer sp) {
                return check.test(sp.createCommandSourceStack());
            }
            return false;
        }, false);
    }
}
