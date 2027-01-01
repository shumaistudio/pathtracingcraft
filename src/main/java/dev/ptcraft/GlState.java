package dev.ptcraft;

import static org.lwjgl.opengl.GL43C.*;

/** Saves everything we touch, so that Minecraft's own cached GL state stays correct. */
final class GlState {
    private static final int UNITS = 10;
    private final int program = glGetInteger(GL_CURRENT_PROGRAM);
    private final int active = glGetInteger(GL_ACTIVE_TEXTURE);
    private final int[] tex2d = new int[UNITS], texArr = new int[UNITS], tex3d = new int[UNITS], sampler = new int[UNITS];
    private final int[] ssbo = new int[3];
    private final int ssboGeneric = glGetInteger(GL_SHADER_STORAGE_BUFFER_BINDING);
    private final int readFbo = glGetInteger(GL_READ_FRAMEBUFFER_BINDING);
    private final int drawFbo = glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING);
    private final int pbo = glGetInteger(GL_PIXEL_UNPACK_BUFFER_BINDING);
    private final boolean scissor = glIsEnabled(GL_SCISSOR_TEST);
    private static final int[] UNPACK = { GL_UNPACK_ALIGNMENT, GL_UNPACK_ROW_LENGTH, GL_UNPACK_SKIP_ROWS,
            GL_UNPACK_SKIP_PIXELS, GL_UNPACK_SKIP_IMAGES, GL_UNPACK_IMAGE_HEIGHT };
    private final int[] unpack = new int[UNPACK.length];

    GlState() {
        for (int i = 0; i < UNITS; i++) {
            glActiveTexture(GL_TEXTURE0 + i);
            tex2d[i] = glGetInteger(GL_TEXTURE_BINDING_2D);
            texArr[i] = glGetInteger(GL_TEXTURE_BINDING_2D_ARRAY);
            tex3d[i] = glGetInteger(GL_TEXTURE_BINDING_3D);
            sampler[i] = glGetInteger(GL_SAMPLER_BINDING);
            glBindSampler(i, 0);
        }
        glActiveTexture(GL_TEXTURE0);
        for (int i = 0; i < 3; i++) ssbo[i] = glGetIntegeri(GL_SHADER_STORAGE_BUFFER_BINDING, i);
        for (int i = 0; i < UNPACK.length; i++) {
            unpack[i] = glGetInteger(UNPACK[i]);
            glPixelStorei(UNPACK[i], i == 0 ? 1 : 0);
        }
        glBindBuffer(GL_PIXEL_UNPACK_BUFFER, 0);
        glDisable(GL_SCISSOR_TEST);
    }

    void restore() {
        for (int i = 0; i < UNITS; i++) {
            glActiveTexture(GL_TEXTURE0 + i);
            glBindTexture(GL_TEXTURE_2D, tex2d[i]);
            glBindTexture(GL_TEXTURE_2D_ARRAY, texArr[i]);
            glBindTexture(GL_TEXTURE_3D, tex3d[i]);
            glBindSampler(i, sampler[i]);
        }
        glActiveTexture(active);
        for (int i = 0; i < 3; i++) glBindBufferBase(GL_SHADER_STORAGE_BUFFER, i, ssbo[i]);
        glBindBuffer(GL_SHADER_STORAGE_BUFFER, ssboGeneric);
        glBindFramebuffer(GL_READ_FRAMEBUFFER, readFbo);
        glBindFramebuffer(GL_DRAW_FRAMEBUFFER, drawFbo);
        glBindBuffer(GL_PIXEL_UNPACK_BUFFER, pbo);
        for (int i = 0; i < UNPACK.length; i++) glPixelStorei(UNPACK[i], unpack[i]);
        if (scissor) glEnable(GL_SCISSOR_TEST);
        glUseProgram(program);
    }
}
