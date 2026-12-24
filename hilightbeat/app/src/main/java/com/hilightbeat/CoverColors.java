package com.hilightbeat;

import java.util.ArrayList;
import java.util.List;

/**
 * Turns a cover picture into one color per LED: the picture's own shades, darkest on the bass end
 * running to lightest, with the colors that stand out from the rest kept for the treble end.
 * A mostly white or black cover gives whites instead, with any accent color on the treble end.
 */
final class CoverColors {
    private static final int LEDS = 8;
    private static final float SMALLEST = 0.04f; // share of the color a shade needs to get a light
    private static final float SAME = 24;        // shades closer than this in RGB are one
    private static final float MOSTLY_PLAIN = 0.2f; // less color than this: a white or black cover
    private static final float ACCENT = 0.01f;      // color on such a cover worth showing
    private static final float PUSH = 45;           // degrees bass and treble move apart on alike covers
    private static final int WHITE_SPREAD = 130;    // the same for the brightness of whites
    private static final class Shade {
        float r, g, b, share;
        int leds;

        float lightness() { return 0.21f * r + 0.72f * g + 0.07f * b; }

        float hue() {
            float max = Math.max(r, Math.max(g, b)), d = max - Math.min(r, Math.min(g, b));
            if (d == 0) return 0;
            float h = max == r ? (g - b) / d : max == g ? (b - r) / d + 2 : (r - g) / d + 4;
            return (h * 60 + 360) % 360;
        }
    }

    /** @return one 0xRRGGBB color per LED */
    static int[] pick(int[] pixels) {
        int[] colored = new int[pixels.length];
        int[] plain = new int[pixels.length]; // lightness of the white, grey and black ones
        int n = 0, m = 0;
        for (int p : pixels) {
            int r = p >> 16 & 255, g = p >> 8 & 255, b = p & 255;
            int max = Math.max(r, Math.max(g, b)), min = Math.min(r, Math.min(g, b));
            if (max < 50 || max - min < max / 4) { // too dark or grey to have a color
                plain[m++] = (21 * r + 72 * g + 7 * b) / 100;
            } else {
                colored[n++] = p;
            }
        }
        if (n < pixels.length * MOSTLY_PLAIN) return mostlyPlain(plain, m, colored, n, pixels.length);

        List<Shade> shades = cluster(colored, n);
        allot(shades, LEDS);
        // the main color is the hue family covering the most; anything far from it stands out
        float main = 0, most = -1;
        for (Shade a : shades) {
            float family = 0;
            for (Shade b : shades) if (distance(a.hue(), b.hue()) <= 60) family += b.share;
            if (family > most) {
                most = family;
                main = a.hue();
            }
        }
        float mainHue = main;
        shades.sort((a, b) -> {
            boolean oddA = distance(a.hue(), mainHue) > 60, oddB = distance(b.hue(), mainHue) > 60;
            return oddA != oddB ? (oddA ? 1 : -1) : Float.compare(a.lightness(), b.lightness());
        });

        Shade[] perLed = new Shade[LEDS];
        float[] turn = new float[LEDS]; // each LED's hue, in degrees from the main one
        int led = 0;
        for (Shade s : shades) {
            for (int i = 0; i < s.leds; i++, led++) {
                perLed[led] = s;
                turn[led] = (s.hue() - mainHue + 540) % 360 - 180;
            }
        }
        int[] out = render(perLed, mainHue, turn);

        // 0 for a varied cover, which stays as it is; up to 1 the more alike the colors are
        float alike = Chase.strength(out);
        if (alike > 0) {
            // LEDs 0-2 are bass and 6-7 treble: move each further from the other, mids stay
            float direction = (turn[6] + turn[7]) / 2 >= (turn[0] + turn[1] + turn[2]) / 3 ? 1 : -1;
            for (int i = 0; i < LEDS; i++) {
                if (i >= 3 && i < 6 || Math.abs(turn[i]) > 60) continue; // nor standout colors
                turn[i] += (i < 3 ? -PUSH : PUSH) * alike * direction;
            }
            out = render(perLed, mainHue, turn);
        }
        return out;
    }

    private static int[] render(Shade[] perLed, float mainHue, float[] turn) {
        int[] out = new int[LEDS];
        for (int i = 0; i < LEDS; i++) out[i] = forLed(perLed[i], (mainHue + turn[i] + 360) % 360);
        return out;
    }
    /** Whites running from the cover's darkest to its lightest, then up to 3 accent colors. */
    private static int[] mostlyPlain(int[] plain, int m, int[] colored, int n, int total) {
        int[] out = new int[LEDS];
        int accents = n < total * ACCENT ? 0 : Math.max(1, Math.min(3, Math.round(16f * n / total)));
        java.util.Arrays.sort(plain, 0, m);
        int whites = LEDS - accents;
        for (int i = 0; i < whites; i++) {
            // black is just an unlit LED, so the darkest parts stay a faint white
            out[i] = Math.round(255 * (0.45f + 0.55f * plain[(2 * i + 1) * m / (2 * whites)] / 255));
        }
        if (out[whites - 1] - out[0] < WHITE_SPREAD) {
            int middle = (out[0] + out[whites - 1]) / 2;
            int start = Math.max(60, Math.min(255 - WHITE_SPREAD, middle - WHITE_SPREAD / 2));
            for (int i = 0; i < whites; i++) out[i] = start + WHITE_SPREAD * i / (whites - 1);
        }
        for (int i = 0; i < whites; i++) out[i] *= 0x010101;
        if (accents > 0) {
            List<Shade> shades = cluster(colored, n);
            allot(shades, accents);
            int led = whites;
            for (Shade s : shades) {
                for (int i = 0; i < s.leds; i++) out[led++] = forLed(s, s.hue());
            }
        }
        return out;
    }

