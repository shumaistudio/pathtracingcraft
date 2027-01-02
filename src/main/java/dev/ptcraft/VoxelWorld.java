package dev.ptcraft;

import java.nio.ByteBuffer;
import java.nio.ShortBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL43C;

/** 128^3 block window around the camera, stored toroidally and refreshed a few sections per frame. */
final class VoxelWorld {
    static final int N = 128, S = N / 16;
    final int voxels, bricks, offsets;
    private final ByteBuffer shift = BufferUtils.createByteBuffer(4096);
    private final long[] tag = new long[S * S * S];
    private final List<float[]>[] lights;
    private final ShortBuffer scratch = BufferUtils.createShortBuffer(4096);
    private final ByteBuffer one = BufferUtils.createByteBuffer(1);
    private int[][] order;
    private int cursor, near;
    int originX, originY, originZ;

    @SuppressWarnings("unchecked")
    VoxelWorld() {
        lights = new List[S * S * S];
        Arrays.setAll(lights, i -> new ArrayList<float[]>());
        Arrays.fill(tag, Long.MIN_VALUE);
        voxels = texture(GL43C.GL_R16UI, N);
        bricks = texture(GL43C.GL_R8UI, S);
        offsets = texture(GL43C.GL_R8UI, N);
        org.lwjgl.opengl.GL44C.glClearTexImage(offsets, 0, GL43C.GL_RED_INTEGER, GL43C.GL_UNSIGNED_BYTE, (ByteBuffer) null);
        org.lwjgl.opengl.GL44C.glClearTexImage(voxels, 0, GL43C.GL_RED_INTEGER, GL43C.GL_UNSIGNED_SHORT, (ByteBuffer) null);
        org.lwjgl.opengl.GL44C.glClearTexImage(bricks, 0, GL43C.GL_RED_INTEGER, GL43C.GL_UNSIGNED_BYTE, (ByteBuffer) null);
        List<int[]> o = new ArrayList<>();
        for (int x = 0; x < S; x++) for (int y = 0; y < S; y++) for (int z = 0; z < S; z++) o.add(new int[] { x, y, z });
        o.sort(Comparator.comparingDouble(a -> Math.pow(a[0] - 3.5, 2) + Math.pow(a[1] - 3.5, 2) + Math.pow(a[2] - 3.5, 2)));
        order = o.toArray(int[][]::new);
    }

    private static int texture(int format, int size) {
        int t = GL43C.glGenTextures();
        GL43C.glBindTexture(GL43C.GL_TEXTURE_3D, t);
        GL43C.glTexStorage3D(GL43C.GL_TEXTURE_3D, 1, format, size, size, size);
        GL43C.glTexParameteri(GL43C.GL_TEXTURE_3D, GL43C.GL_TEXTURE_MIN_FILTER, GL43C.GL_NEAREST);
        GL43C.glTexParameteri(GL43C.GL_TEXTURE_3D, GL43C.GL_TEXTURE_MAG_FILTER, GL43C.GL_NEAREST);
        return t;
    }

    private static int slot(int sx, int sy, int sz) {
        return ((sx & 7) * S + (sy & 7)) * S + (sz & 7);
    }

    private void clearSlot(int sx, int sy, int sz, int slot) {
        scratch.clear();
        for (int i = 0; i < 4096; i++) {
            scratch.put((short) 0);
            shift.put(i, (byte) 0);
        }
        upload(sx, sy, sz, false);
        lights[slot].clear();
    }

    private void upload(int sx, int sy, int sz, boolean used) {
        scratch.position(0).limit(4096);
        GL43C.glBindTexture(GL43C.GL_TEXTURE_3D, voxels);
        GL43C.glTexSubImage3D(GL43C.GL_TEXTURE_3D, 0, (sx & 7) * 16, (sy & 7) * 16, (sz & 7) * 16, 16, 16, 16,
                GL43C.GL_RED_INTEGER, GL43C.GL_UNSIGNED_SHORT, scratch);
        GL43C.glBindTexture(GL43C.GL_TEXTURE_3D, offsets);
        shift.position(0).limit(4096);
        GL43C.glTexSubImage3D(GL43C.GL_TEXTURE_3D, 0, (sx & 7) * 16, (sy & 7) * 16, (sz & 7) * 16, 16, 16, 16,
                GL43C.GL_RED_INTEGER, GL43C.GL_UNSIGNED_BYTE, shift);
        one.put(0, (byte) (used ? 1 : 0));
        GL43C.glBindTexture(GL43C.GL_TEXTURE_3D, bricks);
        GL43C.glTexSubImage3D(GL43C.GL_TEXTURE_3D, 0, sx & 7, sy & 7, sz & 7, 1, 1, 1,
                GL43C.GL_RED_INTEGER, GL43C.GL_UNSIGNED_BYTE, one);
    }

