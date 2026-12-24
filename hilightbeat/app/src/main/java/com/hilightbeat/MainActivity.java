package com.hilightbeat;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.os.Bundle;
import android.view.KeyEvent;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;

import java.util.function.IntConsumer;

public class MainActivity extends Activity {
    private TextView status;
    private final Button[] swatches = new Button[HiLightHelper.LEDS];
    private AlertDialog latencyTest; // non-null while it runs
    // controls that another option can override
    private final java.util.List<View> ownColors = new java.util.ArrayList<>();
    private TextView colorsNote, speed;
    private SeekBar speedBar;
    private CheckBox chase;
    private TextView training;
    private final android.os.Handler ui = new android.os.Handler(android.os.Looper.getMainLooper());
    // static, so turning the phone does not lose a training run
    private static volatile boolean busy;
    private static volatile String trainingNews = "";

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        Look.load(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        status = label(root, TapModel.load(this) == null
                ? "No tap model yet: record data, train, rebuild."
                : "Tap model loaded. 2 taps play/pause, 3 next, 4 previous.");
        Switch lightsSwitch = new Switch(this);
        lightsSwitch.setText("Music lights");
        lightsSwitch.setChecked(Look.lightsOn);
        lightsSwitch.setOnCheckedChangeListener((s, on) -> {
            Look.lightsOn = on;
            Look.save(this);
            if (on) LedHelper.ensure(this, status::setText);
        });
        root.addView(lightsSwitch);

        Switch tapsSwitch = new Switch(this);
        tapsSwitch.setText("Tap controls");
        tapsSwitch.setChecked(Look.tapsOn);
        tapsSwitch.setOnCheckedChangeListener((s, on) -> {
            Look.tapsOn = on;
            Look.save(this);
            if (on) BeatService.newModel = true; // fresh detector, no half-heard taps
        });
        root.addView(tapsSwitch);

        button(root, "Start", () -> run(null, "Running"));
        button(root, "Stop", () -> {
            stopService(new Intent(this, BeatService.class));
            status.setText("Stopped");
        });

        button(root, "Latency test: line up light and sound", this::testLatency);

        CheckBox adapt = new CheckBox(this);
        adapt.setText("Adapt to each song: every light uses its full range");
        adapt.setChecked(Look.adapt);
        adapt.setOnCheckedChangeListener((box, on) -> {
            Look.adapt = on;
            Look.save(this);
        });
        root.addView(adapt);

        CheckBox loud = new CheckBox(this);
        loud.setText("Brightness follows the phone's volume");
        loud.setChecked(Look.followVolume);
        loud.setOnCheckedChangeListener((box, on) -> {
            Look.followVolume = on;
            Look.save(this);
        });
        root.addView(loud);

        CheckBox cover = new CheckBox(this);
        cover.setText("Colors from the song's cover (needs notification access)");
        cover.setChecked(Look.useCover);
        cover.setOnCheckedChangeListener((box, on) -> {
            Look.useCover = on;
            Look.save(this);
            if (on && !CoverWatcher.allowed(this)) {
                startActivity(new android.content.Intent(
                        android.provider.Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS));
            }
            greyOut();
        });
        root.addView(cover);

        CheckBox inTime = new CheckBox(this);
        inTime.setText("Rotate to the tempo: one turn every 4 beats (ignores the rotation slider)");
        inTime.setChecked(Look.tempoSpin);
        inTime.setOnCheckedChangeListener((box, on) -> {
            Look.tempoSpin = on;
            Look.save(this);
            greyOut();
        });
        root.addView(inTime);

        chase = new CheckBox(this);
        chase.setText("Moving bright spot when the colors are alike (needs rotation)");
        chase.setChecked(Look.chase);
        chase.setOnCheckedChangeListener((box, on) -> {
            Look.chase = on;
            Look.save(this);
        });
        root.addView(chase);

        CheckBox rough = new CheckBox(this);
        rough.setText("Filter out road noise: taps must be even and stand alone");
        rough.setChecked(Look.noiseFilter);
        rough.setOnCheckedChangeListener((box, on) -> {
            Look.noiseFilter = on;
            Look.save(this);
        });
        root.addView(rough);

        label(root, "When the phone is set down, the light:");
        RadioGroup down = new RadioGroup(this);
        String[] choices = {"Stays on", "Stays on only if face down", "Turns off"}; // Look's order
        for (int i = 0; i < choices.length; i++) {
            RadioButton choice = new RadioButton(this);
            choice.setId(View.generateViewId());
            choice.setText(choices[i]);
            down.addView(choice);
            if (i == Look.whenSetDown) down.check(choice.getId());
        }
        down.setOnCheckedChangeListener((group, id) -> {
            Look.whenSetDown = group.indexOfChild(group.findViewById(id));
            Look.save(this);
        });
        down.setPadding(32, 0, 32, 0);
        root.addView(down);

        TextView percent = label(root, brightnessText());
        slider(root, 95, Math.round(Look.brightness * 100) - 5, value -> {
            Look.brightness = (value + 5) / 100f;
            percent.setText(brightnessText());
            Look.save(this);
        });

        TextView glow = label(root, baseText());
        slider(root, 90, Math.round(Look.base * 100), value -> {
            Look.base = value / 100f;
            glow.setText(baseText());
            Look.save(this);
        });

        speed = label(root, spinText());
        speedBar = slider(root, 20, Math.round(Look.spin * 10), value -> {
            Look.spin = value / 10f;
            Look.save(this);
            greyOut();
        });

        colorsNote = label(root, "");
        LinearLayout row = new LinearLayout(this);
        for (int i = 0; i < swatches.length; i++) {
            int led = i;
            swatches[i] = new Button(this);
            swatches[i].setText(String.valueOf(i + 1));
            swatches[i].setMinWidth(0);
            swatches[i].setMinimumWidth(0);
            swatches[i].setOnClickListener(v -> pickColor(led));
            row.addView(swatches[i], new LinearLayout.LayoutParams(0, -2, 1));
            ownColors.add(swatches[i]);
        }
        root.addView(row);
        paintSwatches();
        label(root, "Pop per band: 0% holds steady, 200% swings hard.");
        String[] ranges = {"40-90 Hz", "90-160 Hz", "160-250 Hz", "250-600 Hz",
                "600 Hz-1.2 kHz", "1.2-2.5 kHz", "2.5-6 kHz", "6-14 kHz"};
        for (int i = 0; i < ranges.length; i++) {
            int band = i;
            String name = "Band " + (i + 1) + " (" + ranges[i] + "): ";
            TextView amount = label(root, name + Math.round(Look.pop[i] * 100) + "%");
            slider(root, 20, Math.round(Look.pop[i] * 10), value -> {
                Look.pop[band] = value / 10f;
                amount.setText(name + value * 10 + "%");
                Look.save(this);
            });
        }
        for (int i = 0; i < Look.PRESET_NAMES.length; i++) {
            int preset = i;
            ownColors.add(button(root, "Preset: " + Look.PRESET_NAMES[i], () -> {
                Look.usePreset(preset);
                Look.save(this);
                paintSwatches();
            }));
        }
        button(root, "Switch light style", () -> {
            BeatService.spectrumStyle = !BeatService.spectrumStyle;
            status.setText(BeatService.spectrumStyle ? "Style: 8-band spectrum" : "Style: beat pulse");
        });

        label(root, "Tap training data");
        button(root, "Record TAPS", () -> run("tap", "Recording taps: tap once after each ting. 40 tings, then three beeps."));
        button(root, "Record NOT taps", () -> run("none", "Recording non-taps: walk, pocket it, type, set it down"));
        button(root, "Stop recording", () -> run(null, "Running, recording saved"));
        button(root, "Train on this phone", this::train);
        training = label(root, "");
        button(root, "Delete the newest recording", this::deleteNewest);
        button(root, "Go back to the built-in model", () -> {
            if (busy) return;
            TapModel.trained(this).delete();
            BeatService.newModel = true;
            trainingNews = "Using the built-in model.";
        });
        ScrollView scroll = new ScrollView(this);
        scroll.setFitsSystemWindows(true);
        scroll.addView(root);
        setContentView(scroll);
        requestPermissions(new String[] {
                Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS}, 0);
    }

