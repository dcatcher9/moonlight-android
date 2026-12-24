package com.limelight.ui;

import static org.junit.Assert.assertEquals;
import org.junit.Test;

public class FocusControlTest {
    @Test public void onlyHostDepthRoutesCanEnableFocus() {
        for (PresentationMode mode : PresentationMode.values()) {
            assertEquals(mode == PresentationMode.HOST_SBS_AI,
                    FocusControl.available(mode, false));
            assertEquals(mode == PresentationMode.HOST_SBS_AI || mode == PresentationMode.GAME_3D,
                    FocusControl.available(mode, true));
        }
    }
}
