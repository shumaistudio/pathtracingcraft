package dev.ptcraft;

import static org.lwjgl.opengl.GL43C.*;

import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import org.joml.Quaternionf;
import org.joml.Vector3f;

public final class Renderer {
    private final EntityShapes shapes = new EntityShapes();
    private int cubeBuf;
    private int trace, denoise, composite;
    private Materials materials;
    private VoxelWorld world;
    private ClientLevel level;
    private int lightBuf, entBuf, blitFbo, output, width, height, tw, th, frame, ping;
    private final int[] irr = new int[2], spec = new int[2], geo = new int[2], filter = new int[2], mom = new int[2];
    private int specFiltered;
    private int albedo;
    private final int[] queries = new int[2];
    private boolean queryPending, reset = true, failed, reloadRequested;
    private float autoFactor = 1f;
    private double gpuMs;
    private float exposure = 1f;
    // camera of the last traced frame, world space
    private final double[] tPos = new double[3];
    private final float[] tFwd = new float[3], tRight = new float[3], tUp = new float[3];
    private String status = "状態: ワールドに入ると開始します";

    String status() { return status; }
    void resetHistory() { reset = true; failed = false; }
    void reload() { reloadRequested = true; resetHistory(); }

    void render() {
        Config cfg = PathtracingCraft.CONFIG;
        Minecraft mc = Minecraft.getInstance();
        if (!cfg.enabled || failed || mc.level == null) return;
        try {
            var target = mc.gameRenderer.mainRenderTarget();
            // ids are looked up first: on the Vulkan backend they do not exist and no GL call may be made
            int color = glId(call(target, "getColorTexture"));
            int depth = glId(call(target, "getDepthTexture"));
            GlState saved = new GlState();
            try {
                frame(mc, cfg, color, depth);
            } finally {
                saved.restore();
            }
        } catch (Throwable e) {
            failed = true;
            status = "エラー: ビデオ設定の Graphics API を OpenGL に (ログ参照)";
            PathtracingCraft.LOG.error("path tracer disabled", e);
        }
    }

    private void frame(Minecraft mc, Config cfg, int color, int depth) throws Exception {
        if (trace == 0) init();
        if (mc.level != level || reloadRequested) {
            if (world != null) { world.close(); materials.close(); }
            materials = new Materials();
            world = new VoxelWorld();
            level = mc.level;
            reloadRequested = false;
            reset = true;
        }
        glBindTexture(GL_TEXTURE_2D, color);
        int w = glGetTexLevelParameteri(GL_TEXTURE_2D, 0, GL_TEXTURE_WIDTH);
        int h = glGetTexLevelParameteri(GL_TEXTURE_2D, 0, GL_TEXTURE_HEIGHT);

        var camera = mc.gameRenderer.mainCamera();
        var p = camera.position();
        Quaternionf q = camera.rotation();
        float tan = (float) Math.tan(Math.toRadians(fov(mc, camera)) / 2);
        Vector3f fwd = new Vector3f(0, 0, -1).rotate(q);
        Vector3f right = new Vector3f(1, 0, 0).rotate(q).mul(tan * w / h);
        Vector3f up = new Vector3f(0, 1, 0).rotate(q).mul(tan);

        world.update(level, materials, p.x, p.y, p.z);

        float scale = cfg.upscale ? cfg.preset.scale : 1f;
        measure();
        if (cfg.autoScale && cfg.upscale && gpuMs > 0 && frame % 20 == 0) {
            // leave about 8 ms of a 28 ms frame to the game itself
            if (gpuMs > 22) autoFactor = Math.max(0.5f, autoFactor * 0.9f);
            else if (gpuMs < 15) autoFactor = Math.min(1.3f, autoFactor * 1.05f);
        }
        if (cfg.autoScale && cfg.upscale) scale *= autoFactor;
        int nw = Math.max(64, Math.round(w * scale / 16) * 16), nh = Math.max(64, Math.round(h * scale / 16) * 16);
        if (w != width || h != height || nw != tw || nh != th) allocate(w, h, nw, nh);

        double rx = p.x - world.originX, ry = p.y - world.originY, rz = p.z - world.originZ;
        boolean traceNow = reset || !cfg.frameSkip || frame % 3 == 0;
        if (traceNow) {
            if (!queryPending) glQueryCounter(queries[0], GL_TIMESTAMP);
            trace(mc, cfg, color, depth, p.x, p.y, p.z, fwd, right, up, (float) rx, (float) ry, (float) rz);
            if (!queryPending) { glQueryCounter(queries[1], GL_TIMESTAMP); queryPending = true; }
        }

        glUseProgram(composite);
        int result = cfg.preset.denoise % 2 == 0 ? filter[1] : filter[0];
        bind(0, GL_TEXTURE_2D, result);
        bind(1, GL_TEXTURE_2D, specFiltered);
        bind(2, GL_TEXTURE_2D, albedo);
        bind(3, GL_TEXTURE_2D, geo[ping]);
        bind(4, GL_TEXTURE_2D, depth);
        camera(composite, "u", (float) rx, (float) ry, (float) rz, vec(fwd), vec(right), vec(up));
        camera(composite, "uT", (float) (tPos[0] - world.originX), (float) (tPos[1] - world.originY),
                (float) (tPos[2] - world.originZ), tFwd, tRight, tUp);
        glUniform1f(loc(composite, "uExposure"), exposure);
        glBindImageTexture(0, output, 0, false, 0, GL_WRITE_ONLY, GL_RGBA8);
        dispatch(w, h);
        glMemoryBarrier(GL_FRAMEBUFFER_BARRIER_BIT);

        glBindFramebuffer(GL_READ_FRAMEBUFFER, blitFbo);
        glFramebufferTexture2D(GL_READ_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, output, 0);
        int dst = glGenFramebuffers();
        glBindFramebuffer(GL_DRAW_FRAMEBUFFER, dst);
        glFramebufferTexture2D(GL_DRAW_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, color, 0);
        glBlitFramebuffer(0, 0, w, h, 0, 0, w, h, GL_COLOR_BUFFER_BIT, GL_NEAREST);
        glDeleteFramebuffers(dst);
        frame++;
        status = String.format("%dx%d / PT %.1f ms / 影 モデル%d 箱%d", tw, th, gpuMs, shapes.modelled, shapes.boxed);
    }