    private void testLatency() {
        if (Look.lightsOn
                && checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            status.setText("Allow the microphone permission first (needed to read the music).");
            return;
        }
        run(null, "Running");
        BeatService.testing = true;
        Clicks clicks = new Clicks(this);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        label(box, "Turn the phone so you can see the back. Press volume up to make the flash"
                + " later, volume down to make it sooner, until flash and beep land together.");
        TextView amount = label(box, delayText());
        SeekBar bar = slider(box, 50, Look.delayMs / 10, value -> {
            Look.delayMs = value * 10;
            amount.setText(delayText());
        });
        latencyTest = new AlertDialog.Builder(this)
                .setTitle("Latency test")
                .setView(box)
                .setPositiveButton("Done", null)
                .setOnKeyListener((dialog, key, event) -> {
                    int step = key == KeyEvent.KEYCODE_VOLUME_UP ? 10
                            : key == KeyEvent.KEYCODE_VOLUME_DOWN ? -10 : 0;
                    if (step == 0) return false;
                    if (event.getAction() == KeyEvent.ACTION_DOWN) {
                        Look.delayMs = Math.max(0, Math.min(500, Look.delayMs + step));
                        bar.setProgress(Look.delayMs / 10);
                        amount.setText(delayText());
                    }
                    return true; // keep the volume as it is
                })
                .setOnDismissListener(d -> {
                    latencyTest = null;
                    BeatService.testing = false;
                    clicks.stop();
                    Look.save(this);
                })
                .show();
    }

