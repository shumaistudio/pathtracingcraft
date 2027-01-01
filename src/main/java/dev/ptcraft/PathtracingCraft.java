package dev.ptcraft;

import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.minecraft.client.KeyMapping;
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
        LevelRenderEvents.AFTER_RENDER_PASS.register(context -> RENDERER.render());
    }
}
