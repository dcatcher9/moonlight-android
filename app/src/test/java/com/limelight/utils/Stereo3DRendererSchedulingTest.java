package com.limelight.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

public class Stereo3DRendererSchedulingTest {
    @Test
    public void cpuReuseGateOnlyRejectsWhenBothGpuOwnerTiersAreImpossible() {
        long owner = 2_000_000_000L;
        assertFalse(Stereo3DRenderer.couldHaveReusableModelOwner(0, owner, 10, owner));
        assertFalse(Stereo3DRenderer.couldHaveReusableModelOwner(10, owner, 10, owner));
        assertFalse(Stereo3DRenderer.couldHaveReusableModelOwner(10, owner, 11, owner - 1));
        assertTrue(Stereo3DRenderer.couldHaveReusableModelOwner(10, owner, 11, owner));
        // Neither elapsed time nor callback count expires a content-matching owner.
        assertTrue(Stereo3DRenderer.couldHaveReusableModelOwner(
                10, owner, 1000, owner + 499_999_999L));
        assertTrue(Stereo3DRenderer.couldHaveReusableModelOwner(
                10, owner, 1000, owner + 500_000_000L));
        assertTrue(Stereo3DRenderer.couldHaveReusableModelOwner(
                10, owner, 100_000, owner + 60_000_000_000L));
        assertTrue(Stereo3DRenderer.couldHaveReusableModelOwner(
                10, owner, Long.MAX_VALUE, Long.MAX_VALUE));
    }

    @Test
    public void refinementDoublesOnlyTheHorizontalWarpMapLattice() {
        assertEquals(2, Stereo3DRenderer.WARP_MAP_HORIZONTAL_SCALE);
        assertEquals(1, Stereo3DRenderer.WARP_MAP_VERTICAL_SCALE);
    }

    @Test
    public void liveResizeDiscardsPendingImageBeforeGenerationAdvance() {
        AtomicInteger generation = new AtomicInteger(7);
        StringBuilder order = new StringBuilder();

        int advancedGeneration = ClientSbsDecoderFrameSource.advanceLiveResizeFrameBoundary(
                generation,
                () -> {
                    assertEquals(7, generation.get());
                    order.append("invalidate>");
                },
                () -> {
                    assertEquals(7, generation.get());
                    order.append("discard>");
                },
                () -> {
                    assertEquals(7, generation.get());
                    order.append("clear");
                });

        assertEquals("invalidate>discard>clear", order.toString());
        assertEquals(8, advancedGeneration);
        assertEquals(8, generation.get());
    }

    @Test
    public void failedLiveResizeDiscardDoesNotAdvanceGenerationOrClearPendingFrame() {
        AtomicInteger generation = new AtomicInteger(7);
        boolean[] cleared = {false};

        try {
            ClientSbsDecoderFrameSource.advanceLiveResizeFrameBoundary(
                    generation,
                    () -> { },
                    () -> { throw new IllegalStateException("no EGL image"); },
                    () -> cleared[0] = true);
        } catch (IllegalStateException expected) {
            assertEquals("no EGL image", expected.getMessage());
        }

        assertEquals(7, generation.get());
        assertFalse(cleared[0]);
    }

    @Test
    public void staleResultReleaseCannotClearNewOverlapClaim() {
        AtomicLong claim = new AtomicLong(41L);

        assertTrue(ClientSbsInferenceOwner.releaseInferenceClaimToken(claim, 41L));
        assertTrue(claim.compareAndSet(0L, 42L));
        assertFalse(ClientSbsInferenceOwner.releaseInferenceClaimToken(claim, 41L));
        assertEquals(42L, claim.get());
    }

    @Test
    public void postSwapCaptureTicketBindsGenerationAndOutputAttachment() {
        long ticket = Stereo3DRenderer.postSwapCaptureTicket(9, 4);

        assertTrue(Stereo3DRenderer.isPostSwapCaptureTicketCurrent(ticket, 9, 4));
        assertFalse(Stereo3DRenderer.isPostSwapCaptureTicketCurrent(ticket, 10, 4));
        assertFalse(Stereo3DRenderer.isPostSwapCaptureTicketCurrent(ticket, 9, 5));
        assertFalse(Stereo3DRenderer.isPostSwapCaptureTicketCurrent(0L, 9, 4));
        assertEquals(0L, Stereo3DRenderer.postSwapCaptureTicket(0, 4));
        assertEquals(0L, Stereo3DRenderer.postSwapCaptureTicket(9, 0));
    }