    private String delayText() {
        return "Lights wait " + Look.delayMs + " ms";
    }

    @Override protected void onPause() {
        ui.removeCallbacks(showTraining);
        super.onPause();
    }

    @Override protected void onStop() {
        if (latencyTest != null) latencyTest.dismiss();
        super.onStop();
    }

    /** Greys out whatever currently has no effect. */
    private void greyOut() {
        boolean fromCover = Look.useCover && CoverWatcher.allowed(this);
        for (View v : ownColors) enable(v, !fromCover);
        colorsNote.setText(fromCover
                ? "Band colors are coming from the song's cover. Turn that off to pick your own."
                : "Band colors, bass (1) to treble (8). Tap one to change it.");
        enable(speedBar, !Look.tempoSpin);
        enable(speed, !Look.tempoSpin);
        speed.setText(Look.tempoSpin ? "Rotation: set by the tempo" : spinText());
        enable(chase, Look.tempoSpin || Look.spin > 0);
    }

    private static void enable(View v, boolean on) {
        v.setEnabled(on);
        v.setAlpha(on ? 1 : 0.35f);
    }

    @Override protected void onResume() {
        super.onResume();
        greyOut(); // notification access may have changed in Settings
        ui.post(showTraining);
    }

    private java.io.File recordings() {
        return new java.io.File(getExternalFilesDir(null), "recordings");
    }

