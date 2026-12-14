package lhtrk_sndct.sleep;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class PluralPlayersTest {
    @Test
    void ukrainianPluralForms() {
        assertEquals("1 гравець", LhtrkNightSkipperMod.pluralPlayers(1));
        assertEquals("2 гравці", LhtrkNightSkipperMod.pluralPlayers(2));
        assertEquals("3 гравці", LhtrkNightSkipperMod.pluralPlayers(3));
        assertEquals("4 гравці", LhtrkNightSkipperMod.pluralPlayers(4));
        assertEquals("5 гравців", LhtrkNightSkipperMod.pluralPlayers(5));
        assertEquals("11 гравців", LhtrkNightSkipperMod.pluralPlayers(11));
        assertEquals("12 гравців", LhtrkNightSkipperMod.pluralPlayers(12));
        assertEquals("14 гравців", LhtrkNightSkipperMod.pluralPlayers(14));
        assertEquals("21 гравець", LhtrkNightSkipperMod.pluralPlayers(21));
        assertEquals("22 гравці", LhtrkNightSkipperMod.pluralPlayers(22));
        assertEquals("24 гравці", LhtrkNightSkipperMod.pluralPlayers(24));
        assertEquals("25 гравців", LhtrkNightSkipperMod.pluralPlayers(25));
        assertEquals("101 гравець", LhtrkNightSkipperMod.pluralPlayers(101));
        assertEquals("111 гравців", LhtrkNightSkipperMod.pluralPlayers(111));
    }
}
