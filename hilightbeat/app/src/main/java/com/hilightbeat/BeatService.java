package com.hilightbeat;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.media.AudioManager;
import android.media.ToneGenerator;
import android.media.audiofx.Visualizer;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Log;
import android.view.KeyEvent;

import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.PrintWriter;
import java.net.Socket;

public class BeatService extends Service implements SensorEventListener {
    static final String EXTRA_RECORD = "record"; // "tap", "none" or absent
    private static final String TAG = "HiLightBeat";
    private static final long TAP_GAP_MS = 550;

    private HandlerThread sensorThread, lightThread;
    private Handler sensors, lights;
    private AudioManager audio;
    private PowerManager.WakeLock wakeLock;
    private TapDetector taps;
    private PrintWriter recording; // sensor thread only
    
    private static final int CUES = 40; // tings in one tap recording
    private ToneGenerator tone;    // sensor thread only
    private int cuesLeft;          // sensor thread only

    static volatile boolean newModel; // set after training or going back to the built-in one
    static volatile boolean testing; // latency test: flash on each beep
    private static final Object PENDING = new Object(); // delayed light frames
    private boolean helperMissing; // light thread only
    static volatile boolean spectrumStyle = true; // false = whole-array beat pulse
    private final BeatPulse pulse = new BeatPulse();
    private final Spectrum spectrum = new Spectrum();
    private final Tempo tempo = new Tempo();
    private float bpm; // light thread only; 0 while unknown
    private final Rest rest = new Rest();
    private Visualizer visualizer;
    private Socket socket;
    private DataOutputStream out;

    @Override public void onCreate() {
        super.onCreate();
        Look.load(this);
        NotificationChannel channel = new NotificationChannel("run", "Running", NotificationManager.IMPORTANCE_LOW);
        getSystemService(NotificationManager.class).createNotificationChannel(channel);
        // the microphone type is refused without the permission, and tap controls work without it
        int kinds = ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE;
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            kinds |= ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE;
        }
        startForeground(1, new Notification.Builder(this, "run")
                .setSmallIcon(android.R.drawable.ic_media_play)
                .setContentTitle("HiLight Beat is running").build(), kinds);

