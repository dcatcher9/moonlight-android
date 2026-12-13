package com.limelight.sbs;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLSurface;
import android.opengl.GLES20;
import android.opengl.GLES30;
import android.opengl.GLES31;

import androidx.test.ext.junit.runners.AndroidJUnit4;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.nio.Buffer;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Device gate for the GPU-published near-identical decision record and for the rule that only a
 * V2-valid real inference commits its model input and becomes the reuse owner.
 */
@RunWith(AndroidJUnit4.class)
public final class ClientSbsGpuNearReuseDecisionInstrumentedTest {
    // Exercise a partial tile in both dimensions, including a final tile smaller than 64 texels.
    private static final int WIDTH = 35;
    private static final int HEIGHT = 19;
    private static final int EGL_OPENGL_ES3_BIT_KHR = 0x0040;

    @Test
    public void decisionRecordDistinguishesContentMonotonicIdentityAndCollapsedOwner() {
        try (EglFixture ignored = EglFixture.create();
             ClientSbsGpuNearReuseClassifier classifier =
                     new ClientSbsGpuNearReuseClassifier(WIDTH, HEIGHT)) {
            int[] textures = {createTexture(64), createTexture(64)};
            int[] inputBuffers = createInputBuffers();
            int processorState = createProcessorStateBuffer();
            try {
                process(classifier, writable(classifier, textures), inputBuffers[0], false,
                        1L, 100L, 1_000_000_000L);
                assertEquals(ClientSbsNearIdenticalPolicy.REASON_NOT_CANDIDATE,
                        readDecisionReason(classifier, 0));
                classifier.commitAcceptedFrame(processorState);
                GLES20.glFinish();

                process(classifier, writable(classifier, textures), inputBuffers[0], true,
                        2L, 101L, 1_033_000_000L);
                assertEquals(ClientSbsNearIdenticalPolicy.REASON_REUSE,
                        readDecisionReason(classifier, 0));
                classifier.discardPendingFrame();

                // Repeated/regressed source identities cannot borrow the retained result.
                process(classifier, writable(classifier, textures), inputBuffers[0], true,
                        3L, 100L, 1_033_000_000L);
                assertEquals(ClientSbsNearIdenticalPolicy.REASON_OWNER_INVALID,
                        readDecisionReason(classifier, 0));
                classifier.discardPendingFrame();

                process(classifier, writable(classifier, textures), inputBuffers[0], true,
                        4L, 101L, 999_999_999L);
                assertEquals(ClientSbsNearIdenticalPolicy.REASON_OWNER_INVALID,
                        readDecisionReason(classifier, 0));
                classifier.discardPendingFrame();

                updateTexture(writable(classifier, textures), 70);
                process(classifier, writable(classifier, textures), inputBuffers[0], true,
                        5L, 101L, 1_033_000_000L);
                assertEquals(ClientSbsNearIdenticalPolicy.REASON_CONTENT_MEDIUM,
                        readDecisionReason(classifier, 0));
                classifier.discardPendingFrame();

                // A complete but collapsed result must not become a reusable geometry owner.
                // The next candidate must infer again.
                process(classifier, writable(classifier, textures), inputBuffers[0], false,
                        6L, 106L, 1_200_000_000L);
                updateProcessorFrameState(processorState,
                        ClientSbsGpuDepthProcessor.FRAME_STATE_CURRENT_DEPTH_VALID);
                classifier.commitAcceptedFrame(processorState);
                GLES20.glFinish();

                process(classifier, writable(classifier, textures), inputBuffers[0], true,
                        7L, 107L, 1_233_000_000L);
                assertEquals(ClientSbsNearIdenticalPolicy.REASON_OWNER_INVALID,
                        readDecisionReason(classifier, 0));
                classifier.discardPendingFrame();
            } finally {
                GLES20.glDeleteTextures(textures.length, textures, 0);
                GLES30.glDeleteBuffers(inputBuffers.length, inputBuffers, 0);
                GLES30.glDeleteBuffers(1, new int[] {processorState}, 0);
            }
        }
    }