    private void trace(Minecraft mc, Config cfg, int color, int depth, double px, double py, double pz,
                       Vector3f fwd, Vector3f right, Vector3f up, float rx, float ry, float rz) throws Exception {
        List<float[]> lights = world.lights(px, py, pz, cfg.preset.lights);
        float[] l = new float[Math.max(1, lights.size()) * 8];
        for (int i = 0; i < lights.size(); i++) {
            float[] a = lights.get(i);
            System.arraycopy(a, 0, l, i * 8, 8);
            l[i * 8] -= world.originX; l[i * 8 + 1] -= world.originY; l[i * 8 + 2] -= world.originZ;
        }
        glBindBuffer(GL_SHADER_STORAGE_BUFFER, lightBuf);
        glBufferData(GL_SHADER_STORAGE_BUFFER, l, GL_STREAM_DRAW);

        if (cfg.entityShadows) {
            shapes.collect(mc, level, px, py, pz, world.originX, world.originY, world.originZ);
        } else {
            shapes.count = shapes.cubeCount = shapes.modelled = shapes.boxed = 0;
        }
        glBindBuffer(GL_SHADER_STORAGE_BUFFER, entBuf);
        glBufferData(GL_SHADER_STORAGE_BUFFER, shapes.ents, GL_STREAM_DRAW);
        glBindBuffer(GL_SHADER_STORAGE_BUFFER, cubeBuf);
        glBufferData(GL_SHADER_STORAGE_BUFFER, shapes.cubes, GL_STREAM_DRAW);

        int prev = ping;
        ping ^= 1;
        glUseProgram(trace);
        bind(0, GL_TEXTURE_3D, world.voxels);
        bind(1, GL_TEXTURE_3D, world.bricks);
        bind(2, GL_TEXTURE_2D_ARRAY, materials.albedo);
        bind(3, GL_TEXTURE_2D_ARRAY, materials.normal);
        bind(4, GL_TEXTURE_2D_ARRAY, materials.spec);
        bind(5, GL_TEXTURE_2D, color);
        bind(6, GL_TEXTURE_2D, depth);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_COMPARE_MODE, GL_NONE);
        bind(7, GL_TEXTURE_2D, irr[prev]);
        bind(8, GL_TEXTURE_2D, spec[prev]);
        bind(9, GL_TEXTURE_2D, geo[prev]);
        bind(10, GL_TEXTURE_2D, mom[prev]);
        bind(11, GL_TEXTURE_3D, world.offsets);
        glBindBufferBase(GL_SHADER_STORAGE_BUFFER, 0, materials.buffer);
        glBindBufferBase(GL_SHADER_STORAGE_BUFFER, 1, lightBuf);
        glBindBufferBase(GL_SHADER_STORAGE_BUFFER, 2, entBuf);
        glBindBufferBase(GL_SHADER_STORAGE_BUFFER, 3, cubeBuf);
        glBindBufferBase(GL_SHADER_STORAGE_BUFFER, 4, materials.elements);
        glUniform1i(loc(trace, "uModelShadows"), cfg.specialShadows ? 1 : 0);
        glBindImageTexture(0, irr[ping], 0, false, 0, GL_WRITE_ONLY, GL_RGBA16F);
        glBindImageTexture(1, spec[ping], 0, false, 0, GL_WRITE_ONLY, GL_RGBA16F);
        glBindImageTexture(2, albedo, 0, false, 0, GL_WRITE_ONLY, GL_RGBA16F);
        glBindImageTexture(3, geo[ping], 0, false, 0, GL_WRITE_ONLY, GL_RGBA32F);
        glBindImageTexture(4, mom[ping], 0, false, 0, GL_WRITE_ONLY, GL_RGBA16F);

