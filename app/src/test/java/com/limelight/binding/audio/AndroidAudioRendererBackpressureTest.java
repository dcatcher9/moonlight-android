package com.limelight.binding.audio;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import android.content.Context;
import android.media.AudioManager;
import android.media.AudioTrack;
import androidx.test.core.app.ApplicationProvider;
import com.limelight.LimeLog;
import com.limelight.nvstream.jni.MoonBridge;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.annotation.Resetter;
import org.robolectric.shadows.ShadowSystemClock;
import org.robolectric.util.ReflectionHelpers;

/** Exercises cancellation through the actual renderer and its AudioTrack writer. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33, shadows = {
        AndroidAudioRendererBackpressureTest.PendingAudioShadow.class,
        com.limelight.shadows.ShadowGameManager.class,
})
public final class AndroidAudioRendererBackpressureTest {
    @Implements(value = MoonBridge.class, isInAndroidSdk = false)
    public static class PendingAudioShadow {
        static int pendingMs;

        @Implementation
        protected static void __staticInitializer__() {}

        @Implementation
        public static int getPendingAudioDuration() {
            return pendingMs;
        }

        @Resetter
        public static void reset() {
            pendingMs = 0;
        }
    }

    private AndroidAudioRenderer renderer(AudioTrack track) {
        Context context = ApplicationProvider.getApplicationContext();
        AndroidAudioRenderer renderer = new AndroidAudioRenderer(context, 0);
        ReflectionHelpers.setField(renderer, "track", track);
        ReflectionHelpers.setField(renderer, "started", true);
        ReflectionHelpers.setField(renderer, "hasAudioFocus", true);
        ReflectionHelpers.setField(renderer, "trackPlaying", true);
        ReflectionHelpers.setField(renderer, "selectedChannelCount", 2);
        ReflectionHelpers.setField(renderer, "selectedSampleRate", 48_000);
        ReflectionHelpers.setField(renderer, "audioProcessor", new Pcm16AudioProcessor(0));
        ReflectionHelpers.setField(renderer, "backlogPolicy", new AudioBacklogPolicy(10));
        return renderer;
    }

    private static void play(AndroidAudioRenderer renderer, short[] pcm, int pendingMs) {
        PendingAudioShadow.pendingMs = pendingMs;
        renderer.playDecodedAudio(pcm, pcm.length);
    }

    @Test
    public void shortSkipJoinsEachChannelWithoutDippingContinuousAudioOrChangingOtherSamples() {
        for (int channels : new int[] {2, 4, 6, 8}) {
            AudioTrack track = mock(AudioTrack.class);
            AndroidAudioRenderer renderer = renderer(track);
            ReflectionHelpers.setField(renderer, "selectedChannelCount", channels);
            int count = 240 * channels;
            when(track.write(any(short[].class), anyInt(), anyInt(), anyInt())).thenReturn(count);
            // Reuse the same backing array just like the JNI decoder.
            short[] pcm = new short[count + channels];
            for (int c = 0; c < channels; c++) {
                pcm[count - channels + c] = (short) (1000 + c);
            }
            short[] original = pcm.clone();
            renderer.playDecodedAudio(pcm, count);
            assertArrayEquals(original, pcm);
            Arrays.fill(pcm, (short) 31000);
            for (int pending = 40; pending > 10; pending -= 5) {
                PendingAudioShadow.pendingMs = pending;
                renderer.playDecodedAudio(pcm, count);
            }
            for (int i = 0; i < count; i++) {
                int c = i % channels;
                pcm[i] = (short) (1000 + c + (c == 0 ? 0 : (c % 2 == 0 ? 9500 : -9500)));
            }
            PendingAudioShadow.pendingMs = 10;
            renderer.playDecodedAudio(pcm, count);
            for (int i = 0; i < count; i++) {
                int c = i % channels;
                int step = c == 0 ? 0 : (c % 2 == 0 ? 100 : -100);
                assertEquals(1000 + c + Math.min(95, i / channels) * step, pcm[i]);
            }
            for (int i = count; i < pcm.length; i++) {
                assertEquals(31000, pcm[i]);
            }
            renderer.playDecodedAudio(original, count);
            assertEquals(0, original[0]);
            verify(track, times(3)).write(any(short[].class), anyInt(), anyInt(), anyInt());
            PendingAudioShadow.pendingMs = 0;
        }
    }

    @Test
    public void longDiscardOrLongDeliveryGapRampsFromSilence() {
        for (boolean delay : new boolean[] {false, true}) {
            AudioTrack track = mock(AudioTrack.class);
            AndroidAudioRenderer renderer = renderer(track);
            ReflectionHelpers.setField(renderer, "backlogPolicy", new AudioBacklogPolicy(107));
            when(track.write(any(short[].class), anyInt(), anyInt(), anyInt())).thenReturn(480);
            short[] pcm = new short[480];
            Arrays.fill(pcm, (short) 6000);
            play(renderer, pcm, 0);
            if (delay) {
                ShadowSystemClock.advanceBy(Duration.ofMillis(80));
            }
            // Either a 95 ms burst or only 20 ms dropped after a long delivery gap.
            for (int pending = delay ? 40 : 115; pending > 20; pending -= 5) {
                play(renderer, pcm, pending);
            }
            Arrays.fill(pcm, (short) -9500);
            play(renderer, pcm, 20);
            for (int i = 0; i < pcm.length; i++) {
                assertEquals(-100 * Math.min(95, i / 2), pcm[i]);
            }
            verify(track, times(2)).write(any(short[].class), anyInt(), anyInt(), anyInt());
        }
    }

    @Test
    public void interruptedRampsUseOnlyAcceptedOutputAndRetriesDoNotRepeatGainOrRamp() {
        AudioTrack track = mock(AudioTrack.class);
        AndroidAudioRenderer renderer = renderer(track);
        ReflectionHelpers.setField(renderer, "audioProcessor", new Pcm16AudioProcessor(6));
        int[] calls = {0};
        when(track.write(any(short[].class), anyInt(), anyInt(), anyInt())).thenAnswer(call -> {
            switch (++calls[0]) {
                case 2:
                    PendingAudioShadow.pendingMs = 40;
                    return 0;
                case 3:
                    PendingAudioShadow.pendingMs = 40;
                    return 96; // Only 48 stereo frames from the first ramp were accepted.
                case 4:
                    return 32;
                case 5:
                    assertEquals(32, (int) call.getArgument(1));
                    break;
            }
            return (int) call.getArgument(2);
        });
        short[] pcm = new short[480];
        Arrays.fill(pcm, (short) 1000);
        play(renderer, pcm, 0);
        int last = Math.round(1000f * (float) Math.pow(10, 0.3));
        assertEquals(last, pcm[479]);
        play(renderer, pcm, 40);
        Arrays.fill(pcm, (short) -5000);
        play(renderer, pcm, 10); // No progress. No sample from this array may become the anchor.
        Arrays.fill(pcm, (short) 5000);
        play(renderer, pcm, 10);
        assertEquals(last, pcm[0]);
        int partialEnd = pcm[95];
        assertTrue(partialEnd > last && partialEnd < pcm[479]);
        Arrays.fill(pcm, (short) 2000);
        play(renderer, pcm, 10);
        assertEquals(5, calls[0]);
        assertEquals(partialEnd, pcm[0]);
        int target = Math.round(2000f * (float) Math.pow(10, 0.3));
        assertEquals(Math.round(partialEnd + (target - partialEnd) * 16f / 95), pcm[32]);
        assertEquals(target, pcm[479]);
    }

    @Test
    public void focusFlushInvalidatesBothQueuedRampAndLastAcceptedFrame() {
        AudioTrack track = mock(AudioTrack.class);
        AndroidAudioRenderer renderer = renderer(track);
        when(track.write(any(short[].class), anyInt(), anyInt(), anyInt())).thenReturn(480);
        AudioManager.OnAudioFocusChangeListener focus =
                ReflectionHelpers.getField(renderer, "audioFocusChangeListener");
        short[] pcm = new short[480];
        Arrays.fill(pcm, (short) 6000);
        play(renderer, pcm, 0);
        play(renderer, pcm, 40);
        focus.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT);
        focus.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN);
        Arrays.fill(pcm, (short) -7000);
        play(renderer, pcm, 0);
        assertEquals(-7000, pcm[0]);
        focus.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT);
        focus.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN);
        play(renderer, pcm, 40);
        play(renderer, pcm, 10);
        assertEquals(0, pcm[0]);
        assertEquals(-7000, pcm[479]);
    }

    private void assertMidWriteOverloadDrainsToRecoveryTarget(int firstWriteShorts) {
        AudioTrack track = mock(AudioTrack.class);
        AndroidAudioRenderer renderer = renderer(track);
        int[] writes = {0};
        when(track.write(any(short[].class), anyInt(), anyInt(), anyInt())).thenAnswer(call -> {
            assertEquals(AudioTrack.WRITE_NON_BLOCKING, (int) call.getArgument(3));
            assertEquals(0, (int) call.getArgument(1));
            assertEquals(480, (int) call.getArgument(2));
            if (++writes[0] == 1) {
                // One 5 ms packet arrives after admission, during the nonblocking write.
                PendingAudioShadow.pendingMs = 40;
                return firstWriteShorts;
            }
            assertEquals(10, PendingAudioShadow.pendingMs);
            return 480;
        });

        // Each callback contains 5 ms of 48 kHz stereo PCM. Native pending duration excludes
        // the packet already dequeued for this callback, so the next callback observes 35 ms.
        PendingAudioShadow.pendingMs = 35;
        renderer.playDecodedAudio(new short[480], 480);
        assertEquals(1, writes[0]);
        for (int pendingMs = 35; pendingMs > 10; pendingMs -= 5) {
            PendingAudioShadow.pendingMs = pendingMs;
            renderer.playDecodedAudio(new short[480], 480);
            assertEquals("Recovery must continue at " + pendingMs + " ms", 1, writes[0]);
        }

        PendingAudioShadow.pendingMs = 10;
        renderer.playDecodedAudio(new short[480], 480);
        assertEquals(2, writes[0]);
    }

    @Test
    public void overloadDuringPartialWriteDrainsBeforeResuming() {
        assertMidWriteOverloadDrainsToRecoveryTarget(96); // 1 ms accepted before overload.
    }

    @Test
    public void overloadDuringZeroWriteRetryDrainsBeforeResuming() {
        assertMidWriteOverloadDrainsToRecoveryTarget(0);
    }

    private void assertRecoveryWaitsForCompletedWrite(int interruptedWriteShorts) {
        AudioTrack track = mock(AudioTrack.class);
        AndroidAudioRenderer renderer = renderer(track);
        int[] writes = {0};
        when(track.write(any(short[].class), anyInt(), anyInt(), anyInt())).thenAnswer(call -> {
            if (++writes[0] == 1) {
                // The queue briefly reaches the recovery target, but the next write cannot
                // complete before more queued audio forces another discard.
                PendingAudioShadow.pendingMs = 40;
                return interruptedWriteShorts;
            }
            return (int) call.getArgument(2);
        });

        List<String> recoveries = new ArrayList<>();
        Handler handler = new Handler() {
            @Override public void publish(LogRecord record) {
                if (record.getMessage().startsWith("Audio backlog recovered")) {
                    recoveries.add(record.getMessage());
                }
            }
            @Override public void flush() {}
            @Override public void close() {}
        };
        Logger logger = Logger.getLogger(LimeLog.class.getName());
        logger.addHandler(handler);
        try {
            PendingAudioShadow.pendingMs = 40;
            renderer.playDecodedAudio(new short[480], 480);
            verifyNoInteractions(track);

            PendingAudioShadow.pendingMs = 10;
            renderer.playDecodedAudio(new short[480], 480);
            assertEquals(1, writes[0]);
            assertTrue("A low native queue alone does not establish completed PCM submission",
                    recoveries.isEmpty());

            PendingAudioShadow.pendingMs = 10;
            renderer.playDecodedAudio(new short[480], 480);
            assertEquals(2, writes[0]);
            assertEquals(1, recoveries.size());
            int expectedDroppedMs = 5 + (480 - interruptedWriteShorts) * 1000 / 96_000;
            assertTrue("The recovery must retain drops from both unfinished callbacks",
                    recoveries.get(0).contains("2 blocks (~" + expectedDroppedMs + " ms)"));
            assertTrue(recoveries.get(0).contains(interruptedWriteShorts > 0
                    ? "pcm_join=previous" : "pcm_join=silence"));
        } finally {
            logger.removeHandler(handler);
        }
    }

    @Test
    public void zeroWriteDoesNotPrematurelyReportRecoveryAndResetDropTotals() {
        assertRecoveryWaitsForCompletedWrite(0);
    }

    @Test
    public void interruptedPartialWritePreservesDropsUntilACompleteWrite() {
        assertRecoveryWaitsForCompletedWrite(96);
    }

    @Test
    public void stopDuringPartialWriteDoesNotRetryPausedTrack() {
        AudioTrack track = mock(AudioTrack.class);
        AndroidAudioRenderer renderer = renderer(track);
        when(track.write(any(short[].class), anyInt(), anyInt(), anyInt())).thenAnswer(call -> {
            assertEquals(AudioTrack.WRITE_NON_BLOCKING, (int) call.getArgument(3));
            renderer.stop();
            return 2;
        });
        renderer.playDecodedAudio(new short[8], 8);
        verify(track, times(1)).write(any(short[].class), anyInt(), anyInt(), anyInt());
        verify(track).pause();
        verify(track).flush();
    }

    @Test
    public void focusLossDuringPartialWriteDoesNotRetryPausedTrack() {
        AudioTrack track = mock(AudioTrack.class);
        AndroidAudioRenderer renderer = renderer(track);
        AudioManager.OnAudioFocusChangeListener focus =
                ReflectionHelpers.getField(renderer, "audioFocusChangeListener");
        when(track.write(any(short[].class), anyInt(), anyInt(), anyInt())).thenAnswer(call -> {
            focus.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT);
            return 2;
        });
        renderer.playDecodedAudio(new short[8], 8);
        verify(track, times(1)).write(any(short[].class), anyInt(), anyInt(), anyInt());
        verify(track).pause();
    }

    @Test
    public void transientFocusLossAndGainCannotResumeThePreFlushPacket() {
        AudioTrack track = mock(AudioTrack.class);
        AndroidAudioRenderer renderer = renderer(track);
        AudioManager.OnAudioFocusChangeListener focus =
                ReflectionHelpers.getField(renderer, "audioFocusChangeListener");
        when(track.write(any(short[].class), anyInt(), anyInt(), anyInt())).thenAnswer(call -> {
            focus.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT);
            focus.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN);
            return 2;
        });
        renderer.playDecodedAudio(new short[8], 8);
        verify(track, times(1)).write(any(short[].class), anyInt(), anyInt(), anyInt());
        verify(track).flush();
        verify(track, never()).play();
    }

    @Test
    public void stopAndRestartCannotResumeThePreFlushPacket() {
        AudioTrack track = mock(AudioTrack.class);
        AndroidAudioRenderer renderer = renderer(track);
        when(track.write(any(short[].class), anyInt(), anyInt(), anyInt())).thenAnswer(call -> {
            renderer.stop();
            renderer.start();
            return 2;
        });
        renderer.playDecodedAudio(new short[8], 8);
        verify(track, times(1)).write(any(short[].class), anyInt(), anyInt(), anyInt());
        verify(track).flush();
    }

    @Test
    public void missingChannelConfigurationNeverDividesOrWrites() {
        AudioTrack track = mock(AudioTrack.class);
        AndroidAudioRenderer renderer = renderer(track);
        ReflectionHelpers.setField(renderer, "selectedChannelCount", 0);
        renderer.playDecodedAudio(new short[8], 8);
        verifyNoInteractions(track);
    }

    @Test
    public void replacementNeverReceivesRemainderFromOldTrack() {
        AudioTrack oldTrack = mock(AudioTrack.class);
        AudioTrack replacement = mock(AudioTrack.class);
        AndroidAudioRenderer renderer = renderer(oldTrack);
        when(oldTrack.write(any(short[].class), anyInt(), anyInt(), anyInt())).thenAnswer(call -> {
            ReflectionHelpers.setField(renderer, "track", replacement);
            return 2;
        });
        renderer.playDecodedAudio(new short[8], 8);
        verify(oldTrack, times(1)).write(any(short[].class), anyInt(), anyInt(), anyInt());
        verifyNoInteractions(replacement);
    }

    @Test
    public void malformedLengthSubmitsOnlyCompleteStereoFrames() {
        AudioTrack track = mock(AudioTrack.class);
        AndroidAudioRenderer renderer = renderer(track);
        when(track.write(any(short[].class), anyInt(), anyInt(), anyInt())).thenAnswer(call -> {
            assertEquals(6, (int) call.getArgument(2));
            assertEquals(AudioTrack.WRITE_NON_BLOCKING, (int) call.getArgument(3));
            return 6;
        });
        renderer.playDecodedAudio(new short[9], 7);
        verify(track, times(1)).write(any(short[].class), anyInt(), anyInt(), anyInt());
    }
}
