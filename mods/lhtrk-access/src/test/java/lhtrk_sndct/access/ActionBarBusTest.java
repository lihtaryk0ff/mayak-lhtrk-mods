package lhtrk_sndct.access;

import net.minecraft.network.chat.Component;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ActionBarBusTest {

    @Test
    void composeReturnsNullWhenEmptyOrExpired() {
        long now = 10_000L;
        assertNull(ActionBarBus.compose(List.of(), now));
        var expired = new ActionBarBus.Entry(ActionBarBus.CH_ZONE, ActionBarBus.PRIO_ZONE,
                Component.literal("Територія"), now - 1, now - 3000);
        assertNull(ActionBarBus.compose(List.of(expired), now));
    }

    @Test
    void composeJoinsTwoActiveChannelsByPriorityDescending() {
        long now = 10_000L;
        var sleep = new ActionBarBus.Entry(ActionBarBus.CH_SLEEP, ActionBarBus.PRIO_SLEEP,
                Component.literal("Сплять: 2/4"), now + 5000, now);
        var zone = new ActionBarBus.Entry(ActionBarBus.CH_ZONE, ActionBarBus.PRIO_ZONE,
                Component.literal("Територія: Маяк"), now + 3000, now);

        Component composed = ActionBarBus.compose(List.of(sleep, zone), now);
        assertNotNull(composed);
        assertEquals("Територія: Маяк  │  Сплять: 2/4", composed.getString());
    }

    @Test
    void composeCapsAtTopTwoHighestPriorityChannels() {
        long now = 10_000L;
        var sleep = new ActionBarBus.Entry(ActionBarBus.CH_SLEEP, ActionBarBus.PRIO_SLEEP,
                Component.literal("Сплять: 1/3"), now + 5000, now);
        var zone = new ActionBarBus.Entry(ActionBarBus.CH_ZONE, ActionBarBus.PRIO_ZONE,
                Component.literal("Територія: База"), now + 3000, now);
        var restart = new ActionBarBus.Entry(ActionBarBus.CH_RESTART, ActionBarBus.PRIO_RESTART,
                Component.literal("Рестарт: 20с"), now + 5000, now);

        Component composed = ActionBarBus.compose(List.of(sleep, zone, restart), now);
        assertNotNull(composed);
        assertEquals("Рестарт: 20с  │  Територія: База", composed.getString());
    }
}
