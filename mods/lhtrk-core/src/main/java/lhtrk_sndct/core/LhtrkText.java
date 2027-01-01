package lhtrk_sndct.core;

import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;

import java.util.function.BiConsumer;

/**
 * Shared text sanitization and Ukrainian localization helpers for LHTRK modules.
 *
 * <p><b>Config/Data files owned:</b> None.
 *
 * <p><b>Cross-module callers/dependencies:</b> Leaf utility in {@code lhtrk-core}. Called by
 * {@code lhtrk-access} ({@code ProxyBridge}), {@code lhtrk-night-skipper} ({@code LhtrkNightSkipperMod}),
 * {@code lhtrk-profile} ({@code ProfileDialog}), and {@code lhtrk-zones} ({@code LhtrkZonesMod}).
 *
 * <p><b>Key invariants:</b>
 * <ul>
 *   <li>{@link #stripPua(String)} strips the entire BMP Private Use Area ({@code U+E000..U+F8FF})
 *       so user-supplied text (bios, zone names, etc.) cannot spoof custom resource-pack icons or
 *       badge glyphs.</li>
 *   <li>{@link #pluralUa(int, String, String, String)} follows standard Ukrainian pluralization
 *       rules (including negative numbers via {@code Math.abs(n)} and teen exceptions 11–14).</li>
 * </ul>
 */
public final class LhtrkText {
    private LhtrkText() {
    }

    /**
     * Removes all Unicode Private Use Area characters ({@code U+E000..U+F8FF}) from {@code raw}.
     * Used to prevent players from injecting custom resource-pack font glyphs into chat, bios, or UI.
     */
    public static String stripPua(String raw) {
        if (raw == null) return "";
        StringBuilder out = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            // Exclude BMP Private Use Area where custom server resource-pack icons live
            if (c < '\uE000' || c > '\uF8FF') {
                out.append(c);
            }
        }
        return out.toString();
    }

    /**
     * Selects the grammatically correct Ukrainian plural form for {@code n}.
     *
     * @param n    the quantity (absolute value is used)
     * @param one  singular form (1, 21, 31, …)
     * @param few  paucal form (2–4, 22–24, …)
     * @param many plural genitive form (0, 5–20, 25–30, …)
     */
    public static String pluralUa(int n, String one, String few, String many) {
        int mod100 = Math.abs(n) % 100;
        int mod10 = Math.abs(n) % 10;
        // 11..14 always take the "many" form regardless of trailing digit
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

    /**
     * Walks a {@link Component} tree depth-first, supplying each non-empty node's effective
     * {@link Style} and plain text without depending on Mojang's changing {@code FormattedText.visit} signature.
     */
    public static void walkStyled(Component comp, Style inherited, BiConsumer<Style, String> consumer) {
        if (comp == null) return;
        Style effective = comp.getStyle().applyTo(inherited);
        String selfText = MutableComponent.create(comp.getContents()).getString();
        if (!selfText.isEmpty()) {
            consumer.accept(effective, selfText);
        }
        for (Component sib : comp.getSiblings()) {
            walkStyled(sib, effective, consumer);
        }
    }
}