        audio = getSystemService(AudioManager.class);
        wakeLock = getSystemService(PowerManager.class)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, TAG);
        wakeLock.acquire();

        sensorThread = new HandlerThread("sensors");
        sensorThread.start();
        sensors = new Handler(sensorThread.getLooper());
        lightThread = new HandlerThread("lights");
        lightThread.start();
        lights = new Handler(lightThread.getLooper());

        TapModel model = TapModel.load(this);
        if (model != null) taps = new TapDetector(model, this::onTap);

        SensorManager sm = getSystemService(SensorManager.class);
        for (int type : new int[] {Sensor.TYPE_ACCELEROMETER, Sensor.TYPE_GYROSCOPE}) {
            sm.registerListener(this, sm.getDefaultSensor(type), SensorManager.SENSOR_DELAY_FASTEST, sensors);
        }

        startLights();
    }

    /** Needs the microphone permission; without it only the tap controls run. */
    private void startLights() {
        if (visualizer != null || checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) return;
        try {
            visualizer = new Visualizer(0); // 0 = the whole output mix
            visualizer.setCaptureSize(Visualizer.getCaptureSizeRange()[1]);
            visualizer.setMeasurementMode(Visualizer.MEASUREMENT_MODE_PEAK_RMS);
            visualizer.setEnabled(true);
            lights.post(this::frame);
            lights.post(this::readCover);
        } catch (RuntimeException e) {
            Log.e(TAG, "Visualizer unavailable", e);
        }
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        String label = intent == null ? null : intent.getStringExtra(EXTRA_RECORD);
        startLights(); // the permission may have arrived since the service started
        sensors.post(() -> record(label));
        return START_NOT_STICKY;
    }

    /** Asks for one tap. The time is saved so training knows where to look. */
    private final Runnable cue = new Runnable() {
        @Override public void run() {
            if (recording == null) return;
            if (cuesLeft == 0) { // three quick beeps: round finished
                tone.startTone(ToneGenerator.TONE_PROP_BEEP2, 600);
                recording.close();
                recording = null;
                return;
            }
            cuesLeft--;
            recording.println(SystemClock.elapsedRealtimeNanos() + ",c,0,0,0");
            tone.startTone(ToneGenerator.TONE_PROP_BEEP, 80);
            // random gaps, so taps are reactions rather than a rhythm
            sensors.postDelayed(this, cuesLeft == 0 ? 5000 : 1500 + (long) (Math.random() * 1500));
        }
    };

    private void record(String label) {
        sensors.removeCallbacks(cue);
        if (recording != null) recording.close();
        recording = null;
        if (label == null) return;
        try {
            File dir = new File(getExternalFilesDir(null), "recordings");
            dir.mkdirs();
            recording = new PrintWriter(new File(dir, label + "_" + System.currentTimeMillis() + ".csv"));
            recording.println("t_ns,sensor,x,y,z");
            if (label.equals("tap")) {
                if (tone == null) tone = new ToneGenerator(AudioManager.STREAM_MUSIC, 90);
                cuesLeft = CUES;
                sensors.postDelayed(cue, 4000);
            }
        } catch (IOException e) {
            Log.e(TAG, "Cannot record", e);
        }
    }

    @Override public void onSensorChanged(SensorEvent e) {
        boolean isAccel = e.sensor.getType() == Sensor.TYPE_ACCELEROMETER;
        float x = e.values[0], y = e.values[1], z = e.values[2];
        if (recording != null) {
            recording.println(e.timestamp + "," + (isAccel ? "a" : "g") + "," + x + "," + y + "," + z);
        }
        if (isAccel) rest.accel(z);
        else rest.gyro(e.timestamp, x, y, z);
        if (newModel) {
            newModel = false;
            TapModel model = TapModel.load(this);
            taps = model == null ? null : new TapDetector(model, this::onTap);
        }
        if (taps == null || !Look.tapsOn) return;
        if (isAccel) taps.accel(e.timestamp, x, y, z);
        else taps.gyro(e.timestamp, x, y, z);
    }

    @Override public void onAccuracyChanged(Sensor sensor, int accuracy) { }

    private int heard; // taps in the current group, sensor thread only

    private final Runnable finishTaps = () -> {
        if (taps == null) return;
        int heard = this.heard;
        this.heard = 0;
        int tapCount = taps.takeGroup(Look.noiseFilter);
        int key = tapCount == 2 ? KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
                : tapCount == 3 ? KeyEvent.KEYCODE_MEDIA_NEXT
                : tapCount == 4 ? KeyEvent.KEYCODE_MEDIA_PREVIOUS : 0;
        Log.i(TAG, "taps: " + heard + (tapCount < heard ? " (filtered as noise)" : key == 0 ? " (ignored)" : " -> " + KeyEvent.keyCodeToString(key)));
        if (key == 0 || recording != null || !Look.tapsOn) return;
        audio.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, key));
        audio.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, key));
    };

    private void onTap() {
        if (testing) return; // button presses during the latency test are not taps
        heard++;
        Log.i(TAG, "tap detected");
        sensors.removeCallbacks(finishTaps);
        sensors.postDelayed(finishTaps, TAP_GAP_MS);
    }

    /** ~30 fps: the fastest the LEDs accept (33 ms). */
    private void frame() {
        long delay = 33;
        int mode = Look.whenSetDown;
        boolean resting = !testing && rest.setDown && (mode == Look.ALWAYS_OFF
                || mode == Look.ON_FACE_DOWN && !rest.faceDown);
        if ((Look.lightsOn || testing) && audio.isMusicActive() && !resting) {
            byte[] wave = new byte[visualizer.getCaptureSize()];
            if (visualizer.getWaveForm(wave) == Visualizer.SUCCESS) {
                int[] colors = testing ? flash(wave) : lightColors(wave);
                if (colors != null) show(colors);
                if (helperMissing) delay = 2000; // helper not running; retry later
                helperMissing = false;
            }
        } else {
            lights.removeCallbacksAndMessages(PENDING);
            disconnect(); // lets the helper release the LEDs
            delay = resting ? 100 : 500; // come back quickly when picked up
        }
        lights.postDelayed(this::frame, delay);
    }

    /** Follows song changes; a cover often arrives a moment after its song starts. */
    private void readCover() {
        try {
            Look.useCoverColors(Look.useCover ? CoverWatcher.colors(this) : null);
        } catch (RuntimeException e) {
            Log.w(TAG, "Cannot read the cover", e);
            Look.useCoverColors(null);
        }
        lights.postDelayed(this::readCover, 1500);
    }

    /** All LEDs white while a beep is playing, dark in between. */
    private int[] flash(byte[] wave) {
        int loudest = 0;
        for (byte b : wave) loudest = Math.max(loudest, Math.abs((b & 0xff) - 128));
        int[] colors = new int[HiLightHelper.LEDS];
        java.util.Arrays.fill(colors, loudest > 30 ? 0xffffffff : 0xff000000);
        return colors;
    }

    private void show(int[] colors) {
        Runnable write = () -> {
            if (!send(colors)) helperMissing = true;
        };
        if (Look.delayMs == 0) write.run();
        else lights.postDelayed(write, PENDING, Look.delayMs);
    }

    private double rms = -2000; // loudness before the volume setting, millibels
    private float lastVolumeDb;
    private long volumeChanged;

    /** How far the media volume turns the sound down, in dB (0 or less). */
    private float volumeDb() {
        try {
            int output = audio.getAudioDevicesForAttributes(new android.media.AudioAttributes.Builder()
                    .setUsage(android.media.AudioAttributes.USAGE_MEDIA).build()).get(0).getType();
            float db = audio.getStreamVolumeDb(AudioManager.STREAM_MUSIC,
                    audio.getStreamVolume(AudioManager.STREAM_MUSIC), output);
            return Math.max(-60, Math.min(0, db)); // volume zero is minus infinity
        } catch (RuntimeException e) {
            return 0; // an output without a volume curve
        }
    }

    private int[] lightColors(byte[] wave) {        byte[] fft = new byte[wave.length];
        Visualizer.MeasurementPeakRms measured = new Visualizer.MeasurementPeakRms();
        if (visualizer.getFft(fft) != Visualizer.SUCCESS
                || visualizer.getMeasurementPeakRms(measured) != Visualizer.SUCCESS) return null;
        int rate = visualizer.getSamplingRate() / 1000;
        double sum = 0;
        for (byte b : wave) {
            double s = ((b & 0xff) - 128) / 128.0;
            sum += s * s;
        }
        double waveRms = Math.sqrt(sum / wave.length);
        // the capture gets quieter with the volume setting, so add that attenuation back
        float volumeDb = volumeDb();
        long now = SystemClock.elapsedRealtime();
        if (volumeDb != lastVolumeDb) volumeChanged = now;
        lastVolumeDb = volumeDb;
        // the measurement lags a volume change, so hold the old level until it has caught up
        if (now - volumeChanged > 1000) rms = measured.mRms - 100 * volumeDb; // millibels
        // true RMS over the RMS of the normalized capture
        float gain = waveRms < 0.001 ? 0 : (float) (Math.pow(10, rms / 2000.0) / waveRms);
        float beat = pulse.next(wave, rate, gain);
        float before = bpm;
        bpm = tempo.add(System.nanoTime(), tempo.onset(fft, gain));
        if (Math.abs(bpm - before) > 5) Log.i(TAG, "tempo: " + Math.round(bpm) + " BPM");
        if (spectrumStyle) return byVolume(rotate(spectrum.next(fft, rate, gain, beat), beat));
        int[] colors = new int[HiLightHelper.LEDS];
        for (int i = 0; i < colors.length; i++) colors[i] = Look.color(i, 0.05f + 0.95f * beat * beat);
        return byVolume(rotate(colors, beat));
    }

    /** Dims everything with the phone's media volume, if the user wants that. */
    private int[] byVolume(int[] colors) {
        if (!Look.followVolume) return colors;
        // the square root keeps quiet listening visible: 25% volume gives half brightness
        float scale = (float) Math.sqrt((float) audio.getStreamVolume(AudioManager.STREAM_MUSIC)
                / audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
        for (int i = 0; i < colors.length; i++) {
            int color = 0xff000000;
            for (int shift = 16; shift >= 0; shift -= 8) {
                color |= Math.round((colors[i] >> shift & 0xff) * scale) << shift;
            }
            colors[i] = color;
        }
        return colors;
    }

    private float turn; // in LEDs, 0..8
    private long lastTurn;

    /** Slides the pattern around the LEDs, blending neighbours so it moves smoothly. */
    private int[] rotate(int[] in, float beat) {
        long now = System.nanoTime();
        float seconds = Math.min(0.1f, (now - lastTurn) / 1e9f); // no jump after a pause
        lastTurn = now;
        int n = in.length;
        // in time: one turn every 4 beats, whatever the slider says. Otherwise the slider sets
        // the speed and each beat gives it a kick, as it also does while the tempo is unknown
        float turns = !Look.tempoSpin ? Look.spin * (1 + 2 * beat)
                : bpm > 0 ? bpm / 240 : 0.5f * (1 + 2 * beat);
        turn = (turn + turns * n * seconds) % n;
        int[] out = new int[n];
        for (int i = 0; i < n; i++) {
            float from = (i - turn + n) % n;
            int a = (int) from;
            float mix = from - a;
            int x = in[a % n], y = in[(a + 1) % n];
            int color = 0xff000000;
            for (int shift = 16; shift >= 0; shift -= 8) {
                int c = x >> shift & 0xff, d = y >> shift & 0xff;
                color |= Math.round(c + (d - c) * mix) << shift;
            }
            out[i] = color;
        }
        if (Look.chase && (Look.tempoSpin || Look.spin > 0)) {
            int[] palette = new int[n];
            for (int i = 0; i < n; i++) palette[i] = Look.color(i, 1);
            // once round every 4 beats, however slowly the colors themselves rotate
            chase.draw(out, seconds * (bpm > 0 ? bpm / 240 : 0.5f), Chase.strength(palette));
        }
        return out;
    }

    private final Chase chase = new Chase();

    private boolean send(int[] colors) {
        try {
            if (socket == null) {
                socket = new Socket("127.0.0.1", HiLightHelper.PORT);
                out = new DataOutputStream(socket.getOutputStream());
            }
            byte[] frame = new byte[HiLightHelper.LEDS * 4];
            java.nio.ByteBuffer buffer = java.nio.ByteBuffer.wrap(frame);
            for (int color : colors) buffer.putInt(color);
            out.write(frame);
            return true;
        } catch (IOException e) {
            disconnect();
            return false;
        }
    }

    private void disconnect() {
        try {
            if (socket != null) socket.close();
        } catch (IOException ignored) { }
        socket = null;
    }

    @Override public void onDestroy() {
        getSystemService(SensorManager.class).unregisterListener(this);
        sensors.post(() -> {
            record(null);
            if (tone != null) tone.release();
        });
        lights.removeCallbacksAndMessages(null);
        lights.post(() -> {
            disconnect();
            if (visualizer != null) visualizer.release();
        });
        sensorThread.quitSafely();
        lightThread.quitSafely();
        wakeLock.release();
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
