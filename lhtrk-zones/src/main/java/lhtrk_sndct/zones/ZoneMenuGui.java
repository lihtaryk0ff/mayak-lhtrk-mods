package lhtrk_sndct.zones;

import eu.pb4.sgui.api.elements.GuiElementBuilder;
import eu.pb4.sgui.api.gui.SimpleGui;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.item.Items;

public final class ZoneMenuGui {
    private ZoneMenuGui() {
    }

    public static void openCreateMenu(ServerPlayer player, String zoneName) {
        final ZoneStyle[] selectedStyle = {ZoneStyle.MEDIEVAL};
        final boolean[] openToNeighbors = {false};

        SimpleGui gui = new SimpleGui(MenuType.GENERIC_9x3, player, false);
        gui.setTitle(Component.literal("✦ Нова зона: " + zoneName).withColor(0x00F5D4));

        Runnable render = new Runnable() {
            @Override
            public void run() {
                for (int i = 0; i < 27; i++) {
                    gui.setSlot(i, new GuiElementBuilder(Items.STAINED_GLASS_PANE.gray())
                            .setName(Component.empty())
                            .hideTooltip());
                }

                // Row 1 (slots 1..7): 7 styles
                ZoneStyle[] styles = ZoneStyle.values();
                for (int i = 0; i < styles.length && i < 7; i++) {
                    ZoneStyle s = styles[i];
                    boolean isSel = (s == selectedStyle[0]);
                    GuiElementBuilder btn = new GuiElementBuilder(s.icon)
                            .setName(Component.literal((isSel ? "✔ " : "◇ ") + s.displayName).withColor(s.colorRgb))
                            .addLoreLine(Component.literal(isSel ? "Обраний стиль" : "Натисни, щоб обрати")
                                    .withColor(isSel ? 0x4ADE80 : 0xAAAAAA))
                            .setCallback(() -> {
                                selectedStyle[0] = s;
                                this.run();
                            });
                    if (isSel) {
                        btn.glow();
                    }
                    gui.setSlot(1 + i, btn);
                }

                // Row 2: neighbor toggle (slot 11), preview borders (slot 15)
                boolean isOpen = openToNeighbors[0];
                gui.setSlot(11, new GuiElementBuilder(isOpen ? Items.OAK_DOOR : Items.IRON_DOOR)
                        .setName(Component.literal(isOpen ? "🤝 Відкритий для сусідів" : "🔒 Особиста база")
                                .withColor(isOpen ? 0x4ADE80 : 0xFEE440))
                        .addLoreLine(Component.literal("Натисни, щоб перемкнути статус").withColor(0xAAAAAA))
                        .setCallback(() -> {
                            openToNeighbors[0] = !openToNeighbors[0];
                            this.run();
                        }));

                gui.setSlot(15, new GuiElementBuilder(Items.SPYGLASS)
                        .setName(Component.literal("✦ Показати межі 3×3").withColor(0x00F5D4))
                        .addLoreLine(Component.literal("Підсвітити контур чанків частинками на 15 сек").withColor(0xAAAAAA))
                        .setCallback(() -> {
                            gui.close();
                            LhtrkZonesMod.startPreviewForPlayer(player, selectedStyle[0].colorRgb);
                        }));

                // Row 3: Confirm (slot 21), Cancel (slot 23)
                gui.setSlot(21, new GuiElementBuilder(Items.CONCRETE.lime())
                        .setName(Component.literal("✔ Створити зону (3×3 чанки)").withColor(0x4ADE80))
                        .addLoreLine(Component.literal("Назва: " + zoneName).withColor(0xFFFFFF))
                        .addLoreLine(Component.literal("Стиль: " + selectedStyle[0].displayName).withColor(selectedStyle[0].colorRgb))
                        .addLoreLine(Component.literal("Тривалість: 14 днів (постійна — через Discord)").withColor(0xAAAAAA))
                        .setCallback(() -> {
                            gui.close();
                            LhtrkZonesMod.createZoneFromGui(player, zoneName, selectedStyle[0], openToNeighbors[0]);
                        }));

                gui.setSlot(23, new GuiElementBuilder(Items.CONCRETE.red())
                        .setName(Component.literal("✖ Скасувати").withColor(0xFF5555))
                        .setCallback(() -> gui.close()));
            }
        };

        render.run();
        gui.open();
    }
}