        camera(trace, "u", rx, ry, rz, vec(fwd), vec(right), vec(up));
        camera(trace, "uP", (float) (tPos[0] - world.originX), (float) (tPos[1] - world.originY),
                (float) (tPos[2] - world.originZ), tFwd, tRight, tUp);
        glUniform3i(loc(trace, "uWrap"), world.originX & 127, world.originY & 127, world.originZ & 127);

        double t = (dayTime() % 24000) / 24000.0 * Math.PI * 2;
        String dim = level.dimension().toString();
        boolean overworld = !dim.contains("the_nether") && !dim.contains("the_end");
        float sx = (float) Math.cos(t), sy = (float) Math.sin(t), sz = 0.25f;
        float len = (float) Math.sqrt(sx * sx + sy * sy + sz * sz);
        float day = Math.max(0, Math.min(1, sy * 4 + 0.2f));
        float rain = 1 - level.getRainLevel(1f) * 0.85f;
        exposure = overworld ? 1.0f - 0.4f * day : 1.0f;
        if (overworld && sy < -0.05f) { // the moon takes over at night
            glUniform3f(loc(trace, "uSunDir"), -sx / len, -sy / len, sz / len);
            glUniform3f(loc(trace, "uSunCol"), 0.05f * rain, 0.07f * rain, 0.12f * rain);
        } else {
            float k = overworld ? 3.2f * day * rain : 0;
            float warm = Math.max(0, Math.min(1, sy * 2.5f));
            glUniform3f(loc(trace, "uSunDir"), sx / len, sy / len, sz / len);
            glUniform3f(loc(trace, "uSunCol"), k, k * (0.55f + 0.4f * warm), k * (0.3f + 0.55f * warm));
        }
        if (overworld) glUniform3f(loc(trace, "uSkyCol"), 0.01f + 0.32f * day, 0.015f + 0.5f * day, 0.03f + 0.85f * day);
        else if (dim.contains("the_nether")) glUniform3f(loc(trace, "uSkyCol"), 0.18f, 0.05f, 0.03f);
        else glUniform3f(loc(trace, "uSkyCol"), 0.08f, 0.05f, 0.11f);

