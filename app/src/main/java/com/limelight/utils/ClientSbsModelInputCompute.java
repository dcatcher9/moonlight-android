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
        ClientSbsModelInputCompute rooks = createProgram(width, height, hdr, true, width);
        return rooks != null ? rooks : createProgram(width, height, hdr, false, width);
    }

    static ClientSbsModelInputCompute createExactForCurrentContext(int width, int height, boolean hdr) {
        return supportsCurrentContext(width, height) ? createProgram(width, height, hdr, false, width) : null;
    }

    static ClientSbsModelInputCompute createPortraitForCurrentContext(
            int width, int height, int contentWidth, boolean hdr) {
        return supportsCurrentContext(width, height)
                ? createProgram(width, height, hdr, false, contentWidth) : null;
    }

    private static ClientSbsModelInputCompute createProgram(int width, int height, boolean hdr,
                                                            boolean rooks, int contentWidth) {
        int groupWidth = hdr ? 16 : 8;
        int groupHeight = hdr ? 4 : 8;
        String shader;
        if (contentWidth < width) {
            shader = ClientSbsShaders.createPortraitModelInputCompute(
                    width, height, contentWidth, groupWidth, groupHeight, hdr);
        } else {
            shader = rooks
                    ? ClientSbsShaders.createRooksModelInputCompute(width, height, groupWidth, groupHeight, hdr)
                    : ClientSbsShaders.createModelInputCompute(width, height, groupWidth, groupHeight, hdr);
        }
        int program = ClientSbsGlPrograms.createComputeProgram(
                (hdr ? "HDR" : "SDR") + (rooks ? " 4-Rooks" : " exact") + " model input downsample",
                shader);
        return program == 0 ? null
                : new ClientSbsModelInputCompute(program, contentWidth, height, groupWidth, groupHeight);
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
        if (modelHeight != 384 || (modelWidth != 672 && modelWidth != 896 && modelWidth != 928)) {
            return false;
        }
        // The tap pitch approaches two texels at 8×. A line between those taps can
        // have too little weight to survive RGBA8 quantization. Limit the pitch to 1.875.
        return width >= 2 * modelWidth && width <= 15 * modelWidth / 2
                && height >= 2 * modelHeight && height <= 15 * modelHeight / 2;
    }

    /** Folding after area integration is exact only if both reflection axes are grid lines. */
    static boolean supportsPortrait(int width, int height, int modelWidth, int modelHeight,
                                    int contentWidth) {
        return modelWidth == 672 && modelHeight == 384 && width > 0 && width < height
                && height >= modelHeight
                && height <= (ClientSbsShaders.MODEL_INPUT_MAX_AREA_SOURCE_CELLS - 1) * modelHeight
                && contentWidth > 0 && contentWidth < modelWidth
                && (modelWidth - contentWidth) % 2 == 0
                && (long) width * modelHeight == (long) contentWidth * height;
    }

    boolean draw(int externalTexture, int target, float[] textureTransform,
                 int sourceWidth, int sourceHeight) {
        if (!validated) {
            ClientSbsGlCompute.drainGlErrors();
        }
        try {
            GLES20.glUseProgram(program);
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
            GLES20.glBindTexture(ClientSbsDecoderFrameSource.GL_TEXTURE_EXTERNAL_OES, externalTexture);
            GLES20.glUniformMatrix4fv(transform, 1, false, textureTransform, 0);
            GLES20.glUniform2f(sourceSize, sourceWidth, sourceHeight);
            GLES20.glUniform2f(downsampleRatio, sourceWidth / (float) width, sourceHeight / (float) height);
            GLES31.glBindImageTexture(0, target, 0, false, 0, GLES31.GL_WRITE_ONLY, GLES30.GL_RGBA8);
            if (!validated && !checkFirstDraw("image binding")) {
                return false;
            }
            GLES31.glDispatchCompute(groupsX, groupsY, 1);
            GLES31.glMemoryBarrier(GLES31.GL_SHADER_IMAGE_ACCESS_BARRIER_BIT
                    | GLES31.GL_TEXTURE_FETCH_BARRIER_BIT | GLES31.GL_FRAMEBUFFER_BARRIER_BIT);
        } finally {
            GLES31.glBindImageTexture(0, 0, 0, false, 0, GLES31.GL_READ_ONLY, GLES30.GL_RGBA8);
            GLES20.glBindTexture(ClientSbsDecoderFrameSource.GL_TEXTURE_EXTERNAL_OES, 0);
            GLES20.glUseProgram(0);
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
