package dev.ptcraft;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector3f;

/**
 * Builds shadow geometry from the posed entity models: one oriented box per model cube.
 * The model classes are reached by reflection; an entity that cannot be read gets its hit box instead.
 */
final class EntityShapes {
    static final int MAX_ENTS = 48, MAX_CUBES = 768, ENT_FLOATS = 16, CUBE_FLOATS = 20;

    final float[] ents = new float[MAX_ENTS * ENT_FLOATS];
    final float[] cubes = new float[MAX_CUBES * CUBE_FLOATS];
    int count, cubeCount, modelled, boxed;
    private final Set<String> reported = new HashSet<>();
    private final Map<String, Method> methods = new HashMap<>();
    private final Map<String, Field> fields = new HashMap<>();
    private final Vector3f lo = new Vector3f(), hi = new Vector3f();

    void collect(Minecraft mc, ClientLevel level, double px, double py, double pz, int ox, int oy, int oz) {
        count = cubeCount = modelled = boxed = 0;
        List<Entity> near = new ArrayList<>();
        for (Entity e : level.entitiesForRendering()) {
            if (!e.isInvisible() && e.distanceToSqr(px, py, pz) < 32 * 32) near.add(e);
        }
        near.sort(Comparator.comparingDouble(e -> e.distanceToSqr(px, py, pz)));
        float partial = partialTick(mc);
        for (Entity e : near) {
            if (count == MAX_ENTS) break;
            add(mc, e, partial, ox, oy, oz);
        }
    }

    private void add(Minecraft mc, Entity e, float partial, int ox, int oy, int oz) {
        AABB box = e.getBoundingBox();
        int first = cubeCount;
        lo.set(Float.MAX_VALUE);
        hi.set(-Float.MAX_VALUE);
        boolean ok = false;
        try {
            ok = model(mc, e, partial, ox, oy, oz);
        } catch (Throwable t) {
            String type = e.getClass().getSimpleName();
            if (reported.add(type)) PathtracingCraft.LOG.warn("no model shadow for {}, using a box", type, t);
        }
        if (ok) {
            modelled++;
        } else {
            cubeCount = first;
            if (cubeCount == MAX_CUBES) return;
            lo.set((float) (box.minX - ox) + .08f, (float) (box.minY - oy), (float) (box.minZ - oz) + .08f);
            hi.set((float) (box.maxX - ox) - .08f, (float) (box.maxY - oy), (float) (box.maxZ - oz) - .08f);
            cube(new Matrix4f(), lo.x, lo.y, lo.z, hi.x, hi.y, hi.z);
            boxed++;
        }
        int o = count++ * ENT_FLOATS;
        float[] v = { lo.x, lo.y, lo.z, first, hi.x, hi.y, hi.z, cubeCount - first,
                // rays starting inside the hit box (the entity's own pixels) ignore this entity
                (float) (box.minX - ox) - .1f, (float) (box.minY - oy) + .03f, (float) (box.minZ - oz) - .1f, 0,
                (float) (box.maxX - ox) + .1f, (float) (box.maxY - oy) + .1f, (float) (box.maxZ - oz) + .1f, 0 };
        System.arraycopy(v, 0, ents, o, ENT_FLOATS);
    }

    private boolean model(Minecraft mc, Entity e, float partial, int ox, int oy, int oz) throws Exception {
        Object dispatcher = call(mc, "getEntityRenderDispatcher");
        Object renderer = call(dispatcher, "getRenderer", e);
        Object state = call(renderer, "createRenderState", e, partial);
        Object model = call(renderer, "getModel"); // only living entity renderers have one
        call(model, "setupAnim", state);
        Object root = call(model, "root");

        Vec3 p = e.getPosition(partial);
        float yaw = number(state, "bodyRot", e.getYRot());
        float scale = number(state, "scale", 1f);
        Matrix4f m = new Matrix4f()
                .translate((float) (p.x - ox), (float) (p.y - oy), (float) (p.z - oz))
                .scale(scale)
                .rotateY((float) Math.toRadians(180 - yaw))
                .scale(-1, -1, 1)
                .translate(0, -1.501f, 0);
        int first = cubeCount;
        part(root, m);
        if (cubeCount == first) return false;
        // some renderers add their own scale (slimes, ghasts): fit those to the hit box
        float ratio = (float) e.getBoundingBox().getYsize() / Math.max(0.05f, hi.y - lo.y);
        if (ratio > 1.7f || ratio < 0.5f) {
            cubeCount = first;
            lo.set(Float.MAX_VALUE);
            hi.set(-Float.MAX_VALUE);
            part(root, new Matrix4f()
                    .translate((float) (p.x - ox), (float) (p.y - oy), (float) (p.z - oz))
                    .scale(scale * ratio)
                    .rotateY((float) Math.toRadians(180 - yaw))
                    .scale(-1, -1, 1)
                    .translate(0, -1.501f, 0));
        }
        return true;
    }

