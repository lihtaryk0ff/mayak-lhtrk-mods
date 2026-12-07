package lhtrk_sndct.zones;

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
            int rgb = style.colorRgb;
            int r = (rgb >> 16) & 0xFF;
            int g = (rgb >> 8) & 0xFF;
            int b = rgb & 0xFF;

            float fillAlpha = z.permanent ? 0.30f : 0.20f;
            float lineAlpha = z.permanent ? 0.95f : 0.78f;

            double minX = z.minBlockX();
            double minZ = z.minBlockZ();
            double maxX = z.maxBlockX();
            double maxZ = z.maxBlockZ();
            float markerY = z.markerY > -60 ? z.markerY : 68.0f;

            Shape shape = Shape.createRect(minX, minZ, maxX, maxZ);
            ShapeMarker marker = ShapeMarker.builder()
                    .label((z.permanent ? "✦ " : "⏳ ") + z.name)
                    .detail(buildDetailHtml(z, style, now))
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

    private static String buildDetailHtml(LhtrkZonesMod.ZoneEntry z, ZoneStyle style, long now) {
        String safeName = escapeHtml(z.name);
        String safeOwner = escapeHtml(z.ownerName);
        String safeStyle = escapeHtml(style.displayName);

        String statusHtml;
        if (z.permanent) {
            statusHtml = "<span style='color:#00F5D4;font-weight:600;'>✦ Постійний регіон</span>";
        } else {
            long leftDays = Math.max(0L, (z.expiresAtMs - now + 86_399_999L) / 86_400_000L);
            String until = DATE_FMT.format(Instant.ofEpochMilli(z.expiresAtMs));
            statusHtml = "<span style='color:#FEE440;'>⏳ Тимчасова</span> · до " + until + " (" + leftDays + " дн.)";
        }

        String neighborHtml = z.openToNeighbors
                ? "<span style='color:#4ADE80;'>🤝 Відкритий для сусідів</span>"
                : "<span style='color:#94A3B8;'>🔒 Особиста база</span>";

        StringBuilder membersHtml = new StringBuilder();
        if (z.members != null && !z.members.isEmpty()) {
            membersHtml.append("<div style='margin-top:4px;font-size:12px;color:#CBD5E1;'>Учасники: ")
                    .append(escapeHtml(String.join(", ", z.members)))
                    .append("</div>");
        }

        int size = Math.max(1, z.sizeChunks);
        return "<div style='font-family:sans-serif;min-width:210px;line-height:1.45;'>"
                + "<div style='display:flex;align-items:center;gap:8px;margin-bottom:6px;'>"
                + "<img src='https://mc-heads.net/avatar/" + safeOwner + "/28' width='28' height='28' style='border-radius:4px;'/>"
                + "<div>"
                + "<div style='font-size:14px;font-weight:700;color:#FFFFFF;'>" + safeName + "</div>"
                + "<div style='font-size:12px;color:#94A3B8;'>Власник: <b style='color:#E2E8F0;'>" + safeOwner + "</b></div>"
                + "</div></div>"
                + "<div style='margin-bottom:4px;'>"
                + "<span style='display:inline-block;padding:2px 7px;border-radius:4px;font-size:11px;font-weight:600;background:" + style.hex + "26;color:" + style.hex + ";border:1px solid " + style.hex + "66;'>"
                + safeStyle + "</span> "
                + "<span style='font-size:11px;color:#94A3B8;'>(" + size + "×" + size + " чанки)</span>"
                + "</div>"
                + "<div style='font-size:12px;'>" + neighborHtml + "</div>"
                + "<div style='font-size:12px;margin-top:2px;'>" + statusHtml + "</div>"
                + membersHtml
                + "</div>";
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
