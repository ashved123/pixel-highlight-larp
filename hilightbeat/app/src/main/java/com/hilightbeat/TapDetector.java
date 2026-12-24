package com.hilightbeat;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;

/**
 * A jerk trigger finds candidate impacts; the model decides which are taps.
 * The trigger and features() must stay identical to tools/train.py.
 * Call from one thread only.
 */
final class TapDetector {
    static final float TRIGGER = 1.5f;          // m/s^2 change between accel samples
    static final long PRE = 80_000_000L;        // window before the trigger, ns
    static final long POST = 170_000_000L;      // window after the trigger, ns
    static final long DEAD = 110_000_000L;      // one impact's ringing; shorter than a double tap
    static final int POINTS = 64;
    private static final long MS = 1_000_000L;
    private static final int SMOOTH = 8;         // half-width of the motion filter, in points
    // A dropped phone is nearly weightless before it lands, then bounces.
    private static final float FALL_G = 3f;                  // m/s^2; resting is 9.8
    private static final long FALL_TIME = 40_000_000L;       // about 1 cm of fall or more
    private static final long FALL_MUTE = 1_500_000_000L;    // long enough for the bounces

    static final class Sample {
        final long t; final float x, y, z;
        Sample(long t, float x, float y, float z) { this.t = t; this.x = x; this.y = y; this.z = z; }
    }

    private final ArrayDeque<Sample> accel = new ArrayDeque<>();
    private final ArrayDeque<Sample> gyro = new ArrayDeque<>();
    private final TapModel model;
    private final Runnable onTap;
    private final ArrayDeque<Long> pending = new ArrayDeque<>(); // impacts awaiting their window
    private long lastImpact = -DEAD;
    private final ArrayDeque<Long> recent = new ArrayDeque<>(); // every impact, tap or not
    private final ArrayList<Long> tapTimes = new ArrayList<>();  // the taps of the current group
    private final ArrayList<Float> tapStrengths = new ArrayList<>();
    private long lowSince = -1;
    private long mutedUntil;

    TapDetector(TapModel model, Runnable onTap) {
        this.model = model;
        this.onTap = onTap;
    }

    void gyro(long t, float x, float y, float z) {
        add(gyro, new Sample(t, x, y, z));
    }

    void accel(long t, float x, float y, float z) {
        Sample prev = accel.peekLast();
        add(accel, new Sample(t, x, y, z));
        if (prev == null) return;
        if (x * x + y * y + z * z < FALL_G * FALL_G) {
            if (lowSince < 0) lowSince = t;
            if (t - lowSince >= FALL_TIME) mutedUntil = t + FALL_MUTE;
        } else {
            lowSince = -1;
        }        // A second impact can arrive while the first is still collecting its window.
        float dx = x - prev.x, dy = y - prev.y, dz = z - prev.z;
        if (t - lastImpact >= DEAD && dx * dx + dy * dy + dz * dz > TRIGGER * TRIGGER) {
            pending.add(t);
            recent.add(t);
            while (t - recent.peekFirst() > 4000 * MS) recent.removeFirst();
            lastImpact = t;
        }
        while (!pending.isEmpty() && t - pending.peekFirst() >= POST) {
            long t0 = pending.removeFirst();
            if (t0 >= mutedUntil && !gyro.isEmpty() && model.isTap(features(t0))) {
                tapTimes.add(t0);
                tapStrengths.add(strength(t0));
                onTap.run();
            }
        }
    }

    /**
     * Ends the current group of taps and returns how many it had. With the filter on it
     * returns 0 unless they look deliberate: evenly spaced, about as hard as each other,
     * and with quiet on both sides. Road noise is rarely all three.
     */
    int takeGroup(boolean filter) {
        int count = tapTimes.size();
        boolean deliberate = !filter || count < 2 || isRhythm();
        tapTimes.clear();
        tapStrengths.clear();
        return deliberate ? count : 0;
    }

    private boolean isRhythm() {
        long shortest = Long.MAX_VALUE, longest = 0;
        for (int i = 1; i < tapTimes.size(); i++) {
            long gap = tapTimes.get(i) - tapTimes.get(i - 1);
            shortest = Math.min(shortest, gap);
            longest = Math.max(longest, gap);
        }
        if (longest > 550 * MS || longest > 1.8 * shortest) return false;
        if (Collections.max(tapStrengths) > 4 * Collections.min(tapStrengths)) return false;
        long first = tapTimes.get(0), last = tapTimes.get(tapTimes.size() - 1);
        return impacts(first - 700 * MS, first - 120 * MS) <= 1
                && impacts(last + 150 * MS, last + 550 * MS) <= 1;
    }

    private int impacts(long from, long to) {
        int n = 0;
        for (long t : recent) {
            if (t >= from && t < to) n++;
        }
        return n;
    }

    /** The sharpest change between accel samples in the first 40 ms of an impact. */
    private float strength(long t0) {
        float best = 0;
        Sample prev = null;
        for (Sample s : accel) {
            if (prev != null && s.t >= t0 && s.t < t0 + 40 * MS) {
                float dx = s.x - prev.x, dy = s.y - prev.y, dz = s.z - prev.z;
                best = Math.max(best, (float) Math.sqrt(dx * dx + dy * dy + dz * dz));
            }
            prev = s;
        }
        return best;
    }

    private static void add(ArrayDeque<Sample> q, Sample s) {
        q.addLast(s);
        while (s.t - q.peekFirst().t > 600_000_000L) q.removeFirst();
    }

    private float[] features(long t0) {
        float[] out = new float[6 * POINTS];
        resample(accel.toArray(new Sample[0]), t0, out, 0);
        resample(gyro.toArray(new Sample[0]), t0, out, 3);
        return out;
    }

    /** Interpolates onto a fixed grid, then removes slow motion (gravity, walking, arm swing). */
    static void resample(Sample[] s, long t0, float[] out, int channel) {
        int j = 0;
        for (int i = 0; i < POINTS; i++) {
            long t = t0 - PRE + (PRE + POST) * i / (POINTS - 1);
            while (j < s.length - 2 && s[j + 1].t < t) j++;
            Sample a = s[j], b = s[Math.min(j + 1, s.length - 1)];
            float f = b.t == a.t ? 0 : Math.max(0, Math.min(1, (float) (t - a.t) / (b.t - a.t)));
            out[channel * POINTS + i] = a.x + f * (b.x - a.x);
            out[(channel + 1) * POINTS + i] = a.y + f * (b.y - a.y);
            out[(channel + 2) * POINTS + i] = a.z + f * (b.z - a.z);
        }
        float[] raw = new float[POINTS];
        for (int c = channel; c < channel + 3; c++) {
            System.arraycopy(out, c * POINTS, raw, 0, POINTS);
            for (int i = 0; i < POINTS; i++) {
                float average = 0;
                for (int k = i - SMOOTH; k <= i + SMOOTH; k++) {
                    average += raw[Math.max(0, Math.min(POINTS - 1, k))] / (2 * SMOOTH + 1);
                }
                out[c * POINTS + i] = raw[i] - average;
            }
        }
    }
}