        glUniform1i(loc(trace, "uFrame"), frame);
        glUniform1i(loc(trace, "uLights"), lights.size());
        glUniform1i(loc(trace, "uEnts"), shapes.count);
        glUniform1i(loc(trace, "uBounces"), cfg.preset.bounces);
        glUniform1i(loc(trace, "uSteps"), cfg.preset.steps);
        glUniform1i(loc(trace, "uParallax"), cfg.parallax ? cfg.preset.parallax : 0);
        // below this height a ray that leaves the window is underground; superflat worlds have a very low sea level
        glUniform1f(loc(trace, "uDarkY"), overworld ? seaLevel() - 8 - world.originY : -1e6f);
        glUniform1f(loc(trace, "uUnderwater"), mc.player != null && mc.player.isUnderWater() ? 1 : 0);
        glUniform1f(loc(trace, "uReset"), reset ? 1 : 0);
        dispatch(tw, th);
        glMemoryBarrier(GL_TEXTURE_FETCH_BARRIER_BIT | GL_SHADER_IMAGE_ACCESS_BARRIER_BIT);

        glUseProgram(denoise);
        // one small pass for glossy reflections
        bind(0, GL_TEXTURE_2D, spec[ping]);
        bind(1, GL_TEXTURE_2D, geo[ping]);
        bind(2, GL_TEXTURE_2D, mom[ping]);
        glBindImageTexture(0, specFiltered, 0, false, 0, GL_WRITE_ONLY, GL_RGBA16F);
        glUniform1i(loc(denoise, "uStep"), 1);
        glUniform1i(loc(denoise, "uMode"), 1);
        dispatch(tw, th);
        glMemoryBarrier(GL_TEXTURE_FETCH_BARRIER_BIT);
        glUniform1i(loc(denoise, "uMode"), 0);
        int in = irr[ping];
        for (int i = 0; i < cfg.preset.denoise; i++) {
            bind(0, GL_TEXTURE_2D, in);
            bind(1, GL_TEXTURE_2D, geo[ping]);
            glBindImageTexture(0, filter[i & 1], 0, false, 0, GL_WRITE_ONLY, GL_RGBA16F);
            glUniform1i(loc(denoise, "uStep"), 1 << i);
            dispatch(tw, th);
            glMemoryBarrier(GL_TEXTURE_FETCH_BARRIER_BIT | GL_TEXTURE_UPDATE_BARRIER_BIT);
            in = filter[i & 1];
            // SVGF feeds the first filtered result back as the history of the next frame
            if (i == 0) glCopyImageSubData(in, GL_TEXTURE_2D, 0, 0, 0, 0, irr[ping], GL_TEXTURE_2D, 0, 0, 0, 0, tw, th, 1);
        }

