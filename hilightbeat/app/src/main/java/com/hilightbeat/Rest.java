package com.hilightbeat;

/**
 * Tells whether the phone has been set down, from how much it rotates. A resting phone
 * reads about 0.002 rad/s; a hand is rarely steadier than 0.015. Taps are too brief to
 * move the majority of a block, so tapping a resting phone does not count as picking it up.
 */
final class Rest {
    private static final float STILL = 0.008f, MOVING = 0.015f; // rad/s
    private static final long BLOCK = 300_000_000L;             // ns
    private static final long SETTLE = 3_000_000_000L;

    volatile boolean setDown; // written by the sensor thread, read by the light thread
    volatile boolean faceDown; // screen against the table, lights showing
    private long blockStart = -1, stillSince = -1;
    private int samples, aboveStill, aboveMoving;

    /** Gravity along the screen's axis: about +9.8 face up, -9.8 face down. */
    void accel(float z) {
        faceDown = z < -7f; // within about 45 degrees of flat
    }

    void gyro(long t, float x, float y, float z) {
        if (blockStart < 0) blockStart = t;
        float rate = (float) Math.sqrt(x * x + y * y + z * z);
        samples++;
        if (rate > STILL) aboveStill++;
        if (rate > MOVING) aboveMoving++;
        if (t - blockStart < BLOCK) return;

        if (aboveMoving * 2 > samples) { // picked up: light up again at once
            stillSince = -1;
            setDown = false;
        } else if (aboveStill * 2 < samples) {
            if (stillSince < 0) stillSince = blockStart;
            if (t - stillSince >= SETTLE) setDown = true;
        } else {
            stillSince = -1;
        }
        blockStart = t;
        samples = aboveStill = aboveMoving = 0;
    }
}
