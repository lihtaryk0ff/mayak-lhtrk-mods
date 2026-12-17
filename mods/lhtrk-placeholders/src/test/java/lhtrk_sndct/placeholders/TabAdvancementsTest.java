package lhtrk_sndct.placeholders;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class TabAdvancementsTest {
    @Test
    void creativeWithoutSyncedValueIsEmptyNoInvalidObjective() {
        String text = LhtrkPlaceholdersMod.tabAdvancementsComponent(true, null, 99).getString();
        assertEquals("", text);
    }

    @Test
    void creativeWithSyncedValueShowsBadge() {
        String text = LhtrkPlaceholdersMod.tabAdvancementsComponent(true, 42, 0).getString();
        assertEquals("[\u2605 42]", text);
    }

    @Test
    void mainServerShowsLocalBadge() {
        String text = LhtrkPlaceholdersMod.tabAdvancementsComponent(false, null, 7).getString();
        assertEquals("[\u2605 7]", text);
    }

    @Test
    void zeroAdvancementsShowsZeroOnMainAndEmptyOnCreative() {
        assertEquals("[\u2605 0]", LhtrkPlaceholdersMod.tabAdvancementsComponent(false, null, 0).getString());
        assertEquals("", LhtrkPlaceholdersMod.tabAdvancementsComponent(true, 0, 5).getString());
    }
}
