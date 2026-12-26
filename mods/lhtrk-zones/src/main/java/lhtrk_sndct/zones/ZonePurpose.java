package lhtrk_sndct.zones;

import java.util.List;
import java.util.Locale;

/**
 * Utility for optional zone purpose tags (e.g., {@code "Житловий"}, {@code "Порт"}, {@code "Ринок"})
 * configured in {@code config/lhtrk_zones.json} ({@code purposes} list) and selectable via
 * {@link ZoneMenuGui} or {@code /zone purpose <purpose|clear>}.
 */
public final class ZonePurpose {
    /** Default Ukrainian purpose tags seeded when {@code config/lhtrk_zones.json} has no custom list. */
    public static final List<String> DEFAULT_PURPOSES = List.of(
            "Власна база",
            "Житловий район",
            "Торговий район",
            "Порт / Пристань",
            "Спільне місто",
            "Ферми та ресурси",
            "Промислова зона",
            "Івент-зона / Арена",
            "Логістика / Транспорт",
            "Фортеця / Замок",
            "Магічна вежа / Академія",
            "Храм / Святилище",
            "Таверна / Розваги",
            "Музей / Галерея",
            "Парк / Заповідник",
            "Шахта / Кар'єр",
            "Маяк / Обсерваторія",
            "Ринок / Ярмарок",
            "Кланова / Кооп-база",
            "Дослідницька станція"
    );

    private ZonePurpose() {
    }

    /**
     * Case-insensitively matches {@code raw} against {@code allowed} (falling back to
     * {@link #DEFAULT_PURPOSES}).
     *
     * @return the canonical purpose string if matched, {@code ""} if {@code clear}/{@code none}/{@code очистити},
     *         or {@code null} if invalid/unrecognized
     */
    public static String matchConfigured(String raw, List<String> allowed) {
        if (raw == null || raw.isBlank()) return null;
        String clean = raw.trim();
        if (clean.equalsIgnoreCase("clear") || clean.equalsIgnoreCase("none") || clean.equalsIgnoreCase("очистити")) {
            return "";
        }
        List<String> list = (allowed == null || allowed.isEmpty()) ? DEFAULT_PURPOSES : allowed;
        String lower = clean.toLowerCase(Locale.ROOT);
        for (String p : list) {
            if (p != null && p.toLowerCase(Locale.ROOT).equals(lower)) {
                return p;
            }
        }
        return null;
    }
}
