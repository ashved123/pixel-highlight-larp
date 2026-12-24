package com.hilightbeat;

/** Turns successive audio waveforms into a 0..1 pulse that jumps on bass beats. */
final class BeatPulse {
    private float average;
    private float level;
    private int cooldown;

    /** @param wave unsigned 8-bit PCM as returned by Visualizer.getWaveForm */
    float next(byte[] wave, int sampleRateHz, float gain) {
        // one-pole low-pass at ~150 Hz keeps kick and bass
        float a = (float) (1 - Math.exp(-2 * Math.PI * 150 / sampleRateHz));
        float low = 0, sum = 0;
        for (byte b : wave) {
            low += a * (((b & 0xff) - 128) / 128f - low);
            sum += low * low;
        }
        // gain restores true loudness; the capture alone is normalized, which flattens beats
        float energy = (float) Math.sqrt(sum / wave.length) * gain;

        level *= 0.7f; // short, sharp decay
        if (cooldown > 0) cooldown--;
        if (cooldown == 0 && energy > 0.002f && energy > average * 1.3f) {
            level = 1f;
            cooldown = 6; // ~200 ms at 30 fps
        }
        average += 0.05f * (energy - average); // roughly the last second
        return level;
    }
}
