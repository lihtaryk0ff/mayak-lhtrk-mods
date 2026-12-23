package lhtrk_sndct.zones;

import java.util.List;
import java.util.UUID;

/**
 * Public read-only Java API exposed by {@code lhtrk-zones} for cross-module consumers
 * (such as {@code lhtrk-profile}'s {@code ZonesBridge}, creative-access checks in
 * {@code lhtrk-access}, future NPCs/quests, and web integrations).
 *
 * <p>All methods delegate to {@link LhtrkZonesMod} and {@link CoopManager} and return
 * immutable snapshots or value records so callers cannot mutate live zone/coop state.
 */
public final class MayakZonesAPI {

    /**
     * Compact region &amp; cooperative summary for a player.
     *
     * @param zoneId         unique zone ID, or {@code null} if the player is only in a coop with no zones
     * @param zoneName       display name of the resolved primary zone, or {@code null}
     * @param level          level of the resolved zone ({@code 0..3}), or {@code -1} if none
     * @param permanent      {@code true} if the resolved zone is permanent (Level 1+)
     * @param isOwner        {@code true} if the player directly owns the resolved zone
     * @param purpose        optional configured purpose tag (e.g. {@code "Порт"}), or {@code null}
     * @param coopName       cooperative name if the player is in a coop, or {@code null}
     * @param effectiveLevel maximum zone level across the player's own zones and their cooperative ({@code -1..3})
     */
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
