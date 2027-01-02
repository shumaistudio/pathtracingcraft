package dev.ptcraft;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.resources.Identifier;
import org.joml.Matrix4f;

/**
 * Reads the block model elements (cross plants, fences, vines...) so that shadow rays can test
 * them against the texture: a texel that is not transparent blocks the light.
 */
final class ModelShapes {
    /** 3 matrix rows, from, to, 6 uv rectangles, 8 texture words. */
    static final int INTS = 52;
    private static final String[] FACES = { "down", "up", "north", "south", "west", "east" };

    interface Layers {
        int layer(String texture);
    }

    /** One entry of int[INTS] per model element; empty for blocks without elements (chests, signs...). */
    static List<int[]> build(String ns, String name, String state, Layers layers) throws Exception {
        Map<String, String> props = new HashMap<>();
        int open = state.indexOf('[');
        if (open >= 0) {
            for (String kv : state.substring(open + 1, state.lastIndexOf(']')).split(",")) {
                int eq = kv.indexOf('=');
                if (eq > 0) props.put(kv.substring(0, eq), kv.substring(eq + 1));
            }
        }
        List<int[]> out = new ArrayList<>();
        JsonObject bs = Materials.json(ns, "blockstates/" + name + ".json");
        if (bs.has("variants")) {
            for (var e : bs.getAsJsonObject("variants").entrySet()) {
                if (matchesKey(e.getKey(), props)) {
                    model(e.getValue(), layers, out);
                    break;
                }
            }
        } else if (bs.has("multipart")) {
            for (JsonElement part : bs.getAsJsonArray("multipart")) {
                JsonObject p = part.getAsJsonObject();
                if (!p.has("when") || matches(p.getAsJsonObject("when"), props)) model(p.get("apply"), layers, out);
            }
        }
        return out;
    }

    private static boolean matchesKey(String key, Map<String, String> props) {
        if (key.isEmpty() || key.equals("normal")) return true;
        for (String kv : key.split(",")) {
            int eq = kv.indexOf('=');
            if (eq > 0 && !kv.substring(eq + 1).equals(props.get(kv.substring(0, eq)))) return false;
        }
        return true;
    }

    private static boolean matches(JsonObject when, Map<String, String> props) {
        if (when.has("OR")) {
            for (JsonElement e : when.getAsJsonArray("OR")) if (matches(e.getAsJsonObject(), props)) return true;
            return false;
        }
        if (when.has("AND")) {
            for (JsonElement e : when.getAsJsonArray("AND")) if (!matches(e.getAsJsonObject(), props)) return false;
            return true;
        }
        for (var e : when.entrySet()) {
            String value = props.get(e.getKey());
            if (value == null || !List.of(e.getValue().getAsString().split("\\|")).contains(value)) return false;
        }
        return true;
    }

