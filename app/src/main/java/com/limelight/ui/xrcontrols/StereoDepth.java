package com.limelight.ui.xrcontrols;

import com.limelight.ui.PresentationMode;

/**
 * The 3D depth of Host AI 3D or Game 3D, and the rules both have: what two wished numbers give on
 * a screen, which place explains itself with which sentence, and what a screen starts with.
 *
 * <p>Both numbers are the distance between the left and the right picture in tenths of a percent
 * of the picture's width. <em>In front</em> is how far the nearest things of a scene come out of
 * the screen, <em>behind</em> how far its background lies behind it; 0 and 0 is the flat picture.
 * The host has the same limits ({@code stereo_depth.h}) and its web page the same rules
 * ({@code stereo-depth.js}).</p>
 *
 * <p>Immutable values and pure functions; safe from any thread.</p>
 */
public final class StereoDepth {
    /** The two ends of a scene, from left to right in the drawing. */
    public enum End {
        BEHIND, FRONT;

        End other() {
            return this == FRONT ? BEHIND : FRONT;
        }
    }

    /** The one sentence under the numbers: why a rail ends here, or what to do. */
    public enum Note {
        HINT, STRONG, MOST, GIVES_WAY, BEHIND_EYES, BEHIND_MAXIMUM
    }

    /**
     * In front alone, and both ends together, as far as a depth is saved. On a screen of the
     * reference width the nearest things then stand at an eighth of its distance; closer than that
     * no eyes follow. A connected host may end before it ({@link Limits#total}).
     */
    public static final int TOTAL = 120;
    public static final int BEHIND_MAXIMUM = 31;
    /** Up to this width a scene starts with 5.0 % in front of the screen. */
    public static final int REFERENCE_WIDTH_CENTIMETRES = 356;
    /** Per-mode keys in the session settings store; without them a mode has the default. */
    public static final String FRONT_KEY = "xr_depth_front";
    public static final String BEHIND_KEY = "xr_depth_behind";

    public final int front;
    public final int behind;

    public StereoDepth(int front, int behind) {
        this.front = front;
        this.behind = behind;
    }

    /** The two modes whose depth the host makes. */
    public static boolean appliesTo(PresentationMode mode) {
        return mode == PresentationMode.HOST_SBS_AI || mode == PresentationMode.GAME_3D;
    }

    /** The depth of two saved numbers, or null where they are none. */
    public static StereoDepth orNull(int front, int behind) {
        return front < 0 || behind < 0 || behind > BEHIND_MAXIMUM || front + behind > TOTAL
                ? null : new StereoDepth(front, behind);
    }

    public int get(End end) {
        return end == End.FRONT ? front : behind;
    }

    StereoDepth with(End end, int tenths) {
        return end == End.FRONT ? new StereoDepth(tenths, behind) : new StereoDepth(front, tenths);
    }

    /** One decimal in every locale, for example {@code 5.0}. */
    public static String label(int tenths) {
        return tenths / 10 + "." + tenths % 10;
    }

    /** What a screen starts with. A wider screen needs a smaller share of its width. */
    public static StereoDepth initialFor(int widthCentimetres) {
        return new StereoDepth(widthCentimetres <= REFERENCE_WIDTH_CENTIMETRES ? 50
                : Math.round(50f * REFERENCE_WIDTH_CENTIMETRES / widthCentimetres), 0);
    }

    /**
     * What a screen shows of the viewer's depth through a host that goes as far as
     * {@link StereoStrengthModel#hostTotal}; without a depth, null, it shows its default.
     */
    public static StereoDepth onScreen(StereoDepth depth, int widthCentimetres, int hostTotal) {
        return depth == null ? initialFor(widthCentimetres)
                : fit(depth, End.FRONT, new Limits(widthCentimetres, hostTotal));
    }

    /** A width in the range these rules know, from 20 cm to 30 m; 0 where it is none. */
    public static int screenCentimetres(float metres) {
        return metres > 0f && Float.isFinite(metres)
                ? Math.max(20, Math.min(3000, Math.round(metres * 100f))) : 0;
    }

    /** What a screen of one width and the connected host allow. */
    public static final class Limits {
        /** In front alone, and both ends together. */
        public final int total;
        /** The furthest place behind the screen. */
        public final int behind;
        /** From this many percent in front on, a picture is strong; NaN on a small screen. */
        public final float strongPercent;

        public Limits(int widthCentimetres, int hostTotal) {
            // Without a connection nothing is sent, and the saved numbers are shown as they are.
            total = hostTotal > 0 ? hostTotal : TOTAL;
            // A far end further apart than the viewer's eyes, 6.3 cm, would turn them outwards.
            behind = Math.min(BEHIND_MAXIMUM, 6300 / widthCentimetres);
            float strong = 6f * REFERENCE_WIDTH_CENTIMETRES / widthCentimetres;
            float most = total / 10f;
            strongPercent = strong < most - 0.05f
                    ? Math.max(1f, Math.min(most - 0.1f, strong)) : Float.NaN;
        }

        public int most(End end) {
            return end == End.FRONT ? total : behind;
        }

        boolean isStrong(float frontPercent) {
            return frontPercent > strongPercent;
        }
    }

    /**
     * The numbers a wish gives within these limits. The end moved last is never stuck: where both
     * together would pass the limit, the other one gives way.
     */
    public static StereoDepth fit(StereoDepth wish, End moved, Limits limits) {
        int place = clamp(wish.get(moved), limits.most(moved));
        End other = moved.other();
        int rest = clamp(Math.min(wish.get(other), limits.total - place), limits.most(other));
        return new StereoDepth(place, place).with(other, rest);
    }

    public static Note noteOf(StereoDepth wish, End moved, Limits limits) {
        StereoDepth shown = fit(wish, moved, limits);
        End other = moved.other();
        if (shown.front + shown.behind >= limits.total) {
            return Math.min(wish.get(other), limits.most(other)) > shown.get(other)
                    ? Note.GIVES_WAY : Note.MOST;
        }
        if (shown.behind >= limits.behind) {
            return limits.behind < BEHIND_MAXIMUM ? Note.BEHIND_EYES : Note.BEHIND_MAXIMUM;
        }
        return limits.isStrong(shown.front / 10f) ? Note.STRONG : Note.HINT;
    }

    private static int clamp(int value, int most) {
        return Math.max(0, Math.min(most, value));
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof StereoDepth && ((StereoDepth) other).front == front
                && ((StereoDepth) other).behind == behind;
    }

    @Override
    public int hashCode() {
        return front * 100 + behind;
    }

    @Override
    public String toString() {
        return label(front) + " in front, " + label(behind) + " behind";
    }
}
