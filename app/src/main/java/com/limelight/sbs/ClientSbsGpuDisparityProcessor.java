package com.limelight.sbs;

import static com.limelight.sbs.ClientSbsGlCompute.checkGlError;
import static com.limelight.sbs.ClientSbsGlCompute.createComputeProgram;

import android.opengl.EGLContext;
import android.opengl.GLES20;
import android.opengl.GLES30;
import android.opengl.GLES31;

import com.limelight.LimeLog;

/**
 * Builds a host-style contractive signed-parallax field from the calibrated Client SBS profile.
 *
 * <p>The depth processor publishes the adaptive raw zero and inverse amplitude, using the
 * separately qualified ZipDepth graph scale as its amplitude floor. This processor maps that
 * coordinate linearly with the viewer's pop strength, applies an independent signed display
 * bound, then builds vertical upper/lower Lipschitz envelopes and a horizontal least majorant
 * for one unique inverse.</p>
 *
 * <p>For production fields, one workgroup conditions each line using a prefix scan over chunk
 * endpoints. The two dispatches preserve the serial Float32 recurrence. Larger fields use the
 * four-pass serial scans.</p>
 */
public final class ClientSbsGpuDisparityProcessor implements AutoCloseable {
    private static final int IMAGE_BINDING = 0;
    private static final int LOCAL_SIZE = ClientSbsGpuDisparityShaders.LOCAL_SIZE;

    private final int width;
    private final int height;
    private final boolean cooperativeScan;
    private final EGLContext ownerContext;
    private final int[] integerScratch = new int[1];

    private int verticalProgram;
    private int verticalFinishProgram;
    private int horizontalProgram;
    private int horizontalFinishProgram;
    private int envelopeTexture;
    private int verticalTexture;
    private int finalTexture;
    private int popStrengthUniform = -1;
    private int zeroUniform = -1;
    private boolean validateDispatches = true;
    private boolean released;

    public ClientSbsGpuDisparityProcessor(int width, int height, float rawCoordinateScale) {
        if (width <= 0 || height <= 0) {
            throw new IllegalArgumentException("Disparity field dimensions must be positive");
        }
        if (!Float.isFinite(rawCoordinateScale) || rawCoordinateScale <= 0.0f) {
            throw new IllegalArgumentException(
                    "Raw coordinate scale must be finite and positive");
        }
        EGLContext currentContext = ClientSbsGlCompute.requireCurrentGles31Context(
                "Contractive Client SBS disparity requires GLES 3.1: ");
        String extensions = GLES20.glGetString(GLES20.GL_EXTENSIONS);
        if (extensions == null || !extensions.contains("GL_OES_texture_float_linear")) {
            throw new IllegalStateException(
                    "Contractive Client SBS disparity requires linear R32F sampling");
        }

        this.width = width;
        this.height = height;
        cooperativeScan = ClientSbsGpuDisparityShaders.supportsCooperativeScan(width, height);
        ownerContext = currentContext;
        try {
            initializePrograms();
            initializeStorage();
            initializeUniforms();
            LimeLog.info("Client SBS contractive disparity: R32F " + width + "x" + height
                    + " rawScaleFloor=" + rawCoordinateScale
                    + ", vertical=0.75/0.25@2/W horizontal=majorant@0.5/W"
                    + ", passes=" + (cooperativeScan ? 2 : 4));
        } catch (RuntimeException error) {
            releaseGlResourcesUnchecked();
            released = true;
            throw error;
        }
    }

