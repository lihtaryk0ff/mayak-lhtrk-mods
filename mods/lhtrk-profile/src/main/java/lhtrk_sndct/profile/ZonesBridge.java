package lhtrk_sndct.profile;

import lhtrk_sndct.zones.MayakZonesAPI;
import net.fabricmc.loader.api.FabricLoader;

import java.util.UUID;

/**
 * Safe optional cross-module bridge from {@code lhtrk-profile} to {@code lhtrk-zones}.
 *
 * <p>Allows the profile UI ({@link ProfileDialog}) to display a player's region, level,
 * purpose, and cooperative info without hard-failing when {@code lhtrk_zones} is not
 * installed on a server (e.g., MayakCreative). All calls to {@link MayakZonesAPI} are
 * guarded by a Fabric mod-presence check and a {@code Throwable} catch so class-loading
 * never breaks if the optional dependency is absent.
 */
public final class ZonesBridge {
    private static final boolean ZONES_LOADED = FabricLoader.getInstance().isModLoaded("lhtrk_zones");

    /**
     * Decoupled snapshot of a player's primary region/cooperative summary for profile rendering.
     *
     * @param zoneName  display name of the player's highest-level region, or {@code null} if only in a coop
     * @param level     zone level ({@code 0..3}), or {@code -1} if none
     * @param permanent {@code true} if the zone is permanent (Level 1+)
     * @param isOwner   {@code true} if the player directly owns the zone
     * @param purpose   optional zone purpose tag (e.g., {@code "Порт"}), or {@code null}
     * @param coopName  cooperative name if the player is in a coop, or {@code null}
     */
    public record RegionInfo(String zoneName, int level, boolean permanent, boolean isOwner, String purpose, String coopName) {
    }

    private ZonesBridge() {
    }

    /**
     * Queries {@link MayakZonesAPI#getPlayerRegionSummary(UUID, String)} if {@code lhtrk_zones} is loaded.
     *
     * @param playerUuid target player's UUID
     * @param playerName target player's current username (used for legacy zone-member fallback)
     * @return a {@link RegionInfo} snapshot, or {@code null} if the mod is absent or the player has no region/coop
     */
    public static RegionInfo getRegionInfo(UUID playerUuid, String playerName) {
        if (!ZONES_LOADED || playerUuid == null) return null;
        try {
            MayakZonesAPI.PlayerRegionSummary s = MayakZonesAPI.getPlayerRegionSummary(playerUuid, playerName);
            if (s == null) return null;
            return new RegionInfo(s.zoneName(), s.level(), s.permanent(), s.isOwner(), s.purpose(), s.coopName());
        } catch (Throwable ignored) {
            return null;
        }
    }
}
