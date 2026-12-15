package lhtrk_sndct.portals;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

class PortalChunksTest {

    @Test
    void chunkCoordUsesFloorDivision() {
        assertEquals(0, PortalChunks.chunkCoord(0));
        assertEquals(0, PortalChunks.chunkCoord(15.9));
        assertEquals(1, PortalChunks.chunkCoord(16));
        assertEquals(3, PortalChunks.chunkCoord(60));
        assertEquals(4, PortalChunks.chunkCoord(64));
        assertEquals(-1, PortalChunks.chunkCoord(-1));
        assertEquals(-1, PortalChunks.chunkCoord(-16));
        assertEquals(-2, PortalChunks.chunkCoord(-17));
        assertEquals(-2, PortalChunks.chunkCoord(-32));
        assertEquals(-3, PortalChunks.chunkCoord(-38));
    }

    @Test
    void mayakPortalCrossesChunkBoundaryAt64() {
        // Portal "mayak": X=60..67 crosses the chunk boundary at X=64.
        assertArrayEquals(new int[]{3, 4, 0, 0},
                PortalChunks.chunkSpan(60, 67, 0, 0));
        // With the sync inflation the span must still cover both chunks
        // (Z=0 is a chunk edge itself, so inflated Z reaches chunk -1).
        assertArrayEquals(new int[]{3, 4, -1, 0},
                PortalChunks.chunkSpan(60 - 4.0, 67 + 4.0, 0 - 4.0, 0 + 4.0));
    }

    @Test
    void overPortalCrossesChunkBoundaryAtMinus32() {
        // Portal "over": X=-38..-31 crosses the chunk boundary at X=-32.
        assertArrayEquals(new int[]{-3, -2, 0, 0},
                PortalChunks.chunkSpan(-38, -31, 0, 0));
        assertArrayEquals(new int[]{-3, -2, -1, 0},
                PortalChunks.chunkSpan(-38 - 4.0, -31 + 4.0, 0 - 4.0, 0 + 4.0));
    }

    @Test
    void singleChunkPortal() {
        assertArrayEquals(new int[]{0, 0, 0, 0},
                PortalChunks.chunkSpan(2, 9, 3, 7));
        // Exactly on a boundary: max edge belongs to the next chunk.
        assertArrayEquals(new int[]{0, 1, 0, 0},
                PortalChunks.chunkSpan(0, 16, 0, 15));
    }
}
