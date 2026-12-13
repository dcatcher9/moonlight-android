package com.limelight;

import android.view.KeyEvent;

import com.limelight.nvstream.NvConnection;
import com.limelight.nvstream.input.KeyboardPacket;

import java.util.ArrayList;

/** Main-thread record of physical presses. Sunshine identifies a key by its VK and flags. */
final class HeldKeyboardKeys {
    private static final class Press {
        final int device, scan, code;
        final short vk;
        final byte flags;

        Press(KeyEvent event, short vk, byte flags) {
            device = event.getDeviceId();
            scan = event.getScanCode();
            code = event.getKeyCode();
            this.vk = vk;
            this.flags = flags;
        }

        boolean matches(KeyEvent event) {
            return device == event.getDeviceId() &&
                    (scan != 0 && event.getScanCode() != 0 ?
                            scan == event.getScanCode() : code == event.getKeyCode());
        }
    }

    private final ArrayList<Press> held = new ArrayList<>();

    private boolean containsWireKey(short vk, byte flags) {
        for (Press press : held) {
            if (press.vk == vk && press.flags == flags) return true;
        }
        return false;
    }

    void press(NvConnection connection, KeyEvent event, short vk, byte modifiers, byte flags) {
        for (Press press : held) {
            if (press.matches(event)) return;
        }
        if (!containsWireKey(vk, flags)) {
            connection.sendKeyboardInput(vk, KeyboardPacket.KEY_DOWN, modifiers, flags);
        }
        held.add(new Press(event, vk, flags));
    }

    boolean release(NvConnection connection, KeyEvent event, byte modifiers) {
        for (int i = held.size() - 1; i >= 0; i--) {
            if (held.get(i).matches(event)) {
                releaseAt(connection, i, modifiers);
                return true;
            }
        }
        return false;
    }

    boolean releaseDevice(NvConnection connection, int device) {
        int before = held.size();
        for (int i = before - 1; i >= 0; i--) {
            if (held.get(i).device == device) releaseAt(connection, i, (byte) 0);
        }
        return held.size() != before;
    }

    void releaseAll(NvConnection connection) {
        while (!held.isEmpty()) releaseAt(connection, held.size() - 1, (byte) 0);
    }

    private void releaseAt(NvConnection connection, int index, byte modifiers) {
        Press press = held.remove(index);
        if (!containsWireKey(press.vk, press.flags)) {
            connection.sendKeyboardInput(press.vk, KeyboardPacket.KEY_UP, modifiers, press.flags);
        }
    }
}
