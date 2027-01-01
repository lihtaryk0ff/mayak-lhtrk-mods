package lhtrk_sndct.core;

import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;

import java.util.Arrays;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;

/**
 * Lightweight Brigadier tab-completion helper replacing Mojang's removed/renamed
 * {@code SharedSuggestionProvider.suggest(...)}.
 */
public final class LhtrkSuggest {
    private LhtrkSuggest() {
    }

    public static CompletableFuture<Suggestions> suggest(Iterable<String> candidates, SuggestionsBuilder builder) {
        String remaining = builder.getRemaining().toLowerCase(Locale.ROOT);
        for (String candidate : candidates) {
            if (candidate != null && candidate.toLowerCase(Locale.ROOT).startsWith(remaining)) {
                builder.suggest(candidate);
            }
        }
        return builder.buildFuture();
    }

    public static CompletableFuture<Suggestions> suggest(String[] candidates, SuggestionsBuilder builder) {
        return suggest(Arrays.asList(candidates), builder);
    }
}
