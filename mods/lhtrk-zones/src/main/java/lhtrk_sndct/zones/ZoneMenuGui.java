package lhtrk_sndct.zones;

import eu.pb4.sgui.api.elements.GuiElementBuilder;
import eu.pb4.sgui.api.gui.SimpleGui;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;

import java.util.ArrayList;
import java.util.List;

/**
 * Interactive 9&times;5 SGUI chest menu opened by {@code /zone create <name>} so players can
 * configure a new Level 0 temporary zone before placing it on the map.
 *
 * <p>Allows choosing among all 14 {@link ZoneStyle} presets, toggling base openness
 * ({@code private} / {@code open} / {@code proposals}), cycling optional {@link ZonePurpose}
 * tags, previewing the 64&times;64 block border with red dust particles, and confirming creation
 * via {@link LhtrkZonesMod#createZoneFromGui}.
 */
public final class ZoneMenuGui {
    private static final String[] BASE_TYPES = {"private", "open", "proposals"};

    private ZoneMenuGui() {
    }

    /**
     * Opens the zone-creation SGUI for {@code player} with a pre-validated {@code zoneName}.
     */
    public static void openCreateMenu(ServerPlayer player, String zoneName) {
        final ZoneStyle[] selectedStyle = {ZoneStyle.MEDIEVAL};
        final int[] baseTypeIdx = {0}; // 0=private, 1=open, 2=proposals
        final List<String> purposeOptions = new ArrayList<>();
        purposeOptions.add(""); // index 0 = Not specified
        purposeOptions.addAll(LhtrkZonesMod.getConfiguredPurposes());
        final int[] purposeIdx = {0};
        final int sizeBlocks = LhtrkZonesMod.getDefaultSizeBlocks();

        SimpleGui gui = new SimpleGui(MenuType.GENERIC_9x5, player, false);
        gui.setTitle(Component.literal("✦ Нова зона: " + zoneName).withColor(0x00F5D4));

        Runnable render = new Runnable() {
            @Override
            public void run() {
                for (int i = 0; i < 45; i++) {
                    gui.setSlot(i, new GuiElementBuilder(Items.STAINED_GLASS_PANE.gray())
                            .setName(Component.empty())
                            .hideTooltip());
                }

                // 14 styles across rows 2 & 3 (slots 10..16 and 19..25)
                ZoneStyle[] styles = ZoneStyle.values();
                for (int i = 0; i < styles.length && i < 14; i++) {
                    ZoneStyle s = styles[i];
                    boolean isSel = (s == selectedStyle[0]);
                    int slot = (i < 7) ? (10 + i) : (19 + (i - 7));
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
                    gui.setSlot(slot, btn);
                }

                // Row 4: Base type (slot 29), Purpose tag (slot 31), Border preview (slot 33)
                String baseType = BASE_TYPES[baseTypeIdx[0]];
                Item doorItem;
                String doorLabel;
                int doorColor;
                switch (baseType) {
                    case "open" -> {
                        doorItem = Items.OAK_DOOR;
                        doorLabel = "🤝 Відкритий для сусідів";
                        doorColor = 0x4ADE80;
                    }
                    case "proposals" -> {
                        doorItem = Items.BIRCH_DOOR;
                        doorLabel = "💡 Відкритий до пропозицій";
                        doorColor = 0x38BDF8;
                    }
                    default -> {
                        doorItem = Items.IRON_DOOR;
                        doorLabel = "🔒 Особиста база";
                        doorColor = 0xFEE440;
                    }
                }

                gui.setSlot(29, new GuiElementBuilder(doorItem)
                        .setName(Component.literal(doorLabel).withColor(doorColor))
                        .addLoreLine(Component.literal("Натисни, щоб перемкнути тип бази:").withColor(0xAAAAAA))
                        .addLoreLine(Component.literal(" • Особиста база").withColor(baseType.equals("private") ? 0xFEE440 : 0x64748B))
                        .addLoreLine(Component.literal(" • Відкритий для сусідів").withColor(baseType.equals("open") ? 0x4ADE80 : 0x64748B))
                        .addLoreLine(Component.literal(" • Відкритий до пропозицій").withColor(baseType.equals("proposals") ? 0x38BDF8 : 0x64748B))
                        .setCallback(() -> {
                            baseTypeIdx[0] = (baseTypeIdx[0] + 1) % BASE_TYPES.length;
                            this.run();
                        }));

                String curPurpose = purposeOptions.get(purposeIdx[0]);
                String purposeLabel = curPurpose.isEmpty() ? "Не вказано" : curPurpose;
                GuiElementBuilder purposeBtn = new GuiElementBuilder(Items.NAME_TAG)
                        .setName(Component.literal("🏷 Призначення: " + purposeLabel).withColor(curPurpose.isEmpty() ? 0x94A3B8 : 0x00F5D4))
                        .addLoreLine(Component.literal("Необов'язковий тег зони (натисни, щоб змінити):").withColor(0xAAAAAA));
                for (int i = 0; i < purposeOptions.size(); i++) {
                    String opt = purposeOptions.get(i).isEmpty() ? "Не вказано" : purposeOptions.get(i);
                    purposeBtn.addLoreLine(Component.literal(" • " + opt).withColor(i == purposeIdx[0] ? 0x00F5D4 : 0x64748B));
                }
                purposeBtn.setCallback(() -> {
                    purposeIdx[0] = (purposeIdx[0] + 1) % purposeOptions.size();
                    this.run();
                });
                gui.setSlot(31, purposeBtn);

                gui.setSlot(33, new GuiElementBuilder(Items.SPYGLASS)
                        .setName(Component.literal("✦ Показати межі " + sizeBlocks + "×" + sizeBlocks + " бл.").withColor(0xFF5555))
                        .addLoreLine(Component.literal("Підсвітити контур зони червоними частинками на 15 сек").withColor(0xAAAAAA))
                        .setCallback(() -> {
                            gui.close();
                            LhtrkZonesMod.startPreviewForPlayer(player);
                        }));

                // Row 5: Confirm (slot 39), Cancel (slot 41)
                GuiElementBuilder confirmBtn = new GuiElementBuilder(Items.CONCRETE.lime())
                        .setName(Component.literal("✔ Створити зону (" + sizeBlocks + "×" + sizeBlocks + " бл.)").withColor(0x4ADE80))
                        .addLoreLine(Component.literal("Назва: " + zoneName).withColor(0xFFFFFF))
                        .addLoreLine(Component.literal("Стиль: " + selectedStyle[0].displayName).withColor(selectedStyle[0].colorRgb))
                        .addLoreLine(Component.literal("Тип: " + doorLabel).withColor(doorColor));
                if (!curPurpose.isEmpty()) {
                    confirmBtn.addLoreLine(Component.literal("Призначення: " + curPurpose).withColor(0x00F5D4));
                }
                confirmBtn.addLoreLine(Component.literal("Рівень 0 · Тимчасова: " + LhtrkZonesMod.getTempDurationDays() + " дн. (підвищення через Discord)").withColor(0xAAAAAA))
                        .setCallback(() -> {
                            gui.close();
                            LhtrkZonesMod.createZoneFromGui(player, zoneName, selectedStyle[0], baseType, curPurpose.isEmpty() ? null : curPurpose);
                        });
                gui.setSlot(39, confirmBtn);

                gui.setSlot(41, new GuiElementBuilder(Items.CONCRETE.red())
                        .setName(Component.literal("✖ Скасувати").withColor(0xFF5555))
                        .setCallback(() -> gui.close()));
            }
        };

        render.run();
        gui.open();
    }
}
