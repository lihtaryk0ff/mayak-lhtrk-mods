package lhtrk_sndct.core;

public final class LhtrkText {
    private LhtrkText() {
    }

    public static String stripPua(String raw) {
        if (raw == null) return "";
        StringBuilder out = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c < '\uE000' || c > '\uF8FF') {
                out.append(c);
            }
        }
        return out.toString();
    }

    public static String pluralUa(int n, String one, String few, String many) {
        int mod100 = Math.abs(n) % 100;
        int mod10 = Math.abs(n) % 10;
        if (mod100 >= 11 && mod100 <= 14) {
            return many;
        }
        if (mod10 == 1) {
            return one;
        }
        if (mod10 >= 2 && mod10 <= 4) {
            return few;
        }
        return many;
    }
}
