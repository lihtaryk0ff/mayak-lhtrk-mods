package lhtrk_sndct.zones;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class ZonesV2AndCoopTest {
    private static final long DAY_MS = 86_400_000L;

    @Test
    void legacyZonesAndSubZonesMigrateLosslessly() {
        LhtrkZonesMod.ZonesConfig cfg = new LhtrkZonesMod.ZonesConfig();

        LhtrkZonesMod.ZoneEntry perm = new LhtrkZonesMod.ZoneEntry();
        perm.id = "z1";
        perm.ownerUuid = UUID.randomUUID().toString();
        perm.permanent = true;
        perm.level = -1;
        perm.centerBlockX = 32;
        perm.centerBlockZ = 32;
        perm.sizeBlocks = 64;
        LhtrkZonesMod.SubZone legacySub = new LhtrkZonesMod.SubZone();
        legacySub.centerBlockX = 80;
        legacySub.centerBlockZ = 16;
        legacySub.sizeBlocks = 32;
        legacySub.permanent = null;
        perm.subZones.add(legacySub);

        LhtrkZonesMod.ZoneEntry temp = new LhtrkZonesMod.ZoneEntry();
        temp.id = "z2";
        temp.ownerUuid = UUID.randomUUID().toString();
        temp.permanent = false;
        temp.level = -1;
        temp.centerBlockX = -16;
        temp.centerBlockZ = -16;
        temp.sizeBlocks = 32;

        cfg.zones.add(perm);
        cfg.zones.add(temp);

        assertTrue(LhtrkZonesMod.migrateLoadedConfig(cfg));
        assertEquals(1, perm.level);
        assertTrue(perm.hasCells());
        assertTrue(perm.cells.size() >= 5);
        assertTrue(perm.subZones.isEmpty());
        assertEquals(0, temp.level);
        assertTrue(temp.hasCells());
        assertEquals(4, cfg.level0MaxCells);
        assertEquals(6, cfg.level1MaxCells);
        assertEquals(10, cfg.level2MaxCells);
        assertEquals(16, cfg.level3MaxCells);
        assertEquals(5, cfg.coopMaxMembers);
        assertEquals(16, cfg.playerBufferBlocks);
        assertFalse(cfg.bufferBlocksConflict);
    }

    @Test
    void renewWindowAndCapEnforced() {
        long now = 1_000_000_000L;
        // 10 days left -> too early (window max = 5 days)
        assertFalse(LhtrkZonesMod.canRenewNow(now + 10 * DAY_MS, 0, 1, 0, 5, now));
        // 4 days left -> allowed
        assertTrue(LhtrkZonesMod.canRenewNow(now + 4 * DAY_MS, 0, 1, 0, 5, now));
        // Already renewed once -> blocked
        assertFalse(LhtrkZonesMod.canRenewNow(now + 4 * DAY_MS, 1, 1, 0, 5, now));
        // Already expired -> blocked
        assertFalse(LhtrkZonesMod.canRenewNow(now - 1000L, 0, 1, 0, 5, now));
    }

    @Test
    void purposeMatchingWorks() {
        List<String> allowed = ZonePurpose.DEFAULT_PURPOSES;
        assertEquals("Порт", ZonePurpose.matchConfigured("порт", allowed));
        assertEquals("", ZonePurpose.matchConfigured("clear", allowed));
        assertNull(ZonePurpose.matchConfigured("unknown_purpose", allowed));
    }

    @Test
    void coopLifecycleUnanimousVotesAndAntiAbuse(@TempDir Path tempDir) {
        CoopManager mgr = new CoopManager();
        mgr.init(tempDir.resolve("lhtrk_coops.json"));

        UUID u1 = UUID.randomUUID();
        UUID u2 = UUID.randomUUID();
        UUID u3 = UUID.randomUUID();
        UUID newbie = UUID.randomUUID();
        long now = 2_000_000_000L;

        mgr.recordFirstSeen(u1, "Alice", now, now - 30 * DAY_MS);
        mgr.recordFirstSeen(u2, "Bob", now, now - 20 * DAY_MS);
        mgr.recordFirstSeen(u3, "Charlie", now, now - 15 * DAY_MS);
        mgr.recordFirstSeen(newbie, "Newbie", now, now - 2 * DAY_MS);

        // 2-player creation
        CoopManager.ActionResult inv1 = mgr.invite(u1, "Alice", u2, "Bob", "Маяківці", 4, 24, 7, 1, now);
        assertTrue(inv1.ok());
        CoopManager.ActionResult acc1 = mgr.acceptInvite(u2, "Bob", 4, 7, 1, now);
        assertTrue(acc1.ok());
        assertNotNull(mgr.findByMember(u1));
        assertEquals("Маяківці", mgr.findByMember(u2).name);

        // Newbie (<7 days) blocked from joining coop with max zone level > 1
        CoopManager.ActionResult invNewbie = mgr.invite(u1, "Alice", newbie, "Newbie", null, 4, 24, 7, 2, now);
        assertFalse(invNewbie.ok());

        // 3rd member requires unanimous vote
        CoopManager.ActionResult inv3 = mgr.invite(u1, "Alice", u3, "Charlie", null, 4, 24, 7, 2, now);
        assertTrue(inv3.ok());
        assertNotNull(inv3.vote());
        // Bob votes yes -> unanimous (2/2) -> invite dispatched
        CoopManager.ActionResult voteYes = mgr.castVote(u2, true, 4, 7, 24, now);
        assertTrue(voteYes.ok());
        assertNotNull(voteYes.invite());
        // Charlie accepts
        CoopManager.ActionResult acc3 = mgr.acceptInvite(u3, "Charlie", 4, 7, 2, now);
        assertTrue(acc3.ok());
        assertEquals(3, mgr.findByMember(u1).memberUuids.size());

        // Kick requires unanimous vote among remaining 2 members
        CoopManager.ActionResult kickStart = mgr.startKickVote(u1, "Charlie", 24, now);
        assertTrue(kickStart.ok());
        CoopManager.ActionResult kickApprove = mgr.castVote(u2, true, 4, 7, 24, now);
        assertTrue(kickApprove.ok());
        assertNull(mgr.findByMember(u3));
        assertTrue(mgr.getLeaveCooldownRemainingMs(u3, now) > 0);

        // Leaving when 2 players remain auto-disbands the coop
        CoopManager.ActionResult leave = mgr.leave(u1, 7, now);
        assertTrue(leave.ok());
        assertNull(mgr.findByMember(u1));
        assertNull(mgr.findByMember(u2));
    }
}
