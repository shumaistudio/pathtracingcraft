package dev.ptcraft;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.awt.image.BufferedImage;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import javax.imageio.ImageIO;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL43C;

/** Turns block states into GPU materials, reading textures (and LabPBR _n/_s maps) from the active resource packs. */
final class Materials {
    static final int SIZE = 32, MAX_LAYERS = 1536, MAX_MATS = 16384, STRIDE = 12;
    static final int GLASS = 1, WATER = 2, CUTOUT = 4, TINT = 8, LIGHT = 16, SHAPE = 32, TWOBOX = 64, THIN = 128, MODEL = 256;
    static final int MAX_ELEMS = 16384;

    final int albedo, normal, spec, buffer, elements;
    private final boolean[] small = new boolean[MAX_MATS];
    private final boolean[] offsets = new boolean[MAX_MATS];
    private int nextElem;
    private final Map<BlockState, Integer> ids = new HashMap<>();
    private final Map<String, Integer> layers = new HashMap<>();
    private final float[][] lightColor = new float[MAX_MATS][];
    private int nextMat = 1, nextLayer = 1, waterId;

    Materials() {
        albedo = array();
        normal = array();
        spec = array();
        elements = GL43C.glGenBuffers();
        GL43C.glBindBuffer(GL43C.GL_SHADER_STORAGE_BUFFER, elements);
        GL43C.glBufferData(GL43C.GL_SHADER_STORAGE_BUFFER, (long) MAX_ELEMS * ModelShapes.INTS * 4, GL43C.GL_STATIC_DRAW);
        buffer = GL43C.glGenBuffers();
        GL43C.glBindBuffer(GL43C.GL_SHADER_STORAGE_BUFFER, buffer);
        GL43C.glBufferData(GL43C.GL_SHADER_STORAGE_BUFFER, (long) MAX_MATS * STRIDE * 4, GL43C.GL_DYNAMIC_DRAW);
    }

    private static int array() {
        int t = GL43C.glGenTextures();
        GL43C.glBindTexture(GL43C.GL_TEXTURE_2D_ARRAY, t);
        int levels = 6; // 32 -> 1, the last level is the average colour
        GL43C.glTexStorage3D(GL43C.GL_TEXTURE_2D_ARRAY, levels, GL43C.GL_RGBA8, SIZE, SIZE, MAX_LAYERS);
        GL43C.glTexParameteri(GL43C.GL_TEXTURE_2D_ARRAY, GL43C.GL_TEXTURE_MIN_FILTER, GL43C.GL_NEAREST_MIPMAP_NEAREST);
        GL43C.glTexParameteri(GL43C.GL_TEXTURE_2D_ARRAY, GL43C.GL_TEXTURE_MAG_FILTER, GL43C.GL_NEAREST);
        return t;
    }

    /** Average light colour of an emitting material, or null. */
    float[] light(int id) {
        return lightColor[id];
    }

    /** A light source that is not a cube (torch, lantern). */
    boolean small(int id) {
        return small[id];
    }

    /** Flowers and grass are shifted randomly inside their block. */
    boolean offsets(int id) {
        return offsets[id];
    }

    /** A block that is drawn by the rasteriser; its model is only used for shadows. */
    private int modelMaterial(BlockState state, BlockGetter level, BlockPos pos, Identifier key) {
        int first = nextElem, count = 0;
        try {
            for (int[] e : ModelShapes.build(key.getNamespace(), key.getPath(), state.toString(), this::layer)) {
                if (nextElem >= MAX_ELEMS) break;
                GL43C.glBindBuffer(GL43C.GL_SHADER_STORAGE_BUFFER, elements);
                GL43C.glBufferSubData(GL43C.GL_SHADER_STORAGE_BUFFER, (long) nextElem * ModelShapes.INTS * 4, e);
                nextElem++;
                count++;
            }
        } catch (Exception e) {
            PathtracingCraft.LOG.debug("no model shadow for {}", key, e);
        }
        int[] data = new int[STRIDE];
        data[6] = MODEL;
        data[8] = first;
        data[9] = count;
        GL43C.glBindBuffer(GL43C.GL_SHADER_STORAGE_BUFFER, buffer);
        GL43C.glBufferSubData(GL43C.GL_SHADER_STORAGE_BUFFER, (long) nextMat * STRIDE * 4, data);
        offsets[nextMat] = offset(state, pos)[0] != 0;
        return nextMat++;
    }

