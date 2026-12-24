package com.hilightbeat;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;

/** One beep a second, played like music so it takes the same route to the lights. */
final class Clicks {
    private static final int RATE = 48000;
    private final AudioManager audio;
    private final AudioFocusRequest focus;
    private final AudioTrack track;

    Clicks(Context context) {
        AudioAttributes music = new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build();
        short[] second = new short[RATE];
        for (int i = 0; i < RATE * 8 / 100; i++) { // 80 ms at 1 kHz
            float fade = Math.min(1, Math.min(i, RATE * 8 / 100 - i) / 96f); // no pop
            second[i] = (short) (9000 * fade * Math.sin(2 * Math.PI * 1000 * i / RATE));
        }
        track = new AudioTrack.Builder()
                .setAudioAttributes(music)
                .setAudioFormat(new AudioFormat.Builder()
                        .setSampleRate(RATE)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setTransferMode(AudioTrack.MODE_STATIC)
                .setBufferSizeInBytes(RATE * 2)
                .build();
        track.write(second, 0, RATE);
        track.setLoopPoints(0, RATE, -1);
        audio = context.getSystemService(AudioManager.class);
        // pauses the music player while the test runs
        focus = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                .setAudioAttributes(music).build();
        audio.requestAudioFocus(focus);
        track.play();
    }

    void stop() {
        track.release();
        audio.abandonAudioFocusRequest(focus);
    }
}