    @Test
    public void decoderCallbackRequiresTheExactLiveRegistrationAndSurfaceGeneration() {
        assertTrue(ClientSbsDecoderFrameSource.isFrameCallbackCurrent(
                41L, 41L, true, true, false, false, 7, 7));
        assertFalse(ClientSbsDecoderFrameSource.isFrameCallbackCurrent(
                40L, 41L, true, true, false, false, 7, 7));
        assertFalse(ClientSbsDecoderFrameSource.isFrameCallbackCurrent(
                41L, 41L, false, true, false, false, 7, 7));
        assertFalse(ClientSbsDecoderFrameSource.isFrameCallbackCurrent(
                41L, 41L, true, false, false, false, 7, 7));
        assertFalse(ClientSbsDecoderFrameSource.isFrameCallbackCurrent(
                41L, 41L, true, true, true, false, 7, 7));
        assertFalse(ClientSbsDecoderFrameSource.isFrameCallbackCurrent(
                41L, 41L, true, true, false, true, 7, 7));
        assertFalse(ClientSbsDecoderFrameSource.isFrameCallbackCurrent(
                41L, 41L, true, true, false, false, 6, 7));
    }

    @Test
    public void surfaceTextureCallbacksUseOneExplicitUrgentDisplayLooper() throws IOException {
        String source = rendererSource();
        String frameSource = frameSourceSource();
        String constructor = source.substring(
                source.indexOf("public Stereo3DRenderer(ClientSbsRenderSurface view,"),
                source.indexOf("Atomically drains all Client-SBS counters into one elapsed"));
        assertTrue(constructor.contains("new ClientSbsDecoderFrameSource("));
        String sourceConstructor = frameSource.substring(
                frameSource.indexOf("ClientSbsDecoderFrameSource(ClientSbsRenderSurface glSurfaceView,"),
                frameSource.indexOf("void createDecoderSurface()"));
        assertTrue(sourceConstructor.contains("new HandlerThread("));
        assertTrue(sourceConstructor.contains("Process.THREAD_PRIORITY_URGENT_DISPLAY"));
        assertTrue(sourceConstructor.contains("new Handler(frameCallbackThread.getLooper())"));
        assertTrue(sourceConstructor.contains("In Normal/Host modes this Looper remains idle"));

        String registration = frameSource.substring(
                frameSource.indexOf("void registerFrameAvailableListener("),
                frameSource.indexOf("void invalidateFrameCallbackRegistration()"));
        assertTrue(registration.contains(
                "texture.setOnFrameAvailableListener(listener, frameCallbackHandler)"));
        assertFalse(source.contains("setOnFrameAvailableListener(this)"));
        assertFalse(frameSource.contains("setOnFrameAvailableListener(this)"));

        String surfaceCreation = source.substring(
                source.indexOf("private void onSurfaceCreatedLocked"),
                source.indexOf("private void logGlCapabilities"));
        String surfaceReplacement = source.substring(
                source.indexOf("private void onSurfaceChangedLocked"),
                source.indexOf("private boolean initializeModelInputTarget(int slot)"));
        assertTrue(surfaceCreation.contains("frameSource.createDecoderSurface()"));
        assertTrue(surfaceReplacement.contains(
                "frameSource.replaceDecoderSurface(requestedGeneration)"));
        String sourceCreation = frameSource.substring(
                frameSource.indexOf("void createDecoderSurface()"),
                frameSource.indexOf("void replaceDecoderSurface("));
        String sourceReplacement = frameSource.substring(
                frameSource.indexOf("void replaceDecoderSurface("),
                frameSource.indexOf("void releaseDecoderSurface()"));
        assertTrue(sourceCreation.contains(
                "registerFrameAvailableListener(videoSurfaceTexture)"));
        assertTrue(sourceReplacement.contains(
                "registerFrameAvailableListener(videoSurfaceTexture)"));
    }

