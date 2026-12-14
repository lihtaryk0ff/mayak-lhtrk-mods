package lhtrk_sndct.profile;

import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.FontDescription;
import net.minecraft.resources.Identifier;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

class ProfileDialogFontTest {
    @Test
    void appliesProfileUiFontWhenFontIsDefault() {
        Component result = ProfileDialog.withProfileBaseFont(Component.literal("test"));

        assertEquals(
                new FontDescription.Resource(ProfileDialog.PROFILE_UI_FONT),
                result.getStyle().getFont());
    }

    @Test
    void keepsExplicitFontUnchanged() {
        FontDescription.Resource header = new FontDescription.Resource(
                Identifier.fromNamespaceAndPath("mayak", "header"));
        Component explicit = Component.literal("test").withStyle(style -> style.withFont(header));

        Component result = ProfileDialog.withProfileBaseFont(explicit);

        assertSame(explicit, result);
        assertEquals(header, result.getStyle().getFont());
    }

    @Test
    void nullComponentStaysNull() {
        assertNull(ProfileDialog.withProfileBaseFont((Component) null));
    }
}
