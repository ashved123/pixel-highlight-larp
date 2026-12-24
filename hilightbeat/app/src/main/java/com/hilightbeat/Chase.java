package com.hilightbeat;

/**
 * A bright spot running round the LEDs. Rotating colors that are all alike looks like nothing
 * is moving, so the more alike they are, the stronger the spot.
 */
final class Chase {
    private static final float LENGTH = 2.5f; // LEDs from the head to the end of its glow
    private float head;

    /** How strong to draw the spot: 1 for near-identical colors, 0 for clearly different ones. */
    static float strength(int[] palette) {
        float total = 0; // the average hue difference, so one odd color does not count as variety
        for (int a : palette) {
            for (int b : palette) {
                float d = Math.abs(hue(a) - hue(b));
                if (hue(a) >= 0 && hue(b) >= 0) total += Math.min(d, 360 - d);
            }
        }
        float average = total / (palette.length * palette.length);
        return Math.max(0, Math.min(1, (75 - average) / 35));
    }
    private static float hue(int color) { // degrees, or -1 for white and grey
        int r = color >> 16 & 255, g = color >> 8 & 255, b = color & 255;
        int max = Math.max(r, Math.max(g, b)), d = max - Math.min(r, Math.min(g, b));
        if (d * 4 < max || d == 0) return -1;
        float h = max == r ? (float) (g - b) / d : max == g ? (float) (b - r) / d + 2 : (float) (r - g) / d + 4;
        return (h * 60 + 360) % 360;
    }

    /** Moves the spot on by {@code turns} of the ring and draws it over {@code colors}. */
    void draw(int[] colors, float turns, float strength) {
        int n = colors.length;
        head = (head + turns * n) % n;
        for (int i = 0; i < n; i++) {
            float away = Math.abs(i - head);
            float glow = Math.max(0, 1 - Math.min(away, n - away) / LENGTH);
            float dim = 1 - 0.65f * strength * (1 - glow);     // the rest steps back
            float white = 0.6f * strength * glow * glow;       // the head turns whitish
            int out = 0xff000000;
            for (int shift = 16; shift >= 0; shift -= 8) {
                int c = colors[i] >> shift & 255;
                out |= Math.round((c + (255 - c) * white) * dim) << shift;
            }
            colors[i] = out;
        }
    }
}