    @Test
    public void callbackBoundariesRetokenizeBeforeDiscardAndTerminalShutdownNeverJoins()
            throws IOException {
        String source = rendererSource();
        String frameSource = frameSourceSource();
        String callback = frameSource.substring(
                frameSource.indexOf("private void onFrameAvailable("),
                frameSource.indexOf("static boolean isFrameCallbackCurrent"));
        assertEquals(2, occurrences(callback, "isFrameCallbackCurrent("));
        assertTrue(callback.contains("queueFrameDrain(surfaceTexture, callbackGeneration)"));
        assertFalse(callback.contains("GLES"));
        assertFalse(callback.contains("updateTexImage"));
        assertFalse(callback.contains("captureLatestFrameIfReady"));
        assertFalse(callback.contains("presentClientSbs"));

        String resize = frameSource.substring(
                frameSource.indexOf("int discardPendingFrameAndAdvanceLiveResizeGeneration()"),
                frameSource.indexOf("static int advanceLiveResizeFrameBoundary"));
        assertTrue(resize.indexOf("registerFrameAvailableListener(texture)")
                < resize.indexOf("advanceLiveResizeFrameBoundary("));

        String hdrCommit = source.substring(
                source.indexOf("private void commitHdrInputTransitionOnGlThread"),
                source.indexOf("public boolean isHdrOutputCapable"));
        int hdrRegistration = hdrCommit.indexOf("registerFrameAvailableListener(texture)");
        int hdrDiscard = hdrCommit.indexOf("texture.updateTexImage()");
        int hdrCommitState = hdrCommit.indexOf("hdrInputTransition.commit(transitionGeneration)");
        assertTrue(hdrRegistration >= 0 && hdrRegistration < hdrDiscard);
        assertTrue(hdrDiscard < hdrCommitState);

        String shutdown = frameSource.substring(
                frameSource.indexOf("void shutdownFrameCallbackThread()"),
                frameSource.indexOf("void invalidateQueuedFrameDrain()"));
        assertTrue(shutdown.contains(
                "frameCallbackThreadStopped.compareAndSet(false, true)"));
        assertTrue(shutdown.indexOf("invalidateFrameCallbackRegistration()")
                < shutdown.indexOf("frameCallbackThread.quitSafely()"));
        assertTrue(shutdown.contains("frameCallbackThread.quitSafely()"));
        assertFalse(shutdown.contains("join("));

        String terminalEntry = source.substring(
                source.indexOf("public void onSurfaceDestroyedAsync"),
                source.indexOf("private boolean awaitTerminalWorkerCleanup"));
        assertTrue(terminalEntry.contains("terminalSurfaceDestroyRequested = true"));
        assertFalse(terminalEntry.contains("synchronized (surfaceLifecycleLock)"));
        String terminalWorker = source.substring(
                source.indexOf("private boolean awaitTerminalWorkerCleanup"),
                source.indexOf("private static boolean awaitTerminalCleanupRetry"));
        assertTrue(terminalWorker.contains("shutdownFrameCallbackThread()"));
    }

    @Test
    public void adoptedResultCannotStartNextCaptureBeforePresentation() throws IOException {
        String source = Files.readString(new File(
                "src/main/java/com/limelight/utils/Stereo3DRenderer.java").toPath(),
                StandardCharsets.UTF_8);
        String draw = source.substring(
                source.indexOf("private void onDrawFrameLocked"),
                source.indexOf("public void clearClientSbsModeSwitchCompletion"));
        assertTrue(draw.contains("if (!resultAdopted)"));
        assertTrue(draw.indexOf("presentClientSbs();")
                < draw.indexOf("scheduleCaptureAfterSwap("));

        String inferenceAdoption = source.substring(
                source.indexOf("private boolean adoptLatestGpuInferenceResultLocked"),
                source.indexOf("private boolean adoptNearIdenticalReuseLocked"));
        String reuseAdoption = source.substring(
                source.indexOf("private boolean adoptNearIdenticalReuseLocked"),
                source.indexOf("private boolean validateCurrentOutputSurface("));
        assertFalse(inferenceAdoption.contains("captureLatestFrameIfReady();"));
        assertFalse(reuseAdoption.contains("captureLatestFrameIfReady();"));
    }