    /** Random x/z shift of this block at this position, looked up at run time. */
    static double[] offset(BlockState state, BlockPos pos) {
        try {
            for (var m : state.getClass().getMethods()) {
                if (m.getName().equals("getOffset") && m.getParameterCount() == 1) {
                    var v = (net.minecraft.world.phys.Vec3) m.invoke(state, pos);
                    return new double[] { v.x, v.z };
                }
            }
        } catch (Exception ignored) {
            // without the offset the shadow sits in the middle of the block
        }
        return new double[] { 0, 0 };
    }

    /** 0 means "not in the ray traced world" (drawn by the vanilla rasteriser only). */
    int get(BlockState state, BlockGetter level, BlockPos pos) {
        Integer id = ids.get(state);
        if (id == null) {
            try {
                id = create(state, level, pos);
            } catch (Exception e) {
                PathtracingCraft.LOG.warn("material failed for {}", state, e);
                id = 0;
            }
            ids.put(state, id);
        }
        return id;
    }

    private int create(BlockState state, BlockGetter level, BlockPos pos) throws Exception {
        if (state.isAir() || nextMat >= MAX_MATS) return 0;
        Identifier key = BuiltInRegistries.BLOCK.getKey(state.getBlock());
        String name = key.getPath();
        int emission = state.getLightEmission();
        int flags = 0;
        List<AABB> boxes = null;
        boolean water = name.equals("water"), lava = name.equals("lava");
        boolean solid = true;
        if (!water && !lava) {
            var shape = state.getShape(level, pos);
            // flowers, tall plants, kelp and so on have an outline but nothing to collide with
            solid = !state.getCollisionShape(level, pos).isEmpty();
            boxes = shape.isEmpty() ? List.of() : shape.toAabbs();
        }
        boolean full = water || lava || (solid && boxes.size() == 1 && boxes.get(0).getXsize() > .99
                && boxes.get(0).getYsize() > .99 && boxes.get(0).getZsize() > .99);
        boolean partial = !full && (name.endsWith("_slab") || name.endsWith("_stairs") || name.endsWith("_carpet")
                || name.equals("snow") || name.equals("farmland") || name.equals("dirt_path"));
        boolean pane = name.endsWith("glass_pane");
        if (pane) {
            // two thin boxes built from the connections; the vanilla outline can need more than two
            String s = state.toString();
            boolean n = s.contains("north=true"), so = s.contains("south=true");
            boolean w = s.contains("west=true"), ea = s.contains("east=true");
            List<AABB> arms = new java.util.ArrayList<>();
            if (n || so) arms.add(new AABB(7 / 16d, 0, n ? 0 : 7 / 16d, 9 / 16d, 1, so ? 1 : 9 / 16d));
            if (w || ea) arms.add(new AABB(w ? 0 : 7 / 16d, 0, 7 / 16d, ea ? 1 : 9 / 16d, 1, 9 / 16d));
            if (arms.isEmpty()) arms.add(new AABB(7 / 16d, 0, 7 / 16d, 9 / 16d, 1, 9 / 16d));
            boxes = arms;
            partial = true;
            flags |= THIN | GLASS;
        }
        boolean wet = state.toString().contains("waterlogged=true") || name.equals("seagrass")
                || name.equals("tall_seagrass") || name.equals("kelp") || name.equals("kelp_plant")
                || name.equals("bubble_column");
        // plants inside water must not leave air holes in the water
        if (!full && !partial && wet && emission == 0) return waterMaterial();
        // plants, fences, vines... stay rasterised; their models only cast shadows
        if (!full && !partial && emission == 0) return modelMaterial(state, level, pos, key);
        // one id for every water level, otherwise each level looks like a separate body of water
        if (water) return waterMaterial();
        if (name.endsWith("glass") || name.equals("ice")) flags |= GLASS;
        if (name.endsWith("leaves")) flags |= CUTOUT | TINT;
        if (name.equals("grass_block")) flags |= TINT;
        if (emission > 0) flags |= LIGHT;

        String[] tex = faceTextures(state, key);
        int[] face = new int[6];
        for (int i = 0; i < 6; i++) face[i] = layer(tex[i]);
        int[] data = new int[STRIDE];
        System.arraycopy(face, 0, data, 0, 6);
        // grass sides carry their own colour; only the top is biome tinted
        if (name.equals("grass_block")) flags &= ~TINT;
        if (name.equals("grass_block")) data[0] = layer(tex[0] + "#tint");

        float[] avg = average(tex[2]);
        if (emission > 0) {
            float max = Math.max(0.01f, Math.max(avg[0], Math.max(avg[1], avg[2])));
            float[] c = { (float) Math.pow(avg[0] / max, 2.2), (float) Math.pow(avg[1] / max, 2.2),
                    (float) Math.pow(avg[2] / max, 2.2), emission / 15f };
            lightColor[nextMat] = c;
        }
        if (!full && !partial) {
            // small light sources (torch, lantern...) stay rasterised but still emit light
            small[nextMat] = true;
            data[6] = MODEL;
            GL43C.glBindBuffer(GL43C.GL_SHADER_STORAGE_BUFFER, buffer);
            GL43C.glBufferSubData(GL43C.GL_SHADER_STORAGE_BUFFER, (long) nextMat * STRIDE * 4, data);
            return nextMat++;
        }
        if (partial) {
            if (boxes.isEmpty()) return 0;
            flags |= SHAPE;
            if (boxes.size() > 1) flags |= TWOBOX;
            for (int i = 0; i < Math.min(2, boxes.size()); i++) {
                AABB b = boxes.get(i);
                data[8 + i * 2] = pack(b.minX, b.minY, b.minZ);
                data[9 + i * 2] = pack(b.maxX, b.maxY, b.maxZ);
            }
        }
        data[6] = flags;
        data[7] = emission * 17 << 24;
        GL43C.glBindBuffer(GL43C.GL_SHADER_STORAGE_BUFFER, buffer);
        GL43C.glBufferSubData(GL43C.GL_SHADER_STORAGE_BUFFER, (long) nextMat * STRIDE * 4, data);
        return nextMat++;
    }

