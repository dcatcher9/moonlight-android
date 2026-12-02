package com.limelight.utils;

import android.opengl.GLES20;
import android.opengl.GLES30;
import android.opengl.GLES31;
import android.os.Build;

import com.limelight.LimeLog;
import com.limelight.sbs.ClientSbsGlCompute;

/** Optional model-input downsample for the native Galaxy XR driver. Owned by one EGL context. */
final class ClientSbsModelInputCompute implements AutoCloseable {
    private final int program;
    private final int transform;
    private final int sourceSize;
    private final int downsampleRatio;
    private final int width;
    private final int height;
    private final int groupsX;
    private final int groupsY;
    private boolean validated;

    static boolean supportsCurrentContext(int width, int height) {
        if (height != 384 || (width != 672 && width != 896 && width != 928)
                || !"SM-I610".equals(Build.MODEL)
                || !"Adreno (TM) 740".equals(GLES20.glGetString(GLES20.GL_RENDERER))) {
            return false;
        }
        String extensions = GLES20.glGetString(GLES20.GL_EXTENSIONS);
        return extensions != null
                && (" " + extensions + " ").contains(" GL_OES_EGL_image_external_essl3 ");
    }

    static ClientSbsModelInputCompute createForCurrentContext(int width, int height, boolean hdr) {
        if (!supportsCurrentContext(width, height)) {
            return null;
        }
        ClientSbsModelInputCompute rooks = createProgram(width, height, hdr, true);
        return rooks != null ? rooks : createProgram(width, height, hdr, false);
    }

    static ClientSbsModelInputCompute createExactForCurrentContext(int width, int height, boolean hdr) {
        return supportsCurrentContext(width, height) ? createProgram(width, height, hdr, false) : null;
    }

    private static ClientSbsModelInputCompute createProgram(int width, int height, boolean hdr, boolean rooks) {
        int groupWidth = hdr ? 16 : 8;
        int groupHeight = hdr ? 4 : 8;
        String shader = rooks
                ? ClientSbsShaders.createRooksModelInputCompute(width, height, groupWidth, groupHeight, hdr)
                : ClientSbsShaders.createModelInputCompute(width, height, groupWidth, groupHeight, hdr);
        int program = ClientSbsGlPrograms.createComputeProgram(
                (hdr ? "HDR" : "SDR") + (rooks ? " 4-Rooks" : " exact") + " model input downsample",
                shader);
        return program == 0 ? null
                : new ClientSbsModelInputCompute(program, width, height, groupWidth, groupHeight);
    }

    private ClientSbsModelInputCompute(int program, int width, int height, int groupWidth,
                                       int groupHeight) {
        this.program = program;
        this.width = width;
        this.height = height;
        groupsX = (width + groupWidth - 1) / groupWidth;
        groupsY = (height + groupHeight - 1) / groupHeight;
        transform = GLES20.glGetUniformLocation(program, "u_TextureTransform");
        sourceSize = GLES20.glGetUniformLocation(program, "u_sourceSize");
        downsampleRatio = GLES20.glGetUniformLocation(program, "u_downsampleRatio");
        // The external sampler uses its initial value of texture unit zero.
    }

    static boolean supportsSource(int width, int height, int modelWidth, int modelHeight) {
        if (modelHeight != 384) {
            return false;
        }
        // These source and model grid pairs were qualified together on the native driver.
        switch (modelWidth) {
            case 672:
                return (width == 2560 && height == 1440)
                        || (width == 2880 && height == 1620)
                        || (width == 3840 && height == 2160);
            case 896:
                return width == 5120 && height == 2160;
            case 928:
                return (width == 3440 && height == 1440) || (width == 3840 && height == 1080);
            default:
                return false;
        }
    }

    boolean draw(int externalTexture, int target, float[] textureTransform,
                 int sourceWidth, int sourceHeight) {
        if (!validated) {
            ClientSbsGlCompute.drainGlErrors();
        }
        GLES20.glUseProgram(program);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(ClientSbsDecoderFrameSource.GL_TEXTURE_EXTERNAL_OES, externalTexture);
        GLES20.glUniformMatrix4fv(transform, 1, false, textureTransform, 0);
        GLES20.glUniform2f(sourceSize, sourceWidth, sourceHeight);
        GLES20.glUniform2f(downsampleRatio, sourceWidth / (float) width, sourceHeight / (float) height);
        GLES31.glBindImageTexture(0, target, 0, false, 0, GLES31.GL_WRITE_ONLY, GLES30.GL_RGBA8);
        try {
            if (!validated && !checkFirstDraw("image binding")) {
                return false;
            }
            GLES31.glDispatchCompute(groupsX, groupsY, 1);
            GLES31.glMemoryBarrier(GLES31.GL_SHADER_IMAGE_ACCESS_BARRIER_BIT
                    | GLES31.GL_TEXTURE_FETCH_BARRIER_BIT | GLES31.GL_FRAMEBUFFER_BARRIER_BIT);
        } finally {
            GLES31.glBindImageTexture(0, 0, 0, false, 0, GLES31.GL_READ_ONLY, GLES30.GL_RGBA8);
        }
        validated = validated || checkFirstDraw("dispatch");
        return validated;
    }

    private static boolean checkFirstDraw(String stage) {
        int error = GLES20.glGetError();
        if (error == GLES20.GL_NO_ERROR) {
            return true;
        }
        LimeLog.warning("Client SBS model input compute " + stage + " failed: GL=0x"
                + Integer.toHexString(error));
        ClientSbsGlCompute.drainGlErrors();
        return false;
    }

    @Override
    public void close() {
        GLES20.glDeleteProgram(program);
    }
}