    @Test
    public void dirtyWakeOnlySubmitsNewPairsFlatFallbackOrExplicitPresentationProof() {
        // A newer decoder frame can start inference without replacing the already submitted pair.
        // A wakeup after capture or worker initialization must not rotate that unchanged output.
        assertFalse(Stereo3DRenderer.shouldSubmitClientSbsFrame(false, true, false, false));
        assertTrue(Stereo3DRenderer.shouldSubmitClientSbsFrame(true, true, false, false));
        assertTrue(Stereo3DRenderer.shouldSubmitClientSbsFrame(false, false, false, false));
        assertTrue(Stereo3DRenderer.shouldSubmitClientSbsFrame(false, true, true, false));
        assertTrue(Stereo3DRenderer.shouldSubmitClientSbsFrame(false, true, false, true));
    }

    @Test
    public void onlyCompletedFramebufferDrawsAuthorizeTheEglOwnersSwap() throws IOException {
        String source = rendererSource();
        String callback = source.substring(source.indexOf("public void onDrawFrame(GL10 gl)"),
                source.indexOf("private void onDrawFrameLocked"));
        assertTrue(callback.indexOf("frameSubmittedForSwap = false")
                < callback.indexOf("onDrawFrameLocked(gl)"));
        assertTrue(callback.contains("public boolean consumeFrameForSwap()"));
        assertTrue(callback.contains("boolean submitted = frameSubmittedForSwap"));

        String present = source.substring(source.indexOf("private void presentClientSbs()"),
                source.indexOf("private boolean prepareMatchedDepth()"));
        assertEquals(2, occurrences(present, "frameSubmittedForSwap = true"));
        assertFalse(present.contains("glClear("));
        assertTrue(present.indexOf("drawFlatSbs()")
                < present.indexOf("frameSubmittedForSwap = true"));
        assertTrue(present.lastIndexOf("recordGlOutputSubmit(")
                < present.lastIndexOf("frameSubmittedForSwap = true"));
    }

    @Test
    public void traceMarkersSeparateAcceptedHostRetentionFromAdoptionAndComposition()
            throws IOException {
        String source = rendererSource();
        String repeat = source.substring(source.indexOf("private boolean consumeProvenSourceRepeat()"),
                source.indexOf("private void scheduleCaptureAfterSwap("));
        int acceptedMarker = repeat.indexOf("Trace.beginSection(\"ClientSbs.sourceRepeat\")");
        assertTrue(acceptedMarker > repeat.lastIndexOf("return false"));
        assertTrue(repeat.indexOf("return true", acceptedMarker) > acceptedMarker);
        assertTrue(repeat.contains("finally {\n            Trace.endSection()"));

        String adoption = source.substring(source.indexOf("private boolean adoptLatestGpuInferenceResult()"),
                source.indexOf("private boolean adoptLatestGpuInferenceResultLocked()"));
        assertTrue(adoption.indexOf("latestGpuInferenceResult.get() == null")
                < adoption.indexOf("Trace.beginSection(\"ClientSbs.adopt\")"));
        assertTrue(adoption.contains("finally {\n                Trace.endSection()"));
        String compose = source.substring(source.indexOf("private void presentClientSbs()"),
                source.indexOf("private boolean prepareMatchedDepth()"));
        assertTrue(compose.contains("Trace.beginSection(\"ClientSbs.compose\")"));
        assertTrue(compose.contains("finally {\n            Trace.endSection()"));
    }

    @Test
    public void frameDrainHotPathReusesOneRunnableAndSnapshotsAGuardedTicket()
            throws IOException {
        String source = frameSourceSource();
        assertTrue(source.contains(
                "private final Runnable frameDrainRunnable = this::drainQueuedFrameWithoutSwap"));

        String enqueue = source.substring(
                source.indexOf("private void queueFrameDrain("),
                source.indexOf("private void drainQueuedFrameWithoutSwap()"));
        assertTrue(enqueue.contains("synchronized (frameLock)"));
        assertTrue(enqueue.contains("glSurfaceView.queueEvent(frameDrainRunnable)"));
        assertFalse(enqueue.contains("queueEvent(() ->"));
        assertFalse(enqueue.contains("new Runnable"));

        String drain = source.substring(
                source.indexOf("private void drainQueuedFrameWithoutSwap()"),
                source.indexOf("boolean latchPendingVideoFrame()"));
        assertTrue(drain.contains("synchronized (frameLock)"));
        assertTrue(drain.indexOf("token = queuedFrameDrainToken")
                < drain.indexOf("clearQueuedFrameDrainTicketLocked()"));
        assertTrue(drain.indexOf("clearQueuedFrameDrainTicketLocked()")
                < drain.indexOf("drainLatestFrameWithoutSwap("));
    }

