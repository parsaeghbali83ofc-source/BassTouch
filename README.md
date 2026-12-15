# BassTouch v0.1

A minimal Android prototype that captures eligible audio playback from other apps, estimates energy in the 20–80 Hz band, and maps that level to phone vibration.

## Requirements

- Android 10 (API 29) or newer
- A playback app that allows Audio Playback Capture
- User approval for the Android screen/audio capture prompt
- `RECORD_AUDIO` runtime permission

## Build in the cloud

This repository includes `.github/workflows/android.yml`.

1. Create a new empty GitHub repository named `BassTouch`.
2. Upload the contents of this folder to the repository root (not the enclosing folder).
3. Push/commit to the `main` branch.
4. Open the repository's **Actions** tab.
5. Open **Build BassTouch APK** and wait for the run to finish.
6. Download the `BassTouch-debug-apk` artifact.
7. Extract the ZIP and install `app-debug.apk` on the Android phone.

The workflow builds a debug APK. It is suitable for testing, not Play Store distribution.

## How to use

1. Install and open BassTouch.
2. Grant the audio permission.
3. Tap **شروع دریافت صدای موسیقی**.
4. Approve Android's system capture prompt.
5. Start music in a compatible playback app.
6. Adjust haptic intensity and toggle vibration.

## Important capture limitations

Android Audio Playback Capture is not a universal system loopback. The source app must permit capture, and protected/DRM audio or apps that opt out may not be captured. The API captures supported media/game usage; it does not guarantee Spotify, YouTube Music, or every other app will expose audio on every device/OS build.

The app asks for the system MediaProjection consent each time a capture session starts. Android may show a prominent system capture indicator.

## Prototype notes

- FFT size: 4096 samples at 44.1 kHz.
- Frequency bins are selected to approximate 20–80 Hz.
- Level mapping is a simple fixed dB mapping and may need calibration on the target device.
- Haptics are short pulses with an 85 ms minimum interval, not a continuous tactile waveform.
- Background capture is kept alive by a foreground service while the MediaProjection session is active.
- This is an unsigned debug build. A release build needs a signing key and additional device testing.
