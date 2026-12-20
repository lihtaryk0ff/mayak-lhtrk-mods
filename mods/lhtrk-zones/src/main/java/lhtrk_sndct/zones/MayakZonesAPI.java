package lhtrk_sndct.zones;

import java.util.List;
import java.util.UUID;

/**
 * Public read-only Java API for lhtrk-profile, future NPCs, quests, and web integrations.
 */
public final class MayakZonesAPI {

    public record PlayerRegionSummary(
            String zoneId,
            String zoneName,
            int level,
            boolean permanent,
            boolean isOwner,
            String purpose,
            String coopName,
            int effectiveLevel
    ) {
    }

    private MayakZonesAPI() {
    }

    /**
     * Highest level among zones owned directly by this player (0..3), or -1 if the player owns no active zone.
     */
    public static int getOwnMaxZoneLevel(UUID playerUuid) {
        return LhtrkZonesMod.getOwnMaxZoneLevel(playerUuid);
    }

    /**
     * Effective formal zone level for NPCs/progression:
     * maximum across the player's own zones and all zones owned by members of their cooperative (or legacy zone membership).
     * Returns -1 if the player has no zone and no coop zone.
     */
    public static int getEffectiveZoneLevel(UUID playerUuid) {
        return LhtrkZonesMod.getEffectiveZoneLevel(playerUuid);
    }

    /**
     * Returns the cooperative this player belongs to, or null.
     */
    public static CoopManager.CoopEntry getPlayerCoop(UUID playerUuid) {
        return LhtrkZonesMod.getCoopManager().findByMember(playerUuid);
    }

    /**
     * Compact region summary for profile UI / placeholders. Returns null if player belongs to no zone and no coop.
     */
    public static PlayerRegionSummary getPlayerRegionSummary(UUID playerUuid, String playerName) {
        return LhtrkZonesMod.getPlayerRegionSummary(playerUuid, playerName);
    }

    public static List<LhtrkZonesMod.ZoneEntry> getZonesSnapshot() {
        return LhtrkZonesMod.getZonesSnapshot();
    }

    public static List<CoopManager.CoopEntry> getCoopsSnapshot() {
        return LhtrkZonesMod.getCoopManager().getCoopsSnapshot();
    }
}
