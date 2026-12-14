package lhtrk_sndct.access;

import net.minecraft.resources.Identifier;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CombatDamageTest {
    private static Identifier type(String path) {
        return Identifier.fromNamespaceAndPath("minecraft", path);
    }

    @Test
    void hostileDamageCountsAsCombat() {
        assertTrue(LhtrkAccessMod.isCombatDamage(type("player_attack")));
        assertTrue(LhtrkAccessMod.isCombatDamage(type("mob_attack")));
        assertTrue(LhtrkAccessMod.isCombatDamage(type("arrow")));
        assertTrue(LhtrkAccessMod.isCombatDamage(type("fireball")));
        assertTrue(LhtrkAccessMod.isCombatDamage(type("wither_skull")));
    }

    @Test
    void environmentalDamageDoesNotCountAsCombat() {
        assertFalse(LhtrkAccessMod.isCombatDamage(type("fall")));
        assertFalse(LhtrkAccessMod.isCombatDamage(type("starve")));
        assertFalse(LhtrkAccessMod.isCombatDamage(type("on_fire")));
        assertFalse(LhtrkAccessMod.isCombatDamage(type("lava")));
        assertFalse(LhtrkAccessMod.isCombatDamage(type("drown")));
        assertFalse(LhtrkAccessMod.isCombatDamage(type("fell_out_of_world")));
        assertFalse(LhtrkAccessMod.isCombatDamage(type("generic")));
        assertFalse(LhtrkAccessMod.isCombatDamage(null));
    }
}