    @Test
    public void onlyV2ValidRealInferenceOwnsRetainedTextureForReuse() throws Exception {
        final int valid = ClientSbsGpuDepthProcessor.FRAME_STATE_CURRENT_DEPTH_VALID
                | ClientSbsGpuDepthProcessor.FRAME_STATE_CURRENT_V2_VALID;
        try (EglFixture ignored = EglFixture.create();
             ClientSbsGpuNearReuseClassifier classifier =
                     new ClientSbsGpuNearReuseClassifier(WIDTH, HEIGHT)) {
            int[] textures = {createTexture(64), createTexture(64)};
            int[] inputs = createInputBuffers();
            int state = createProcessorStateBuffer();
            try {
                // A V2-valid real inference commits its input and becomes the owner.
                process(classifier, writable(classifier, textures), inputs[0], false,
                        1L, 100L, 1_000_000_000L);
                classifier.commitAcceptedFrame(state);
                GLES20.glFinish();
                assertOwner(classifier, true, 100L, 1_000_000_000L);
                assertEquals(textures[1], writable(classifier, textures));

                // Complete-but-collapsed, incomplete, and malformed (V2 bit without the
                // complete-field bit) results commit nothing and invalidate the owner. The
                // owner identity stays that of frame 100 until the next valid inference.
                int[] rejectedStates = {
                        ClientSbsGpuDepthProcessor.FRAME_STATE_CURRENT_DEPTH_VALID,
                        0,
                        ClientSbsGpuDepthProcessor.FRAME_STATE_CURRENT_V2_VALID};
                long frame = 110L;
                for (int rejected : rejectedStates) {
                    updateTexture(writable(classifier, textures), 200);
                    process(classifier, writable(classifier, textures), inputs[0], false,
                            frame, frame, 1_000_000_000L + frame);
                    updateProcessorFrameState(state, rejected);
                    classifier.commitAcceptedFrame(state);
                    GLES20.glFinish();
                    assertOwner(classifier, false, 100L, 1_000_000_000L);

                    // Neither the unchanged current content nor the old owner may be reused.
                    process(classifier, writable(classifier, textures), inputs[0], true,
                            frame + 1L, frame + 1L, 1_000_000_000L + frame + 1L);
                    assertEquals(ClientSbsNearIdenticalPolicy.REASON_OWNER_INVALID,
                            readDecisionReason(classifier, 0));
                    classifier.discardPendingFrame();
                    assertOwner(classifier, false, 100L, 1_000_000_000L);
                    frame += 10L;
                }

                // The next V2-valid real inference restores ownership with its own input.
                updateProcessorFrameState(state, valid);
                updateTexture(writable(classifier, textures), 200);
                process(classifier, writable(classifier, textures), inputs[0], false,
                        200L, 200L, 2_000_000_000L);
                classifier.commitAcceptedFrame(state);
                GLES20.glFinish();
                assertOwner(classifier, true, 200L, 2_000_000_000L);

                // Near reuse commits nothing and never renews ownership.
                updateTexture(writable(classifier, textures), 200);
                process(classifier, writable(classifier, textures), inputs[0], true,
                        201L, 201L, 2_000_000_001L);
                assertEquals(ClientSbsNearIdenticalPolicy.REASON_REUSE,
                        readDecisionReason(classifier, 0));
                classifier.discardPendingFrame();
                GLES20.glFinish();
                assertOwner(classifier, true, 200L, 2_000_000_000L);

                // A generation reset clears ownership entirely.
                classifier.reset();
                GLES20.glFinish();
                assertOwner(classifier, false, 0L, 0L);
                assertEquals(textures[0], writable(classifier, textures));
            } finally {
                GLES20.glDeleteTextures(textures.length, textures, 0);
                GLES30.glDeleteBuffers(inputs.length, inputs, 0);
                GLES30.glDeleteBuffers(1, new int[] {state}, 0);
            }
        }
    }

    private static int privateBuffer(ClientSbsGpuNearReuseClassifier classifier, String field)
            throws Exception {
        java.lang.reflect.Field handle =
                ClientSbsGpuNearReuseClassifier.class.getDeclaredField(field);
        handle.setAccessible(true);
        return handle.getInt(classifier);
    }