    private void train() {
        if (busy) return;
        busy = true;
        trainingNews = "Starting";
        run(null, "Running, recording saved"); // closes a recording still open
        android.content.Context app = getApplicationContext();
        java.io.File folder = recordings();
        new Thread(() -> {
            android.os.PowerManager.WakeLock awake = app.getSystemService(android.os.PowerManager.class)
                    .newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "HiLightBeat:train");
            awake.acquire(30 * 60 * 1000L);
            try {
                Thread.sleep(500); // let the service finish writing
                StringBuilder report = new StringBuilder();
                Trainer.Net net = Trainer.train(folder, news -> trainingNews = news, report);
                // write beside it first, so a failure cannot leave half a model
                java.io.File part = new java.io.File(app.getFilesDir(), "tap_model.part");
                java.nio.file.Files.write(part.toPath(), net.json().getBytes("UTF-8"));
                if (!part.renameTo(TapModel.trained(app))) throw new java.io.IOException("could not save");
                BeatService.newModel = true;
                trainingNews = "Done, the new model is in use.\n" + report;
            } catch (IllegalStateException e) {
                trainingNews = e.getMessage();
            } catch (Exception | OutOfMemoryError e) {
                android.util.Log.e("HiLightBeat", "Training failed", e);
                trainingNews = "Training failed: " + e;
            } finally {
                busy = false;
                awake.release();
            }
        }).start();
    }

    /** Shows how training is going, a few times a second. */
    private final Runnable showTraining = new Runnable() {
        @Override public void run() {
            if (!trainingNews.contentEquals(training.getText())) training.setText(trainingNews);
            if (busy) getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            else getWindow().clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            ui.postDelayed(this, 300);
        }
    };

    /** For a round that went wrong: a mislabelled recording teaches the model the wrong thing. */
    private void deleteNewest() {
        if (busy) return;
        java.io.File newest = null;
        java.io.File[] files = recordings().listFiles();
        if (files != null) {
            for (java.io.File f : files) {
                if (newest == null || f.lastModified() > newest.lastModified()) newest = f;
            }
        }
        if (newest == null) {
            trainingNews = "There are no recordings.";
            return;
        }
        java.io.File target = newest;
        String kind = target.getName().startsWith("tap_") ? "Taps" : "Not taps";
        String when = java.text.DateFormat.getDateTimeInstance().format(new java.util.Date(target.lastModified()));
        new AlertDialog.Builder(this)
                .setTitle("Delete this recording?")
                .setMessage(kind + ", recorded " + when + ". This cannot be undone.")
                .setPositiveButton("Delete", (d, w) -> trainingNews = target.delete() ? "Deleted." : "Could not delete it.")
                .setNegativeButton("Keep", null)
                .show();
    }

    private String brightnessText() {
        return "Brightness: " + Math.round(Look.brightness * 100) + "%";
    }

    private String baseText() {
        return "Base glow: " + Math.round(Look.base * 100) + "% (lowest each LED goes)";
    }

    private String spinText() {
        return Look.spin == 0 ? "Rotation: off" : "Rotation: " + Look.spin + " turns per second";
    }

    private void paintSwatches() {
        for (int i = 0; i < swatches.length; i++) {
            int color = Look.bandColor(i);
            swatches[i].setBackgroundTintList(ColorStateList.valueOf(color));
            swatches[i].setTextColor(Color.luminance(color) > 0.3f ? Color.BLACK : Color.WHITE);
        }
    }

    private void pickColor(int led) {
        float[] hsv = new float[3];
        Color.colorToHSV(Look.bandColor(led), hsv);
        hsv[2] = 1;
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        View preview = new View(this);
        preview.setBackgroundColor(Color.HSVToColor(hsv));
        box.addView(preview, new LinearLayout.LayoutParams(-1, 200));
        Runnable apply = () -> {
            int color = Color.HSVToColor(hsv);
            preview.setBackgroundColor(color);
            Look.setBandColor(led, color); // shows on the LEDs while you drag
            paintSwatches();
        };
        label(box, "Hue");
        slider(box, 360, Math.round(hsv[0]), v -> { hsv[0] = v; apply.run(); });
        label(box, "Saturation (left is white)");
        slider(box, 100, Math.round(hsv[1] * 100), v -> { hsv[1] = v / 100f; apply.run(); });
        new AlertDialog.Builder(this)
                .setTitle("Band " + (led + 1))
                .setView(box)
                .setPositiveButton("Done", null)
                .setOnDismissListener(d -> Look.save(this))
                .show();
    }

    private TextView label(LinearLayout parent, String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(16);
        t.setPadding(32, 24, 32, 8);
        parent.addView(t);
        return t;
    }

    private SeekBar slider(LinearLayout parent, int max, int value, IntConsumer onChange) {
        SeekBar bar = new SeekBar(this);
        bar.setMax(max);
        bar.setProgress(value);
        bar.setPadding(48, 24, 48, 24);
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int progress, boolean fromUser) {
                if (fromUser) onChange.accept(progress);
            }
            @Override public void onStartTrackingTouch(SeekBar s) { }
            @Override public void onStopTrackingTouch(SeekBar s) { }
        });
        parent.addView(bar, new LinearLayout.LayoutParams(-1, -2));
        return bar;
    }

    private Button button(LinearLayout root, String text, Runnable action) {
        Button b = new Button(this);
        b.setText(text);
        b.setOnClickListener(v -> action.run());
        root.addView(b);
        return b;
    }

    private void run(String record, String message) {
        if (Look.lightsOn
                && checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            status.setText("Allow the microphone permission first (needed to read the music).");
            return;
        }
        startForegroundService(new Intent(this, BeatService.class)
                .putExtra(BeatService.EXTRA_RECORD, record));
        status.setText(message);
        if (Look.lightsOn) LedHelper.ensure(this, status::setText);
    }
}
