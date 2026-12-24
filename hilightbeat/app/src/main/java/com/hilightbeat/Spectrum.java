package com.hilightbeat;

/** One frequency band per LED: 3 bass, 3 mids, 2 highs. A bass beat brightens them all. */
final class Spectrum {
    private static final int[] EDGES_HZ = {40, 90, 160, 250, 600, 1200, 2500, 6000, 14000};
    private final float[] peak = new float[8];
    private final float[] level = new float[8];
    private final float[] floor = new float[8];

    /**
     * @param fft  Visualizer.getFft layout: real/imaginary byte pairs from index 2
     * @param gain restores the true loudness that Visualizer normalizes away
     * @param beat 1 on a bass beat, decaying to 0
     * @return one ARGB color per LED
     */
    int[] next(byte[] fft, int sampleRateHz, float gain, float beat) {
        float binHz = (float) sampleRateHz / fft.length;
        int[] colors = new int[8];
        for (int i = 0; i < 8; i++) {
            int from = Math.max(1, Math.round(EDGES_HZ[i] / binHz));
            int to = Math.min(fft.length / 2, Math.max(from + 1, Math.round(EDGES_HZ[i + 1] / binHz)));
            float power = 0;
            for (int k = from; k < to; k++) {
                float re = fft[2 * k], im = fft[2 * k + 1];
                power += re * re + im * im;
            }
            float amplitude = (float) Math.sqrt(power) * gain;
            // each band scales to its own recent peak, so quiet highs still show
            peak[i] = Math.max(Math.max(amplitude, peak[i] * 0.995f), 0.02f);
            // the floor drops at once and creeps up, so it follows what the song keeps playing
            floor[i] = Math.min(amplitude, floor[i] + (amplitude - floor[i]) * 0.02f);
            float from0 = Look.adapt ? 0.5f * floor[i] : 0; // only half, or steady parts go dim
            // stretch floor..peak over the full range; the minimum span keeps hiss from flickering
            float span = Math.max(peak[i] - from0, peak[i] * 0.3f);
            level[i] = Math.max((amplitude - from0) / span, level[i] * 0.75f);
            // the square root lifts quiet and medium levels, which looked dim
            float normal = 0.4f + 0.6f * (float) Math.sqrt(level[i]);
            float pop = Look.pop[i];
            // below 1 blend towards a steady glow, above 1 towards a much steeper curve
            float band = pop <= 1
                    ? 0.5f + (normal - 0.5f) * pop
                    : normal + (level[i] * level[i] - normal) * (pop - 1);
            // the beat lifts a band only as much as its pop setting allows
            float brightness = band * (0.8f + 0.2f * beat * Math.min(1, pop));
            colors[i] = Look.color(i, brightness);
        }
        return colors;
    }
}
