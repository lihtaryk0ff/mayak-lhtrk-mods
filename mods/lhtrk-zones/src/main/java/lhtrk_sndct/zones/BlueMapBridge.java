package lhtrk_sndct.zones;

import com.flowpowered.math.vector.Vector2d;
import de.bluecolored.bluemap.api.BlueMapAPI;
import de.bluecolored.bluemap.api.BlueMapMap;
import de.bluecolored.bluemap.api.markers.MarkerSet;
import de.bluecolored.bluemap.api.markers.POIMarker;
import de.bluecolored.bluemap.api.markers.ShapeMarker;
import de.bluecolored.bluemap.api.math.Color;
import de.bluecolored.bluemap.api.math.Shape;

import java.awt.geom.Area;
import java.awt.geom.PathIterator;
import java.awt.geom.Rectangle2D;
import java.io.InputStream;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Optional BlueMap integration bridge for {@code lhtrk-zones}.
 *
 * <p>Translates zones, temporary/permanent expansion sub-slots, free 4&times;4 outer-ring
 * expansion slots, and infrastructure POIs into 5 BlueMap {@link MarkerSet}s on the configured
 * map ({@code blueMapId}, default {@code "mayak"}):
 * <ul>
 *   <li>{@value #TEMP_SET_ID} &mdash; Level 0 temporary zones, grants, and unapproved temporary sub-slots.</li>
 *   <li>{@value #PERM_SET_ID} &mdash; Permanent Level 1&ndash;3 regions (unioning permanent sub-slots
 *       via {@link Area} into seamless polygons with hole support; Level 3 gets a gold border &amp; ★).</li>
 *   <li>{@value #BUFFER_SET_ID} &mdash; Grey 32&times;32 outer-ring expansion slot grid around player zones.</li>
 *   <li>{@value #ICONS_SET_ID} &mdash; Center SVG {@link POIMarker} icons per region.</li>
 *   <li>{@value #INFRA_SET_ID} &mdash; Staff-placed infrastructure POIs (bridges, metro stations, ports).</li>
 * </ul>
 *
 * <p>Only loaded/invoked by {@link LhtrkZonesMod} when Fabric reports the {@code bluemap} mod is present.
 */
public final class BlueMapBridge {
    private static final String TEMP_SET_ID = "lhtrk_zones_temp";
    private static final String PERM_SET_ID = "lhtrk_zones_perm";
    private static final String BUFFER_SET_ID = "lhtrk_zones_buffer";
    private static final String ICONS_SET_ID = "lhtrk_zones_icons";
    private static final String INFRA_SET_ID = "lhtrk_zones_infra";
    /** Uniform sea-level Y plane for all region & island markers on BlueMap (matches mayak_island & public_build_island). */
    private static final float UNIFORM_MARKER_Y = 64.0f;

    private static final DateTimeFormatter DATE_FMT =
            DateTimeFormatter.ofPattern("dd.MM.yyyy").withZone(ZoneId.of("Europe/Kyiv"));

    private BlueMapBridge() {
    }

    /** Registers the {@link BlueMapAPI#onEnable} hook to perform an initial marker sync when BlueMap loads. */
    public static void init() {
        BlueMapAPI.onEnable(api -> syncWithApi(
                api,
                LhtrkZonesMod.getMapId(),
                LhtrkZonesMod.getZonesSnapshot(),
                LhtrkZonesMod.getInfraSnapshot(),
                LhtrkZonesMod.getPlayerBufferBlocks()
        ));
    }

    /** Pushes a full snapshot of zones, infrastructure POIs, and expansion slots to BlueMap if active. */
    public static void syncAll(String mapId, List<LhtrkZonesMod.ZoneEntry> zones,
                               List<LhtrkZonesMod.InfraPoi> infra, int bufferBlocks) {
        BlueMapAPI.getInstance().ifPresent(api -> syncWithApi(api, mapId, zones, infra, bufferBlocks));
    }

    private static final String[] BUNDLED_ZONE_ICONS = {
            "mayak.png", "public.png", "medieval.png", "fantasy.png", "modern.png",
            "eastern.png", "nordic.png", "steampunk.png", "cyberpunk.png", "gothic.png",
            "desert.png", "nature.png", "nautical.png", "farm.png", "city.png",
            "other.png", "bridge.png", "metro.png", "port.png", "trade_hall.png"
    };
    private static final String[] BUNDLED_PORTAL_ICONS = {
            "portal_overworld.png", "portal_creative.png", "portal_mayak.png"
    };

    private static void deployBundledAssets(BlueMapAPI api) {
        try {
            Path webRoot = api.getWebApp().getWebRoot();
            copyBundledGroup(webRoot, "zones", BUNDLED_ZONE_ICONS);
            copyBundledGroup(webRoot, "portals", BUNDLED_PORTAL_ICONS);
        } catch (Exception e) {
            LhtrkZonesMod.LOGGER.warn("BlueMap: не вдалося розгорнути іконки у webroot: {}", e.getMessage());
        }
    }

    private static void copyBundledGroup(Path webRoot, String folder, String[] files) {
        Path targetDir = webRoot.resolve("assets").resolve(folder);
        try {
            Files.createDirectories(targetDir);
        } catch (Exception e) {
            LhtrkZonesMod.LOGGER.warn("BlueMap: помилка створення директорії {}: {}", targetDir, e.getMessage());
            return;
        }
        ClassLoader cl = BlueMapBridge.class.getClassLoader();
        for (String name : files) {
            String resPath = "bluemap_assets/" + folder + "/" + name;
            try (InputStream in = cl.getResourceAsStream(resPath)) {
                if (in == null) continue;
                Files.copy(in, targetDir.resolve(name), StandardCopyOption.REPLACE_EXISTING);
            } catch (Exception e) {
                LhtrkZonesMod.LOGGER.warn("BlueMap: помилка копіювання {}: {}", resPath, e.getMessage());
            }
        }
    }

    private static void syncWithApi(BlueMapAPI api, String mapId, List<LhtrkZonesMod.ZoneEntry> zones,
                                    List<LhtrkZonesMod.InfraPoi> infra, int bufferBlocks) {
        deployBundledAssets(api);
        Optional<BlueMapMap> optMap = api.getMap(mapId);
        if (optMap.isEmpty()) {
            LhtrkZonesMod.LOGGER.warn("BlueMap: карту '{}' не знайдено, маркери зон пропущено.", mapId);
            return;
        }
        BlueMapMap map = optMap.get();

        MarkerSet tempSet = MarkerSet.builder()
                .label("⏳ Тимчасові забудови")
                .defaultHidden(false)
                .build();

        MarkerSet permSet = MarkerSet.builder()
                .label("✦ Постійні регіони")
                .defaultHidden(false)
                .build();

        MarkerSet bufferSet = MarkerSet.builder()
                .label("🟥 Буферна зона (1 чанк)")
                .defaultHidden(false)
                .build();

        MarkerSet iconsSet = MarkerSet.builder()
                .label("📍 Значки регіонів")
                .defaultHidden(false)
                .build();

        MarkerSet infraSet = MarkerSet.builder()
                .label("🚇 Мости, метро та порти")
                .defaultHidden(false)
                .build();

        long now = System.currentTimeMillis();
        double bufBlocks = Math.max(0, bufferBlocks);

        // Precompute union of all active cell-based regions so buffers around adjacent system islands
        // (e.g. mayak_island & public_build_island) never draw on top of a neighboring island, and
        // collect system islands' expanded areas into a single merged buffer without crossing seams!
        Area allCellRegionsArea = new Area();
        Area mergedSystemBuffer = new Area();
        float systemBufferY = 63.5f;
        boolean hasMergedSystemBuffer = false;
        for (LhtrkZonesMod.ZoneEntry z : zones) {
            if (!z.permanent && z.expiresAtMs > 0 && z.expiresAtMs <= now) continue;
            if ((z.polygon == null || z.polygon.size() < 3) && z.hasCells()) {
                allCellRegionsArea.add(buildCellsArea(z.cells, 0.0));
                if ("mayak_island".equals(z.id) || "public_build_island".equals(z.id)) {
                    if (bufBlocks > 0) {
                        mergedSystemBuffer.add(buildCellsArea(z.cells, bufBlocks));
                        hasMergedSystemBuffer = true;
                        float my = z.markerY > -60 ? z.markerY : 68.0f;
                        systemBufferY = my - 0.5f;
                    }
                }
            }
        }

        for (LhtrkZonesMod.ZoneEntry z : zones) {
            if (!z.permanent && z.expiresAtMs > 0 && z.expiresAtMs <= now) {
                continue;
            }
            ZoneStyle style = ZoneStyle.fromId(z.style);
            int rgb = parseHex(z.customColorHex, style.colorRgb);
            String hex = (z.customColorHex != null && !z.customColorHex.isBlank()) ? z.customColorHex : style.hex;
            int r = (rgb >> 16) & 0xFF;
            int g = (rgb >> 8) & 0xFF;
            int b = rgb & 0xFF;

            int level = z.resolvedLevel();
            boolean isLevel3 = z.permanent && level >= 3;
            float fillAlpha = isLevel3 ? 0.34f : (z.permanent ? 0.28f : 0.20f);
            float lineAlpha = z.permanent ? 0.96f : 0.78f;
            int lineWidth = isLevel3 ? 4 : (z.permanent ? 3 : 2);
            float markerY = UNIFORM_MARKER_Y;

            boolean isPoly = z.polygon != null && z.polygon.size() >= 3;
            boolean hasCells = !isPoly && z.hasCells();
            List<LhtrkZonesMod.SubZone> permSubs = new ArrayList<>();
            List<LhtrkZonesMod.SubZone> tempSubs = new ArrayList<>();
            if (!isPoly && !hasCells && z.subZones != null) {
                for (LhtrkZonesMod.SubZone sub : z.subZones) {
                    if (!sub.isPermanent() && sub.expiresAtMs > 0 && sub.expiresAtMs <= now) continue;
                    if (!z.permanent || sub.isPermanent()) {
                        permSubs.add(sub);
                    } else {
                        tempSubs.add(sub);
                    }
                }
            }

            List<Shape> outerShapes = new ArrayList<>();
            List<Shape> holeShapes = new ArrayList<>();
            double centerX, centerZ;
            Area regionAreaForBuffer = null;

            if (isPoly) {
                Shape.Builder sb = Shape.builder();
                double sx = 0, sz = 0;
                int cnt = 0;
                for (double[] pt : z.polygon) {
                    if (pt != null && pt.length >= 2) {
                        sb.addPoint(new Vector2d(pt[0], pt[1]));
                        sx += pt[0];
                        sz += pt[1];
                        cnt++;
                    }
                }
                outerShapes.add(sb.build());
                centerX = cnt > 0 ? sx / cnt : 0;
                centerZ = cnt > 0 ? sz / cnt : 0;
            } else if (hasCells) {
                Area cellsArea = buildCellsArea(z.cells, 0.0);
                regionAreaForBuffer = cellsArea;
                List<List<Vector2d>> rings = extractRingsFromArea(cellsArea);
                if (!rings.isEmpty()) {
                    List<Vector2d> primary = rings.get(0);
                    outerShapes.add(toShape(primary));
                    for (int i = 1; i < rings.size(); i++) {
                        List<Vector2d> r2 = rings.get(i);
                        if (pointInRing(r2.get(0), primary)) {
                            holeShapes.add(toShape(r2));
                        } else {
                            outerShapes.add(toShape(r2));
                        }
                    }
                } else {
                    outerShapes.add(Shape.createRect(z.minBlockX(), z.minBlockZ(), z.maxBlockX(), z.maxBlockZ()));
                }
                double sx = 0, sz = 0;
                for (RegionGrid.GridCell c : z.cells) {
                    sx += c.centerBlockX();
                    sz += c.centerBlockZ();
                }
                centerX = sx / z.cells.size();
                centerZ = sz / z.cells.size();
            } else if (!permSubs.isEmpty()) {
                Area unionArea = buildZoneArea(z, permSubs, 0.0);
                regionAreaForBuffer = unionArea;
                List<List<Vector2d>> rings = extractRingsFromArea(unionArea);
                if (!rings.isEmpty()) {
                    List<Vector2d> primary = rings.get(0);
                    outerShapes.add(toShape(primary));
                    for (int i = 1; i < rings.size(); i++) {
                        List<Vector2d> r2 = rings.get(i);
                        if (pointInRing(r2.get(0), primary)) {
                            holeShapes.add(toShape(r2));
                        } else {
                            outerShapes.add(toShape(r2));
                        }
                    }
                } else {
                    outerShapes.add(Shape.createRect(z.minBlockX(), z.minBlockZ(), z.maxBlockX(), z.maxBlockZ()));
                }
                centerX = (z.minBlockX() + z.maxBlockX()) * 0.5;
                centerZ = (z.minBlockZ() + z.maxBlockZ()) * 0.5;
            } else {
                double minX = z.minBlockX();
                double minZ = z.minBlockZ();
                double maxX = z.maxBlockX();
                double maxZ = z.maxBlockZ();
                outerShapes.add(Shape.createRect(minX, minZ, maxX, maxZ));
                regionAreaForBuffer = new Area(new Rectangle2D.Double(minX, minZ, maxX - minX, maxZ - minZ));
                centerX = (minX + maxX) * 0.5;
                centerZ = (minZ + maxZ) * 0.5;
            }

            String detailHtml = buildDetailHtml(z, style, hex, now);
            String labelPrefix = isLevel3 ? "★ " : (z.permanent ? "✦ " : "⏳ ");

            for (int partIdx = 0; partIdx < outerShapes.size(); partIdx++) {
                ShapeMarker.Builder markerBuilder = ShapeMarker.builder()
                        .label(labelPrefix + z.name)
                        .detail(detailHtml)
                        .shape(outerShapes.get(partIdx), markerY)
                        .fillColor(new Color(r, g, b, fillAlpha))
                        .lineColor(isLevel3 ? new Color(254, 228, 64, 0.98f) : new Color(r, g, b, lineAlpha))
                        .lineWidth(lineWidth)
                        .depthTestEnabled(false);
                if (partIdx == 0 && !holeShapes.isEmpty()) {
                    markerBuilder.holes(holeShapes.toArray(new Shape[0]));
                }
                String mId = partIdx == 0 ? z.id : (z.id + "_p" + partIdx);
                if (z.permanent) {
                    permSet.put(mId, markerBuilder.build());
                } else {
                    tempSet.put(mId, markerBuilder.build());
                }
            }

            // Render temporary expansion sub-slots on permanent zones distinctly (lighter translucent fill + own timer!)
            for (int sIdx = 0; sIdx < tempSubs.size(); sIdx++) {
                LhtrkZonesMod.SubZone sub = tempSubs.get(sIdx);
                Shape subShape = Shape.createRect(sub.minBlockX(), sub.minBlockZ(), sub.maxBlockX(), sub.maxBlockZ());
                long leftDays = sub.expiresAtMs > 0 ? Math.max(0L, (sub.expiresAtMs - now + 86_399_999L) / 86_400_000L) : 0L;
                String until = sub.expiresAtMs > 0 ? DATE_FMT.format(Instant.ofEpochMilli(sub.expiresAtMs)) : "—";
                String subDetail = "<div style='font-family:sans-serif;font-size:12px;line-height:1.45;color:#E2E8F0;'>"
                        + "<div style='font-size:13px;font-weight:700;color:#FEE440;'>⏳ Тимчасове розширення</div>"
                        + "<div>Регіон: <b>" + escapeHtml(z.name) + "</b></div>"
                        + "<div>Розмістив: <b>" + escapeHtml(sub.memberName != null ? sub.memberName : z.ownerName) + "</b></div>"
                        + "<div>До: <b>" + until + "</b> (" + leftDays + " дн.)</div>"
                        + "<div style='color:#94A3B8;margin-top:3px;'>Якщо не затвердити — зникне лише цей слот.</div>"
                        + "</div>";
                ShapeMarker subMarker = ShapeMarker.builder()
                        .label("⏳ Розширення: " + z.name)
                        .detail(subDetail)
                        .shape(subShape, markerY - 0.1f)
                        .fillColor(new Color(r, g, b, 0.14f))
                        .lineColor(new Color(254, 228, 64, 0.85f))
                        .lineWidth(2)
                        .depthTestEnabled(false)
                        .build();
                tempSet.put("tsub_" + z.id + "_" + sub.slotCol + "_" + sub.slotRow + "_" + sIdx, subMarker);
            }

            // Custom POI icon at the zone center (elevated above island hills so it is never occluded)
            String iconPath = resolveZoneIcon(z, style);
            POIMarker iconMarker = POIMarker.builder()
                    .label(labelPrefix + z.name)
                    .detail(detailHtml)
                    .position(centerX, 108.0, centerZ)
                    .icon(iconPath, 16, 16)
                    .maxDistance(2500)
                    .build();
            iconsSet.put("icon_" + z.id, iconMarker);

            // 1-chunk (16-block) visual buffer around merged region polygon (grey interior + red border!)
            // System islands (mayak_island + public_build_island) are rendered together below as one seamless border.
            boolean isMergedSystemIsland = "mayak_island".equals(z.id) || "public_build_island".equals(z.id);
            if (!isPoly && !isMergedSystemIsland && bufBlocks > 0 && regionAreaForBuffer != null) {
                Area expanded = hasCells
                        ? buildCellsArea(z.cells, bufBlocks)
                        : buildZoneArea(z, permSubs, bufBlocks);
                expanded.subtract(hasCells ? allCellRegionsArea : regionAreaForBuffer);
                String bufDetail = "<div style='font-family:sans-serif;font-size:12px;color:#CBD5E1;'>"
                        + "Буферна зона (1 чанк / " + (int) bufBlocks + " бл.) навколо «<b>" + escapeHtml(z.name) + "</b>».<br/>"
                        + "Червоний контур позначає межу території."
                        + "</div>";
                addBufferAreaMarkers(bufferSet, "buf_" + z.id, "Буфер (" + z.name + ")", bufDetail, expanded, markerY - 0.5f);
            }
        }

        // Single seamless red-bordered buffer wrapping both Острів Маяк and Південний острів Маяка
        if (hasMergedSystemBuffer) {
            mergedSystemBuffer.subtract(allCellRegionsArea);
            String sysBufDetail = "<div style='font-family:sans-serif;font-size:12px;color:#CBD5E1;'>"
                    + "Буферна зона (1 чанк / " + (int) bufBlocks + " бл.) навколо <b>Острова Маяк</b> та <b>Південного острова</b>.<br/>"
                    + "Червоний контур позначає зовнішню межу території."
                    + "</div>";
            addBufferAreaMarkers(bufferSet, "buf_system_islands", "Буфер (Острови Маяка)", sysBufDetail, mergedSystemBuffer, systemBufferY);
        }

        // Infrastructure markers (bridges, metro, ports)
        for (LhtrkZonesMod.InfraPoi poi : infra) {
            String icon = switch (poi.type) {
                case "bridge" -> "assets/zones/bridge.png";
                case "metro" -> "assets/zones/metro.png";
                case "port" -> "assets/zones/port.png";
                default -> "assets/zones/other.png";
            };
            String typeLabel = switch (poi.type) {
                case "bridge" -> "Міст";
                case "metro" -> "Станція метро";
                case "port" -> "Порт";
                default -> "Інфраструктура";
            };
            String poiDetail = "<div style='font-family:sans-serif;min-width:170px;line-height:1.4;'>"
                    + "<div style='font-size:14px;font-weight:700;color:#FFFFFF;'>" + escapeHtml(poi.name) + "</div>"
                    + "<div style='font-size:12px;color:#38BDF8;'>" + typeLabel + "</div>"
                    + "</div>";
            POIMarker m = POIMarker.builder()
                    .label(poi.name)
                    .detail(poiDetail)
                    .position(poi.x, poi.y, poi.z)
                    .icon(icon, 16, 16)
                    .maxDistance(2000)
                    .build();
            infraSet.put(poi.id, m);
        }

        map.getMarkerSets().put(TEMP_SET_ID, tempSet);
        map.getMarkerSets().put(PERM_SET_ID, permSet);
        map.getMarkerSets().put(BUFFER_SET_ID, bufferSet);
        map.getMarkerSets().put(ICONS_SET_ID, iconsSet);
        map.getMarkerSets().put(INFRA_SET_ID, infraSet);
    }

    /** Emits grey-filled, red-bordered BlueMap {@link ShapeMarker}s (with hole support) for a buffer {@link Area}. */
    private static void addBufferAreaMarkers(MarkerSet bufferSet, String baseId, String label, String detailHtml,
                                             Area area, float y) {
        List<List<Vector2d>> bufRings = extractRingsFromArea(area);
        if (bufRings.isEmpty()) return;
        List<List<Vector2d>> bufOuters = new ArrayList<>();
        List<List<Vector2d>> bufHolesAll = new ArrayList<>();
        for (List<Vector2d> ring : bufRings) {
            boolean isHole = false;
            for (List<Vector2d> outer : bufOuters) {
                if (pointInRing(ring.get(0), outer)) {
                    isHole = true;
                    break;
                }
            }
            if (isHole) bufHolesAll.add(ring);
            else bufOuters.add(ring);
        }
        for (int bIdx = 0; bIdx < bufOuters.size(); bIdx++) {
            List<Vector2d> outer = bufOuters.get(bIdx);
            List<Shape> matchedHoles = new ArrayList<>();
            for (List<Vector2d> h : bufHolesAll) {
                if (pointInRing(h.get(0), outer)) {
                    matchedHoles.add(toShape(h));
                }
            }
            ShapeMarker.Builder bufBuilder = ShapeMarker.builder()
                    .label(label)
                    .detail(detailHtml)
                    .shape(toShape(outer), y)
                    .fillColor(new Color(148, 163, 184, 0.14f))
                    .lineColor(new Color(239, 68, 68, 0.85f))
                    .lineWidth(2)
                    .depthTestEnabled(false);
            if (!matchedHoles.isEmpty()) {
                bufBuilder.holes(matchedHoles.toArray(new Shape[0]));
            }
            String bId = bIdx == 0 ? baseId : (baseId + "_p" + bIdx);
            bufferSet.put(bId, bufBuilder.build());
        }
    }

    /** Unions all {@code 32×32} grid cells of a Regions v3 zone into a single seamless {@link Area}. */
    private static Area buildCellsArea(List<RegionGrid.GridCell> cells, double expandBlocks) {
        Area area = new Area();
        if (cells == null) return area;
        for (RegionGrid.GridCell c : cells) {
            double sx = c.minBlockX() - expandBlocks;
            double sz = c.minBlockZ() - expandBlocks;
            double size = RegionGrid.CELL_SIZE + expandBlocks * 2.0;
            area.add(new Area(new Rectangle2D.Double(sx, sz, size, size)));
        }
        return area;
    }

    /** Unions a zone's base rectangle with all its permanent expansion sub-slots using Java2D {@link Area}. */
    private static Area buildZoneArea(LhtrkZonesMod.ZoneEntry z, List<LhtrkZonesMod.SubZone> subs, double expandBlocks) {
        double minX = z.minBlockX() - expandBlocks;
        double minZ = z.minBlockZ() - expandBlocks;
        double w = (z.maxBlockX() - z.minBlockX()) + expandBlocks * 2.0;
        double h = (z.maxBlockZ() - z.minBlockZ()) + expandBlocks * 2.0;
        Area area = new Area(new Rectangle2D.Double(minX, minZ, w, h));
        if (subs != null) {
            for (LhtrkZonesMod.SubZone sub : subs) {
                double sx = sub.minBlockX() - expandBlocks;
                double sz = sub.minBlockZ() - expandBlocks;
                double sw = sub.sizeBlocks + expandBlocks * 2.0;
                area.add(new Area(new Rectangle2D.Double(sx, sz, sw, sw)));
            }
        }
        return area;
    }

    /** Extracts closed polygon rings from a unioned {@link Area}, sorted largest-area-first so outer shells precede holes. */
    private static List<List<Vector2d>> extractRingsFromArea(Area area) {
        List<List<Vector2d>> rings = new ArrayList<>();
        List<Vector2d> current = null;
        double[] coords = new double[6];
        for (PathIterator pi = area.getPathIterator(null); !pi.isDone(); pi.next()) {
            int type = pi.currentSegment(coords);
            switch (type) {
                case PathIterator.SEG_MOVETO -> {
                    current = new ArrayList<>();
                    current.add(new Vector2d(coords[0], coords[1]));
                }
                case PathIterator.SEG_LINETO -> {
                    if (current != null) {
                        Vector2d pt = new Vector2d(coords[0], coords[1]);
                        Vector2d last = current.get(current.size() - 1);
                        if (Math.abs(pt.getX() - last.getX()) > 0.01 || Math.abs(pt.getY() - last.getY()) > 0.01) {
                            current.add(pt);
                        }
                    }
                }
                case PathIterator.SEG_CLOSE -> {
                    if (current != null && current.size() >= 3) {
                        Vector2d first = current.get(0);
                        Vector2d last = current.get(current.size() - 1);
                        if (Math.abs(first.getX() - last.getX()) < 0.01 && Math.abs(first.getY() - last.getY()) < 0.01) {
                            current.remove(current.size() - 1);
                        }
                        if (current.size() >= 3) {
                            rings.add(current);
                        }
                    }
                    current = null;
                }
            }
        }
        rings.sort((a, b) -> Double.compare(Math.abs(signedArea(b)), Math.abs(signedArea(a))));
        return rings;
    }

    private static Shape toShape(List<Vector2d> ring) {
        Shape.Builder sb = Shape.builder();
        for (Vector2d v : ring) sb.addPoint(v);
        return sb.build();
    }

    private static boolean pointInRing(Vector2d pt, List<Vector2d> ring) {
        boolean inside = false;
        double x = pt.getX(), y = pt.getY();
        int n = ring.size();
        for (int i = 0, j = n - 1; i < n; j = i++) {
            double xi = ring.get(i).getX(), yi = ring.get(i).getY();
            double xj = ring.get(j).getX(), yj = ring.get(j).getY();
            boolean intersect = ((yi > y) != (yj > y))
                    && (x < (xj - xi) * (y - yi) / ((yj - yi) == 0 ? 1e-9 : (yj - yi)) + xi);
            if (intersect) inside = !inside;
        }
        return inside;
    }

    private static double signedArea(List<Vector2d> ring) {
        double sum = 0.0;
        int n = ring.size();
        for (int i = 0; i < n; i++) {
            Vector2d a = ring.get(i);
            Vector2d b = ring.get((i + 1) % n);
            sum += (a.getX() * b.getY() - b.getX() * a.getY());
        }
        return sum * 0.5;
    }

    private static String resolveZoneIcon(LhtrkZonesMod.ZoneEntry z, ZoneStyle style) {
        if ("mayak_island".equals(z.id)) return "assets/zones/mayak.png";
        if ("public_build_island".equals(z.id)) return "assets/zones/public.png";
        return style.iconPath;
    }

    /** Builds the sanitized HTML popup card shown in BlueMap when clicking a zone polygon or icon. */
    private static String buildDetailHtml(LhtrkZonesMod.ZoneEntry z, ZoneStyle style, String hex, long now) {
        String safeName = escapeHtml(z.name);
        String safeOwner = escapeHtml(z.ownerName);
        String encodedOwner = URLEncoder.encode(z.ownerName == null ? "" : z.ownerName, StandardCharsets.UTF_8);
        String badgeText = (z.customBadge != null && !z.customBadge.isBlank()) ? z.customBadge : z.displayStyleLabel();
        String safeStyle = escapeHtml(badgeText);

        boolean isSystem = z.ownerUuid == null || z.ownerUuid.isBlank() || "server".equalsIgnoreCase(z.ownerUuid);
        int level = z.resolvedLevel();

        String statusHtml;
        if (isSystem) {
            statusHtml = "<span style='color:#00F5D4;font-weight:600;'>✦ Системний регіон</span>";
        } else if (z.permanent) {
            String lvlColor = level >= 3 ? "#FEE440" : (level == 2 ? "#38BDF8" : "#00F5D4");
            String lvlTitle = LhtrkZonesMod.levelDisplayName(level);
            statusHtml = "<span style='color:" + lvlColor + ";font-weight:600;'>"
                    + (level >= 3 ? "★ " : "✦ ") + "Рівень " + level + " · " + lvlTitle + "</span>";
        } else {
            long leftDays = Math.max(0L, (z.expiresAtMs - now + 86_399_999L) / 86_400_000L);
            String until = DATE_FMT.format(Instant.ofEpochMilli(z.expiresAtMs));
            String prefix = z.isGrant ? ("Грант (Рів. " + level + ")") : "Рівень 0 · Тимчасова";
            statusHtml = "<span style='color:#FEE440;'>⏳ " + prefix + "</span> · до " + until + " (" + leftDays + " дн.)";
        }

        String neighborHtml;
        if (z.customNote != null && !z.customNote.isBlank()) {
            neighborHtml = "<span style='color:#CBD5E1;'>" + escapeHtml(z.customNote) + "</span>";
        } else {
            String bt = z.resolvedBaseType();
            neighborHtml = switch (bt) {
                case "open" -> "<span style='color:#4ADE80;'>🤝 Відкритий регіон</span>";
                case "closed" -> "<span style='color:#38BDF8;'>🚪 Закритий регіон</span>";
                case "proposals" -> "<span style='color:#38BDF8;'>💡 Відкритий до пропозицій</span>";
                default -> "<span style='color:#94A3B8;'>🔒 Особиста база</span>";
            };
        }

        String purposeHtml = "";
        if (z.purpose != null && !z.purpose.isBlank()) {
            purposeHtml = " <span style='display:inline-block;padding:2px 6px;border-radius:4px;font-size:11px;font-weight:600;background:#00F5D422;color:#00F5D4;border:1px solid #00F5D455;'>"
                    + escapeHtml(z.purpose) + "</span>";
        }

        StringBuilder extraHtml = new StringBuilder();
        if (z.customStyleDescription != null && !z.customStyleDescription.isBlank()) {
            extraHtml.append("<div style='margin-top:4px;font-size:12px;color:#CBD5E1;font-style:italic;'>")
                    .append(escapeHtml(z.customStyleDescription))
                    .append("</div>");
        }
        if (!isSystem && z.ownerUuid != null) {
            try {
                CoopManager.CoopEntry coop = LhtrkZonesMod.getCoopManager().findByMember(UUID.fromString(z.ownerUuid));
                if (coop != null) {
                    extraHtml.append("<div style='margin-top:4px;font-size:12px;color:#C77DFF;'>Кооператив: <b>")
                            .append(escapeHtml(coop.name))
                            .append("</b> (")
                            .append(coop.memberUuids.size())
                            .append("/")
                            .append(LhtrkZonesMod.getMaxMembersPerZone())
                            .append(")</div>");
                }
            } catch (IllegalArgumentException ignored) {
            }
        }
        if (z.members != null && !z.members.isEmpty()) {
            extraHtml.append("<div style='margin-top:4px;font-size:12px;color:#CBD5E1;'>Учасники (")
                    .append(z.members.size()).append("/").append(LhtrkZonesMod.getMaxMembersPerZone()).append("): ")
                    .append(escapeHtml(String.join(", ", z.members)))
                    .append("</div>");
        }

        String avatarHtml = isSystem
                ? "<div style='width:28px;height:28px;border-radius:4px;background:" + hex + "26;border:1px solid " + hex + "88;display:flex;align-items:center;justify-content:center;color:" + hex + ";font-weight:700;font-size:15px;'>✦</div>"
                : "<img src='https://mc-heads.net/avatar/" + encodedOwner + "/28' width='28' height='28' style='border-radius:4px;'/>";

        String sizeHtml;
        if (z.polygon != null && z.polygon.size() >= 3) {
            sizeHtml = "";
        } else if (z.hasCells()) {
            if (isSystem) {
                sizeHtml = " <span style='font-size:11px;color:#94A3B8;'>(" + z.cells.size() + " кліт. 32×32)</span>";
            } else {
                int maxC = LhtrkZonesMod.maxCellsForLevel(level);
                sizeHtml = " <span style='font-size:11px;color:#94A3B8;'>(" + z.cells.size() + "/" + maxC + " кліт. 32×32)</span>";
            }
        } else {
            int sb = z.resolvedSizeBlocks();
            sizeHtml = " <span style='font-size:11px;color:#94A3B8;'>(" + sb + "×" + sb + " бл.)</span>";
        }

        return "<div style='font-family:sans-serif;min-width:220px;max-width:290px;line-height:1.45;'>"
                + "<div style='display:flex;align-items:center;gap:8px;margin-bottom:6px;'>"
                + avatarHtml
                + "<div>"
                + "<div style='font-size:14px;font-weight:700;color:#FFFFFF;'>" + safeName + "</div>"
                + "<div style='font-size:12px;color:#94A3B8;'>" + (isSystem ? "" : "Власник: ") + "<b style='color:#E2E8F0;'>" + safeOwner + "</b></div>"
                + "</div></div>"
                + "<div style='margin-bottom:5px;'>"
                + "<span style='display:inline-block;padding:2px 7px;border-radius:4px;font-size:11px;font-weight:600;background:" + hex + "26;color:" + hex + ";border:1px solid " + hex + "66;'>"
                + safeStyle + "</span>"
                + purposeHtml
                + sizeHtml
                + "</div>"
                + "<div style='font-size:12px;'>" + neighborHtml + "</div>"
                + "<div style='font-size:12px;margin-top:4px;'>" + statusHtml + "</div>"
                + extraHtml
                + "</div>";
    }

    private static int parseHex(String hex, int fallback) {
        if (hex == null || hex.isBlank()) return fallback;
        try {
            String clean = hex.startsWith("#") ? hex.substring(1) : hex;
            return Integer.parseInt(clean, 16) & 0xFFFFFF;
        } catch (Exception e) {
            return fallback;
        }
    }

    private static String escapeHtml(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;")
                .replace("'", "&#39;");
    }
}
