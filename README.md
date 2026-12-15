# BassTouch v0.2

Android audio-to-haptics prototype with manually configurable frequency bands and vibration behavior.

## v0.2 manual controls

- Select Media and Game audio playback usages independently.
- Choose FFT window size (2048, 4096, 8192).
- Tune temporal smoothing and global gain.
- Configure five independent frequency bands: Sub-bass, Bass, Low-mid, Mid, High.
- Edit each band's frequency range, enable state, gain, threshold, response curve, pulse duration, cooldown, and haptic style.
- The app detects supported vibration primitives on the current device and only offers the available ones.
- See live per-band levels while audio capture is running.
- Copy current settings as JSON so they can be shared and turned into named presets in a later version.
- Settings persist locally between app launches.

## Build

Push to `main` or `v0.2-manual-controls`. GitHub Actions builds a debug APK and uploads the `BassTouch-debug-apk` artifact.

## Capture limitations

Android Audio Playback Capture requires user approval and only captures eligible audio from apps that allow playback capture. DRM/protected content and apps that opt out may not be captured. Selected Media/Game usages do not guarantee compatibility with every player.

## Haptics

The app offers generic one-shot and waveform patterns, plus device-supported vibration primitives (for example Click, Thud, Tick, Quick Rise, Slow Rise, Spin). Actual hardware feel varies by device. This is a debug build for testing, not a Play Store release.


## Version 0.5
- Keeps the Beat pattern choices from v0.3: One-shot, Waveform, and device-supported Click, Thud, Tick, Quick rise, Slow rise, and Spin primitives.
- Adds only one custom Beat pattern: Triple.
- Keeps the existing Sustain patterns: Steady, Soft Pulse, and Slow Pulse; adds a smooth repeating Sine Wave.
- Beat and Sustain retain separate intensity and response controls per frequency band.
- Global intensity boost remains adjustable up to 150%; output is still limited by the actuator and Android's 255 amplitude ceiling.
- On a single-actuator device, beat events temporarily take priority over sustained vibration.


## Version 0.6
- Adds a dedicated live visualizer with five scrolling frequency traces and per-band output markers.
- Green markers identify Beat/Merged hits that reached the actuator; grey markers identify detected hits that were not played; amber marks Sustain waiting behind a Beat.
- Adds **Thud 2 (Dynamic)**. Bands assigned to Thud 2, or to the device-supported original Thud primitive, can contribute separate short hits to the same multi-band cluster.
- Each hit keeps its band's detected intensity; hits are sequenced on the single vibration actuator rather than being played simultaneously.
- A short arbitration guard prevents a new cluster from cutting off the one currently playing. Sustain resumes after the Beat output clears.


## Version 0.7
- Adds an independent 0–300 ms Thud 2 tail slider for each band. Defaults give Sub-bass 120 ms and Bass 70 ms, with higher bands at 0 ms; all are user-adjustable in the equalizer.
- The Thud 2 attack remains sharp; an optional decaying amplitude tail follows it. When every band has a zero tail, the supported native Android THUD primitive remains in use.
- Adds a scrolling haptic-history lane under each frequency trace. Beat hits, continuous Sustain and Sustain waiting/silenced marks share one visual shape; duration is represented by bar length, green means played and grey means silenced.
- Adds quick independent Beat and Sustain switches for every band directly in the equalizer.


## v0.8 — Smart Beat and merged haptics

- Replaced delayed per-band Thud 2 sub-hits with one short merged actuator event; previous repeating effects are cancelled before a new beat.
- Added per-band tempo estimation from detected beat intervals and a Smart Beat screen.
- Users explicitly approve tempo-based sensitivity and intensity enhancement independently for each frequency band.
- Equalizer timeline marks merged events in amber; ordinary played events remain green and suppressed detections grey.
- New installations default all Beat bands to Dynamic Thud 2.
- Stale repeating output is cancelled if the audio capture stream stalls.

Smart Beat uses rolling per-band intervals and phase-based assistance; the accepted tempo remains independently controlled for each band.


## v0.9 — Smart adaptive and distortion haptics
- Per-band Smart Gain and isolated adaptive DSP overrides that leave manual deep settings untouched.
- Smart adaptation of band range, gain, threshold, sensitivity, response curve, cooldown, beat intensity, sustain threshold/hold, beat style, and tail.
- Independent high-frequency transient detector for synth and harsh/distorted attacks.
- Short aggressive cross-rhythm distortion pattern; visualizer marks these events distinctly.


## v1.1 Melody Studio rebuild

This branch isolates a full Smart Melody Studio rebuild while preserving the existing capture, EQ, and Smart Beat paths. Smart Melody consumes the exact five EQ bands and stores session frames as structured JSON objects.
