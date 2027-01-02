package dev.ptcraft;

import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.fabricmc.fabric.api.client.screen.v1.Screens;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class PathtracingCraft implements ClientModInitializer {
    public static final Logger LOG = LoggerFactory.getLogger("PathtracingCraft");
    public static final Config CONFIG = Config.load();
    public static final Renderer RENDERER = new Renderer();

    @Override
    public void onInitializeClient() {
        KeyMapping settings = KeyMappingHelper.registerKeyMapping(new KeyMapping(
                "key.pathtracingcraft.settings", InputConstants.Type.KEYBOARD, InputConstants.KEY_O, KeyMapping.Category.MISC));
        KeyMapping toggle = KeyMappingHelper.registerKeyMapping(new KeyMapping(
                "key.pathtracingcraft.toggle", InputConstants.Type.KEYBOARD, InputConstants.KEY_K, KeyMapping.Category.MISC));
        ClientTickEvents.END_CLIENT_TICK.register(mc -> {
            while (settings.consumeClick()) mc.gui.setScreen(new SettingsScreen(null));
            while (toggle.consumeClick()) {
                CONFIG.enabled = !CONFIG.enabled;
                CONFIG.save();
                RENDERER.resetHistory();
            }
        });
        ScreenEvents.AFTER_INIT.register((client, screen, width, height) -> {
            if (screen.getClass().getSimpleName().equals("OptionsScreen")) addOptionsButton(screen, width, height);
        });
        LevelRenderEvents.AFTER_RENDER_PASS.register(context -> RENDERER.render());
    }

    /** Puts our button in the empty row of the vanilla options screen, just above skin customisation. */
    private static void addOptionsButton(Screen screen, int width, int height) {
        Button button = Button.builder(Component.literal("パストレーシング設定..."),
                        b -> net.minecraft.client.Minecraft.getInstance().gui.setScreen(new SettingsScreen(screen)))
                .bounds(width / 2 - 155, height / 6 + 42, 310, 20).build();
        Screens.getWidgets(screen).add(button);
        place(screen, button);
        // the vanilla layout can move after init (window resize), so follow it
        ScreenEvents.afterTick(screen).register(s -> place(s, button));
    }

    private static void place(Screen screen, Button button) {
        String skin = Component.translatable("options.skinCustomisation").getString();
        for (AbstractWidget w : Screens.getWidgets(screen)) {
            if (w != button && w.getMessage().getString().equals(skin)) {
                button.setPosition(w.getX(), w.getY() - 30);
                return;
            }
        }
    }
}
