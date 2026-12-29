package com.limelight.ui.xrcontrols;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.limelight.ui.PresentationMode;
import com.limelight.ui.xrcontrols.StereoDepth.End;
import com.limelight.ui.xrcontrols.StereoDepth.Limits;
import com.limelight.ui.xrcontrols.StereoDepth.Note;

import org.junit.Test;

public class StereoDepthTest {
    private static StereoDepth depth(int front, int behind) {
        return new StereoDepth(front, behind);
    }

    @Test
    public void everyScreenStartsInFrontAndAWideOneWithLess() {
        assertEquals(depth(50, 0), StereoDepth.initialFor(20));
        assertEquals(depth(50, 0), StereoDepth.initialFor(356));
        assertEquals(depth(25, 0), StereoDepth.initialFor(712));
        assertEquals(depth(6, 0), StereoDepth.initialFor(3000));
        // Nobody has told the host a width yet.
        assertEquals(depth(50, 0), StereoDepth.initialFor(0));
    }

    @Test
    public void theFarEndStopsAtTheDistanceOfTheEyes() {
        for (int width = 20; width <= 3000; width++) {
            Limits limits = new Limits(width);
            assertTrue(limits.behind * width <= 6300);
            assertTrue(limits.behind == StereoDepth.BEHIND_MAXIMUM || (limits.behind + 1) * width > 6300);
        }
        assertEquals(17, new Limits(356).behind);
        assertEquals(6f, new Limits(356).strongPercent, 1e-6f);
        // On a small screen nothing within the range is strong.
        assertTrue(Float.isNaN(new Limits(60).strongPercent));
        assertFalse(new Limits(60).isStrong(8f));
    }

    @Test
    public void bothEndsAlwaysFitAndTheMovedOneKeepsItsPlace() {
        for (int width : new int[] {60, 203, 356, 1067, 3000}) {
            Limits limits = new Limits(width);
            for (int front = -5; front <= 90; front += 5) {
                for (int behind = -5; behind <= 90; behind += 5) {
                    for (End moved : End.values()) {
                        StereoDepth shown = StereoDepth.fit(depth(front, behind), moved, limits);
                        assertTrue(shown.front >= 0 && shown.behind >= 0);
                        assertTrue(shown.behind <= limits.behind);
                        assertTrue(shown.front + shown.behind <= StereoDepth.TOTAL);
                        int wished = moved == End.FRONT ? front : behind;
                        assertEquals(Math.max(0, Math.min(limits.most(moved), wished)), shown.get(moved));
                    }
                }
            }
        }
    }

    @Test
    public void aWideScreenShowsLessOfTheFarEndAndTheDefaultGoesAlongWithIt() {
        assertEquals(depth(40, 17), StereoDepth.onScreen(depth(40, 17), 356));
        assertEquals(depth(40, 5), StereoDepth.onScreen(depth(40, 17), 1067));
        assertEquals(depth(50, 0), StereoDepth.onScreen(null, 356));
        assertEquals(depth(25, 0), StereoDepth.onScreen(null, 712));
        assertEquals(depth(50, 0), StereoDepth.onScreen(depth(50, 0), 712));
    }

    @Test
    public void onlyARealWidthCounts() {
        assertEquals(356, StereoDepth.screenCentimetres(3.561f));
        assertEquals(20, StereoDepth.screenCentimetres(.01f));
        assertEquals(3000, StereoDepth.screenCentimetres(80f));
        for (float none : new float[] {0f, -2f, Float.NaN, Float.POSITIVE_INFINITY}) {
            assertEquals(0, StereoDepth.screenCentimetres(none));
        }
    }

    @Test
    public void theHostsTwoModesHaveIt() {
        for (PresentationMode mode : PresentationMode.values()) {
            assertEquals(mode == PresentationMode.HOST_SBS_AI || mode == PresentationMode.GAME_3D,
                    StereoDepth.appliesTo(mode));
        }
    }

    @Test
    public void onlyAPairWithinTheRangeIsASavedDepth() {
        assertEquals(depth(49, 31), StereoDepth.orNull(49, 31));
        assertEquals(depth(0, 0), StereoDepth.orNull(0, 0));
        assertNull(StereoDepth.orNull(-1, -1));
        assertNull(StereoDepth.orNull(50, -1));
        assertNull(StereoDepth.orNull(0, 32));
        assertNull(StereoDepth.orNull(90, 31));
    }

    @Test
    public void oneSentenceSaysWhyARailEnds() {
        Limits usual = new Limits(356);
        assertEquals(Note.HINT, StereoDepth.noteOf(depth(50, 0), End.FRONT, usual));
        assertEquals(Note.HINT, StereoDepth.noteOf(depth(60, 0), End.FRONT, usual));
        assertEquals(Note.STRONG, StereoDepth.noteOf(depth(61, 0), End.FRONT, usual));
        assertEquals(Note.STRONG, StereoDepth.noteOf(depth(119, 0), End.FRONT, usual));
        assertEquals(Note.MOST, StereoDepth.noteOf(depth(120, 0), End.FRONT, usual));
        assertEquals(Note.GIVES_WAY, StereoDepth.noteOf(depth(115, 10), End.FRONT, usual));
        assertEquals(Note.MOST, StereoDepth.noteOf(depth(110, 10), End.FRONT, usual));
        assertEquals(Note.BEHIND_EYES, StereoDepth.noteOf(depth(50, 40), End.BEHIND, usual));
        assertEquals(Note.BEHIND_MAXIMUM, StereoDepth.noteOf(depth(40, 31), End.BEHIND, new Limits(60)));
    }

    @Test
    public void numbersHaveOneDecimalInEveryLocale() {
        java.util.Locale previous = java.util.Locale.getDefault();
        java.util.Locale.setDefault(java.util.Locale.GERMANY);
        try {
            assertEquals("5.0", StereoDepth.label(50));
            assertEquals("0.7", StereoDepth.label(7));
        } finally {
            java.util.Locale.setDefault(previous);
        }
    }
}
