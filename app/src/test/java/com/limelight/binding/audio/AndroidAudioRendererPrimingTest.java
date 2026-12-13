package com.limelight.binding.audio;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotSame;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.AudioFormat;
import android.media.AudioTrack;

import androidx.test.core.app.ApplicationProvider;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.InOrder;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowSystemClock;
import org.robolectric.util.ReflectionHelpers;
import org.robolectric.util.ReflectionHelpers.ClassParameter;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33, shadows = {
        AndroidAudioRendererBackpressureTest.PendingAudioShadow.class,
        com.limelight.shadows.ShadowGameManager.class,
})
public final class AndroidAudioRendererPrimingTest {
    private AndroidAudioRenderer renderer(AudioTrack track, int actualFrames, int startFrames) {
        return configure(new AndroidAudioRenderer(ApplicationProvider.getApplicationContext(), 0),
                track, actualFrames, startFrames);
    }

    private AndroidAudioRenderer configure(AndroidAudioRenderer renderer, AudioTrack track,
                                           int actualFrames, int startFrames) {
        Context context = ApplicationProvider.getApplicationContext();
        AudioManager manager = (AudioManager)context.getSystemService(Context.AUDIO_SERVICE);
        Shadows.shadowOf(manager).setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_GRANTED);
        AndroidAudioRendererBackpressureTest.PendingAudioShadow.pendingMs = 0;
        ReflectionHelpers.setField(renderer, "track", track);
        ReflectionHelpers.setField(renderer, "selectedChannelConfig", AudioFormat.CHANNEL_OUT_STEREO);
        ReflectionHelpers.setField(renderer, "selectedChannelCount", 2);
        ReflectionHelpers.setField(renderer, "selectedSampleRate", 48_000);
        ReflectionHelpers.setField(renderer, "selectedBufferSize", 1920);
        ReflectionHelpers.setField(renderer, "pcmBytesPerFrame", 960);
        ReflectionHelpers.setField(renderer, "audioProcessor", new Pcm16AudioProcessor(0));
        ReflectionHelpers.setField(renderer, "backlogPolicy", new AudioBacklogPolicy(10));
        when(track.getBufferSizeInFrames()).thenReturn(actualFrames);
        when(track.getStartThresholdInFrames()).thenReturn(startFrames);
        ReflectionHelpers.callInstanceMethod(renderer, "preparePlaybackLocked",
                ClassParameter.from(AudioTrack.class, track));
        when(track.write(any(short[].class), anyInt(), anyInt(), anyInt()))
                .thenAnswer(call -> (int)call.getArgument(2));
        clearInvocations(track);
        return renderer;
    }

    @Test
    public void focusGainAndNativeResyncDoNotStartAnEmptyTrack() {
        AudioTrack track = mock(AudioTrack.class);
        AndroidAudioRenderer renderer = renderer(track, 480, 480);
        renderer.start();
        verify(track, never()).play();
        // No PCM arrives during the native 500 ms resync. The first 5 ms block is still below
        // the existing 10 ms threshold; the second starts playback without enlarging the buffer.
        renderer.playDecodedAudio(new short[480], 480);
        verify(track, never()).play();
        renderer.playDecodedAudio(new short[480], 480);
        InOrder order = inOrder(track);
        order.verify(track, times(2)).write(any(short[].class), anyInt(), anyInt(), anyInt());
        order.verify(track).play();
        renderer.playDecodedAudio(new short[480], 480);
        verify(track, times(1)).play();
    }

    @Test
    public void actualDeviceThresholdControlsPrimingRatherThanRequestedByteCount() {
        AudioTrack track = mock(AudioTrack.class);
        AndroidAudioRenderer renderer = renderer(track, 960, 720);
        renderer.start();
        renderer.playDecodedAudio(new short[480], 480);
        renderer.playDecodedAudio(new short[480], 480);
        verify(track, never()).play();
        renderer.playDecodedAudio(new short[480], 480);
        verify(track).play();
        assertEquals(1440, (int)ReflectionHelpers.getField(renderer, "startThresholdShortCount"));
    }

    @Test
    public void shortTransferStartsAFullRouteBufferWithoutWaitingForAnObsoleteThreshold() {
        AudioTrack track = mock(AudioTrack.class);
        AndroidAudioRenderer renderer = renderer(track, 960, 960);
        when(track.write(any(short[].class), anyInt(), anyInt(), anyInt()))
                .thenReturn(480, 0, 480);
        renderer.start();
        renderer.playDecodedAudio(new short[480], 480);
        verify(track, never()).play();
        renderer.playDecodedAudio(new short[480], 480);
        verify(track).play();
        verify(track, times(3)).write(any(short[].class), anyInt(), anyInt(), anyInt());
    }

    @Test
    public void focusLossDiscardsPartialPrimingAndRegainWaitsForFreshPcm() {
        AudioTrack track = mock(AudioTrack.class);
        AndroidAudioRenderer renderer = renderer(track, 480, 480);
        AudioManager.OnAudioFocusChangeListener focus = ReflectionHelpers.getField(
                renderer, "audioFocusChangeListener");
        renderer.start();
        renderer.playDecodedAudio(new short[480], 480);
        focus.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT);
        focus.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN);
        verify(track).flush();
        renderer.playDecodedAudio(new short[480], 480);
        verify(track, never()).play();
        renderer.playDecodedAudio(new short[480], 480);
        verify(track).play();
    }

    @Test
    public void stopDuringThresholdWriteCannotRestartTheFlushedTrack() {
        AudioTrack track = mock(AudioTrack.class);
        AndroidAudioRenderer renderer = renderer(track, 240, 240);
        when(track.write(any(short[].class), anyInt(), anyInt(), anyInt())).thenAnswer(call -> {
            renderer.stop();
            return (int)call.getArgument(2);
        });
        renderer.start();
        renderer.playDecodedAudio(new short[480], 480);
        verify(track, never()).play();
        assertFalse((boolean)ReflectionHelpers.getField(renderer, "trackPlaying"));
    }

    @Test
    public void backlogDropsCannotPrimeOrStartTheTrack() {
        AudioTrack track = mock(AudioTrack.class);
        AndroidAudioRenderer renderer = renderer(track, 240, 240);
        renderer.start();
        AndroidAudioRendererBackpressureTest.PendingAudioShadow.pendingMs = 40;
        renderer.playDecodedAudio(new short[480], 480);
        verify(track, never()).write(any(short[].class), anyInt(), anyInt(), anyInt());
        verify(track, never()).play();
        assertEquals(0, (int)ReflectionHelpers.getField(renderer, "primedShortCount"));
    }

    @Test
    public void routeOutageBacksOffThenReprimesOnlyAfterFocusReturns() {
        AudioTrack old = mock(AudioTrack.class);
        AudioTrack replacement = mock(AudioTrack.class);
        when(replacement.getState()).thenReturn(AudioTrack.STATE_INITIALIZED);
        when(replacement.getBufferSizeInFrames()).thenReturn(480);
        when(replacement.write(any(short[].class), anyInt(), anyInt(), anyInt())).thenReturn(480);
        int[] attempts = {0};
        boolean[] available = {false};
        AndroidAudioRenderer renderer = configure(new AndroidAudioRenderer(
                ApplicationProvider.getApplicationContext(), 0) {
            @Override AudioTrack createAudioTrack(int mask, int rate, int bytes, boolean fast) {
                attempts[0]++;
                if (!available[0] || fast) throw new IllegalStateException("route down");
                return replacement;
            }
        }, old, 480, 480);
        when(old.write(any(short[].class), anyInt(), anyInt(), anyInt()))
                .thenReturn(AudioTrack.ERROR_DEAD_OBJECT);
        AudioManager.OnAudioFocusChangeListener focus = ReflectionHelpers.getField(
                renderer, "audioFocusChangeListener");
        renderer.start();
        short[] pcm = new short[480];
        renderer.playDecodedAudio(pcm, pcm.length);
        verify(old).release();
        int initial = attempts[0];
        org.junit.Assert.assertTrue(initial > 0);
        ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(99));
        for (int i = 0; i < 50; i++) renderer.playDecodedAudio(pcm, pcm.length);
        assertEquals(initial, attempts[0]);
        ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(1));
        renderer.playDecodedAudio(pcm, pcm.length);
        assertEquals(initial * 2, attempts[0]);
        available[0] = true;
        ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(199));
        renderer.playDecodedAudio(pcm, pcm.length);
        focus.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT);
        ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(50));
        renderer.playDecodedAudio(pcm, pcm.length);
        assertEquals(initial * 2, attempts[0]);
        focus.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN);
        renderer.playDecodedAudio(pcm, pcm.length);
        verify(replacement, never()).write(any(short[].class), anyInt(), anyInt(), anyInt());
        renderer.playDecodedAudio(pcm, pcm.length);
        verify(replacement, never()).play();
        renderer.playDecodedAudio(pcm, pcm.length);
        verify(replacement).play();
        renderer.cleanup();
    }

    @Test
    public void stopDuringRecoveryReleasesCandidateAndCancelsRetries() {
        AudioTrack old = mock(AudioTrack.class);
        AudioTrack replacement = mock(AudioTrack.class);
        when(replacement.getState()).thenReturn(AudioTrack.STATE_INITIALIZED);
        AndroidAudioRenderer renderer = configure(new AndroidAudioRenderer(
                ApplicationProvider.getApplicationContext(), 0) {
            @Override AudioTrack createAudioTrack(int mask, int rate, int bytes, boolean fast) {
                stop();
                return replacement;
            }
        }, old, 480, 480);
        when(old.write(any(short[].class), anyInt(), anyInt(), anyInt()))
                .thenReturn(AudioTrack.ERROR_DEAD_OBJECT);
        renderer.start();
        renderer.playDecodedAudio(new short[480], 480);
        ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(5));
        renderer.playDecodedAudio(new short[480], 480);
        renderer.cleanup();
        verify(replacement).release();
        verify(replacement, never()).play();
        org.junit.Assert.assertNull(ReflectionHelpers.getField(renderer, "track"));
    }

    @Test
    public void deadRouteCannotCarryItsPendingRampIntoReplacement() {
        AudioTrack old = mock(AudioTrack.class);
        AudioTrack replacement = mock(AudioTrack.class);
        when(replacement.getState()).thenReturn(AudioTrack.STATE_INITIALIZED);
        when(replacement.getBufferSizeInFrames()).thenReturn(480);
        when(replacement.write(any(short[].class), anyInt(), anyInt(), anyInt())).thenReturn(480);
        AndroidAudioRenderer renderer = configure(new AndroidAudioRenderer(
                ApplicationProvider.getApplicationContext(), 0) {
            @Override AudioTrack createAudioTrack(int mask, int rate, int bytes, boolean fast) {
                return replacement;
            }
        }, old, 480, 480);
        when(old.write(any(short[].class), anyInt(), anyInt(), anyInt()))
                .thenReturn(480, AudioTrack.ERROR_DEAD_OBJECT);
        renderer.start();
        short[] pcm = new short[480];
        java.util.Arrays.fill(pcm, (short) 7000);
        renderer.playDecodedAudio(pcm, pcm.length);
        AndroidAudioRendererBackpressureTest.PendingAudioShadow.pendingMs = 40;
        renderer.playDecodedAudio(pcm, pcm.length);
        AndroidAudioRendererBackpressureTest.PendingAudioShadow.pendingMs = 10;
        renderer.playDecodedAudio(pcm, pcm.length);
        verify(old).release();
        java.util.Arrays.fill(pcm, (short) -9000);
        renderer.playDecodedAudio(pcm, pcm.length);
        verify(replacement).write(any(short[].class), anyInt(), anyInt(), anyInt());
        assertEquals(-9000, pcm[0]);
        renderer.cleanup();
    }

    @Test
    public void deadTrackReplacementWaitsForItsOwnFreshPriming() {
        AudioTrack oldTrack = mock(AudioTrack.class);
        AndroidAudioRenderer renderer = renderer(oldTrack, 480, 480);
        renderer.start();
        renderer.playDecodedAudio(new short[480], 480);
        when(oldTrack.write(any(short[].class), anyInt(), anyInt(), anyInt()))
                .thenReturn(AudioTrack.ERROR_DEAD_OBJECT);
        renderer.playDecodedAudio(new short[480], 480);

        AudioTrack replacement = ReflectionHelpers.getField(renderer, "track");
        assertNotSame(oldTrack, replacement);
        assertEquals(AudioAttributes.SPATIALIZATION_BEHAVIOR_AUTO,
                replacement.getAudioAttributes().getSpatializationBehavior());
        assertEquals(AudioAttributes.USAGE_GAME, replacement.getAudioAttributes().getUsage());
        assertEquals(AudioAttributes.CONTENT_TYPE_MOVIE,
                replacement.getAudioAttributes().getContentType());
        verify(oldTrack).release();
        assertEquals(AudioTrack.PLAYSTATE_STOPPED, replacement.getPlayState());
        assertEquals(0, (int)ReflectionHelpers.getField(renderer, "primedShortCount"));
        assertFalse((boolean)ReflectionHelpers.getField(renderer, "trackPlaying"));
        // Fresh PCM threshold behavior is covered above using deterministic mocked writes.
        // Robolectric's real paused AudioTrack does not implement the device write queue.
        renderer.cleanup();
    }
}