    /**
     * Submits the complete conditioner and returns its linearly sampled R32F output texture.
     * Commands remain asynchronous and ordered in the caller's current renderer context.
     * {@code popStrength} is a uniform of the first pass, so a new value needs no new program.
     */
    public int process(int depthTexture, int profileTexture, float popStrength, float zero) {
        assertOwnerContext();
        if (depthTexture == 0 || profileTexture == 0) {
            throw new IllegalArgumentException("Depth and profile textures must be valid");
        }
        if (!ClientSbsV2CoordinateContract.isValidZero(zero)) {
            throw new IllegalArgumentException("Zero adjustment is outside its range");
        }
        if (!ClientSbsV2CoordinateContract.isValidPopStrength(popStrength)) {
            throw new IllegalArgumentException("Pop strength is outside its range");
        }

        if (validateDispatches) {
            ClientSbsGlCompute.drainGlErrors();
        }
        try {
            GLES20.glUseProgram(verticalProgram);
            GLES20.glUniform1f(popStrengthUniform, popStrength);
            GLES20.glUniform1f(zeroUniform, zero);
            bindTexture(0, depthTexture);
            bindTexture(1, profileTexture);
            if (cooperativeScan) {
                bindWriteImage(verticalTexture, GLES30.GL_R32F);
                dispatch(width, "vertical envelope");
            } else {
                bindWriteImage(envelopeTexture, GLES30.GL_RGBA32F);
                dispatch(groups(width), "vertical forward envelope");

                GLES20.glUseProgram(verticalFinishProgram);
                bindTexture(0, envelopeTexture);
                bindWriteImage(verticalTexture, GLES30.GL_R32F);
                dispatch(groups(width), "vertical reverse envelope");
            }

            GLES20.glUseProgram(horizontalProgram);
            bindTexture(0, verticalTexture);
            bindWriteImage(finalTexture, GLES30.GL_R32F);
            if (cooperativeScan) {
                dispatch(height, "horizontal majorant");
            } else {
                dispatch(groups(height), "horizontal forward majorant");

                GLES20.glUseProgram(horizontalFinishProgram);
                // A row owner reads its forward value before replacing it. The vertical
                // candidates remain in their own sampled texture.
                GLES31.glBindImageTexture(IMAGE_BINDING, finalTexture, 0, false, 0,
                        GLES31.GL_READ_WRITE, GLES30.GL_R32F);
                dispatch(groups(height), "horizontal reverse majorant");
            }
            checkGlError("contractive disparity publication");
            validateDispatches = false;
            return finalTexture;
        } finally {
            GLES31.glBindImageTexture(IMAGE_BINDING, 0, 0, false, 0,
                    GLES31.GL_READ_ONLY, GLES30.GL_R32F);
            GLES20.glActiveTexture(GLES20.GL_TEXTURE1);
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0);
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0);
            GLES20.glUseProgram(0);
        }
    }

    @Override
    public void close() {
        if (released) {
            return;
        }
        assertOwnerContext();
        releaseGlResourcesUnchecked();
        released = true;
    }

    /** Drops names after EGL context loss, where deleting through the replacement is invalid. */
    public void abandonAfterContextLoss() {
        if (released) {
            return;
        }
        clearHandles();
        released = true;
    }

    private void initializePrograms() {
        if (cooperativeScan) {
            verticalProgram = createComputeProgram("vertical envelope",
                    ClientSbsGpuDisparityShaders.cooperativeVertical(width, height));
            horizontalProgram = createComputeProgram("horizontal majorant",
                    ClientSbsGpuDisparityShaders.cooperativeHorizontal(width, height));
        } else {
            verticalProgram = createComputeProgram("vertical forward envelope",
                    ClientSbsGpuDisparityShaders.verticalForward(width, height));
            verticalFinishProgram = createComputeProgram("vertical reverse envelope",
                    ClientSbsGpuDisparityShaders.verticalFinish(width, height));
            horizontalProgram = createComputeProgram("horizontal forward majorant",
                    ClientSbsGpuDisparityShaders.horizontalForward(width, height));
            horizontalFinishProgram = createComputeProgram("horizontal reverse majorant",
                    ClientSbsGpuDisparityShaders.horizontalFinish(width, height));
        }
    }

    private void initializeStorage() {
        int maxTextureSize = getInteger(GLES20.GL_MAX_TEXTURE_SIZE);
        if (width > maxTextureSize || height > maxTextureSize) {
            throw new IllegalStateException("Disparity field " + width + "x" + height
                    + " exceeds GL_MAX_TEXTURE_SIZE " + maxTextureSize);
        }
        if (!cooperativeScan) {
            envelopeTexture = createTexture(GLES30.GL_RGBA32F, GLES20.GL_NEAREST);
        }
        verticalTexture = createTexture(GLES30.GL_R32F, GLES20.GL_NEAREST);
        finalTexture = createTexture(GLES30.GL_R32F, GLES20.GL_LINEAR);
        checkGlError("create contractive disparity storage");
    }

    private void initializeUniforms() {
        // Programs are private to this immutable processor and are never relinked. Set fixed
        // sampler units once, without changing the caller's current program. The profile carries
        // the current adaptive zero and inverse amplitude together with its readiness bit.
        setSampler(verticalProgram, "uDepthTexture", 0);
        setSampler(verticalProgram, "uProfileTexture", 1);
        popStrengthUniform = requiredUniform(verticalProgram, "uPopStrength");
        zeroUniform = requiredUniform(verticalProgram, "uZeroAdjustment");
        setSampler(horizontalProgram, "uVerticalConditioned", 0);
        if (!cooperativeScan) {
            setSampler(verticalFinishProgram, "uEnvelopeScratch", 0);
            setSampler(horizontalFinishProgram, "uVerticalConditioned", 0);
        }
        checkGlError("initialize contractive disparity uniforms");
    }

    private int createTexture(int internalFormat, int filtering) {
        return ClientSbsGlCompute.createTexture2D(width, height, internalFormat, filtering,
                "Unable to allocate contractive disparity texture");
    }

    private void dispatch(int groups, String stage) {
        GLES31.glDispatchCompute(groups, 1, 1);
        if (validateDispatches) {
            checkGlError(stage);
        }
        GLES31.glMemoryBarrier(GLES31.GL_SHADER_IMAGE_ACCESS_BARRIER_BIT
                | GLES31.GL_TEXTURE_FETCH_BARRIER_BIT);
    }

    private static int groups(int length) {
        return (length + LOCAL_SIZE - 1) / LOCAL_SIZE;
    }

    private static void bindTexture(int unit, int texture) {
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0 + unit);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture);
    }

    private static void bindWriteImage(int texture, int format) {
        GLES31.glBindImageTexture(IMAGE_BINDING, texture, 0, false, 0,
                GLES31.GL_WRITE_ONLY, format);
    }

    private static void setSampler(int program, String name, int unit) {
        GLES31.glProgramUniform1i(program, requiredUniform(program, name), unit);
    }

    private static int requiredUniform(int program, String name) {
        return ClientSbsGlCompute.requiredUniform(program, name,
                "Required disparity uniform was optimized out: ");
    }

    private int getInteger(int name) {
        return ClientSbsGlCompute.getInteger(name, integerScratch);
    }

    private void assertOwnerContext() {
        ClientSbsGlCompute.assertOwnerContext(released, ownerContext,
                "Client SBS disparity processor is released",
                "Client SBS disparity processor used from a different EGL context");
    }

    private void releaseGlResourcesUnchecked() {
        int[] programs = {verticalProgram, verticalFinishProgram,
                horizontalProgram, horizontalFinishProgram};
        for (int program : programs) {
            if (program != 0) {
                GLES20.glDeleteProgram(program);
            }
        }
        int[] textures = {envelopeTexture, verticalTexture, finalTexture};
        GLES20.glDeleteTextures(textures.length, textures, 0);
        clearHandles();
    }

    private void clearHandles() {
        verticalProgram = 0;
        verticalFinishProgram = 0;
        horizontalProgram = 0;
        horizontalFinishProgram = 0;
        popStrengthUniform = -1;
        zeroUniform = -1;
        envelopeTexture = 0;
        verticalTexture = 0;
        finalTexture = 0;
    }
}
