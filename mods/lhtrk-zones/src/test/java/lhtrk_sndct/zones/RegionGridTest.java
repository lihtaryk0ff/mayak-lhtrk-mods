package lhtrk_sndct.zones;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class RegionGridTest {

    @Test
    void floorDivisionMapsPositiveAndNegativeBlocksTo32x32Cells() {
        assertEquals(0, RegionGrid.blockToGrid(0));
        assertEquals(0, RegionGrid.blockToGrid(31));
        assertEquals(1, RegionGrid.blockToGrid(32));
        assertEquals(-1, RegionGrid.blockToGrid(-1));
        assertEquals(-1, RegionGrid.blockToGrid(-32));
        assertEquals(-2, RegionGrid.blockToGrid(-33));

        RegionGrid.GridCell c = RegionGrid.cellAtBlock(-10, 40);
        assertEquals(new RegionGrid.GridCell(-1, 1), c);
        assertEquals(-32, c.minBlockX());
        assertEquals(0, c.maxBlockX());
        assertEquals(32, c.minBlockZ());
        assertEquals(64, c.maxBlockZ());
    }

    @Test
    void orthogonalAdjacencyRejectsDiagonals() {
        RegionGrid.GridCell origin = new RegionGrid.GridCell(0, 0);
        assertTrue(RegionGrid.isOrthogonallyAdjacent(origin, new RegionGrid.GridCell(1, 0)));
        assertTrue(RegionGrid.isOrthogonallyAdjacent(origin, new RegionGrid.GridCell(-1, 0)));
        assertTrue(RegionGrid.isOrthogonallyAdjacent(origin, new RegionGrid.GridCell(0, 1)));
        assertTrue(RegionGrid.isOrthogonallyAdjacent(origin, new RegionGrid.GridCell(0, -1)));
        assertFalse(RegionGrid.isOrthogonallyAdjacent(origin, new RegionGrid.GridCell(1, 1)));
        assertFalse(RegionGrid.isOrthogonallyAdjacent(origin, origin));
    }

    @Test
    void adjacentExpansionCellsCoverFourSidesOfSingleCellAndSixSidesOfDomino() {
        RegionGrid.GridCell a = new RegionGrid.GridCell(0, 0);
        List<RegionGrid.GridCell> singleAdj = RegionGrid.getAdjacentExpansionCells(List.of(a));
        assertEquals(4, singleAdj.size());
        assertTrue(singleAdj.contains(new RegionGrid.GridCell(1, 0)));
        assertTrue(singleAdj.contains(new RegionGrid.GridCell(-1, 0)));
        assertTrue(singleAdj.contains(new RegionGrid.GridCell(0, 1)));
        assertTrue(singleAdj.contains(new RegionGrid.GridCell(0, -1)));

        RegionGrid.GridCell b = new RegionGrid.GridCell(1, 0);
        List<RegionGrid.GridCell> dominoAdj = RegionGrid.getAdjacentExpansionCells(List.of(a, b));
        assertEquals(6, dominoAdj.size());
        assertFalse(dominoAdj.contains(a));
        assertFalse(dominoAdj.contains(b));
    }

    @Test
    void connectivityPreservedWhenRemovingLeafButBlockedOnBridgeCell() {
        RegionGrid.GridCell c0 = new RegionGrid.GridCell(0, 0);
        RegionGrid.GridCell c1 = new RegionGrid.GridCell(1, 0);
        RegionGrid.GridCell c2 = new RegionGrid.GridCell(2, 0);
        List<RegionGrid.GridCell> line = List.of(c0, c1, c2);

        // Removing ends keeps region connected
        assertTrue(RegionGrid.isConnectedAfterRemoval(line, c0));
        assertTrue(RegionGrid.isConnectedAfterRemoval(line, c2));
        // Removing middle bridge splits region into 2 disconnected pieces
        assertFalse(RegionGrid.isConnectedAfterRemoval(line, c1));

        // 2x2 square stays connected when removing any single cell
        List<RegionGrid.GridCell> square = List.of(
                new RegionGrid.GridCell(0, 0),
                new RegionGrid.GridCell(1, 0),
                new RegionGrid.GridCell(0, 1),
                new RegionGrid.GridCell(1, 1)
        );
        for (RegionGrid.GridCell cell : square) {
            assertTrue(RegionGrid.isConnectedAfterRemoval(square, cell));
        }
    }

    @Test
    void bufferGapEnforcesFull32x32CellBetweenDistinctRegions() {
        List<RegionGrid.GridCell> regionA = List.of(new RegionGrid.GridCell(0, 0));
        // Same cell, orthogonal neighbors, and diagonal neighbors all conflict (buffer gap < 1 full cell)
        assertTrue(RegionGrid.conflictsWithOtherCells(regionA, new RegionGrid.GridCell(0, 0)));
        assertTrue(RegionGrid.conflictsWithOtherCells(regionA, new RegionGrid.GridCell(1, 0)));
        assertTrue(RegionGrid.conflictsWithOtherCells(regionA, new RegionGrid.GridCell(-1, 0)));
        assertTrue(RegionGrid.conflictsWithOtherCells(regionA, new RegionGrid.GridCell(0, 1)));
        assertTrue(RegionGrid.conflictsWithOtherCells(regionA, new RegionGrid.GridCell(1, 1)));
        assertTrue(RegionGrid.conflictsWithOtherCells(regionA, new RegionGrid.GridCell(-1, -1)));

        // Leaving 1 full empty 32x32 cell (2x2 chunks = 1 chunk buffer per side) is allowed!
        assertFalse(RegionGrid.conflictsWithOtherCells(regionA, new RegionGrid.GridCell(2, 0)));
        assertFalse(RegionGrid.conflictsWithOtherCells(regionA, new RegionGrid.GridCell(0, -2)));
        assertFalse(RegionGrid.conflictsWithOtherCells(regionA, new RegionGrid.GridCell(2, 1)));
        assertFalse(RegionGrid.conflictsWithOtherCells(regionA, new RegionGrid.GridCell(-2, -2)));
    }

    @Test
    void snapRectToCellsCovers64x64AsFour32x32Cells() {
        List<RegionGrid.GridCell> cells = RegionGrid.snapRectToCells(0, 64, 0, 64);
        assertEquals(4, cells.size());
        assertTrue(cells.contains(new RegionGrid.GridCell(0, 0)));
        assertTrue(cells.contains(new RegionGrid.GridCell(1, 0)));
        assertTrue(cells.contains(new RegionGrid.GridCell(0, 1)));
        assertTrue(cells.contains(new RegionGrid.GridCell(1, 1)));
    }

    @Test
    void rasterizePolygonToCellsSnapsSquareCleanly() {
        List<double[]> square64 = List.of(
                new double[]{0, 0},
                new double[]{64, 0},
                new double[]{64, 64},
                new double[]{0, 64}
        );
        List<RegionGrid.GridCell> cells = RegionGrid.rasterizePolygonToCells(square64, 0.25);
        assertEquals(4, cells.size());
        assertTrue(cells.contains(new RegionGrid.GridCell(0, 0)));
        assertTrue(cells.contains(new RegionGrid.GridCell(1, 0)));
        assertTrue(cells.contains(new RegionGrid.GridCell(0, 1)));
        assertTrue(cells.contains(new RegionGrid.GridCell(1, 1)));
    }
}
