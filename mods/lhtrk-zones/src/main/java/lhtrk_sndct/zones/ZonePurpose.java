package lhtrk_sndct.zones;

import java.util.List;
import java.util.Locale;

public final class ZonePurpose {
    public static final List<String> DEFAULT_PURPOSES = List.of(
            "Житловий",
            "Порт",
            "Ринок",
            "Ферми",
            "Івент-зона",
            "Логістика"
    );

    private ZonePurpose() {
    }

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
