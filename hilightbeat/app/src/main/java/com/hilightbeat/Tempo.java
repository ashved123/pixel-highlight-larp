package com.hilightbeat;

/** Estimates a song's tempo from how regularly new sounds start. */
final class Tempo {
    private static final float STEP = 0.02f; // seconds between history samples
    private static final int SIZE = 400;     // 8 seconds
    private static final float SLOWEST = 70, FASTEST = 180;

    private final float[] history = new float[SIZE];
    private final float[] before = new float[512];
    private int count;                  // samples ever written
    private long start = -1, last;      // nanoseconds
    private float lastOnset, bpm, candidate;

    /** How much louder each frequency got since the last frame, summed. */
    float onset(byte[] fft, float gain) {
        float sum = 0;
        for (int k = 1; k < Math.min(before.length, fft.length / 2); k++) {
            float re = fft[2 * k], im = fft[2 * k + 1];
            float loud = (float) Math.log1p(10 * gain * Math.sqrt(re * re + im * im));
            sum += Math.max(0, loud - before[k]);
            before[k] = loud;
        }
        return sum;
    }

    /** @return beats per minute, or 0 while the tempo is unknown */
    float add(long nanos, float onset) {
        if (start < 0 || nanos - last > 1_000_000_000L) { // first frame, or after a pause
            start = nanos;
            count = 0;
            lastOnset = onset;
        }
        // frames arrive unevenly, so spread them over evenly spaced samples
        float then = (last - start) / 1e9f, now = (nanos - start) / 1e9f;
        while (count * STEP <= now) {
            float mix = now > then ? Math.max(0, (count * STEP - then) / (now - then)) : 1;
            history[count % SIZE] = lastOnset + (onset - lastOnset) * mix;
            count++;
            if (count >= SIZE / 2 && count % 50 == 0) estimate(); // once a second after 4 s
        }
        last = nanos;
        lastOnset = onset;
        return bpm;
    }

    private void estimate() {
        int n = Math.min(count, SIZE);
        float[] x = new float[n];
        float mean = 0;
        for (int i = 0; i < n; i++) {
            x[i] = history[(count - n + i) % SIZE];
            mean += x[i] / n;
        }
        float energy = 0;
        for (int i = 0; i < n; i++) {
            x[i] -= mean;
            energy += x[i] * x[i] / n;
        }
        if (energy <= 1e-6f) return;

        // how well the history matches itself shifted by one beat
        int min = (int) (60 / FASTEST / STEP), max = (int) Math.ceil(60 / SLOWEST / STEP);
        float[] match = new float[max + 2];
        for (int lag = min - 1; lag <= max + 1; lag++) {
            float sum = 0;
            for (int i = lag; i < n; i++) sum += x[i] * x[i - lag];
            match[lag] = sum / (n - lag) / energy;
        }
        int best = 0;
        float bestScore = 0;
        for (int lag = min; lag <= max; lag++) {
            // a gentle preference for everyday tempos settles half/double ties
            double octaves = Math.log(60 / (lag * STEP) / 120) / Math.log(2);
            float score = match[lag] * (float) Math.exp(-0.5 * octaves * octaves);
            if (match[lag] >= match[lag - 1] && match[lag] >= match[lag + 1] && score > bestScore) {
                best = lag;
                bestScore = score;
            }
        }
        if (best == 0 || match[best] < 0.2f) return; // no steady beat: keep the last answer
        float a = match[best - 1], b = match[best], c = match[best + 1];
        float shift = a - 2 * b + c == 0 ? 0 : 0.5f * (a - c) / (a - 2 * b + c);
        float found = 60 / ((best + shift) * STEP);

        if (bpm > 0 && Math.abs(found - bpm) < bpm * 0.06f) {
            bpm += (found - bpm) * 0.3f;
        } else if (bpm == 0 || Math.abs(found - candidate) < found * 0.06f) {
            bpm = found; // a new tempo must show up twice in a row
        }
        candidate = found;
    }
}