    private void part(Object part, Matrix4f parent) throws Exception {
        if (!(boolean) field(part, "visible")) return;
        Matrix4f m = new Matrix4f(parent)
                .translate(number(part, "x", 0) / 16, number(part, "y", 0) / 16, number(part, "z", 0) / 16)
                .rotateZYX(number(part, "zRot", 0), number(part, "yRot", 0), number(part, "xRot", 0))
                .scale(number(part, "xScale", 1), number(part, "yScale", 1), number(part, "zScale", 1));
        if (!(boolean) field(part, "skipDraw")) {
            for (Object c : (List<?>) field(part, "cubes")) {
                if (cubeCount == MAX_CUBES) return;
                cube(m, number(c, "minX", 0) / 16, number(c, "minY", 0) / 16, number(c, "minZ", 0) / 16,
                        number(c, "maxX", 0) / 16, number(c, "maxY", 0) / 16, number(c, "maxZ", 0) / 16);
            }
        }
        for (Object child : ((Map<?, ?>) field(part, "children")).values()) part(child, m);
    }

    private void cube(Matrix4f m, float x0, float y0, float z0, float x1, float y1, float z1) {
        if (Math.abs(m.determinant()) < 1e-9f) return; // hidden by a zero scale
        Vector3f v = new Vector3f();
        for (int i = 0; i < 8; i++) {
            m.transformPosition((i & 1) == 0 ? x0 : x1, (i & 2) == 0 ? y0 : y1, (i & 4) == 0 ? z0 : z1, v);
            lo.min(v);
            hi.max(v);
        }
        Matrix4f r = new Matrix4f(m).invertAffine();
        float[] d = { r.m00(), r.m10(), r.m20(), r.m30(), r.m01(), r.m11(), r.m21(), r.m31(),
                r.m02(), r.m12(), r.m22(), r.m32(), x0, y0, z0, 0, x1, y1, z1, 0 };
        System.arraycopy(d, 0, cubes, cubeCount++ * CUBE_FLOATS, CUBE_FLOATS);
    }

    private static float partialTick(Minecraft mc) {
        try {
            Object timer = mc.getClass().getMethod("getDeltaTracker").invoke(mc);
            Method m = timer.getClass().getMethod("getGameTimeDeltaPartialTick", boolean.class);
            m.setAccessible(true);
            return (float) m.invoke(timer, false);
        } catch (Exception e) {
            return 1f;
        }
    }

    private Object call(Object target, String name, Object... args) throws Exception {
        StringBuilder key = new StringBuilder(target.getClass().getName()).append('#').append(name);
        for (Object a : args) key.append(',').append(a.getClass().getName());
        Method found = methods.get(key.toString());
        if (found == null) {
            for (Class<?> c = target.getClass(); c != null && found == null; c = c.getSuperclass()) {
                search:
                for (Method m : c.getDeclaredMethods()) {
                    if (!m.getName().equals(name) || m.getParameterCount() != args.length) continue;
                    Class<?>[] types = m.getParameterTypes();
                    for (int i = 0; i < args.length; i++) {
                        if (types[i] == float.class ? !(args[i] instanceof Float) : !types[i].isInstance(args[i])) continue search;
                    }
                    m.setAccessible(true);
                    found = m;
                    break;
                }
            }
            if (found == null) throw new NoSuchMethodException(key.toString());
            methods.put(key.toString(), found);
        }
        return found.invoke(target, args);
    }

    private Object field(Object target, String name) throws Exception {
        String key = target.getClass().getName() + '#' + name;
        Field found = fields.get(key);
        if (found == null) {
            for (Class<?> c = target.getClass(); c != null && found == null; c = c.getSuperclass()) {
                try {
                    found = c.getDeclaredField(name);
                } catch (NoSuchFieldException ignored) {
                    // try the superclass
                }
            }
            if (found == null) throw new NoSuchFieldException(key);
            found.setAccessible(true);
            fields.put(key, found);
        }
        return found.get(target);
    }

    private float number(Object target, String name, float fallback) {
        try {
            return ((Number) field(target, name)).floatValue();
        } catch (Exception e) {
            return fallback;
        }
    }
}
