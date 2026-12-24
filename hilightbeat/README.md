# HiLight Beat

Pulses the Pixel 11 Pro's rear HiLight with the music and controls playback with back taps.

Light styles (button in the app): an 8-band spectrum (3 bass, 3 mids, 2 highs, with
bass beats boosting every LED's level; the default) or a whole-array beat pulse.
The app has a brightness slider, a color picker for each of the 8 bands, and
RGB, blues, oranges and reds presets. Each band also has a pop slider for how hard
its brightness swings, and there is a rotation speed slider. Base glow sets the lowest level the LEDs drop to.
After the phone has lain still for 3 seconds the light turns off (default), stays on,
or stays on only when face down; pick in the app.

## Setup

1. Open this folder in Android Studio and run the app on the phone.
2. On the phone: Developer options > Wireless debugging > Pair device with pairing code. On the PC:

       adb pair <ip>:<pairing-port>
       adb connect <ip>:<port>

3. `.\start-helper.ps1` should print `connected: 8 HiLight LEDs`. Repeat after every reboot.
4. Open the app, allow the microphone (used to read the music output), press Start, play music.

Turn off Quick Tap (Settings > System > Gestures) so it doesn't fight with this,
and stop any other HiLight app.

## Training the tap model

Record at least 2 sessions of each kind, a minute or more each:

- **TAPS**: tap once after each ting (40 tings, then it stops itself). Vary strength, grip,
  case on/off, music on.
- **NOT taps**: walking, pocketing, typing, setting it down, loud music on a table. No taps.

Then:

    adb pull /sdcard/Android/data/com.hilightbeat/files/recordings tools/recordings
    cd tools
    python train.py recordings

Rebuild and run. 2 taps = play/pause, 3 = next, 4 = previous.
Taps are ignored for 1.5 s after a free fall, so a bouncing drop does nothing.
A noise filter (a switch in the app) also drops tap groups that are uneven, mismatched in
strength, or surrounded by other jolts, as on a bike.

## Limits

- Any app on the phone could connect to the helper's local port and set LED colors (nothing else).
- The app holds a wake lock while running; press Stop when you're done.
- Recordings are motion data only, no audio.
