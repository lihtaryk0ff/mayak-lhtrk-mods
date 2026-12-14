package lhtrk_sndct.placeholders;

import net.minecraft.network.chat.Component;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CrossServerTabOrderTest {

    @Test
    void dimensionSortingOrderMatchesSpecification() {
        int mayak = CrossServerTabManager.computeListOrderByDim("mayak:mayak");
        int overworld = CrossServerTabManager.computeListOrderByDim("minecraft:overworld");
        int nether = CrossServerTabManager.computeListOrderByDim("minecraft:the_nether");
        int end = CrossServerTabManager.computeListOrderByDim("minecraft:the_end");
        int other = CrossServerTabManager.computeListOrderByDim("custom:unknown");
        int creative = CrossServerTabManager.computeListOrderByDim("creative");

        assertTrue(mayak > overworld, "Маяк має бути вище Великих Земель");
        assertTrue(overworld > nether, "Великі Землі мають бути вище Незеру");
        assertTrue(nether > end, "Незер має бути вище Енду");
        assertTrue(end > other, "Енд має бути вище невідомих вимірів");
        assertTrue(other > creative, "Креатив має бути в самому кінці TAB");
        assertEquals(CrossServerTabManager.ORDER_OTHER, CrossServerTabManager.computeListOrderByDim(null));
    }

    @Test
    void creativeNickGradientPreservesTextAndColors() {
        Component empty = CrossServerTabManager.formatCreativeNick("");
        assertEquals("", empty.getString());

        Component single = CrossServerTabManager.formatCreativeNick("A");
        assertEquals("A", single.getString());
        assertEquals(1, single.getSiblings().size());

        Component styled = CrossServerTabManager.formatCreativeNick("lihtaryk");
        assertEquals("lihtaryk", styled.getString());
        assertEquals(8, styled.getSiblings().size());
        assertNotNull(styled.getSiblings().get(0).getStyle().getColor());
        assertNotNull(styled.getSiblings().get(7).getStyle().getColor());
        assertNotEquals(
                styled.getSiblings().get(0).getStyle().getColor().getValue(),
                styled.getSiblings().get(7).getStyle().getColor().getValue(),
                "Нік Креативу має мати плавний градієнт від початку до кінця"
        );
    }
}
