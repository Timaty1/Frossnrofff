package com.unrealnoob.addmods;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.fabricmc.fabric.api.client.screen.v1.Screens;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.TitleScreen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.client.gui.widget.ClickableWidget;
import net.minecraft.text.Text;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;

/**
 * Добавляет кнопку «Add mods» в главное меню (под кнопками Singleplayer / Multiplayer / Options).
 * Отключается системным свойством {@code -Dunrealnoob.addmods=false}
 * (лаунчер при выключенной настройке просто не кладёт этот мод в mods).
 */
public final class UnrealAddModsClient implements ClientModInitializer {

    public static final Logger LOGGER = LoggerFactory.getLogger("UnrealNoob/AddMods");

    @Override
    public void onInitializeClient() {
        if ("false".equalsIgnoreCase(System.getProperty("unrealnoob.addmods"))) {
            LOGGER.info("Add mods button disabled by -Dunrealnoob.addmods=false");
            return;
        }
        ScreenEvents.AFTER_INIT.register((client, screen, scaledWidth, scaledHeight) -> {
            if (!(screen instanceof TitleScreen)) {
                return;
            }
            List<ClickableWidget> buttons = Screens.getButtons(screen);

            // Самая нижняя из «широких» кнопок меню: иконки языка/доступности (маленькие) не считаем.
            int bottom = -1;
            int x = screen.width / 2 - 100;
            int width = 200;
            for (ClickableWidget w : new ArrayList<>(buttons)) {
                if (w instanceof ButtonWidget && w.getWidth() >= 98) {
                    bottom = Math.max(bottom, w.getBottom());
                    if (w.getWidth() >= 200) {
                        x = w.getX();
                        width = w.getWidth();
                    }
                }
            }
            if (bottom < 0) {
                return;
            }
            int y = bottom + 4;
            if (y + 20 > screen.height - 12) {
                // Совсем маленький экран: кладём кнопку в верхний левый угол, чтобы не наползала на копирайт.
                x = 4;
                y = 4;
                width = 90;
            }
            buttons.add(ButtonWidget.builder(
                            Text.literal(AddModsScreen.tr("Add mods", "Добавить моды")),
                            b -> MinecraftClient.getInstance().setScreen(new AddModsScreen(screen)))
                    .dimensions(x, y, width, 20)
                    .build());
        });
    }
}
