package dev.ptcraft;

import java.util.function.Supplier;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

public class SettingsScreen extends Screen {
    private final Screen parent;
    private int row;

    SettingsScreen(Screen parent) {
        super(Component.literal("PathtracingCraft"));
        this.parent = parent;
    }

    @Override
    protected void init() {
        Config c = PathtracingCraft.CONFIG;
        row = Math.max(4, height / 2 - 120);
        add(() -> "パストレーシング: " + onOff(c.enabled), () -> c.enabled = !c.enabled);
        add(() -> "プリセット: " + c.preset.label, () -> c.preset = Config.Preset.values()[(c.preset.ordinal() + 1) % 3]);
        add(() -> "フレームパストレーシングスキップ: " + onOff(c.frameSkip), () -> c.frameSkip = !c.frameSkip);
        add(() -> "アップスケーリング: " + onOff(c.upscale), () -> c.upscale = !c.upscale);
        add(() -> "視差 (凹凸の奥行き): " + onOff(c.parallax), () -> c.parallax = !c.parallax);
        add(() -> "エンティティの影を描画: " + onOff(c.entityShadows), () -> c.entityShadows = !c.entityShadows);
        add(() -> "特殊ブロックの影: " + onOff(c.specialShadows), () -> c.specialShadows = !c.specialShadows);
        add(() -> "解像度の自動調整 (35FPS目標): " + onOff(c.autoScale), () -> c.autoScale = !c.autoScale);
        add(() -> "テクスチャ再読込", () -> PathtracingCraft.RENDERER.reload());
        add(() -> PathtracingCraft.RENDERER.status(), () -> { });
        add(() -> "完了", this::onClose);
    }

    private static String onOff(boolean b) {
        return b ? "ON" : "OFF";
    }

    private void add(Supplier<String> label, Runnable action) {
        addRenderableWidget(Button.builder(Component.literal(label.get()), button -> {
            action.run();
            button.setMessage(Component.literal(label.get()));
            PathtracingCraft.CONFIG.save();
            PathtracingCraft.RENDERER.resetHistory();
        }).bounds(width / 2 - 140, row, 280, 20).build());
        row += 21;
    }

    @Override
    public void onClose() {
        minecraft.gui.setScreen(parent);
    }
}
