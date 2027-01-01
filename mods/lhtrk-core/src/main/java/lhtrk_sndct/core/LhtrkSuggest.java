package lhtrk_sndct.core;

import com.mojang.brigadier.suggestion.SuggestionProvider;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.suggestions.SuggestionProviders;
import net.minecraft.server.MinecraftServer;

import java.util.Arrays;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Brigadier tab-completion helpers for Minecraft 26.4.1, replacing Mojang's
 * removed {@code SharedSuggestionProvider.suggest(...)} and wrapping custom
 * server-side suggestions via {@link SuggestionProviders#serverOnly}.
 */
public final class LhtrkSuggest {
    private LhtrkSuggest() {
    }

    public static SuggestionProvider<CommandSourceStack> players() {
        return SuggestionProviders.serverOnly((server, ctx, builder) -> suggest(server.getPlayerNames(), builder));
    }

    public static SuggestionProvider<CommandSourceStack> of(Function<MinecraftServer, Iterable<String>> provider) {
        return SuggestionProviders.serverOnly((server, ctx, builder) -> suggest(provider.apply(server), builder));
    }

    public static SuggestionProvider<CommandSourceStack> of(Supplier<Iterable<String>> supplier) {
        return SuggestionProviders.serverOnly((server, ctx, builder) -> suggest(supplier.get(), builder));
    }

    public static SuggestionProvider<CommandSourceStack> of(Iterable<String> staticCandidates) {
        return SuggestionProviders.serverOnly((server, ctx, builder) -> suggest(staticCandidates, builder));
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