    private static void model(JsonElement apply, Layers layers, List<int[]> out) throws Exception {
        JsonObject a = (apply instanceof JsonArray list ? list.get(0) : apply).getAsJsonObject();
        Map<String, String> textures = new HashMap<>();
        JsonArray elements = null;
        String model = a.get("model").getAsString();
        for (int depth = 0; model != null && depth < 10; depth++) {
            Identifier id = Identifier.parse(model);
            JsonObject o;
            try {
                o = Materials.json(id.getNamespace(), "models/" + id.getPath() + ".json");
            } catch (Exception e) {
                break; // builtin parents have no file
            }
            if (o.has("textures")) {
                for (var e : o.getAsJsonObject("textures").entrySet()) {
                    JsonElement x = e.getValue();
                    textures.putIfAbsent(e.getKey(),
                            x.isJsonObject() ? x.getAsJsonObject().get("sprite").getAsString() : x.getAsString());
                }
            }
            if (elements == null && o.has("elements")) elements = o.getAsJsonArray("elements");
            model = o.has("parent") ? o.get("parent").getAsString() : null;
        }
        if (elements == null) return;

        // blockstate rotation around the block centre: x first, then y
        Matrix4f state = new Matrix4f().translate(.5f, .5f, .5f)
                .rotateY((float) Math.toRadians(-number(a, "y", 0)))
                .rotateX((float) Math.toRadians(-number(a, "x", 0)))
                .rotateZ((float) Math.toRadians(-number(a, "z", 0)))
                .translate(-.5f, -.5f, -.5f);
        for (JsonElement el : elements) {
            JsonObject e = el.getAsJsonObject();
            float[] from = vector(e.get("from")), to = vector(e.get("to"));
            Matrix4f m = new Matrix4f(state);
            if (e.has("rotation")) rotate(m, e.getAsJsonObject("rotation"));
            m.invertAffine();

            int[] d = new int[INTS];
            float[] head = { m.m00(), m.m10(), m.m20(), m.m30(), m.m01(), m.m11(), m.m21(), m.m31(),
                    m.m02(), m.m12(), m.m22(), m.m32(),
                    from[0] / 16, from[1] / 16, from[2] / 16, 0, to[0] / 16, to[1] / 16, to[2] / 16, 0 };
            for (int i = 0; i < head.length; i++) d[i] = Float.floatToRawIntBits(head[i]);
            JsonObject faces = e.getAsJsonObject("faces");
            for (int f = 0; f < 6; f++) {
                if (!faces.has(FACES[f])) continue;
                JsonObject face = faces.getAsJsonObject(FACES[f]);
                String texture = face.get("texture").getAsString();
                for (int i = 0; i < 8 && texture != null && texture.startsWith("#"); i++) {
                    texture = textures.get(texture.substring(1));
                }
                if (texture == null) continue;
                float[] uv = face.has("uv") ? vector(face.get("uv")) : defaultUv(f, from, to);
                for (int i = 0; i < 4; i++) d[20 + f * 4 + i] = Float.floatToRawIntBits(uv[i] / 16);
                d[44 + f] = layers.layer(texture) | ((int) number(face, "rotation", 0) / 90 & 3) << 16;
            }
            out.add(d);
        }
    }

    private static void rotate(Matrix4f m, JsonObject r) {
        float[] o = r.has("origin") ? vector(r.get("origin")) : new float[] { 8, 8, 8 };
        float x = number(r, "x", 0), y = number(r, "y", 0), z = number(r, "z", 0);
        if (r.has("axis")) {
            float angle = number(r, "angle", 0);
            switch (r.get("axis").getAsString()) {
                case "x" -> x = angle;
                case "y" -> y = angle;
                default -> z = angle;
            }
        }
        m.translate(o[0] / 16, o[1] / 16, o[2] / 16)
                .rotateZ((float) Math.toRadians(z)).rotateY((float) Math.toRadians(y)).rotateX((float) Math.toRadians(x));
        if (r.has("rescale") && r.get("rescale").getAsBoolean()) {
            float angle = Math.max(Math.abs(x), Math.max(Math.abs(y), Math.abs(z)));
            float s = (float) (1 / Math.cos(Math.toRadians(angle)));
            m.scale(x != 0 ? 1 : s, y != 0 ? 1 : s, z != 0 ? 1 : s);
        }
        m.translate(-o[0] / 16, -o[1] / 16, -o[2] / 16);
    }

    private static float[] defaultUv(int face, float[] a, float[] b) {
        return switch (face) {
            case 0 -> new float[] { a[0], 16 - b[2], b[0], 16 - a[2] };
            case 1 -> new float[] { a[0], a[2], b[0], b[2] };
            case 2 -> new float[] { 16 - b[0], 16 - b[1], 16 - a[0], 16 - a[1] };
            case 3 -> new float[] { a[0], 16 - b[1], b[0], 16 - a[1] };
            case 4 -> new float[] { a[2], 16 - b[1], b[2], 16 - a[1] };
            default -> new float[] { 16 - b[2], 16 - b[1], 16 - a[2], 16 - a[1] };
        };
    }

    private static float[] vector(JsonElement e) {
        JsonArray a = e.getAsJsonArray();
        float[] v = new float[a.size()];
        for (int i = 0; i < v.length; i++) v[i] = a.get(i).getAsFloat();
        return v;
    }

    private static float number(JsonObject o, String key, float fallback) {
        return o.has(key) ? o.get(key).getAsFloat() : fallback;
    }
}
