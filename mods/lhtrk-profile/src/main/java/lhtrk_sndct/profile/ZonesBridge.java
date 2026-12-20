package lhtrk_sndct.profile;

import lhtrk_sndct.zones.MayakZonesAPI;
import net.fabricmc.loader.api.FabricLoader;

import java.util.UUID;

/**
 * Safe optional bridge to lhtrk-zones so lhtrk-profile can show region/level/coop info
 * without hard-failing if lhtrk-zones is disabled on a server (e.g., MayakCreative).
 */
public final class ZonesBridge {
    private static final boolean ZONES_LOADED = FabricLoader.getInstance().isModLoaded("lhtrk_zones");

    public record RegionInfo(String zoneName, int level, boolean permanent, boolean isOwner, String purpose, String coopName) {
    }

    private ZonesBridge() {
    }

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