        tPos[0] = px; tPos[1] = py; tPos[2] = pz;
        System.arraycopy(vec(fwd), 0, tFwd, 0, 3);
        System.arraycopy(vec(right), 0, tRight, 0, 3);
        System.arraycopy(vec(up), 0, tUp, 0, 3);
        reset = false;
    }

    private void measure() {
        if (queryPending && glGetQueryObjecti(queries[1], GL_QUERY_RESULT_AVAILABLE) != 0) {
            double ms = (glGetQueryObjecti64(queries[1], GL_QUERY_RESULT) - glGetQueryObjecti64(queries[0], GL_QUERY_RESULT)) / 1e6;
            if (PathtracingCraft.CONFIG.frameSkip) ms /= 3;
            gpuMs = gpuMs == 0 ? ms : gpuMs * 0.9 + ms * 0.1;
            queryPending = false;
        }
    }

    private void init() throws Exception {
        trace = program("trace");
        denoise = program("denoise");
        composite = program("composite");
        lightBuf = glGenBuffers();
        entBuf = glGenBuffers();
        cubeBuf = glGenBuffers();
        blitFbo = glGenFramebuffers();
        glGenQueries(queries);
    }

    private static int program(String name) throws Exception {
        String src;
        try (InputStream in = Renderer.class.getResourceAsStream("/assets/pathtracingcraft/shaders/" + name + ".comp")) {
            src = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        int s = glCreateShader(GL_COMPUTE_SHADER);
        glShaderSource(s, src);
        glCompileShader(s);
        if (glGetShaderi(s, GL_COMPILE_STATUS) == 0) throw new IllegalStateException(name + ": " + glGetShaderInfoLog(s));
        int p = glCreateProgram();
        glAttachShader(p, s);
        glLinkProgram(p);
        glDeleteShader(s);
        if (glGetProgrami(p, GL_LINK_STATUS) == 0) throw new IllegalStateException(name + ": " + glGetProgramInfoLog(p));
        return p;
    }

    private static int texture(int format, int w, int h, int filtering) {
        int t = glGenTextures();
        glBindTexture(GL_TEXTURE_2D, t);
        glTexStorage2D(GL_TEXTURE_2D, 1, format, w, h);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, filtering);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, filtering);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
        return t;
    }

    private void allocate(int w, int h, int nw, int nh) {
        if (output != 0) {
            glDeleteTextures(new int[] { output, albedo, irr[0], irr[1], spec[0], spec[1], geo[0], geo[1], filter[0], filter[1], mom[0], mom[1], specFiltered });
        }
        width = w; height = h; tw = nw; th = nh;
        output = texture(GL_RGBA8, w, h, GL_NEAREST);
        albedo = texture(GL_RGBA16F, nw, nh, GL_NEAREST);
        specFiltered = texture(GL_RGBA16F, nw, nh, GL_NEAREST);
        for (int i = 0; i < 2; i++) {
            irr[i] = texture(GL_RGBA16F, nw, nh, GL_LINEAR);
            spec[i] = texture(GL_RGBA16F, nw, nh, GL_LINEAR);
            geo[i] = texture(GL_RGBA32F, nw, nh, GL_NEAREST);
            filter[i] = texture(GL_RGBA16F, nw, nh, GL_NEAREST);
            mom[i] = texture(GL_RGBA16F, nw, nh, GL_NEAREST);
        }
        reset = true;
    }

    private static void bind(int unit, int target, int tex) {
        glActiveTexture(GL_TEXTURE0 + unit);
        glBindTexture(target, tex);
    }

    private static int loc(int program, String name) { return glGetUniformLocation(program, name); }

    private static void dispatch(int w, int h) { glDispatchCompute((w + 7) / 8, (h + 7) / 8, 1); }

    private static float[] vec(Vector3f v) { return new float[] { v.x, v.y, v.z }; }

    private static void camera(int program, String prefix, float x, float y, float z, float[] f, float[] r, float[] u) {
        glUniform3f(loc(program, prefix + "Cam"), x, y, z);
        glUniform3f(loc(program, prefix + "Fwd"), f[0], f[1], f[2]);
        glUniform3f(loc(program, prefix + "Right"), r[0], r[1], r[2]);
        glUniform3f(loc(program, prefix + "Up"), u[0], u[1], u[2]);
    }

    // The members below changed names between game versions, so they are looked up at run time.

    private static Object call(Object o, String name) throws Exception {
        for (Class<?> c = o.getClass(); c != null; c = c.getSuperclass()) {
            for (Method m : c.getDeclaredMethods()) {
                if (m.getName().equals(name) && m.getParameterCount() == 0) {
                    m.setAccessible(true);
                    return m.invoke(o);
                }
            }
        }
        throw new NoSuchMethodException(o.getClass().getName() + "." + name);
    }

    private static int glId(Object texture) throws Exception {
        try {
            return (int) call(texture, "glId");
        } catch (NoSuchMethodException e) {
            for (Class<?> c = texture.getClass(); c != null; c = c.getSuperclass()) {
                try {
                    Field f = c.getDeclaredField("id");
                    f.setAccessible(true);
                    return f.getInt(texture);
                } catch (NoSuchFieldException ignored) {
                    // try the superclass
                }
            }
            throw new IllegalStateException("not an OpenGL texture: " + texture.getClass().getName());
        }
    }

    private static float fov(Minecraft mc, Object camera) {
        for (String name : new String[] { "getFov", "fov" }) {
            try {
                return ((Number) call(camera, name)).floatValue();
            } catch (Exception ignored) {
                // next name
            }
        }
        return mc.options.fov().get();
    }

    private int seaLevel() {
        try {
            return ((Number) call2(level, "getSeaLevel")).intValue();
        } catch (Exception e) {
            return 63;
        }
    }

    private long dayTime() {
        for (String name : new String[] { "getOverworldClockTime", "getDefaultClockTime", "getDayTime", "getGameTime" }) {
            try {
                return ((Number) call2(level, name)).longValue();
            } catch (Exception ignored) {
                // next name
            }
        }
        return 6000;
    }

    private static Object call2(Object o, String name) throws Exception {
        return o.getClass().getMethod(name).invoke(o); // also finds interface default methods
    }
}
