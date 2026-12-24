package lhtrk_sndct.zones;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Pure headless geometry &amp; connectivity math for Regions v3.
 *
 * <p>The entire Mayak dimension is partitioned into {@value #CELL_SIZE}&times;{@value #CELL_SIZE}-block
 * cells ({@code 2x2} Minecraft chunks each), indexed by floor-divided grid coordinates
 * {@code (gx, gz) = (Math.floorDiv(blockX, 32), Math.floorDiv(blockZ, 32))}.
 *
 * <p>Player regions grow by claiming orthogonally adjacent ({@code N/S/E/W}) cells, allowing
 * arbitrary contiguous shapes (straight lines, L-shapes, T-shapes, crosses, etc.) instead of
 * rigid squares.
 */
public final class RegionGrid {
    /** Width and depth of one claimable cell in blocks (2x2 chunks = 32x32 blocks). */
    public static final int CELL_SIZE = 32;

    /** Orthogonal 4-directional neighbor offsets (North, South, West, East). */
    public static final int[][] DIRS = {
            {0, -1}, // North (-Z)
            {0, 1},  // South (+Z)
            {-1, 0}, // West  (-X)
            {1, 0}   // East  (+X)
    };

    private RegionGrid() {
    }

    /** Serializable 32&times;32-block grid cell coordinate. */
    public static class GridCell {
        public int gx;
        public int gz;

        public GridCell() {
        }

        public GridCell(int gx, int gz) {
            this.gx = gx;
            this.gz = gz;
        }

        public int minBlockX() {
            return gx * CELL_SIZE;
        }

        public int maxBlockX() {
            return (gx + 1) * CELL_SIZE;
        }

        public int minBlockZ() {
            return gz * CELL_SIZE;
        }

        public int maxBlockZ() {
            return (gz + 1) * CELL_SIZE;
        }

        public int centerBlockX() {
            return gx * CELL_SIZE + (CELL_SIZE / 2);
        }

        public int centerBlockZ() {
            return gz * CELL_SIZE + (CELL_SIZE / 2);
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof GridCell other)) return false;
            return gx == other.gx && gz == other.gz;
        }

        @Override
        public int hashCode() {
            return Objects.hash(gx, gz);
        }

        @Override
        public String toString() {
            return "(" + gx + "," + gz + ")";
        }
    }

    /** Converts a world block coordinate to its containing 32-block grid index. */
    public static int blockToGrid(int blockCoord) {
        return Math.floorDiv(blockCoord, CELL_SIZE);
    }

    /** Returns the {@link GridCell} containing the given world block coordinates. */
    public static GridCell cellAtBlock(int blockX, int blockZ) {
        return new GridCell(blockToGrid(blockX), blockToGrid(blockZ));
    }

    /** Returns {@code true} iff two cells share a full orthogonal edge (N/S/E/W, not diagonal). */
    public static boolean isOrthogonallyAdjacent(GridCell a, GridCell b) {
        if (a == null || b == null) return false;
        return Math.abs(a.gx - b.gx) + Math.abs(a.gz - b.gz) == 1;
    }

    /**
     * Returns {@code true} iff {@code a} and {@code b} are the same cell or touch orthogonally/diagonally
     * (Chebyshev distance &le; 1). Enforcing distance &ge; 2 between distinct regions guarantees at least
     * one full empty {@code 32×32} ({@code 2×2}-chunk) cell between them — exactly 1 chunk of buffer
     * from each side without ever overlapping or shifting off the global grid.
     */
    public static boolean isWithinBufferGap(GridCell a, GridCell b) {
        if (a == null || b == null) return false;
        return Math.abs(a.gx - b.gx) <= 1 && Math.abs(a.gz - b.gz) <= 1;
    }

    /** Returns {@code true} iff {@code candidate} is occupied by or touches (including diagonals) any cell in {@code otherCells}. */
    public static boolean conflictsWithOtherCells(Collection<GridCell> otherCells, GridCell candidate) {
        if (otherCells == null || otherCells.isEmpty() || candidate == null) return false;
        for (GridCell c : otherCells) {
            if (isWithinBufferGap(c, candidate)) return true;
        }
        return false;
    }

    /** Returns {@code true} iff {@code candidate} is orthogonally adjacent to at least one cell in {@code existing}. */
    public static boolean isAdjacentToAny(Collection<GridCell> existing, GridCell candidate) {
        if (existing == null || existing.isEmpty() || candidate == null) return false;
        for (GridCell c : existing) {
            if (isOrthogonallyAdjacent(c, candidate)) return true;
        }
        return false;
    }

    /** Returns all unique orthogonal (N/S/E/W) neighbor cells not already present in {@code claimed}. */
    public static List<GridCell> getAdjacentExpansionCells(Collection<GridCell> claimed) {
        if (claimed == null || claimed.isEmpty()) return List.of();
        Set<GridCell> owned = new HashSet<>(claimed);
        Set<GridCell> adj = new LinkedHashSet<>();
        for (GridCell c : claimed) {
            for (int[] d : DIRS) {
                GridCell n = new GridCell(c.gx + d[0], c.gz + d[1]);
                if (!owned.contains(n)) {
                    adj.add(n);
                }
            }
        }
        return new ArrayList<>(adj);
    }

    /**
     * Checks via BFS whether removing {@code toRemove} leaves the remaining cells as a single
     * orthogonally connected component (and non-empty).
     */
    public static boolean isConnectedAfterRemoval(Collection<GridCell> claimed, GridCell toRemove) {
        if (claimed == null || toRemove == null) return false;
        Set<GridCell> remaining = new HashSet<>(claimed);
        if (!remaining.remove(toRemove)) return false;
        if (remaining.isEmpty()) return false;
        if (remaining.size() == 1) return true;

        GridCell start = remaining.iterator().next();
        Set<GridCell> visited = new HashSet<>();
        Deque<GridCell> queue = new ArrayDeque<>();
        visited.add(start);
        queue.add(start);
        while (!queue.isEmpty()) {
            GridCell cur = queue.poll();
            for (int[] d : DIRS) {
                GridCell nb = new GridCell(cur.gx + d[0], cur.gz + d[1]);
                if (remaining.contains(nb) && visited.add(nb)) {
                    queue.add(nb);
                }
            }
        }
        return visited.size() == remaining.size();
    }

    /**
     * Migrates a legacy rectangular block bounding box {@code [minX, maxX) x [minZ, maxZ)} into
     * snapped 32&times;32 grid cells.
     */
    public static List<GridCell> snapRectToCells(double minX, double maxX, double minZ, double maxZ) {
        int gx0 = blockToGrid((int) Math.floor(minX));
        int gx1 = blockToGrid((int) Math.ceil(maxX) - 1);
        int gz0 = blockToGrid((int) Math.floor(minZ));
        int gz1 = blockToGrid((int) Math.ceil(maxZ) - 1);
        List<GridCell> out = new ArrayList<>();
        for (int gx = gx0; gx <= gx1; gx++) {
            for (int gz = gz0; gz <= gz1; gz++) {
                out.add(new GridCell(gx, gz));
            }
        }
        return out;
    }

    /**
     * Rasterizes an arbitrary 2D polygon ({@code [x, z]} vertices) onto the global {@code 32×32}
     * ({@code 2×2}-chunk) grid using 4&times;4 sub-cell sampling. A cell is included when at least
     * {@code coverageThreshold} (e.g. {@code 0.25}) of its 16 sample points lie inside the polygon.
     */
    public static List<GridCell> rasterizePolygonToCells(List<double[]> polygon, double coverageThreshold) {
        if (polygon == null || polygon.size() < 3) return List.of();
        double minX = Double.POSITIVE_INFINITY, maxX = Double.NEGATIVE_INFINITY;
        double minZ = Double.POSITIVE_INFINITY, maxZ = Double.NEGATIVE_INFINITY;
        for (double[] pt : polygon) {
            if (pt == null || pt.length < 2) continue;
            if (pt[0] < minX) minX = pt[0];
            if (pt[0] > maxX) maxX = pt[0];
            if (pt[1] < minZ) minZ = pt[1];
            if (pt[1] > maxZ) maxZ = pt[1];
        }
        if (minX > maxX || minZ > maxZ) return List.of();
        int gx0 = blockToGrid((int) Math.floor(minX));
        int gx1 = blockToGrid((int) Math.floor(maxX));
        int gz0 = blockToGrid((int) Math.floor(minZ));
        int gz1 = blockToGrid((int) Math.floor(maxZ));
        List<GridCell> out = new ArrayList<>();
        for (int gx = gx0; gx <= gx1; gx++) {
            for (int gz = gz0; gz <= gz1; gz++) {
                int hits = 0;
                for (int sx = 0; sx < 4; sx++) {
                    for (int sz = 0; sz < 4; sz++) {
                        double px = gx * CELL_SIZE + 4.0 + sx * 8.0;
                        double pz = gz * CELL_SIZE + 4.0 + sz * 8.0;
                        if (pointInPolygon(px, pz, polygon)) hits++;
                    }
                }
                if (hits / 16.0 >= coverageThreshold) {
                    out.add(new GridCell(gx, gz));
                }
            }
        }
        return out;
    }

    private static boolean pointInPolygon(double x, double z, List<double[]> poly) {
        boolean inside = false;
        int n = poly.size();
        for (int i = 0, j = n - 1; i < n; j = i++) {
            double[] pi = poly.get(i);
            double[] pj = poly.get(j);
            if (pi == null || pj == null || pi.length < 2 || pj.length < 2) continue;
            double xi = pi[0], zi = pi[1];
            double xj = pj[0], zj = pj[1];
            boolean intersect = ((zi > z) != (zj > z))
                    && (x < (xj - xi) * (z - zi) / ((zj - zi) == 0 ? 1e-9 : (zj - zi)) + xi);
            if (intersect) inside = !inside;
        }
        return inside;
    }
}
