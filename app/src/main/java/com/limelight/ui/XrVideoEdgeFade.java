package com.limelight.ui;

import android.annotation.SuppressLint;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

import androidx.xr.runtime.Session;
import androidx.xr.scenecore.SurfaceEntity;
import androidx.xr.scenecore.Texture;

import com.limelight.LimeLog;

import java.nio.file.Paths;

import kotlin.ResultKt;
import kotlin.coroutines.Continuation;
import kotlin.coroutines.CoroutineContext;
import kotlin.coroutines.EmptyCoroutineContext;
import kotlin.coroutines.intrinsics.IntrinsicsKt;

/** Owns the optional vertical fade texture for one SceneCore video entity. */
final class XrVideoEdgeFade {
    private static final float EDGE_RADIUS = 0.015f;
    static final String MASK_ASSET = "textures/xr_video_vertical_fade.png";

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private Texture mask;
    private boolean closed;

    void apply(Session session, SurfaceEntity target) {
        requestFallback(target);
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            return;
        }
        try {
            Object result = Texture.create(session, Paths.get(MASK_ASSET), new Continuation<Texture>() {
                @Override
                public CoroutineContext getContext() {
                    return EmptyCoroutineContext.INSTANCE;
                }

                @Override
                public void resumeWith(Object result) {
                    mainHandler.post(() -> onMaskLoaded(target, result));
                }
            });
            if (result != IntrinsicsKt.getCOROUTINE_SUSPENDED()) {
                onMaskLoaded(target, result);
            }
        } catch (Exception | LinkageError error) {
            LimeLog.warning("XR: unable to load video edge mask: " + error);
        }
    }

    /** A vertical mask allows separate top and bottom fades while SceneCore feathers the sides. */
    @SuppressLint("RestrictedApi")
    private void onMaskLoaded(SurfaceEntity target, Object result) {
        Texture loaded;
        try {
            ResultKt.throwOnFailure(result);
            loaded = (Texture) result;
        } catch (Exception | LinkageError error) {
            LimeLog.warning("XR: unable to load video edge mask: " + error);
            return;
        }
        if (closed || target.isDisposed()) {
            release(loaded);
            return;
        }
        try {
            target.setEdgeFeatheringParams(
                    new SurfaceEntity.EdgeFeatheringParams.RectangleFeather(EDGE_RADIUS, 0f));
            target.setPrimaryAlphaMaskTexture(loaded);
            mask = loaded;
        } catch (RuntimeException | LinkageError error) {
            LimeLog.warning("XR: unable to apply video edge mask: " + error);
            requestFallback(target);
            release(loaded);
        }
    }

    private static void requestFallback(SurfaceEntity target) {
        try {
            target.setEdgeFeatheringParams(new SurfaceEntity.EdgeFeatheringParams.RectangleFeather(
                    EDGE_RADIUS, EDGE_RADIUS));
        } catch (RuntimeException | LinkageError error) {
            LimeLog.warning("XR: video edge feathering request failed: " + error);
        }
    }

    /** Called after the video entity is disposed. Pending results release themselves. */
    void close() {
        closed = true;
        if (mask != null) {
            release(mask);
            mask = null;
        }
    }

    private static void release(Texture texture) {
        try {
            texture.close();
        } catch (RuntimeException | LinkageError error) {
            LimeLog.warning("XR: unable to release video edge mask: " + error);
        }
    }
}