    /** k-means: up to 8 shades that together describe the pixels. */
    private static List<Shade> cluster(int[] pixels, int n) {
        float[][] centers = new float[LEDS][3];
        float[] nearest = new float[n];
        java.util.Arrays.fill(nearest, Float.MAX_VALUE);
        // start from colors as far apart as possible, so small accents get their own
        int pick = 0;
        for (int c = 0; c < LEDS; c++) {
            for (int s = 0; s < 3; s++) centers[c][s] = pixels[pick] >> (16 - 8 * s) & 255;
            for (int i = 0; i < n; i++) {
                nearest[i] = Math.min(nearest[i], squared(pixels[i], centers[c]));
                if (nearest[i] > nearest[pick]) pick = i;
            }
        }
        float[][] sum = new float[LEDS][3];
        int[] size = new int[LEDS];
        for (int round = 0; round < 12; round++) {
            for (float[] s : sum) java.util.Arrays.fill(s, 0);
            java.util.Arrays.fill(size, 0);
            for (int i = 0; i < n; i++) {
                int best = 0;
                for (int c = 1; c < LEDS; c++) {
                    if (squared(pixels[i], centers[c]) < squared(pixels[i], centers[best])) best = c;
                }
                size[best]++;
                for (int s = 0; s < 3; s++) sum[best][s] += pixels[i] >> (16 - 8 * s) & 255;
            }
            for (int c = 0; c < LEDS; c++) {
                for (int s = 0; size[c] > 0 && s < 3; s++) centers[c][s] = sum[c][s] / size[c];
            }
        }

        List<Shade> shades = new ArrayList<>();
        for (int c = 0; c < LEDS; c++) {
            if (size[c] == 0) continue;
            Shade s = new Shade();
            s.r = centers[c][0];
            s.g = centers[c][1];
            s.b = centers[c][2];
            s.share = (float) size[c] / n;
            Shade twin = null;
            for (Shade other : shades) {
                float dr = s.r - other.r, dg = s.g - other.g, db = s.b - other.b;
                if (dr * dr + dg * dg + db * db < SAME * SAME) twin = other;
            }
            if (twin == null) {
                shades.add(s);
            } else {
                float w = s.share / (s.share + twin.share);
                twin.r += (s.r - twin.r) * w;
                twin.g += (s.g - twin.g) * w;
                twin.b += (s.b - twin.b) * w;
                twin.share += s.share;
            }
        }
        return shades;
    }

    /** Hands out the LEDs one at a time to whichever shade is most short of its share. */
    private static void allot(List<Shade> shades, int leds) {
        shades.sort((a, b) -> Float.compare(b.share, a.share));
        while (shades.size() > 1 && shades.get(shades.size() - 1).share < SMALLEST) {
            shades.remove(shades.size() - 1);
        }
        for (int given = 0; given < leds; given++) {
            Shade next = shades.get(0);
            for (Shade s : shades) {
                if (s.share / (2 * s.leds + 1) > next.share / (2 * next.leds + 1)) next = s;
            }
            next.leds++;
        }
    }

    private static float squared(int pixel, float[] center) {
        float r = (pixel >> 16 & 255) - center[0];
        float g = (pixel >> 8 & 255) - center[1];
        float b = (pixel & 255) - center[2];
        return r * r + g * g + b * b;
    }

    private static float distance(float a, float b) {
        float d = Math.abs(a - b) % 360;
        return Math.min(d, 360 - d);
    }

    /**
     * Makes a shade show on the LEDs: much richer, because pale colors look white, and never very
     * dim, because the music already moves the brightness.
     */
    private static int forLed(Shade s, float hue) {
        float max = Math.max(s.r, Math.max(s.g, s.b)), min = Math.min(s.r, Math.min(s.g, s.b));
        float pale = 1 - (max - min) / max;
        float saturation = 1 - pale * pale * pale;
        float value = 0.8f + 0.2f * max / 255;
        int rgb = 0;
        for (int n : new int[] {5, 3, 1}) { // hue, saturation and value back to red, green, blue
            float k = (n + hue / 60) % 6;
            float part = Math.max(0, Math.min(1, Math.min(k, 4 - k)));
            rgb = rgb << 8 | Math.round(255 * value * (1 - saturation * part));
        }
        return rgb;
    }
}