    private int waterMaterial() {
        if (waterId == 0 && nextMat < MAX_MATS) {
            int[] data = new int[STRIDE];
            java.util.Arrays.fill(data, 0, 6, layer("minecraft:block/water_still"));
            data[6] = WATER;
            GL43C.glBindBuffer(GL43C.GL_SHADER_STORAGE_BUFFER, buffer);
            GL43C.glBufferSubData(GL43C.GL_SHADER_STORAGE_BUFFER, (long) nextMat * STRIDE * 4, data);
            waterId = nextMat++;
        }
        return waterId;
    }

    private static int pack(double x, double y, double z) {
        return clamp16(x) | clamp16(y) << 8 | clamp16(z) << 16;
    }

    private static int clamp16(double v) {
        return (int) Math.max(0, Math.min(255, Math.round(v * 16)));
    }

    /** up, down, north, south, west, east */
    private String[] faceTextures(BlockState state, Identifier key) {
        String ns = key.getNamespace(), name = key.getPath();
        Map<String, String> t = new HashMap<>();
        if (name.equals("water") || name.equals("lava")) {
            t.put("all", "minecraft:block/" + name + "_still");
        } else {
            try {
                JsonObject bs = json(ns, "blockstates/" + name + ".json");
                JsonElement v = bs.has("variants")
                        ? bs.getAsJsonObject("variants").entrySet().iterator().next().getValue()
                        : bs.getAsJsonArray("multipart").get(0).getAsJsonObject().get("apply");
                // prefer the "lit" model when the block is lit
                if (bs.has("variants") && state.toString().contains("lit=true")) {
                    for (var e : bs.getAsJsonObject("variants").entrySet()) {
                        if (e.getKey().contains("lit=true")) { v = e.getValue(); break; }
                    }
                }
                if (v instanceof JsonArray a) v = a.get(0);
                String model = v.getAsJsonObject().get("model").getAsString();
                for (int depth = 0; model != null && depth < 8; depth++) {
                    Identifier m = Identifier.parse(model);
                    JsonObject o = json(m.getNamespace(), "models/" + m.getPath() + ".json");
                    if (o.has("textures")) {
                        for (var e : o.getAsJsonObject("textures").entrySet()) {
                            JsonElement x = e.getValue();
                            String s = x.isJsonObject() ? x.getAsJsonObject().get("sprite").getAsString() : x.getAsString();
                            t.putIfAbsent(e.getKey(), s);
                        }
                    }
                    model = o.has("parent") ? o.get("parent").getAsString() : null;
                }
            } catch (Exception e) {
                PathtracingCraft.LOG.debug("no model for {}", key, e);
            }
        }
        String any = pick(t, "all", "side", "texture", "pane", "particle", "wool", "cross", "end", "top");
        if (any == null) any = ns + ":block/" + name;
        String side = or(pick(t, "side", "wall", "all", "texture"), any);
        String[] r = {
            or(pick(t, "up", "top", "end", "all"), any), or(pick(t, "down", "bottom", "end", "all"), any),
            or(pick(t, "north", "side"), side), or(pick(t, "south", "side"), side),
            or(pick(t, "west", "side"), side), or(pick(t, "east", "side"), side) };
        String s = state.toString();
        if (s.contains("axis=x")) r = new String[] { side, side, side, side, r[0], r[0] };
        if (s.contains("axis=z")) r = new String[] { side, side, r[0], r[0], side, side };
        String front = t.get("front");
        if (front != null) {
            int f = s.contains("facing=south") ? 3 : s.contains("facing=west") ? 4 : s.contains("facing=east") ? 5 : 2;
            r[f] = resolve(t, front);
        }
        return r;
    }

