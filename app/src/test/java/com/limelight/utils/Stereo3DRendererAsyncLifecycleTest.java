package com.limelight.utils;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

import android.opengl.EGL14;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.GLES20;
import android.opengl.GLES30;

import com.limelight.preferences.PreferenceConfiguration;
import com.limelight.ui.ClientSbsRenderSurface;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.MockedStatic;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.util.ReflectionHelpers;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public final class Stereo3DRendererAsyncLifecycleTest {
    @Test public void firstEligibleResizePreparesComputeOnExistingModelInputTextures()
            throws Exception {
        Stereo3DRenderer renderer = createRenderer(mock(ClientSbsRenderSurface.class), 1280, 720);
        ClientSbsModelInputCompute sdr = mock(ClientSbsModelInputCompute.class);
        ClientSbsModelInputCompute hdr = mock(ClientSbsModelInputCompute.class);
        CountDownLatch cleaned = new CountDownLatch(1);
        AtomicInteger nextName = new AtomicInteger(1);
        try (MockedStatic<EGL14> egl = mockStatic(EGL14.class);
             MockedStatic<GLES20> gl = mockStatic(GLES20.class);
             MockedStatic<GLES30> gl30 = mockStatic(GLES30.class);
             MockedStatic<ClientSbsGlPrograms> programs = mockStatic(ClientSbsGlPrograms.class);
             MockedStatic<ClientSbsModelInputCompute> compute =
                     mockStatic(ClientSbsModelInputCompute.class)) {
            egl.when(EGL14::eglGetCurrentContext).thenReturn(mock(EGLContext.class));
            gl.when(() -> GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER))
                    .thenReturn(GLES20.GL_FRAMEBUFFER_COMPLETE);
            gl.when(() -> GLES20.glGenTextures(anyInt(), any(int[].class), anyInt()))
                    .thenAnswer(call -> fillGlNames(nextName, call.getArgument(0),
                            call.getArgument(1), call.getArgument(2)));
            gl.when(() -> GLES20.glGenFramebuffers(anyInt(), any(int[].class), anyInt()))
                    .thenAnswer(call -> fillGlNames(nextName, call.getArgument(0),
                            call.getArgument(1), call.getArgument(2)));
            compute.when(() -> ClientSbsModelInputCompute.supportsCurrentContext(672, 384))
                    .thenReturn(true);
            compute.when(() -> ClientSbsModelInputCompute.supportsSource(
                    anyInt(), anyInt(), anyInt(), anyInt()))
                    .thenCallRealMethod();
            compute.when(() -> ClientSbsModelInputCompute.createForCurrentContext(672, 384, false))
                    .thenReturn(sdr);
            compute.when(() -> ClientSbsModelInputCompute.createForCurrentContext(672, 384, true))
                    .thenReturn(hdr);

            renderer.setOutputSizeOverride(2560, 720);
            renderer.onSurfaceCreated(null, null);
            int[] modelTextures = ReflectionHelpers.getField(renderer, "modelInputTextures");
            int[] originalTextures = modelTextures.clone();
            assertTrue(originalTextures[0] != 0 && originalTextures[1] != 0);
            assertNull(ReflectionHelpers.getField(renderer, "modelInputSdrCompute"));
            assertNull(ReflectionHelpers.getField(renderer, "modelInputHdrCompute"));

            renderer.setClientSbs(true);
            assertTrue(renderer.prepareLiveStreamResize(2560, 1440, 5120, 1440));
            assertTrue(ReflectionHelpers.callInstanceMethod(renderer, "applyPendingLiveStreamResize"));
            assertSame(sdr, ReflectionHelpers.getField(renderer, "modelInputSdrCompute"));
            assertSame(hdr, ReflectionHelpers.getField(renderer, "modelInputHdrCompute"));

            assertTrue(renderer.prepareLiveStreamResize(3840, 2160, 7680, 2160));
            assertTrue(ReflectionHelpers.callInstanceMethod(renderer, "applyPendingLiveStreamResize"));
            assertTrue(renderer.prepareLiveStreamResize(1280, 720, 2560, 720));
            assertTrue(ReflectionHelpers.callInstanceMethod(renderer, "applyPendingLiveStreamResize"));
            assertTrue(renderer.prepareLiveStreamResize(1920, 1080, 3840, 1080));
            assertTrue(ReflectionHelpers.callInstanceMethod(renderer, "applyPendingLiveStreamResize"));
            assertArrayEquals(originalTextures, modelTextures);
            gl30.verify(() -> GLES30.glTexStorage2D(GLES20.GL_TEXTURE_2D, 1, GLES30.GL_RGBA8,
                    672, 384), times(2));
            compute.verify(() -> ClientSbsModelInputCompute.createForCurrentContext(672, 384, false));
            compute.verify(() -> ClientSbsModelInputCompute.createForCurrentContext(672, 384, true));
        } finally {
            renderer.onSurfaceDestroyedAsync(Runnable::run, cleaned::countDown);
            assertTrue(cleaned.await(5, TimeUnit.SECONDS));
        }
        assertNull(ReflectionHelpers.getField(renderer, "modelInputSdrCompute"));
        assertNull(ReflectionHelpers.getField(renderer, "modelInputHdrCompute"));
        verifyNoInteractions(sdr, hdr);
    }

    private static Void fillGlNames(AtomicInteger nextName, int count, int[] names, int offset) {
        for (int i = 0; i < count; i++) {
            names[offset + i] = nextName.getAndIncrement();
        }
        return null;
    }

    @Test public void nativeCleanupQueuesOnlyFinishAndRequiresItsExactCurrentContext()
            throws Exception {
        ClientSbsRenderSurface surface = mock(ClientSbsRenderSurface.class);
        Stereo3DRenderer renderer = createRenderer(surface);
        EGLContext ownerContext = mock(EGLContext.class);
        EGLContext differentContext = mock(EGLContext.class);
        ReflectionHelpers.setField(owner(renderer), "rendererOwnerContext", ownerContext);
        doAnswer(call -> { ((Runnable) call.getArgument(0)).run(); return null; })
                .when(surface).queueEvent(any());
        try (MockedStatic<EGL14> egl = mockStatic(EGL14.class);
             MockedStatic<GLES20> gl = mockStatic(GLES20.class)) {
            egl.when(EGL14::eglGetCurrentContext).thenReturn(differentContext);
            assertFalse(ReflectionHelpers.callInstanceMethod(owner(renderer), "requestRendererFinishAndAwait"));
            gl.verifyNoInteractions();
            egl.when(EGL14::eglGetCurrentContext).thenReturn(ownerContext);
            assertTrue(ReflectionHelpers.callInstanceMethod(owner(renderer), "requestRendererFinishAndAwait"));
            gl.verify(GLES20::glFinish);
            verify(surface, times(2)).queueEvent(any());
            verify(surface, never()).requestRender();
        } finally {
            CountDownLatch cleaned = new CountDownLatch(1);
            renderer.onSurfaceDestroyedAsync(Runnable::run, cleaned::countDown);
            assertTrue(cleaned.await(5, TimeUnit.SECONDS));
        }
    }

    @Test public void destroyedOwnerContextStandsInForTheRendererFinish() throws Exception {
        ClientSbsRenderSurface surface = mock(ClientSbsRenderSurface.class);
        Stereo3DRenderer renderer = createRenderer(surface);
        EGLContext lostContext = mock(EGLContext.class);
        EGLContext replacementContext = mock(EGLContext.class);
        ReflectionHelpers.setField(owner(renderer), "rendererOwnerContext", lostContext);
        try (MockedStatic<EGL14> egl = mockStatic(EGL14.class);
             MockedStatic<GLES20> gl = mockStatic(GLES20.class)) {
            egl.when(EGL14::eglGetCurrentContext).thenReturn(replacementContext);
            egl.when(EGL14::eglGetCurrentDisplay).thenReturn(mock(EGLDisplay.class));
            egl.when(() -> EGL14.eglQueryContext(any(), eq(lostContext), anyInt(), any(),
                    anyInt())).thenReturn(false);

            // Context-loss recovery runs before the inference owner reports its failure.
            ReflectionHelpers.callInstanceMethod(owner(renderer), "retireDestroyedRendererOwnerContext");
            ((AtomicBoolean) ReflectionHelpers.getField(
                    owner(renderer), "gpuFailureNeedsRendererFinish")).set(true);

            // The replacement context cannot glFinish the destroyed one, and nothing may wait
            // for a GL-thread event while that thread is joining the inference owner.
            assertTrue(ReflectionHelpers.callInstanceMethod(
                    owner(renderer), "requestRendererFinishAndAwait"));
            gl.verifyNoInteractions();
            verify(surface, never()).queueEvent(any());
        } finally {
            CountDownLatch cleaned = new CountDownLatch(1);
            renderer.onSurfaceDestroyedAsync(Runnable::run, cleaned::countDown);
            assertTrue(cleaned.await(5, TimeUnit.SECONDS));
        }
    }

    @Test public void contextLossReleasesAWorkerAlreadyWaitingForTheLostFinish()
            throws Exception {
        ClientSbsRenderSurface surface = mock(ClientSbsRenderSurface.class);
        Stereo3DRenderer renderer = createRenderer(surface);
        EGLContext lostContext = mock(EGLContext.class);
        ReflectionHelpers.setField(owner(renderer), "rendererOwnerContext", lostContext);
        ((AtomicBoolean) ReflectionHelpers.getField(
                owner(renderer), "gpuFailureNeedsRendererFinish")).set(true);
        ExecutorService worker = Executors.newSingleThreadExecutor();
        try (MockedStatic<EGL14> egl = mockStatic(EGL14.class);
             MockedStatic<GLES20> gl = mockStatic(GLES20.class)) {
            // The queued finish never runs: the GL thread is busy recovering the context.
            Future<Boolean> waiting = worker.submit(() -> ReflectionHelpers.callInstanceMethod(
                    owner(renderer), "requestRendererFinishAndAwait"));
            verify(surface, timeout(1000)).queueEvent(any());

            egl.when(EGL14::eglGetCurrentContext).thenReturn(mock(EGLContext.class));
            egl.when(EGL14::eglGetCurrentDisplay).thenReturn(mock(EGLDisplay.class));
            egl.when(() -> EGL14.eglQueryContext(any(), eq(lostContext), anyInt(), any(),
                    anyInt())).thenReturn(false);
            ReflectionHelpers.callInstanceMethod(owner(renderer), "retireDestroyedRendererOwnerContext");

            assertTrue(waiting.get(1, TimeUnit.SECONDS));
            gl.verifyNoInteractions();
        } finally {
            worker.shutdownNow();
            CountDownLatch cleaned = new CountDownLatch(1);
            renderer.onSurfaceDestroyedAsync(Runnable::run, cleaned::countDown);
            assertTrue(cleaned.await(5, TimeUnit.SECONDS));
        }
    }

    @Test public void liveOwnerContextStillRequiresItsOwnFinish() throws Exception {
        ClientSbsRenderSurface surface = mock(ClientSbsRenderSurface.class);
        Stereo3DRenderer renderer = createRenderer(surface);
        EGLContext ownerContext = mock(EGLContext.class);
        EGLContext otherContext = mock(EGLContext.class);
        ReflectionHelpers.setField(owner(renderer), "rendererOwnerContext", ownerContext);
        doAnswer(call -> { ((Runnable) call.getArgument(0)).run(); return null; })
                .when(surface).queueEvent(any());
        try (MockedStatic<EGL14> egl = mockStatic(EGL14.class);
             MockedStatic<GLES20> gl = mockStatic(GLES20.class)) {
            egl.when(EGL14::eglGetCurrentContext).thenReturn(otherContext);
            egl.when(EGL14::eglGetCurrentDisplay).thenReturn(mock(EGLDisplay.class));
            egl.when(() -> EGL14.eglQueryContext(any(), eq(ownerContext), anyInt(), any(),
                    anyInt())).thenReturn(true);

            ReflectionHelpers.callInstanceMethod(owner(renderer), "retireDestroyedRendererOwnerContext");
            ((AtomicBoolean) ReflectionHelpers.getField(
                    owner(renderer), "gpuFailureNeedsRendererFinish")).set(true);

            assertFalse(ReflectionHelpers.callInstanceMethod(
                    owner(renderer), "requestRendererFinishAndAwait"));
            gl.verifyNoInteractions();
            verify(surface).queueEvent(any());
        } finally {
            CountDownLatch cleaned = new CountDownLatch(1);
            renderer.onSurfaceDestroyedAsync(Runnable::run, cleaned::countDown);
            assertTrue(cleaned.await(5, TimeUnit.SECONDS));
        }
    }

    /** The renderer-finish handshake state lives in the renderer's inference owner. */
    private static Object owner(Stereo3DRenderer renderer) {
        return ReflectionHelpers.getField(renderer, "inferenceOwner");
    }

    private static Stereo3DRenderer createRenderer(ClientSbsRenderSurface surface) {
        return createRenderer(surface, 1920, 1080);
    }

    private static Stereo3DRenderer createRenderer(ClientSbsRenderSurface surface, int width, int height) {
        PreferenceConfiguration prefs = new PreferenceConfiguration();
        prefs.width = width;
        prefs.height = height;
        try (MockedStatic<ClientSbsModelAssetCache> cache = mockStatic(ClientSbsModelAssetCache.class)) {
            return new Stereo3DRenderer(surface,
                    mock(Stereo3DRenderer.OnSurfaceReadyListener.class),
                    RuntimeEnvironment.getApplication(), prefs, false);
        }
    }

    @Test public void transitionRequestsAndTeardownDoNotWaitForRendererOrInitialization()
            throws Exception {
        PreferenceConfiguration prefs = new PreferenceConfiguration();
        prefs.width = 1920;
        prefs.height = 1080;
        Stereo3DRenderer renderer;
        try (MockedStatic<ClientSbsModelAssetCache> cache = mockStatic(ClientSbsModelAssetCache.class)) {
            renderer = new Stereo3DRenderer(mock(ClientSbsRenderSurface.class),
                    mock(Stereo3DRenderer.OnSurfaceReadyListener.class),
                    RuntimeEnvironment.getApplication(), prefs, false);
        }
        ReflectionHelpers.setField(renderer, "clientSbs", true);
        Object initialization = ReflectionHelpers.getField(renderer, "surfaceLifecycleLock");
        Object draw = ReflectionHelpers.getField(renderer, "glCallbackLifecycleLock");
        Object frame = ReflectionHelpers.getField(
                ReflectionHelpers.getField(renderer, "frameSource"), "frameLock");
        Object resize = ReflectionHelpers.getField(renderer, "liveStreamResizeLock");
        CountDownLatch blocked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch cleaned = new CountDownLatch(1);
        Thread driver = new Thread(() -> {
            synchronized (initialization) {
                synchronized (draw) {
                    synchronized (frame) {
                        synchronized (resize) {
                            blocked.countDown();
                            try { assertTrue(release.await(5, TimeUnit.SECONDS)); }
                            catch (InterruptedException error) { throw new AssertionError(error); }
                        }
                    }
                }
            }
        });
        driver.start();
        try {
            assertTrue(blocked.await(3, TimeUnit.SECONDS));
            assertTrue(renderer.suspendPresentationForLiveStreamResize(1920, 1080));
            int hdr = renderer.beginHdrInputTransition(true);
            assertTrue(hdr > 0);
            renderer.cancelHdrInputTransition(hdr);
            renderer.abandonPresentation();
            renderer.onSurfaceDestroyedAsync(Runnable::run, cleaned::countDown);
            // No resource can be released while the simulated renderer/native owner is blocked.
            assertEquals(1, cleaned.getCount());
            release.countDown();
            assertTrue(cleaned.await(5, TimeUnit.SECONDS));
        } finally {
            release.countDown();
            renderer.onSurfaceDestroyedAsync(Runnable::run, () -> { });
            driver.join(3000);
        }
    }
}