    @Test
    public void packedSingleDrawRequiresTheFullViewportToFit() {
        assertTrue(Stereo3DRenderer.packedSingleDrawFitsViewport(7680, 16384));
        assertFalse(Stereo3DRenderer.packedSingleDrawFitsViewport(7680, 4096));
        assertFalse(Stereo3DRenderer.packedSingleDrawFitsViewport(0, 16384));
        assertFalse(Stereo3DRenderer.packedSingleDrawFitsViewport(7680, 0));
    }

    @Test
    public void performanceSamplesCannotCrossAStatsEpochBoundary() {
        assertTrue(ClientSbsPerfStats.isPerformanceSamplingEpochCurrent(true, 12L, 12L));
        assertFalse(ClientSbsPerfStats.isPerformanceSamplingEpochCurrent(true, 11L, 12L));
        assertFalse(ClientSbsPerfStats.isPerformanceSamplingEpochCurrent(true, 0L, 12L));
        assertFalse(ClientSbsPerfStats.isPerformanceSamplingEpochCurrent(false, 12L, 12L));
    }

    @Test
    public void unchangedDecodedSourceNeverExpiresMatchedPresentation() {
        assertFalse(StaleDepthWatchdog.shouldPresentCurrentFlat(
                41L, 41L, TimeUnit.HOURS.toNanos(1L)));
    }

    @Test
    public void newerDecodedSourceUsesStrictHostPresentationAgeBoundary() {
        long boundaryNs = StaleDepthWatchdog.MAX_PRESENTATION_AGE_NS;

        assertFalse(StaleDepthWatchdog.shouldPresentCurrentFlat(
                41L, 42L, boundaryNs));
        assertTrue(StaleDepthWatchdog.shouldPresentCurrentFlat(
                41L, 42L, boundaryNs + 1L));
    }

    @Test
    public void modeEntryAcceptsFreshFrameAlreadyLatchedByQueuedDrain() {
        assertTrue(Stereo3DRenderer.hasFreshModeEntryFrame(false, true, 9, 9));
        assertFalse(Stereo3DRenderer.hasFreshModeEntryFrame(false, true, 8, 9));
        assertTrue(Stereo3DRenderer.hasFreshModeEntryFrame(true, false, 8, 9));
        assertFalse(Stereo3DRenderer.hasFreshModeEntryFrame(false, false, 9, 9));
    }

    @Test
    public void staleDepthWatchdogSchedulesAfterInclusiveBoundary() {
        assertEquals(251L, StaleDepthWatchdog.delayMillis(0L));
        assertEquals(1L, StaleDepthWatchdog.delayMillis(
                StaleDepthWatchdog.MAX_PRESENTATION_AGE_NS));
    }

    @Test
    public void hdrTransitionBlocksUntilItsExactFreshFrameCommit() {
        HdrInputTransitionState state =
                new HdrInputTransitionState();

        int hdrGeneration = state.begin(true);
        assertTrue(state.isActive());
        assertTrue(state.isBlockingFrames());
        assertTrue(state.getTargetHdr());
        assertFalse(state.commit(hdrGeneration + 1));
        assertTrue(state.commit(hdrGeneration));
        assertFalse(state.isBlockingFrames());
        assertTrue(state.isCommitted(hdrGeneration));
        assertTrue(state.finish(hdrGeneration));
        assertFalse(state.isActive());
    }