    private static String or(String a, String b) {
        return a != null ? a : b;
    }

    private static String pick(Map<String, String> t, String... keys) {
        for (String k : keys) {
            String v = t.get(k);
            if (v != null) {
                String r = resolve(t, v);
                if (r != null) return r;
            }
        }
        return null;
    }

    private static String resolve(Map<String, String> t, String v) {
        for (int i = 0; i < 8 && v != null && v.startsWith("#"); i++) v = t.get(v.substring(1));
        return v;
    }

    static JsonObject json(String ns, String path) throws Exception {
        var res = Minecraft.getInstance().getResourceManager()
                .getResource(Identifier.fromNamespaceAndPath(ns, path)).orElseThrow();
        try (var r = new InputStreamReader(res.open(), StandardCharsets.UTF_8)) {
            return JsonParser.parseReader(r).getAsJsonObject();
        }
    }

    private static BufferedImage image(String texture, String suffix) {
        Identifier id = Identifier.parse(texture);
        var res = Minecraft.getInstance().getResourceManager().getResource(
                Identifier.fromNamespaceAndPath(id.getNamespace(), "textures/" + id.getPath() + suffix + ".png"));
        if (res.isEmpty()) return null;
        try (InputStream in = res.get().open()) {
            return ImageIO.read(in);
        } catch (Exception e) {
            return null;
        }
    }

    private int layer(String texture) {
        Integer l = layers.get(texture);
        if (l != null) return l;
        if (nextLayer >= MAX_LAYERS) return 0;
        boolean tinted = texture.endsWith("#tint");
        String base = tinted ? texture.substring(0, texture.length() - 5) : texture;
        int layer = nextLayer++;
        layers.put(texture, layer);
        upload(albedo, layer, image(base, ""), 0xFFFF00FF, tinted);
        upload(normal, layer, image(base, "_n"), 0xFF8080FF, false);
        upload(spec, layer, image(base, "_s"), 0xFF000000 | 10 << 8, false);
        return layer;
    }

    /** fallback and returned pixels are ARGB. Only the first animation frame is used. */
    private static void upload(int tex, int layer, BufferedImage img, int fallback, boolean tint) {
        // the _s fallback (alpha 255 = no emission) is rough, non-metal
        GL43C.glBindTexture(GL43C.GL_TEXTURE_2D_ARRAY, tex);
        for (int level = 0, s = SIZE; s >= 1; level++, s /= 2) {
            ByteBuffer buf = BufferUtils.createByteBuffer(s * s * 4);
            for (int y = 0; y < s; y++) {
                for (int x = 0; x < s; x++) {
                    int p = fallback;
                    if (img != null) {
                        int w = img.getWidth(), h = Math.min(img.getHeight(), w);
                        p = img.getRGB((int) ((x + 0.5) * w / s), (int) ((y + 0.5) * h / s));
                    }
                    int r = p >> 16 & 255, g = p >> 8 & 255, b = p & 255;
                    if (tint) { r = r * 145 / 255; g = g * 189 / 255; b = b * 89 / 255; }
                    buf.put((byte) r).put((byte) g).put((byte) b).put((byte) (p >>> 24));
                }
            }
            buf.flip();
            GL43C.glTexSubImage3D(GL43C.GL_TEXTURE_2D_ARRAY, level, 0, 0, layer, s, s, 1,
                    GL43C.GL_RGBA, GL43C.GL_UNSIGNED_BYTE, buf);
        }
    }

    private static float[] average(String texture) {
        BufferedImage img = image(texture, "");
        float r = 0, g = 0, b = 0, n = 0;
        if (img != null) {
            for (int y = 0; y < Math.min(img.getHeight(), img.getWidth()); y++) {
                for (int x = 0; x < img.getWidth(); x++) {
                    int p = img.getRGB(x, y);
                    if (p >>> 24 < 128) continue;
                    float w = 0.05f + ((p >> 16 & 255) + (p >> 8 & 255) + (p & 255)) / 765f;
                    r += (p >> 16 & 255) * w; g += (p >> 8 & 255) * w; b += (p & 255) * w; n += 255 * w;
                }
            }
        }
        return n == 0 ? new float[] { 1, 0.8f, 0.5f } : new float[] { r / n, g / n, b / n };
    }

    void close() {
        GL43C.glDeleteTextures(new int[] { albedo, normal, spec });
        GL43C.glDeleteBuffers(buffer);
        GL43C.glDeleteBuffers(elements);
    }
}
