package com.limelight.ui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.robolectric.Shadows.shadowOf;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.os.Looper;

import androidx.xr.runtime.Session;
import androidx.xr.scenecore.SurfaceEntity;
import androidx.xr.scenecore.Texture;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.MockedStatic;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.annotation.LooperMode;

import java.io.InputStream;
import java.nio.file.Paths;
import java.util.concurrent.atomic.AtomicReference;

import kotlin.coroutines.Continuation;
import kotlin.coroutines.intrinsics.IntrinsicsKt;

/** Tests the video perimeter request independently of the headset compositor. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, shadows = com.limelight.shadows.ShadowMoonBridge.class)
@LooperMode(LooperMode.Mode.PAUSED)
public class XrVideoBlendingTest {
    @Test
    public void usesTheMaskForVerticalEdgesAndLeavesTheSideFeatherInPlace() {
        Session session = mock(Session.class);
        SurfaceEntity target = mock(SurfaceEntity.class);
        Texture mask = mock(Texture.class);
        XrVideoEdgeFade fade = new XrVideoEdgeFade();

        try (MockedStatic<Texture> textures = mockStatic(Texture.class)) {
            textures.when(() -> Texture.create(eq(session), eq(Paths.get(XrVideoEdgeFade.MASK_ASSET)),
                    null)).thenReturn(mask);
            fade.apply(session, target);
        }

        InOrder calls = inOrder(target, mask);
        verifyFeather(calls, target, 0.015f);
        calls.verify(target).isDisposed();
        verifyFeather(calls, target, 0f);
        calls.verify(target).setPrimaryAlphaMaskTexture(mask);
        fade.close();
        calls.verify(mask).close();
        verifyNoMoreInteractions(target, mask);
    }

    @Test
    public void rejectedMaskRestoresTheOriginalFadeAndReleasesTheTexture() {
        Session session = mock(Session.class);
        SurfaceEntity target = mock(SurfaceEntity.class);
        Texture mask = mock(Texture.class);
        doThrow(new IllegalStateException("mask unavailable"))
                .when(target).setPrimaryAlphaMaskTexture(mask);
        XrVideoEdgeFade fade = new XrVideoEdgeFade();

        try (MockedStatic<Texture> textures = mockStatic(Texture.class)) {
            textures.when(() -> Texture.create(eq(session), eq(Paths.get(XrVideoEdgeFade.MASK_ASSET)),
                    null)).thenReturn(mask);
            fade.apply(session, target);
        }

        InOrder calls = inOrder(target, mask);
        verifyFeather(calls, target, 0.015f);
        calls.verify(target).isDisposed();
        verifyFeather(calls, target, 0f);
        calls.verify(target).setPrimaryAlphaMaskTexture(mask);
        verifyFeather(calls, target, 0.015f);
        calls.verify(mask).close();
        fade.close();
        verifyNoMoreInteractions(target, mask);
    }

    @Test
    public void textureDeliveredAfterTeardownIsReleasedWithoutTouchingTheVideoEntity() {
        Session session = mock(Session.class);
        SurfaceEntity target = mock(SurfaceEntity.class);
        Texture mask = mock(Texture.class);
        XrVideoEdgeFade fade = new XrVideoEdgeFade();
        AtomicReference<Continuation<? super Texture>> pending = new AtomicReference<>();

        try (MockedStatic<Texture> textures = mockStatic(Texture.class)) {
            textures.when(() -> Texture.create(eq(session), eq(Paths.get(XrVideoEdgeFade.MASK_ASSET)),
                    null)).thenAnswer(invocation -> {
                        // Mockito excludes the continuation from Kotlin suspend-method matchers.
                        @SuppressWarnings("unchecked")
                        Continuation<? super Texture> continuation =
                                (Continuation<? super Texture>) invocation.getRawArguments()[2];
                        pending.set(continuation);
                        return IntrinsicsKt.getCOROUTINE_SUSPENDED();
                    });
            fade.apply(session, target);
        }
        fade.close();
        pending.get().resumeWith(mask);
        shadowOf(Looper.getMainLooper()).idle();

        InOrder calls = inOrder(target, mask);
        verifyFeather(calls, target, 0.015f);
        calls.verify(mask).close();
        verifyNoMoreInteractions(target, mask);
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void packagedMaskHasANarrowerTopFadeAndConsistentAlphaAcrossEachRow() throws Exception {
        try (InputStream stream = RuntimeEnvironment.getApplication().getAssets()
                .open(XrVideoEdgeFade.MASK_ASSET)) {
            Bitmap image = BitmapFactory.decodeStream(stream);
            int lastRow = image.getHeight() - 1;
            int nearEdge = Math.round(lastRow * 0.0025f);
            int pastTopFade = Math.round(lastRow * 0.006f);
            int pastBottomFade = Math.round(lastRow * 0.016f);

            assertEquals(0, Color.alpha(image.getPixel(0, 0)));
            assertTrue(Color.alpha(image.getPixel(0, nearEdge)) > 100);
            assertEquals(255, Color.alpha(image.getPixel(0, pastTopFade)));
            assertEquals(255, Color.alpha(image.getPixel(0, lastRow / 2)));
            assertEquals(0, Color.alpha(image.getPixel(0, lastRow)));
            assertTrue(Color.alpha(image.getPixel(0, lastRow - pastTopFade)) < 127);
            assertEquals(255, Color.alpha(image.getPixel(0, lastRow - pastBottomFade)));
            for (int row = 0; row <= lastRow; row++) {
                assertEquals(image.getPixel(0, row), image.getPixel(image.getWidth() - 1, row));
            }
            image.recycle();
        }
    }

    private static void verifyFeather(InOrder calls, SurfaceEntity target, float verticalRadius) {
        ArgumentCaptor<SurfaceEntity.EdgeFeatheringParams.RectangleFeather> feather =
                ArgumentCaptor.forClass(SurfaceEntity.EdgeFeatheringParams.RectangleFeather.class);
        calls.verify(target).setEdgeFeatheringParams(feather.capture());
        assertEquals(0.015f, feather.getValue().getLeftRight(), 0f);
        assertEquals(verticalRadius, feather.getValue().getTopBottom(), 0f);
    }
}
