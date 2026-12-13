package com.limelight;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.*;

import android.view.KeyEvent;

import com.limelight.binding.input.ControllerHandler;
import com.limelight.binding.input.KeyboardTranslator;
import com.limelight.nvstream.NvConnection;
import com.limelight.nvstream.input.KeyboardPacket;
import com.limelight.nvstream.jni.MoonBridge;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.util.ReflectionHelpers;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35, shadows = {com.limelight.shadows.ShadowMoonBridge.class,
        com.limelight.shadows.ShadowGameManager.class})
public class GameHeldKeyboardTest {
    private static final byte RAW = MoonBridge.SS_KBE_FLAG_NON_NORMALIZED;
    private final NvConnection conn = mock(NvConnection.class);
    private final KeyboardTranslator translator = mock(KeyboardTranslator.class);
    private Game game;

    @Before public void setup() {
        game = Robolectric.buildActivity(Game.class).get();
        game.conn = conn;
        game.connected = true;
        ReflectionHelpers.setField(game, "controllerHandler", mock(ControllerHandler.class));
        ReflectionHelpers.setField(game, "keyboardTranslator", translator);
        when(translator.translate(eq(KeyEvent.KEYCODE_W), anyInt(), anyInt())).thenReturn((short) 87);
    }

    private KeyEvent key(int device, int action) {
        return new KeyEvent(1, 2, action, KeyEvent.KEYCODE_W, 0, 0, device, 17);
    }

    @Test public void focusLossReleasesOnceAndRejectsLateCallbacks() {
        assertTrue(game.handleKeyDown(key(101, KeyEvent.ACTION_DOWN)));
        game.onWindowFocusChanged(false);
        assertFalse(game.handleKeyDown(key(101, KeyEvent.ACTION_DOWN)));
        game.onWindowFocusChanged(true);
        game.handleKeyUp(key(101, KeyEvent.ACTION_UP));
        verify(conn).sendKeyboardInput((short) 87, KeyboardPacket.KEY_DOWN, (byte) 0, RAW);
        verify(conn).sendKeyboardInput((short) 87, KeyboardPacket.KEY_UP, (byte) 0, RAW);
    }

    @Test public void ungrabAndFocusLossDoNotReleaseTwice() {
        game.handleKeyDown(key(101, KeyEvent.ACTION_DOWN));
        ReflectionHelpers.callInstanceMethod(game, "setInputGrabState",
                ReflectionHelpers.ClassParameter.from(boolean.class, false));
        verify(conn).sendKeyboardInput((short) 87, KeyboardPacket.KEY_UP, (byte) 0, RAW);
        assertFalse(game.handleKeyUp(key(101, KeyEvent.ACTION_UP)));
        game.onWindowFocusChanged(false);
        verify(conn).sendKeyboardInput((short) 87, KeyboardPacket.KEY_UP, (byte) 0, RAW);
    }

    @Test public void deviceRemovalKeepsOtherOwnerAndUpUsesOriginalWireMapping() {
        game.handleKeyDown(key(101, KeyEvent.ACTION_DOWN));
        game.handleKeyDown(key(101, KeyEvent.ACTION_DOWN));
        game.handleKeyDown(key(102, KeyEvent.ACTION_DOWN));
        ReflectionHelpers.callInstanceMethod(game, "onKeyboardDeviceRemoved",
                ReflectionHelpers.ClassParameter.from(int.class, 101));
        verify(conn).sendKeyboardInput((short) 87, KeyboardPacket.KEY_DOWN, (byte) 0, RAW);
        verifyNoMoreInteractions(conn);
        when(translator.translate(anyInt(), anyInt(), anyInt())).thenReturn((short) 90);
        when(translator.hasNormalizedMapping(anyInt(), anyInt())).thenReturn(true);
        game.handleKeyUp(key(102, KeyEvent.ACTION_UP));
        verify(conn).sendKeyboardInput((short) 87, KeyboardPacket.KEY_UP, (byte) 0, RAW);
        verifyNoMoreInteractions(conn);
    }

    @Test public void remappedEscapeCanBeReleasedByUnpluggingTheOriginalKeyboard() {
        Game previous = Game.instance;
        Game.instance = game;
        try {
            KeyboardAccessibilityService service = new KeyboardAccessibilityService();
            when(translator.translate(KeyEvent.KEYCODE_ESCAPE, 1, 105)).thenReturn((short) 27);
            KeyEvent back = new KeyEvent(1, 2, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK, 0, 0, 105, 1);
            assertTrue(service.onKeyEvent(back));
            verify(conn).sendKeyboardInput((short) 27, KeyboardPacket.KEY_DOWN, (byte) 0, RAW);
            ReflectionHelpers.callInstanceMethod(game, "onKeyboardDeviceRemoved",
                    ReflectionHelpers.ClassParameter.from(int.class, 105));
            verify(conn).sendKeyboardInput((short) 27, KeyboardPacket.KEY_UP, (byte) 0, RAW);
            game.onWindowFocusChanged(false);
            assertFalse(service.onKeyEvent(back));
            verifyNoMoreInteractions(conn);
        } finally {
            Game.instance = previous;
        }
    }
}
