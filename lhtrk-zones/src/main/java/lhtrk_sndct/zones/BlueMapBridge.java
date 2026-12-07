package lhtrk_sndct.zones;

import com.flowpowered.math.vector.Vector2d;
import de.bluecolored.bluemap.api.BlueMapAPI;
import de.bluecolored.bluemap.api.BlueMapMap;
import de.bluecolored.bluemap.api.markers.MarkerSet;
import de.bluecolored.bluemap.api.markers.ShapeMarker;
import de.bluecolored.bluemap.api.math.Color;
import de.bluecolored.bluemap.api.math.Shape;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Optional;

public final class BlueMapBridge {
    private static final String TEMP_SET_ID = "lhtrk_zones_temp";
    private static final String PERM_SET_ID = "lhtrk_zones_perm";
    private static final DateTimeFormatter DATE_FMT =
            DateTimeFormatter.ofPattern("dd.MM.yyyy").withZone(ZoneId.of("Europe/Kyiv"));

    private BlueMapBridge() {
    }

    public static void init() {
        BlueMapAPI.onEnable(api -> syncWithApi(api, LhtrkZonesMod.getMapId(), LhtrkZonesMod.getZonesSnapshot()));
    }

    public static void syncAll(String mapId, List<LhtrkZonesMod.ZoneEntry> zones) {
        BlueMapAPI.getInstance().ifPresent(api -> syncWithApi(api, mapId, zones));
    }

    private static void syncWithApi(BlueMapAPI api, String mapId, List<LhtrkZonesMod.ZoneEntry> zones) {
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

        long now = System.currentTimeMillis();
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

            float fillAlpha = z.permanent ? 0.28f : 0.20f;
            float lineAlpha = z.permanent ? 0.95f : 0.78f;

            float markerY = z.markerY > -60 ? z.markerY : 68.0f;

            Shape shape;
            if (z.polygon != null && z.polygon.size() >= 3) {
                Shape.Builder sb = Shape.builder();
                for (double[] pt : z.polygon) {
                    if (pt != null && pt.length >= 2) {
                        sb.addPoint(new Vector2d(pt[0], pt[1]));
                    }
                }
                shape = sb.build();
            } else {
                shape = Shape.createRect(z.minBlockX(), z.minBlockZ(), z.maxBlockX(), z.maxBlockZ());
            }

            ShapeMarker marker = ShapeMarker.builder()
                    .label((z.permanent ? "✦ " : "⏳ ") + z.name)
                    .detail(buildDetailHtml(z, style, hex, now))
                    .shape(shape, markerY)
                    .fillColor(new Color(r, g, b, fillAlpha))
                    .lineColor(new Color(r, g, b, lineAlpha))
                    .lineWidth(z.permanent ? 3 : 2)
                    .depthTestEnabled(false)
                    .build();

            if (z.permanent) {
                permSet.put(z.id, marker);
            } else {
                tempSet.put(z.id, marker);
            }
        }

        map.getMarkerSets().put(TEMP_SET_ID, tempSet);
        map.getMarkerSets().put(PERM_SET_ID, permSet);
    }

    private static String buildDetailHtml(LhtrkZonesMod.ZoneEntry z, ZoneStyle style, String hex, long now) {
        String safeName = escapeHtml(z.name);
        String safeOwner = escapeHtml(z.ownerName);
        String badgeText = (z.customBadge != null && !z.customBadge.isBlank()) ? z.customBadge : style.displayName;
        String safeStyle = escapeHtml(badgeText);

        String statusHtml;
        if (z.permanent) {
            statusHtml = "<span style='color:#00F5D4;font-weight:600;'>✦ Постійний регіон</span>";
        } else {
            long leftDays = Math.max(0L, (z.expiresAtMs - now + 86_399_999L) / 86_400_000L);
            String until = DATE_FMT.format(Instant.ofEpochMilli(z.expiresAtMs));
            statusHtml = "<span style='color:#FEE440;'>⏳ Тимчасова</span> · до " + until + " (" + leftDays + " дн.)";
        }

        String neighborHtml;
        if (z.customNote != null && !z.customNote.isBlank()) {
            neighborHtml = "<span style='color:#CBD5E1;'>" + escapeHtml(z.customNote) + "</span>";
        } else {
            neighborHtml = z.openToNeighbors
                    ? "<span style='color:#4ADE80;'>🤝 Відкритий для сусідів</span>"
                    : "<span style='color:#94A3B8;'>🔒 Особиста база</span>";
        }

        StringBuilder membersHtml = new StringBuilder();
        if (z.members != null && !z.members.isEmpty()) {
            membersHtml.append("<div style='margin-top:4px;font-size:12px;color:#CBD5E1;'>Учасники: ")
                    .append(escapeHtml(String.join(", ", z.members)))
                    .append("</div>");
        }

        boolean isSystem = z.ownerUuid == null || z.ownerUuid.isBlank() || "server".equalsIgnoreCase(z.ownerUuid);
        String avatarHtml = isSystem
                ? "<div style='width:28px;height:28px;border-radius:4px;background:" + hex + "26;border:1px solid " + hex + "88;display:flex;align-items:center;justify-content:center;color:" + hex + ";font-weight:700;font-size:15px;'>✦</div>"
                : "<img src='https://mc-heads.net/avatar/" + safeOwner + "/28' width='28' height='28' style='border-radius:4px;'/>";

        String sizeHtml = (z.polygon != null && z.polygon.size() >= 3)
                ? ""
                : (" <span style='font-size:11px;color:#94A3B8;'>(" + Math.max(1, z.sizeChunks) + "×" + Math.max(1, z.sizeChunks) + " чанки)</span>");

        return "<div style='font-family:sans-serif;min-width:220px;max-width:280px;line-height:1.45;'>"
                + "<div style='display:flex;align-items:center;gap:8px;margin-bottom:6px;'>"
                + avatarHtml
                + "<div>"
                + "<div style='font-size:14px;font-weight:700;color:#FFFFFF;'>" + safeName + "</div>"
                + "<div style='font-size:12px;color:#94A3B8;'>" + (isSystem ? "" : "Власник: ") + "<b style='color:#E2E8F0;'>" + safeOwner + "</b></div>"
                + "</div></div>"
                + "<div style='margin-bottom:5px;'>"
                + "<span style='display:inline-block;padding:2px 7px;border-radius:4px;font-size:11px;font-weight:600;background:" + hex + "26;color:" + hex + ";border:1px solid " + hex + "66;'>"
                + safeStyle + "</span>"
                + sizeHtml
                + "</div>"
                + "<div style='font-size:12px;'>" + neighborHtml + "</div>"
                + "<div style='font-size:12px;margin-top:4px;'>" + statusHtml + "</div>"
                + membersHtml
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
