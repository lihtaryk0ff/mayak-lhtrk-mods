package lhtrk_sndct.zones;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ZoneNameAndBoundsTest {
    @Test
    void sanitizeRemovesPuaAndControlCharacters() {
        assertEquals("Привіт", LhtrkZonesMod.sanitizeZoneName("  При\uE001віт\u0007 "));
        assertEquals("", LhtrkZonesMod.sanitizeZoneName(null));
        assertEquals("abc", LhtrkZonesMod.sanitizeZoneName("abc"));
        assertEquals("Zone", LhtrkZonesMod.sanitizeZoneName("\uF8FFZone\uE000"));
    }

    @Test
    void polygonContainsBlockIsStableWithAabbCache() {
        LhtrkZonesMod.ZoneEntry entry = new LhtrkZonesMod.ZoneEntry();
        entry.polygon = List.of(
                new double[]{0, 0},
                new double[]{10, 0},
                new double[]{10, 10},
                new double[]{0, 10}
        );

        assertTrue(entry.containsBlock(5, 5));
        assertFalse(entry.containsBlock(-1, 5));
        assertFalse(entry.containsBlock(5, -1));

        for (int x = -2; x <= 12; x++) {
            for (int z = -2; z <= 12; z++) {
                boolean first = entry.containsBlock(x, z);
                boolean second = entry.containsBlock(x, z);
                assertEquals(first, second, "cache mismatch at " + x + "," + z);
                if (x > 0 && x < 9 && z > 0 && z < 9) {
                    assertTrue(first, "must be inside at " + x + "," + z);
                }
                if (x < 0 || x > 10 || z < 0 || z > 10) {
                    assertFalse(first, "must be outside at " + x + "," + z);
                }
            }
        }
    }

    @Test
    void rectangleBoundsInvalidateAfterMove() {
        LhtrkZonesMod.ZoneEntry entry = new LhtrkZonesMod.ZoneEntry();
        entry.centerBlockX = 0;
        entry.centerBlockZ = 0;
        entry.sizeBlocks = 16;

        assertTrue(entry.containsBlock(0, 0));
        assertFalse(entry.containsBlock(100, 0));

        entry.centerBlockX = 100;
        entry.invalidateBounds();

        assertFalse(entry.containsBlock(0, 0));
        assertTrue(entry.containsBlock(100, 0));
    }
}