    /** Returns true when the window moved. */
    boolean update(ClientLevel level, Materials mats, double cx, double cy, double cz) {
        int ox = (Math.floorDiv((int) Math.floor(cx) + 8, 16) - 4) * 16;
        int oy = (Math.floorDiv((int) Math.floor(cy) + 8, 16) - 4) * 16;
        int oz = (Math.floorDiv((int) Math.floor(cz) + 8, 16) - 4) * 16;
        boolean moved = ox != originX || oy != originY || oz != originZ;
        if (moved) {
            originX = ox; originY = oy; originZ = oz;
            cursor = 0;
            // drop stale sections at once so that they are never shown in the wrong place
            for (int[] s : order) {
                int sx = (ox >> 4) + s[0], sy = (oy >> 4) + s[1], sz = (oz >> 4) + s[2];
                int slot = slot(sx, sy, sz);
                if (tag[slot] != Long.MIN_VALUE && tag[slot] != SectionPos.asLong(sx, sy, sz)) {
                    clearSlot(sx, sy, sz, slot);
                    tag[slot] = Long.MIN_VALUE;
                }
            }
        }
        long end = System.nanoTime() + 2_000_000L;
        // the 64 nearest sections are revisited often so that placed or broken blocks show up quickly
        load(level, mats, order[near++ % 32]);
        do {
            load(level, mats, order[cursor++ % order.length]);
        } while (System.nanoTime() < end);
        return moved;
    }

    private void load(ClientLevel level, Materials mats, int[] s) {
        int sx = (originX >> 4) + s[0], sy = (originY >> 4) + s[1], sz = (originZ >> 4) + s[2];
        int slot = slot(sx, sy, sz);
        var chunk = level.getChunk(sx, sz);
        int index = chunk.getSectionIndexFromSectionY(sy);
        if (index < 0 || index >= chunk.getSectionsCount() || chunk.getSection(index).hasOnlyAir()) {
            if (tag[slot] != SectionPos.asLong(sx, sy, sz)) {
                clearSlot(sx, sy, sz, slot);
                tag[slot] = SectionPos.asLong(sx, sy, sz);
            }
            return;
        }
        var section = chunk.getSection(index);
        var pos = new BlockPos.MutableBlockPos();
        lights[slot].clear();
        scratch.clear();
        boolean used = false;
        for (int z = 0; z < 16; z++) for (int y = 0; y < 16; y++) for (int x = 0; x < 16; x++) {
            pos.set(sx * 16 + x, sy * 16 + y, sz * 16 + z);
            int id = mats.get(section.getBlockState(x, y, z), level, pos);
            float[] c = mats.light(id);
            int packed = 0;
            if (mats.offsets(id)) {
                double[] o = Materials.offset(section.getBlockState(x, y, z), pos);
                int ix = (int) Math.max(0, Math.min(15, Math.round((o[0] + .25) * 30)));
                int iz = (int) Math.max(0, Math.min(15, Math.round((o[1] + .25) * 30)));
                packed = ix | iz << 4;
            }
            shift.put(x + y * 16 + z * 256, (byte) packed);
            // skip buried emitters such as the inside of a lava lake
            if (c != null && (mats.small(id) || level.getBlockState(pos.above()).getLightEmission() == 0)) {
                lights[slot].add(new float[] { pos.getX() + .5f, pos.getY() + (mats.small(id) ? .65f : .5f), pos.getZ() + .5f,
                        mats.small(id) ? .15f : 1.05f, c[0], c[1], c[2], c[3] * 7f });
            }
            if (id > 0) used = true;
            scratch.put((short) id);
        }
        upload(sx, sy, sz, used);
        tag[slot] = SectionPos.asLong(sx, sy, sz);
    }

    /** Nearest lights, positions relative to the window origin. */
    List<float[]> lights(double cx, double cy, double cz, int max) {
        List<float[]> all = new ArrayList<>();
        for (List<float[]> l : lights) all.addAll(l);
        all.sort(Comparator.comparingDouble(a -> (a[0] - cx) * (a[0] - cx) + (a[1] - cy) * (a[1] - cy) + (a[2] - cz) * (a[2] - cz)));
        return all.subList(0, Math.min(max, all.size()));
    }

    void close() {
        GL43C.glDeleteTextures(new int[] { voxels, bricks, offsets });
    }
}