    private static void assertOwner(ClientSbsGpuNearReuseClassifier classifier, boolean valid,
                                    long frameSequence, long capturedAtNs) throws Exception {
        GLES31.glMemoryBarrier(GLES31.GL_BUFFER_UPDATE_BARRIER_BIT);
        GLES30.glBindBuffer(GLES31.GL_SHADER_STORAGE_BUFFER,
                privateBuffer(classifier, "ownerBuffer"));
        Buffer mapped = GLES30.glMapBufferRange(GLES31.GL_SHADER_STORAGE_BUFFER, 0,
                ClientSbsGpuNearReuseClassifier.OWNER_BYTES, GLES30.GL_MAP_READ_BIT);
        assertTrue(mapped instanceof ByteBuffer);
        ByteBuffer owner = ((ByteBuffer) mapped).order(ByteOrder.nativeOrder());
        long ownerSequence = owner.getLong(
                ClientSbsGpuNearReuseClassifier.OWNER_FRAME_SEQUENCE_BYTE_OFFSET);
        long ownerCapturedAtNs = owner.getLong(
                ClientSbsGpuNearReuseClassifier.OWNER_CAPTURED_AT_NS_BYTE_OFFSET);
        int ownerValid = owner.getInt(ClientSbsGpuNearReuseClassifier.OWNER_VALID_BYTE_OFFSET);
        assertTrue(GLES30.glUnmapBuffer(GLES31.GL_SHADER_STORAGE_BUFFER));
        GLES30.glBindBuffer(GLES31.GL_SHADER_STORAGE_BUFFER, 0);
        assertEquals(GLES20.GL_NO_ERROR, GLES20.glGetError());
        assertEquals(valid ? 1 : 0, ownerValid);
        assertEquals(frameSequence, ownerSequence);
        assertEquals(capturedAtNs, ownerCapturedAtNs);
    }

    @Test
    public void thinObjectsRejectAcrossTilePhasesWithoutPenalizingNoiseAndSmallMotion() {
        final int width = 672, height = 384;
        try (EglFixture ignored = EglFixture.create();
             ClientSbsGpuNearReuseClassifier classifier =
                     new ClientSbsGpuNearReuseClassifier(width, height)) {
            int[] textures = {createTexture(0, width, height), createTexture(0, width, height)};
            int[] inputs = createInputBuffers(width, height);
            int state = createProcessorStateBuffer();
            try {
                classifier.reset();
                classifier.processRendererOwnedAndPack(writable(classifier, textures), inputs[0],
                        false, 1L, 0, 100L, 1_000_000_000L, true);
                classifier.commitAcceptedFrame(state);
                ByteBuffer rgba = ByteBuffer.allocateDirect(width * height * 4);
                long token = 2L;
                for (int thickness : new int[]{2, 8}) {
                    for (int offset = 0; offset < 16; offset++) {
                        fillPatch(rgba, width, 32 + offset, 64 + offset, thickness, 128, 255);
                        classifyPatch(classifier, textures, inputs[1], rgba, width, height, token++,
                                ClientSbsNearIdenticalPolicy.REASON_CONTENT_STRONG);
                    }
                }
                // Old and new cursor footprints straddle eight tiles.
                fillPatch(rgba, width, 12, 12, 8, 8, 255);
                fillPatch(rgba, width, 44, 28, 8, 8, 255);
                classifyPatch(classifier, textures, inputs[1], rgba, width, height, token++,
                        ClientSbsNearIdenticalPolicy.REASON_REUSE);
                // Two isolated tiles exceed the count floor but lack spatial support.
                fillPatch(rgba, width, 0, 0, 10, 10, 255);
                fillPatch(rgba, width, 32, 0, 10, 10, 255);
                classifyPatch(classifier, textures, inputs[1], rgba, width, height, token++,
                        ClientSbsNearIdenticalPolicy.REASON_REUSE);
                // Four strong speckles per tile across the frame stay below the global limit.
                for (int y = 0; y < height; y += 16) {
                    for (int x = 0; x < width; x += 16) {
                        fillPatch(rgba, width, x, y, 2, 2, 255);
                    }
                }
                classifyPatch(classifier, textures, inputs[1], rgba, width, height, token++,
                        ClientSbsNearIdenticalPolicy.REASON_REUSE);
                // 4 * (1024 - 8 * 4) = 3968. Equality with medium + 64 is inclusive.
                for (int extra : new int[]{2880, 2879}) {
                    fillPatch(rgba, width, 32, 64, 8, 128, 255);
                    fillPatch(rgba, width, 128, 64, 45, 64, 16);
                    if (extra < 2880) fillPatch(rgba, width, 128, 64, 1, 1, 0);
                    classifyPatch(classifier, textures, inputs[1], rgba, width, height, token++,
                            extra == 2880 ? ClientSbsNearIdenticalPolicy.REASON_REUSE
                                    : ClientSbsNearIdenticalPolicy.REASON_CONTENT_STRONG);
                }
            } finally {
                GLES20.glDeleteTextures(textures.length, textures, 0);
                GLES30.glDeleteBuffers(inputs.length, inputs, 0);
                GLES30.glDeleteBuffers(1, new int[]{state}, 0);
            }
        }
    }