    @Test
    public void newerHdrTransitionSupersedesStaleCommitAndCompletion() {
        HdrInputTransitionState state =
                new HdrInputTransitionState();

        int hdrGeneration = state.begin(true);
        int sdrGeneration = state.begin(false);
        assertFalse(state.getTargetHdr());
        assertFalse(state.commit(hdrGeneration));
        assertTrue(state.commit(sdrGeneration));
        assertFalse(state.finish(hdrGeneration));
        assertTrue(state.finish(sdrGeneration));
    }

    @Test
    public void hdrTimeoutCancelsOnlyItsExactOwnerAndRejectsLateCompletion() {
        HdrInputTransitionState state =
                new HdrInputTransitionState();
        int retired = state.begin(true);
        int current = state.begin(false);
        assertFalse(state.cancel(retired));
        assertTrue(state.commit(current));
        assertTrue(state.cancel(current));
        assertFalse(state.finish(current));
        assertFalse(state.isActive());
    }

    @Test
    public void shutdownControlWaitsForAFullQueueToDrain() throws Exception {
        BlockingQueue<String> queue = new ArrayBlockingQueue<>(1);
        assertTrue(queue.offer("frame"));
        CountDownLatch consumerStarted = new CountDownLatch(1);
        Thread consumer = new Thread(() -> {
            consumerStarted.countDown();
            try {
                Thread.sleep(25L);
                queue.take();
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
            }
        });
        consumer.start();
        assertTrue(consumerStarted.await(1, TimeUnit.SECONDS));

        assertTrue(ClientSbsInferenceOwner.offerControlMessage(
                queue, "shutdown", 1, TimeUnit.SECONDS));
        consumer.join(TimeUnit.SECONDS.toMillis(1));
        assertFalse(consumer.isAlive());
        assertEquals("shutdown", queue.poll());
    }

    @Test
    public void shutdownControlReportsAQueueThatNeverDrains() throws Exception {
        BlockingQueue<String> queue = new ArrayBlockingQueue<>(1);
        assertTrue(queue.offer("frame"));

        assertFalse(ClientSbsInferenceOwner.offerControlMessage(
                queue, "shutdown", 1, TimeUnit.MILLISECONDS));
        assertEquals("frame", queue.poll());
    }

    @Test
    public void drawAdmissionReopensBeforeAnyEarlyReturnOrFirstFrameWait() throws IOException {
        String source = rendererSource();
        String draw = source.substring(source.indexOf("private void onDrawFrameLocked"),
                source.indexOf("/** Clears the proof during a handoff"));
        int acknowledge = draw.indexOf("frameDrainScheduler.onDrawStarted()");
        assertTrue(acknowledge >= 0);
        assertTrue(acknowledge < draw.indexOf("serviceRendererFinishRequest()"));
        assertTrue(acknowledge < draw.indexOf("awaitFirstModeEntryFrameIfNeeded()"));
        String frameSource = frameSourceSource();
        String admission = frameSource.substring(
                frameSource.indexOf("private void queueFrameDrain("),
                frameSource.indexOf("private void drainQueuedFrameWithoutSwap()"));
        assertTrue(admission.contains("!host.isSurfaceLifecycleReady()"));
        assertTrue(admission.contains("!host.isOutputSurfaceValidated()"));
        // The renderer answers those reads with its own lifecycle and output flags.
        String host = source.substring(source.indexOf("private final class FrameSourceHost"));
        assertTrue(host.contains("return surfaceLifecycleReady;"));
        assertTrue(host.contains("return outputSurfaceValidated;"));
    }

    private static String rendererSource() throws IOException {
        return Files.readString(new File(
                "src/main/java/com/limelight/utils/Stereo3DRenderer.java").toPath(),
                StandardCharsets.UTF_8)
                // Assertions use "\n"; the checkout may carry CRLF.
                .replace("\r\n", "\n");
    }

    private static String frameSourceSource() throws IOException {
        return Files.readString(new File(
                "src/main/java/com/limelight/utils/ClientSbsDecoderFrameSource.java").toPath(),
                StandardCharsets.UTF_8)
                .replace("\r\n", "\n");
    }

    private static int occurrences(String text, String needle) {
        int count = 0;
        int offset = 0;
        while ((offset = text.indexOf(needle, offset)) >= 0) {
            count++;
            offset += needle.length();
        }
        return count;
    }
}
