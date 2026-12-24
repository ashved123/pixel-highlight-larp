package com.hilightbeat;

import android.content.Context;
import android.content.SharedPreferences;

/** The user's colors and brightness, read by the light thread on every frame. */
final class Look {
    /** Presets as bass, mid and high colors: far apart so the three groups are obvious. */
    static final String[] PRESET_NAMES = {"RGB", "Blues", "Oranges", "Reds"};
    private static final int[][] PRESETS = {
            {0xff0000, 0x00ff00, 0x0000ff},
            {0x5000ff, 0x0060ff, 0x00ffc0},
            {0xff0000, 0xff5000, 0xffd000},
            {0xff0000, 0xff0080, 0xffa0a0},
    };

    private static volatile int[] colors = expand(PRESETS[0]);
    /** How strongly each band's brightness swings: 0 steady, 1 normal, 2 exaggerated. */
    static final float[] pop = {1, 1, 1, 1, 1, 1, 1, 1};
    static volatile float brightness = 1f;
    // the two halves of the app; either works without the other
    static volatile boolean lightsOn = true;
    static volatile boolean tapsOn = true;
    static volatile boolean useCover = false; // take the colors from the song's cover
    static volatile int[] cover; // one color per LED while a cover is in use, else null
    static volatile boolean tempoSpin = true; // rotation speed follows the song's tempo
    static volatile int delayMs = 0; // how long the lights wait, to match the sound
    static volatile boolean followVolume = false; // dim the light with the phone's media volume
    static volatile boolean chase = true; // a moving bright spot when the colors are alike
    static volatile boolean adapt = true; // each band stretches to the current song's range
    static volatile boolean noiseFilter = true; // taps must be even and stand alone
    static final int STAY_ON = 0, ON_FACE_DOWN = 1, ALWAYS_OFF = 2;
    static volatile int whenSetDown = ALWAYS_OFF; // what the light does while the phone lies still
    static volatile float base = 0.55f; // lowest level an LED drops to while playing
    static volatile float spin = 0.5f; // turns per second; 0 holds still

    static void useCoverColors(int[] perLed) {
        cover = perLed;
    }

    private static int[] expand(int[] p) {
        return new int[] {p[0], p[0], p[0], p[1], p[1], p[1], p[2], p[2]};
    }

    static int bandColor(int led) {
        return 0xff000000 | colors[led];
    }

    static void setBandColor(int led, int rgb) {
        int[] next = colors.clone();
        next[led] = rgb & 0xffffff;
        colors = next;
    }

    static void usePreset(int index) {
        colors = expand(PRESETS[index]);
    }

    /** ARGB for one LED at level 0..1, after the brightness setting. */
    static int color(int led, float level) {
        int[] art = cover;
        int rgb = art != null ? art[led] : colors[led];
        float scale = (base + (1 - base) * Math.min(1, level)) * brightness;
        int out = 0xff000000;
        for (int shift = 16; shift >= 0; shift -= 8) {
            out |= Math.round((rgb >> shift & 0xff) * scale) << shift;
        }
        return out;
    }

    static void load(Context context) {
        SharedPreferences p = context.getSharedPreferences("look", Context.MODE_PRIVATE);
        int[] next = colors.clone();
        for (int i = 0; i < next.length; i++) next[i] = p.getInt("color" + i, next[i]);
        colors = next;
        brightness = p.getFloat("brightness", brightness);
        spin = p.getFloat("spin", spin);
        lightsOn = p.getBoolean("lightsOn", lightsOn);
        tapsOn = p.getBoolean("tapsOn", tapsOn);
        useCover = p.getBoolean("useCover", useCover);
        tempoSpin = p.getBoolean("tempoSpin", tempoSpin);
        delayMs = p.getInt("delayMs", delayMs);
        followVolume = p.getBoolean("followVolume", followVolume);
        chase = p.getBoolean("chase", chase);
        adapt = p.getBoolean("adapt", adapt);
        noiseFilter = p.getBoolean("noiseFilter", noiseFilter);
        whenSetDown = p.getInt("whenSetDown", whenSetDown);
        base = p.getFloat("base", base);
        for (int i = 0; i < pop.length; i++) pop[i] = p.getFloat("pop" + i, pop[i]);
    }

    static void save(Context context) {
        SharedPreferences.Editor e = context.getSharedPreferences("look", Context.MODE_PRIVATE).edit();
        int[] now = colors;
        for (int i = 0; i < now.length; i++) e.putInt("color" + i, now[i]);
        for (int i = 0; i < pop.length; i++) e.putFloat("pop" + i, pop[i]);
        e.putFloat("base", base);
        e.putInt("whenSetDown", whenSetDown);
        e.putBoolean("noiseFilter", noiseFilter);
        e.putBoolean("adapt", adapt);
        e.putBoolean("chase", chase);
        e.putBoolean("followVolume", followVolume);
        e.putInt("delayMs", delayMs);
        e.putBoolean("tempoSpin", tempoSpin);
        e.putBoolean("useCover", useCover);
        e.putBoolean("lightsOn", lightsOn).putBoolean("tapsOn", tapsOn);
        e.putFloat("brightness", brightness).putFloat("spin", spin).apply();
    }
}