    private static void fillPatch(ByteBuffer rgba, int width, int x, int y, int w, int h, int red) {
        for (int row = y; row < y + h; row++) {
            for (int col = x; col < x + w; col++) rgba.put((row * width + col) * 4, (byte) red);
        }
    }

    private static void classifyPatch(ClientSbsGpuNearReuseClassifier classifier, int[] textures,
                                      int input, ByteBuffer rgba, int width, int height,
                                      long token, int reason) {
        int texture = writable(classifier, textures);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture);
        GLES20.glTexSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, width, height,
                GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, rgba);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0);
        processLazy(classifier, texture, input, token, 100L + token, 1_000_000_000L + token);
        assertDecision(classifier, reason == ClientSbsNearIdenticalPolicy.REASON_REUSE
                ? ClientSbsNearIdenticalPolicy.DECISION_REUSE_TAG
                : ClientSbsNearIdenticalPolicy.DECISION_INFER_TAG, reason, token);
        classifier.discardPendingFrame();
        for (int i = 0; i < rgba.capacity(); i += 4) rgba.putInt(i, 0);
    }

    @Test
    public void longLivedNearReuseKeepsRealOwnerAndRejectsCumulativeChange() {
        try (EglFixture ignored = EglFixture.create();
             ClientSbsGpuNearReuseClassifier classifier =
                     new ClientSbsGpuNearReuseClassifier(WIDTH, HEIGHT)) {
            int[] textures = {createTexture(64), createTexture(64)};
            int[] inputs = createInputBuffers();
            int state = createProcessorStateBuffer();
            final long ownerFrame = 0x1_0000_0064L;
            final long ownerTime = 1_000_000_000L;
            final long firstToken = 0x7654_3210_fedc_ba98L;
            try {
                process(classifier, writable(classifier, textures), inputs[0], false,
                        firstToken, ownerFrame, ownerTime);
                classifier.commitAcceptedFrame(state);
                fillInputWithSentinel(inputs[1]);

                for (int step = 0; step < 4; step++) {
                    updateTexture(writable(classifier, textures), 64 + step);
                    processLazy(classifier, writable(classifier, textures), inputs[1], firstToken + 1L + step,
                            ownerFrame + 0x1_0000_0000L + step,
                            ownerTime + 86_401_000_000_000L + step);
                    assertDecision(classifier, ClientSbsNearIdenticalPolicy.DECISION_REUSE_TAG,
                            ClientSbsNearIdenticalPolicy.REASON_REUSE, firstToken + 1L + step);
                    assertInputSentinelUnchanged(inputs[1]);
                    // Reused frames never commit a replacement inference reference.
                    classifier.discardPendingFrame();
                }

                // Each preceding step changed only one code. Against the actual owner (64),
                // this is four codes everywhere and must infer; a chained 67 owner would reuse.
                updateTexture(writable(classifier, textures), 68);
                processLazy(classifier, writable(classifier, textures), inputs[1], firstToken + 5L,
                        ownerFrame + 0x1_0000_0004L, ownerTime + 86_401_000_000_004L);
                assertDecision(classifier, ClientSbsNearIdenticalPolicy.DECISION_INFER_TAG,
                        ClientSbsNearIdenticalPolicy.REASON_CONTENT_MEDIUM, firstToken + 5L);
                assertInputSentinelUnchanged(inputs[1]);
                classifier.discardPendingFrame();

                // A successful new real result replaces the content reference.
                process(classifier, writable(classifier, textures), inputs[0], false,
                        firstToken + 6L, ownerFrame + 0x1_0000_0005L,
                        ownerTime + 86_401_000_000_005L);
                classifier.commitAcceptedFrame(state);
                updateTexture(writable(classifier, textures), 68);
                processLazy(classifier, writable(classifier, textures), inputs[1], firstToken + 7L,
                        ownerFrame + 0x1_0000_0006L, ownerTime + 172_802_000_000_000L);
                assertDecision(classifier, ClientSbsNearIdenticalPolicy.DECISION_REUSE_TAG,
                        ClientSbsNearIdenticalPolicy.REASON_REUSE, firstToken + 7L);
                classifier.discardPendingFrame();

                classifier.reset();
                processLazy(classifier, writable(classifier, textures), inputs[1], firstToken + 8L,
                        ownerFrame + 0x1_0000_0007L, ownerTime + 172_802_000_000_001L);
                assertDecision(classifier, ClientSbsNearIdenticalPolicy.DECISION_INFER_TAG,
                        ClientSbsNearIdenticalPolicy.REASON_NOT_CANDIDATE, firstToken + 8L);
                classifier.discardPendingFrame();
            } finally {
                GLES20.glDeleteTextures(textures.length, textures, 0);
                GLES30.glDeleteBuffers(inputs.length, inputs, 0);
                GLES30.glDeleteBuffers(1, new int[] {state}, 0);
            }
        }
    }

    @Test
    public void lazyNonCandidateLeavesBuffersUntouchedAndKeepsHistoryTransaction() throws Exception {
        try (EglFixture ignored = EglFixture.create();
             ClientSbsGpuNearReuseClassifier classifier =
                     new ClientSbsGpuNearReuseClassifier(WIDTH, HEIGHT)) {
            int[] textures = {createTexture(64), createTexture(64)};
            int[] inputs = createInputBuffers();
            int state = createProcessorStateBuffer();
            try {
                classifier.reset();
                fillInputWithSentinel(inputs[0]);
                classifier.processRendererOwnedAndPack(writable(classifier, textures), inputs[0], false,
                        1L, 0, 100L, 1_000_000_000L, true);
                GLES20.glFinish();
                for (int word = 0; word < ClientSbsNearIdenticalPolicy.DECISION_RECORD_BYTES
                        / Integer.BYTES; word++) {
                    assertEquals(0, readDecisionWord(classifier, 0, word));
                }
                assertInputSentinelUnchanged(inputs[0]);

                classifier.commitAcceptedFrame(state);
                assertOwner(classifier, true, 100L, 1_000_000_000L);
                processLazy(classifier, writable(classifier, textures), inputs[1], 2L, 101L, 1_033_000_000L);
                assertDecision(classifier, ClientSbsNearIdenticalPolicy.DECISION_REUSE_TAG,
                        ClientSbsNearIdenticalPolicy.REASON_REUSE, 2L);
                classifier.discardPendingFrame();

                classifier.processRendererOwnedAndPack(writable(classifier, textures), inputs[0], false,
                        3L, 0, 102L, 1_066_000_000L, true);
                classifier.discardPendingFrame();
                assertOwner(classifier, true, 100L, 1_000_000_000L);

                updateProcessorFrameState(state, 0);
                classifier.processRendererOwnedAndPack(writable(classifier, textures), inputs[0], false,
                        4L, 0, 103L, 1_099_000_000L, true);
                classifier.commitAcceptedFrame(state);
                assertOwner(classifier, false, 100L, 1_000_000_000L);
            } finally {
                GLES20.glDeleteTextures(textures.length, textures, 0);
                GLES30.glDeleteBuffers(inputs.length, inputs, 0);
                GLES30.glDeleteBuffers(1, new int[] {state}, 0);
            }
        }
    }

    private static int writable(ClientSbsGpuNearReuseClassifier classifier, int[] textures) {
        return classifier.getWritableModelInputTexture(textures[0], textures[1]);
    }

    private static void processLazy(ClientSbsGpuNearReuseClassifier classifier, int texture,
                                    int inputBuffer, long token, long frame, long capturedAtNs) {
        classifier.processRendererOwnedAndPack(texture, inputBuffer,
                true, token, 0, frame, capturedAtNs, true);
        GLES20.glFinish();
        assertEquals(GLES20.GL_NO_ERROR, GLES20.glGetError());
    }

    private static void assertDecision(ClientSbsGpuNearReuseClassifier classifier,
                                       int tag, int reason, long token) {
        GLES30.glBindBuffer(GLES31.GL_SHADER_STORAGE_BUFFER,
                classifier.getNearIdenticalDecisionBufferId());
        Buffer mapped = GLES30.glMapBufferRange(GLES31.GL_SHADER_STORAGE_BUFFER, 0,
                ClientSbsNearIdenticalPolicy.DECISION_RECORD_BYTES,
                GLES30.GL_MAP_READ_BIT);
        assertTrue(mapped instanceof ByteBuffer);
        ByteBuffer words = ((ByteBuffer) mapped).order(ByteOrder.nativeOrder());
        assertEquals(tag, words.getInt(0));
        assertEquals(reason, words.getInt(7 * Integer.BYTES));
        assertEquals(tag ^ ClientSbsNearIdenticalPolicy.DECISION_COOKIE,
                words.getInt(Integer.BYTES));
        assertEquals((int) token, words.getInt(2 * Integer.BYTES));
        assertEquals((int) (token >>> 32), words.getInt(3 * Integer.BYTES));
        assertEquals((int) token ^ ClientSbsNearIdenticalPolicy.TOKEN_LOW_COOKIE,
                words.getInt(4 * Integer.BYTES));
        assertEquals((int) (token >>> 32) ^ ClientSbsNearIdenticalPolicy.TOKEN_HIGH_COOKIE,
                words.getInt(5 * Integer.BYTES));
        assertEquals(ClientSbsNearIdenticalPolicy.PROPOSAL_MAGIC,
                words.getInt(6 * Integer.BYTES));
        assertTrue(GLES30.glUnmapBuffer(GLES31.GL_SHADER_STORAGE_BUFFER));
        GLES30.glBindBuffer(GLES31.GL_SHADER_STORAGE_BUFFER, 0);
    }

    private static void fillInputWithSentinel(int inputBuffer) {
        ByteBuffer sentinel = ByteBuffer.allocateDirect(WIDTH * HEIGHT * 3 * Float.BYTES)
                .order(ByteOrder.nativeOrder());
        while (sentinel.hasRemaining()) sentinel.putInt(0x7fc12345);
        sentinel.flip();
        GLES30.glBindBuffer(GLES31.GL_SHADER_STORAGE_BUFFER, inputBuffer);
        GLES30.glBufferSubData(GLES31.GL_SHADER_STORAGE_BUFFER, 0, sentinel.capacity(), sentinel);
        GLES30.glBindBuffer(GLES31.GL_SHADER_STORAGE_BUFFER, 0);
    }

    private static void assertInputSentinelUnchanged(int inputBuffer) {
        GLES30.glBindBuffer(GLES31.GL_SHADER_STORAGE_BUFFER, inputBuffer);
        Buffer mapped = GLES30.glMapBufferRange(GLES31.GL_SHADER_STORAGE_BUFFER, 0,
                WIDTH * HEIGHT * 3 * Float.BYTES, GLES30.GL_MAP_READ_BIT);
        assertTrue(mapped instanceof ByteBuffer);
        ByteBuffer words = ((ByteBuffer) mapped).order(ByteOrder.nativeOrder());
        for (int index = 0; index < WIDTH * HEIGHT * 3; index++) {
            assertEquals("Lazy classifier wrote input word " + index,
                    0x7fc12345, words.getInt(index * Integer.BYTES));
        }
        assertTrue(GLES30.glUnmapBuffer(GLES31.GL_SHADER_STORAGE_BUFFER));
        GLES30.glBindBuffer(GLES31.GL_SHADER_STORAGE_BUFFER, 0);
    }

    private static void process(ClientSbsGpuNearReuseClassifier classifier, int texture,
                                int inputBuffer, boolean candidate, long token,
                                long frameSequence, long capturedAtNs) {
        classifier.processRendererOwnedAndPack(texture, inputBuffer,
                candidate, token, 0, frameSequence, capturedAtNs, false);
        GLES20.glFinish();
        assertEquals(GLES20.GL_NO_ERROR, GLES20.glGetError());
    }

    private static int readDecisionReason(ClientSbsGpuNearReuseClassifier classifier, int slot) {
        return readDecisionWord(classifier, slot, 7);
    }

    private static int readDecisionWord(ClientSbsGpuNearReuseClassifier classifier, int slot, int word) {
        GLES30.glBindBuffer(GLES31.GL_SHADER_STORAGE_BUFFER,
                classifier.getNearIdenticalDecisionBufferId());
        int offset = classifier.getNearIdenticalDecisionByteOffset(slot);
        Buffer mapped = GLES30.glMapBufferRange(GLES31.GL_SHADER_STORAGE_BUFFER,
                offset, ClientSbsNearIdenticalPolicy.DECISION_RECORD_BYTES,
                GLES30.GL_MAP_READ_BIT);
        assertTrue(mapped instanceof ByteBuffer);
        int value = ((ByteBuffer) mapped).order(ByteOrder.nativeOrder())
                .getInt(word * Integer.BYTES);
        assertTrue(GLES30.glUnmapBuffer(GLES31.GL_SHADER_STORAGE_BUFFER));
        GLES30.glBindBuffer(GLES31.GL_SHADER_STORAGE_BUFFER, 0);
        assertEquals(GLES20.GL_NO_ERROR, GLES20.glGetError());
        return value;
    }

    private static int createTexture(int channel) {
        return createTexture(channel, WIDTH, HEIGHT);
    }

    private static int createTexture(int channel, int width, int height) {
        int[] texture = new int[1];
        GLES20.glGenTextures(1, texture, 0);
        assertTrue(texture[0] != 0);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture[0]);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER,
                GLES20.GL_NEAREST);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER,
                GLES20.GL_NEAREST);
        uploadTexture(channel, false, width, height);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0);
        assertEquals(GLES20.GL_NO_ERROR, GLES20.glGetError());
        return texture[0];
    }

    private static void updateTexture(int texture, int channel) {
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture);
        uploadTexture(channel, true, WIDTH, HEIGHT);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0);
        assertEquals(GLES20.GL_NO_ERROR, GLES20.glGetError());
    }

    private static void uploadTexture(int channel, boolean update, int width, int height) {
        ByteBuffer pixels = ByteBuffer.allocateDirect(width * height * 4);
        for (int index = 0; index < width * height; index++) {
            pixels.put((byte) channel);
            pixels.put((byte) channel);
            pixels.put((byte) channel);
            // The classifier reads RGB only; alpha is deliberately not opaque here.
            pixels.put((byte) channel);
        }
        pixels.flip();
        if (update) {
            GLES20.glTexSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, width, height,
                    GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, pixels);
        } else {
            GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, width, height, 0,
                    GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, pixels);
        }
    }

    private static int[] createInputBuffers() {
        return createInputBuffers(WIDTH, HEIGHT);
    }

    private static int[] createInputBuffers(int width, int height) {
        int[] buffers = new int[ClientSbsGpuNearReuseClassifier.NEAR_IDENTICAL_DECISION_SLOT_COUNT];
        GLES30.glGenBuffers(buffers.length, buffers, 0);
        int bytes = width * height * 3 * Float.BYTES;
        for (int buffer : buffers) {
            assertTrue(buffer != 0);
            GLES30.glBindBuffer(GLES31.GL_SHADER_STORAGE_BUFFER, buffer);
            GLES30.glBufferData(GLES31.GL_SHADER_STORAGE_BUFFER, bytes, null,
                    GLES30.GL_DYNAMIC_DRAW);
        }
        GLES30.glBindBuffer(GLES31.GL_SHADER_STORAGE_BUFFER, 0);
        assertEquals(GLES20.GL_NO_ERROR, GLES20.glGetError());
        return buffers;
    }

    private static int createProcessorStateBuffer() {
        int[] buffer = new int[1];
        GLES30.glGenBuffers(1, buffer, 0);
        assertTrue(buffer[0] != 0);
        ByteBuffer state = ByteBuffer.allocateDirect(ClientSbsGpuDepthProcessor.STATE_BYTES)
                .order(ByteOrder.nativeOrder());
        state.putInt(ClientSbsGpuDepthProcessor.FRAME_STATE_BYTE_OFFSET,
                ClientSbsGpuDepthProcessor.FRAME_STATE_CURRENT_DEPTH_VALID
                        | ClientSbsGpuDepthProcessor.FRAME_STATE_CURRENT_V2_VALID);
        GLES30.glBindBuffer(GLES31.GL_SHADER_STORAGE_BUFFER, buffer[0]);
        GLES30.glBufferData(GLES31.GL_SHADER_STORAGE_BUFFER, state.capacity(), state,
                GLES30.GL_DYNAMIC_DRAW);
        GLES30.glBindBuffer(GLES31.GL_SHADER_STORAGE_BUFFER, 0);
        assertEquals(GLES20.GL_NO_ERROR, GLES20.glGetError());
        return buffer[0];
    }

    private static void updateProcessorFrameState(int buffer, int frameState) {
        ByteBuffer state = ByteBuffer.allocateDirect(Integer.BYTES)
                .order(ByteOrder.nativeOrder());
        state.putInt(frameState);
        state.flip();
        GLES30.glBindBuffer(GLES31.GL_SHADER_STORAGE_BUFFER, buffer);
        GLES30.glBufferSubData(GLES31.GL_SHADER_STORAGE_BUFFER,
                ClientSbsGpuDepthProcessor.FRAME_STATE_BYTE_OFFSET, Integer.BYTES, state);
        GLES30.glBindBuffer(GLES31.GL_SHADER_STORAGE_BUFFER, 0);
        assertEquals(GLES20.GL_NO_ERROR, GLES20.glGetError());
    }

    private static final class EglFixture implements AutoCloseable {
        private final EGLDisplay display;
        private final EGLSurface surface;
        private final EGLContext context;

        private EglFixture(EGLDisplay display, EGLSurface surface, EGLContext context) {
            this.display = display;
            this.surface = surface;
            this.context = context;
        }

        static EglFixture create() {
            EGLDisplay display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
            assertTrue(display != EGL14.EGL_NO_DISPLAY);
            assertTrue(EGL14.eglInitialize(display, new int[2], 0, new int[2], 0));
            assertTrue(EGL14.eglBindAPI(EGL14.EGL_OPENGL_ES_API));
            int[] attributes = {
                    EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
                    EGL14.EGL_RENDERABLE_TYPE, EGL_OPENGL_ES3_BIT_KHR,
                    EGL14.EGL_RED_SIZE, 8,
                    EGL14.EGL_GREEN_SIZE, 8,
                    EGL14.EGL_BLUE_SIZE, 8,
                    EGL14.EGL_ALPHA_SIZE, 8,
                    EGL14.EGL_NONE
            };
            EGLConfig[] configs = new EGLConfig[1];
            int[] count = new int[1];
            assertTrue(EGL14.eglChooseConfig(display, attributes, 0,
                    configs, 0, 1, count, 0));
            assertEquals(1, count[0]);
            int[] contextAttributes = {
                    EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE
            };
            EGLContext context = EGL14.eglCreateContext(display, configs[0],
                    EGL14.EGL_NO_CONTEXT, contextAttributes, 0);
            assertTrue(context != EGL14.EGL_NO_CONTEXT);
            int[] surfaceAttributes = {
                    EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE
            };
            EGLSurface surface = EGL14.eglCreatePbufferSurface(display, configs[0],
                    surfaceAttributes, 0);
            assertTrue(surface != EGL14.EGL_NO_SURFACE);
            assertTrue(EGL14.eglMakeCurrent(display, surface, surface, context));
            return new EglFixture(display, surface, context);
        }

        @Override
        public void close() {
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE,
                    EGL14.EGL_NO_CONTEXT);
            EGL14.eglDestroySurface(display, surface);
            EGL14.eglDestroyContext(display, context);
            EGL14.eglTerminate(display);
        }
    }
}
