package dev.ptcraft;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import net.fabricmc.loader.api.FabricLoader;

public class Config {
    public enum Preset {
        HIGH("高", 0.67f, 2, 5, 192, 128, 48),
        MEDIUM("中", 0.5f, 1, 4, 128, 64, 24),
        LOW("低", 0.35f, 1, 3, 80, 32, 12);

        final String label;
        final float scale;
        final int bounces, denoise, steps, lights, parallax;

        Preset(String label, float scale, int bounces, int denoise, int steps, int lights, int parallax) {
            this.label = label;
            this.scale = scale;
            this.bounces = bounces;
            this.denoise = denoise;
            this.steps = steps;
            this.lights = lights;
            this.parallax = parallax;
        }
    }

    public boolean enabled = true;
    public Preset preset = Preset.MEDIUM;
    public boolean frameSkip = false;
    public boolean upscale = true;
    public boolean parallax = true;
    public boolean entityShadows = true;
    public boolean specialShadows = false; // fences, flowers, vines...
    public boolean autoScale = true; // adjust resolution to hold ~35 FPS

    private static Path path() {
        return FabricLoader.getInstance().getConfigDir().resolve("pathtracingcraft.properties");
    }

    static Config load() {
        Config c = new Config();
        Properties p = new Properties();
        try (Reader r = Files.newBufferedReader(path())) {
            p.load(r);
            c.enabled = Boolean.parseBoolean(p.getProperty("enabled", "true"));
            c.preset = Preset.valueOf(p.getProperty("preset", "MEDIUM"));
            c.frameSkip = Boolean.parseBoolean(p.getProperty("frameSkip", "false"));
            c.upscale = Boolean.parseBoolean(p.getProperty("upscale", "true"));
            c.parallax = Boolean.parseBoolean(p.getProperty("parallax", "true"));
            c.entityShadows = Boolean.parseBoolean(p.getProperty("entityShadows", "true"));
            c.specialShadows = Boolean.parseBoolean(p.getProperty("specialShadows", "false"));
            c.autoScale = Boolean.parseBoolean(p.getProperty("autoScale", "true"));
        } catch (IOException | IllegalArgumentException ignored) {
            // first start or broken file: keep defaults
        }
        return c;
    }

    void save() {
        Properties p = new Properties();
        p.setProperty("enabled", "" + enabled);
        p.setProperty("preset", preset.name());
        p.setProperty("frameSkip", "" + frameSkip);
        p.setProperty("upscale", "" + upscale);
        p.setProperty("parallax", "" + parallax);
        p.setProperty("entityShadows", "" + entityShadows);
        p.setProperty("specialShadows", "" + specialShadows);
        p.setProperty("autoScale", "" + autoScale);
        try (Writer w = Files.newBufferedWriter(path())) {
            p.store(w, "PathtracingCraft");
        } catch (IOException e) {
            PathtracingCraft.LOG.warn("config save failed", e);
        }
    }
}
