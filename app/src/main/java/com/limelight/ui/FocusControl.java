package com.limelight.ui;

/** Host-only matting requires an active host depth pipeline. */
final class FocusControl {
    private FocusControl() {}

    static boolean available(PresentationMode mode, boolean gameDepthReady) {
        return mode == PresentationMode.HOST_SBS_AI
                || (mode == PresentationMode.GAME_3D && gameDepthReady);
    }
}
