package lhtrk_sndct.portals;

/**
 * Pure chunk-span arithmetic for portal visual sync (no Minecraft
 * bootstrap needed, so it is unit-testable headlessly).
 *
 * <p><b>Purpose:</b> Computes the exact inclusive range of chunk coordinates overlapped by a
 * portal's inflated search bounding box so {@link LhtrkPortalsMod} can verify every relevant
 * chunk is loaded before cleaning up and respawning surface tiles.
 *
 * <p><b>Owned files:</b> None (stateless utility).
 *
 * <p><b>Cross-module callers/dependencies:</b> Called by {@code LhtrkPortalsMod#allPortalChunksLoaded}
 * and tested headlessly by {@code PortalChunksTest}.
 *
 * <p><b>Key invariant:</b> A portal may straddle several chunks (e.g. {@code mayak} spans
 * X=60..67 across the X=64 boundary). Visual cleanup must only run when <em>every</em> overlapped
 * chunk is loaded, otherwise stale {@code ItemDisplay} tiles in an unloaded neighbour chunk
 * survive while fresh ones are spawned — the duplicated-tile artifact.
 */
public final class PortalChunks {

    private PortalChunks() {
    }

    /**
     * Chunk coordinate containing the given block coordinate.
     * Uses floor-division so negative coordinates map correctly
     * (e.g. -1 and -16 are chunk -1, -17 is chunk -2).
     */
    public static int chunkCoord(double blockCoord) {
        return Math.floorDiv((int) Math.floor(blockCoord), 16);
    }

    /**
     * Inclusive chunk span {@code {minChunkX, maxChunkX, minChunkZ, maxChunkZ}}
     * overlapped by the given block-coordinate bounds (already inflated,
     * e.g. by the caller's {@code inflate(4.0)} search box).
     */
    public static int[] chunkSpan(double minX, double maxX, double minZ, double maxZ) {
        return new int[]{
                chunkCoord(minX),
                chunkCoord(maxX),
                chunkCoord(minZ),
                chunkCoord(maxZ)
        };
    }
}
