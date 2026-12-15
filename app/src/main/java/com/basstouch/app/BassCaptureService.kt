package com.basstouch.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.IBinder
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.content.pm.ServiceInfo
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sqrt

class BassCaptureService : Service() {
    private data class HapticState(var activeSustainBand: Int = -1, var beatUntil: Long = 0L)

    companion object {
        const val ACTION_START = "com.basstouch.action.START"
        const val ACTION_LEVEL = "com.basstouch.action.LEVEL"
        const val EXTRA_LEVEL = "level"
        const val EXTRA_BANDS = "bands"
        const val EXTRA_HAPTIC_STATE = "haptic_state"
        const val EXTRA_MERGED_COUNT = "merged_count"
        const val EXTRA_HAPTIC_DURATION = "haptic_duration_ms"
        const val EXTRA_FRAME_DURATION = "frame_duration_ms"
        const val EXTRA_SMART_BPM = "smart_bpm"
        const val EXTRA_SMART_CONFIDENCE = "smart_confidence"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
        const val PREFS = BassSettings.PREFS
        const val KEY_INTENSITY = "intensity"
        const val KEY_HAPTIC = "haptic_enabled"
        private const val CHANNEL_ID = "basstouch_capture"
        private const val NOTIFICATION_ID = 73
        private const val SAMPLE_RATE = 44100
        @Volatile var isCapturing: Boolean = false
            private set
    }
    @Volatile private var running = false
    private var captureThread: Thread? = null
    private var projection: MediaProjection? = null
    private var audioRecord: AudioRecord? = null
    private var vibrator: Vibrator? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action != ACTION_START) { stopSelf(); return START_NOT_STICKY }
        if (running) stopCapture()
        val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, 0)
        @Suppress("DEPRECATION")
        val resultData = intent.getParcelableExtra<Intent>(EXTRA_RESULT_DATA)
        if (resultData == null) { stopSelf(); return START_NOT_STICKY }
        createNotificationChannel()
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        else startForeground(NOTIFICATION_ID, notification)
        try {
            val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            projection = manager.getMediaProjection(resultCode, resultData)
            projection?.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() { stopCapture(); stopSelf() }
            }, android.os.Handler(mainLooper))
            startAudioCapture()
        } catch (_: Exception) { stopCapture(); stopSelf() }
        return START_NOT_STICKY
    }

    private fun startAudioCapture() {
        val mediaProjection = projection ?: return
        val prefs = BassSettings.prefs(this)
        val media = prefs.getBoolean("capture_media", true)
        val game = prefs.getBoolean("capture_game", true)
        if (!media && !game) { stopSelf(); return }
        val configBuilder = android.media.AudioPlaybackCaptureConfiguration.Builder(mediaProjection)
        if (media) configBuilder.addMatchingUsage(AudioAttributes.USAGE_MEDIA)
        if (game) configBuilder.addMatchingUsage(AudioAttributes.USAGE_GAME)
        val format = AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(SAMPLE_RATE).setChannelMask(AudioFormat.CHANNEL_IN_MONO).build()
        val fftSize = prefs.getInt("fft_size", 4096).let { if (it == 2048 || it == 8192) it else 4096 }
        val minBuffer = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val record = AudioRecord.Builder().setAudioFormat(format)
            .setBufferSizeInBytes(maxOf(minBuffer * 2, fftSize * 4))
            .setAudioPlaybackCaptureConfig(configBuilder.build()).build()
        if (record.state != AudioRecord.STATE_INITIALIZED) { record.release(); stopSelf(); return }
        audioRecord = record
        vibrator = if (Build.VERSION.SDK_INT >= 31) (getSystemService(VIBRATOR_MANAGER_SERVICE) as VibratorManager).defaultVibrator
        else { @Suppress("DEPRECATION") getSystemService(VIBRATOR_SERVICE) as Vibrator }
        running = true
        isCapturing = true
        record.startRecording()
        captureThread = Thread {
            val samples = ShortArray(fftSize)
            val readBuffer = ShortArray(fftSize)
            val smooth = DoubleArray(BassSettings.profiles.size)
            val noiseFloor = DoubleArray(BassSettings.profiles.size)
            val peakSinceBeat = DoubleArray(BassSettings.profiles.size)
            val armed = BooleanArray(BassSettings.profiles.size) { true }
            val lastBeatAt = LongArray(BassSettings.profiles.size)
            val beatTimes = Array(BassSettings.profiles.size) { mutableListOf<Long>() }
            val smartBpms = IntArray(BassSettings.profiles.size)
            val smartConfidence = IntArray(BassSettings.profiles.size)
            val sustainSince = LongArray(BassSettings.profiles.size)
            val sustainActive = BooleanArray(BassSettings.profiles.size)
            val hapticState = HapticState()
            var filled = 0
            var emptyReads = 0
            var previousHighLevel = 0.0
            var lastDistortionAt = 0L
            while (running) {
                val count = try { record.read(readBuffer, 0, readBuffer.size, AudioRecord.READ_BLOCKING) } catch (_: Exception) { -1 }
                if (count <= 0) {
                    emptyReads++
                    if (emptyReads >= 10) {
                        try { vibrator?.cancel() } catch (_: Exception) {}
                        hapticState.activeSustainBand = -1
                        hapticState.beatUntil = 0L
                    }
                    try { Thread.sleep(20) } catch (_: InterruptedException) {}
                    continue
                }
                emptyReads = 0
                var offset = 0
                while (offset < count && running) {
                    val copy = minOf(fftSize - filled, count - offset)
                    System.arraycopy(readBuffer, offset, samples, filled, copy)
                    filled += copy; offset += copy
                    if (filled == fftSize) {
                        // One FFT pass is the single source of truth for both the EQ/haptic
                        // display path and Smart Melody. Raw spectral bands are never altered by
                        // haptic gains, thresholds, curves, or enabled toggles.
                        val analysisRaw = BassFft.levels(samples, SAMPLE_RATE, prefs, analysisOnly = true)
                        val raw = BassFft.applyOutputSettings(analysisRaw, prefs)
                        val factor = prefs.getInt("smoothing", 68).coerceIn(0, 95) / 100.0
                        val levels = IntArray(raw.size) { i ->
                            smooth[i] = smooth[i] * factor + raw[i] * (1.0 - factor)
                            smooth[i].toInt().coerceIn(0, 100)
                        }
                        val beatLevels = IntArray(raw.size) { raw[it].toInt().coerceIn(0, 100) }
                        val highFlux = ((raw.getOrNull(4) ?: 0.0) - previousHighLevel).coerceAtLeast(0.0)
                        previousHighLevel = raw.getOrNull(4) ?: 0.0
                        val hapticStates = IntArray(raw.size)
                        val hapticDurations = LongArray(raw.size)
                        val operationMode = BassSettings.prefs(this@BassCaptureService).getString("operation_mode", "smart_beat") ?: "smart_beat"
                        // Smart Melody consumes the exact same five-band FFT frame as the EQ.
                        val melodyLevels = analysisRaw.map { it.toInt().coerceIn(0, 100) }.toIntArray()
                        MelodyEngine.processFrame(this@BassCaptureService, melodyLevels, vibrator,
                            playHaptics = operationMode == "smart_melody")
                        val mergedCount = if (operationMode == "smart_melody") 0 else
                            applyHaptics(beatLevels, noiseFloor, peakSinceBeat, armed, lastBeatAt,
                                sustainSince, sustainActive, hapticState, hapticStates, hapticDurations, beatTimes, smartBpms, smartConfidence)
                        val fxPrefs = BassSettings.prefs(this@BassCaptureService)
                        val fxNow = System.currentTimeMillis()
                        val fxEnabled = operationMode != "smart_melody" && fxPrefs.getBoolean("high_fx_enabled", true) &&
                            BassSettings.enabled(fxPrefs, "high") && BassSettings.beatEnabled(fxPrefs, "high")
                        val fxThreshold = fxPrefs.getInt("high_fx_threshold", 7).coerceIn(3, 24)
                        if (fxEnabled && mergedCount == 0 && fxNow >= hapticState.beatUntil && highFlux >= fxThreshold &&
                            (beatLevels.getOrNull(4) ?: 0) >= 9 && fxNow - lastDistortionAt >= 78L) {
                            val fxGain = fxPrefs.getInt("band_high_smart_gain", 100).coerceIn(50, 200) / 100.0
                            val fxStrength = (highFlux * fxGain * fxPrefs.getInt(KEY_INTENSITY, 65) / 65.0).toInt().coerceIn(22, 100)
                            try {
                                vibrator?.cancel()
                                vibrator?.vibrate(createDistortionEffect(fxStrength))
                                hapticState.activeSustainBand = -1
                                hapticState.beatUntil = fxNow + 142L
                                hapticStates[4] = 7
                                hapticDurations[4] = 132L
                                lastDistortionAt = fxNow
                            } catch (_: Exception) {}
                        }
                        sendBroadcast(Intent(ACTION_LEVEL).setPackage(packageName)
                            .putExtra(EXTRA_LEVEL, levels.maxOrNull() ?: 0)
                            .putExtra(EXTRA_BANDS, levels)
                            .putExtra(EXTRA_HAPTIC_STATE, hapticStates)
                            .putExtra(EXTRA_HAPTIC_DURATION, hapticDurations)
                            .putExtra(EXTRA_FRAME_DURATION, (fftSize * 1000L / SAMPLE_RATE).coerceAtLeast(1L))
                            .putExtra(EXTRA_SMART_BPM, smartBpms)
                            .putExtra(EXTRA_SMART_CONFIDENCE, smartConfidence)
                            .putExtra(EXTRA_MERGED_COUNT, mergedCount))
                        filled = 0
                    }
                }
            }
        }.apply { name = "BassTouch-AudioCapture"; start() }
    }

    /**
     * Beat mode reacts to transients. Sustain mode reacts to a high energy
     * level held for a configured time. One physical actuator means the
     * strongest beat temporarily takes priority over a sustained vibration.
     */
    private fun applyHaptics(
        levels: IntArray,
        noiseFloor: DoubleArray,
        peakSinceBeat: DoubleArray,
        armed: BooleanArray,
        lastBeatAt: LongArray,
        sustainSince: LongArray,
        sustainActive: BooleanArray,
        state: HapticState,
        visualState: IntArray,
        visualDuration: LongArray,
        beatTimes: Array<MutableList<Long>>,
        smartBpms: IntArray,
        smartConfidence: IntArray
    ): Int {
        visualState.fill(0)
        visualDuration.fill(0L)
        val prefs = BassSettings.prefs(this)
        val v = vibrator ?: return 0
        if (!prefs.getBoolean(KEY_HAPTIC, true)) {
            if (state.activeSustainBand != -1) v.cancel()
            state.activeSustainBand = -1
            state.beatUntil = 0L
            return 0
        }
        val globalIntensity = prefs.getInt(KEY_INTENSITY, 65).coerceIn(0, 150)
        val now = System.currentTimeMillis()
        val beatCandidates = mutableListOf<Pair<Int, Int>>()

        levels.indices.forEach { i ->
            val band = BassSettings.profiles[i]
            val level = levels[i].toDouble()
            if (!BassSettings.enabled(prefs, band.id)) {
                sustainSince[i] = 0L
                sustainActive[i] = false
                return@forEach
            }

            // Sustain detector: threshold crossing must persist for the hold
            // duration; a lower release threshold prevents rapid on/off chatter.
            if (BassSettings.sustainEnabled(prefs, band.id)) {
                val smartSustain = prefs.getString("operation_mode", "smart_beat") == "smart_beat" && prefs.getBoolean("band_${band.id}_smart_accepted", false)
                val sustainThreshold = BassSettings.sustainThreshold(prefs, band.id).coerceIn(1, 100).toDouble() * if (smartSustain) 0.88 else 1.0
                if (level >= sustainThreshold) {
                    if (sustainSince[i] == 0L) sustainSince[i] = now
                    if (now - sustainSince[i] >= (BassSettings.sustainHold(prefs, band.id).coerceIn(80, 2000) * if (smartSustain) 0.85 else 1.0).toLong()) {
                        sustainActive[i] = true
                    }
                } else if (level < sustainThreshold * 0.78) {
                    sustainSince[i] = 0L
                    sustainActive[i] = false
                }
            } else {
                sustainSince[i] = 0L
                sustainActive[i] = false
            }

            // Beat detector from v0.3, independently armed for every band.
            val smartAccepted = prefs.getString("operation_mode", "smart_beat") == "smart_beat" && prefs.getBoolean("band_${band.id}_smart_accepted", false)
            val smartGain = if (smartAccepted) prefs.getInt("band_${band.id}_smart_gain", 100).coerceIn(50, 200) / 100.0 else 1.0
            val baseThreshold = BassSettings.threshold(prefs, band.id).toDouble() * if (smartAccepted) 0.78 else 1.0
            val baseSensitivity = prefs.getInt("band_${band.id}_beat_sensitivity", 7).coerceIn(1, 40).toDouble() * if (smartAccepted) 0.72 else 1.0
            val smartBpm = prefs.getInt("band_${band.id}_smart_bpm", 0).coerceIn(40, 240)
            val period = if (smartBpm > 0) 60000L / smartBpm else 0L
            val elapsed = if (lastBeatAt[i] > 0L) now - lastBeatAt[i] else Long.MAX_VALUE
            val phase = if (period > 0L && lastBeatAt[i] > 0L) elapsed % period else Long.MAX_VALUE
            val smartWindow = smartAccepted && period > 0L && lastBeatAt[i] > 0L && (phase <= 100L || phase >= period - 100L)
            val threshold = if (smartWindow) baseThreshold * 0.88 else baseThreshold
            val sensitivity = if (smartWindow) baseSensitivity * 0.62 else baseSensitivity
            if (!BassSettings.beatEnabled(prefs, band.id)) {
                armed[i] = true
                peakSinceBeat[i] = 0.0
            }
            if (!armed[i] && (level < peakSinceBeat[i] * 0.55 || level < threshold * 0.65)) {
                armed[i] = true
                peakSinceBeat[i] = 0.0
            }
            noiseFloor[i] = if (level < noiseFloor[i]) {
                noiseFloor[i] * 0.88 + level * 0.12
            } else {
                noiseFloor[i] * 0.985 + level * 0.015
            }
            val prominence = level - noiseFloor[i]
            val configuredCooldown = (BassSettings.cooldown(prefs, band.id).coerceIn(60, 800) * if (smartAccepted) 0.78 else 1.0).toLong().coerceAtLeast(48L)
            val minInterval = if (smartAccepted && period > 0L) minOf(configuredCooldown, (period * 0.72).toLong()) else configuredCooldown
            if (BassSettings.beatEnabled(prefs, band.id) && armed[i] &&
                level >= threshold.coerceAtLeast(3.0) &&
                prominence >= sensitivity && now - lastBeatAt[i] >= minInterval
            ) {
                armed[i] = false
                peakSinceBeat[i] = level
                lastBeatAt[i] = now
                val history = beatTimes[i]
                history.add(now)
                while (history.size > 9) history.removeAt(0)
                val intervals = history.zipWithNext { a, b -> b - a }.filter { it in 250L..1500L }
                if (intervals.size >= 3) {
                    val sorted = intervals.sorted()
                    val median = sorted[sorted.size / 2]
                    val bpm = (60000.0 / median).toInt().coerceIn(40, 240)
                    val consistent = intervals.count { kotlin.math.abs(it - median).toDouble() <= median * 0.18 }
                    smartBpms[i] = bpm
                    smartConfidence[i] = (consistent * 100 / intervals.size).coerceIn(0, 100)
                }
                val bandIntensity = BassSettings.beatIntensity(prefs, band.id).coerceIn(0, 150) * if (smartAccepted) 1.18 else 1.0
                val smartBoost = if (smartWindow) 1.25 else 1.0
                val strength = (level * globalIntensity / 100.0 * bandIntensity / 100.0 * smartGain * smartBoost).toInt().coerceIn(0, 100)
                if (strength > 0) {
                    val style = if (smartAccepted) "thud2" else BassSettings.beatStyle(prefs, band)
                    visualDuration[i] = when {
                        style == "thud2" -> 42L + BassSettings.thud2Sustain(prefs, band.id)
                        style == "primitive_${VibrationEffect.Composition.PRIMITIVE_THUD}" -> 65L
                        else -> BassSettings.beatDuration(prefs, band.id).coerceIn(10, 300).toLong()
                    }
                    beatCandidates.add(i to strength)
                    visualState[i] = 3 // Detected, waiting for output arbitration.
                }
            } else if (!armed[i] && level > peakSinceBeat[i]) {
                peakSinceBeat[i] = level
            }
        }

        // Never interrupt a beat cluster already sent to the single actuator.
        // New detections remain visible as detected-but-not-played in the visualizer.
        if (beatCandidates.isNotEmpty() && now < state.beatUntil) {
            sustainActive.indices.filter { sustainActive[it] }.forEach { if (visualState[it] == 0) visualState[it] = 5 }
            return 0
        }

        // Thud 2 is a dynamic multi-band mode. Every simultaneous band
        // configured as Thud 2 (or the original Thud primitive) contributes
        // one short hit; intensity is preserved per band instead of ranking
        // the candidates down to a single winner.
        val dynamicThuds = beatCandidates.filter { (index, _) ->
            val id = BassSettings.profiles[index].id
            prefs.getBoolean("band_${id}_smart_accepted", false) || run {
                val style = BassSettings.beatStyle(prefs, BassSettings.profiles[index])
                style == "thud2" || style == "primitive_${VibrationEffect.Composition.PRIMITIVE_THUD}"
            }
        }.sortedBy { it.first }

        if (dynamicThuds.isNotEmpty()) {
            var dynamicPlayed = true
            try {
                v.cancel() // Clear any previous repeating/queued actuator effect.
                v.vibrate(createDynamicThudEffect(v, dynamicThuds, prefs))
            } catch (_: Exception) {
                dynamicPlayed = false
                val fallback = dynamicThuds.first()
                try { v.vibrate(VibrationEffect.createOneShot(28L, (fallback.second * 2.55).toInt().coerceIn(1, 255))) } catch (_: Exception) {}
            }
            val tails = dynamicThuds.map { (index, _) ->
                if (prefs.getBoolean("band_${BassSettings.profiles[index].id}_smart_accepted", false) || BassSettings.beatStyle(prefs, BassSettings.profiles[index]) == "thud2")
                    (BassSettings.thud2Sustain(prefs, BassSettings.profiles[index].id) * 1.15).toInt().coerceAtMost(300) else 0
            }
            val mergedDuration = 42L + (tails.maxOrNull() ?: 0).toLong()
            dynamicThuds.forEachIndexed { order, (index, _) ->
                if (dynamicPlayed || order == 0) {
                    visualState[index] = if (dynamicThuds.size > 1) 6 else 1
                    visualDuration[index] = mergedDuration
                } else {
                    visualState[index] = 3
                }
            }
            val effectDuration = mergedDuration
            state.beatUntil = now + effectDuration + 90L
            state.activeSustainBand = -1
            sustainActive.indices.filter { sustainActive[it] }.forEach { if (visualState[it] == 0) visualState[it] = 5 }
            return if (dynamicPlayed) dynamicThuds.size else 1
        }

        // Other legacy patterns retain their existing single-winner behavior.
        val selectedBeat = beatCandidates.maxByOrNull { it.second }
        if (selectedBeat != null) {
            val band = BassSettings.profiles[selectedBeat.first]
            val strength = selectedBeat.second
            val duration = BassSettings.beatDuration(prefs, band.id).coerceIn(10, 300).toLong()
            val amplitude = (strength * 2.55).toInt().coerceIn(1, 255)
            val style = BassSettings.beatStyle(prefs, band)
            try {
                v.cancel() // Do not let a previous repeating sustain overlap this beat.
                v.vibrate(createBeatEffect(v, style, duration, amplitude, strength))
            } catch (_: Exception) {
                try { v.vibrate(VibrationEffect.createOneShot(duration, VibrationEffect.DEFAULT_AMPLITUDE)) } catch (_: Exception) {}
            }
            val effectDuration = when (style) {
                "triple_tap" -> 160L
                "waveform" -> duration + 35L + duration / 2L
                else -> duration
            }
            visualState[selectedBeat.first] = 1
            visualDuration[selectedBeat.first] = effectDuration
            state.beatUntil = now + effectDuration + 100L
            state.activeSustainBand = -1
            sustainActive.indices.filter { sustainActive[it] }.forEach { if (visualState[it] == 0) visualState[it] = 5 }
            return 1
        }

        if (now < state.beatUntil) {
            sustainActive.indices.filter { sustainActive[it] }.forEach { visualState[it] = 5 }
            return 0
        }

        // If several bands are sustained, the strongest one owns the actuator.
        val sustained = levels.indices
            .filter { sustainActive[it] }
            .maxByOrNull { levels[it] }

        if (sustained == null) {
            if (state.activeSustainBand != -1) {
                try { v.cancel() } catch (_: Exception) {}
                state.activeSustainBand = -1
            }
            return 0
        }

        if (state.activeSustainBand != sustained) {
            val band = BassSettings.profiles[sustained]
            val smartSustain = prefs.getString("operation_mode", "smart_beat") == "smart_beat" && prefs.getBoolean("band_${band.id}_smart_accepted", false)
            val bandIntensity = BassSettings.sustainIntensity(prefs, band.id).coerceIn(0, 150) * if (smartSustain) 1.15 else 1.0
            val smartGain = if (smartSustain) prefs.getInt("band_${band.id}_smart_gain", 100).coerceIn(50, 200) / 100.0 else 1.0
            val strength = (levels[sustained] * globalIntensity / 100.0 * bandIntensity / 100.0 * smartGain)
                .toInt().coerceIn(0, 100)
            if (strength <= 0) {
                if (state.activeSustainBand != -1) v.cancel()
                state.activeSustainBand = -1
                return 0
            }
            val amplitude = (strength * 2.55).toInt().coerceIn(1, 255)
            try {
                v.vibrate(createSustainEffect(BassSettings.sustainStyle(prefs, band.id), amplitude))
                state.activeSustainBand = sustained
            } catch (_: Exception) {
                try { v.vibrate(VibrationEffect.createOneShot(700, VibrationEffect.DEFAULT_AMPLITUDE)) } catch (_: Exception) {}
                state.activeSustainBand = sustained
            }
        }
        sustainActive.indices.filter { sustainActive[it] }.forEach { index ->
            visualState[index] = if (index == sustained) 4 else 5
        }
        return 0
    }

    private fun createDistortionEffect(strength: Int): VibrationEffect {
        val a = (strength * 2.55).toInt().coerceIn(1, 255)
        return VibrationEffect.createWaveform(
            longArrayOf(0, 12, 9, 20, 7, 11, 13, 24, 8, 14),
            intArrayOf(0, a, 0, (a * 0.42).toInt(), 0, (a * 0.92).toInt(), 0, (a * 0.58).toInt(), 0, (a * 0.78).toInt()), -1)
    }

    private fun createDynamicThudEffect(
        v: Vibrator,
        candidates: List<Pair<Int, Int>>,
        prefs: android.content.SharedPreferences
    ): VibrationEffect {
        // A single actuator cannot represent several bands independently.
        // Merge simultaneous candidates into one short tactile event so no
        // delayed sub-hits can remain queued after the music has moved on.
        val peak = kotlin.math.sqrt(candidates.sumOf { it.second.toDouble() * it.second }).toInt().coerceIn(1, 100)
        val tail = candidates.maxOfOrNull { (index, _) ->
            val band = BassSettings.profiles[index]
            if (BassSettings.beatStyle(prefs, band) == "thud2") BassSettings.thud2Sustain(prefs, band.id) else 0
        }?.coerceIn(0, 300) ?: 0
        val amplitude = (peak * 2.55).toInt().coerceIn(1, 255)
        if (tail == 0 && Build.VERSION.SDK_INT >= 30) {
            val thud = VibrationEffect.Composition.PRIMITIVE_THUD
            if (try { v.arePrimitivesSupported(thud).firstOrNull() == true } catch (_: Exception) { false }) {
                return VibrationEffect.startComposition()
                    .addPrimitive(thud, (peak / 100f).coerceIn(0.08f, 1f))
                    .compose()
            }
        }
        val timings = mutableListOf(0L, 28L, 14L)
        val amplitudes = mutableListOf(0, amplitude, 0)
        val steps = (tail + 19) / 20
        for (step in 0 until steps) {
            val duration = minOf(20, tail - step * 20).toLong()
            val progress = (step + 1).toFloat() / steps
            val envelope = 0.58f * (1f - progress) + 0.12f
            timings.add(duration)
            amplitudes.add((amplitude * envelope).toInt().coerceIn(1, 255))
        }
        return VibrationEffect.createWaveform(timings.toLongArray(), amplitudes.toIntArray(), -1)
    }

    private fun createBeatEffect(v: Vibrator, style: String, duration: Long, amplitude: Int, strength: Int): VibrationEffect {
        val a = amplitude.coerceIn(1, 255)
        return when {
            style == "thud2" -> VibrationEffect.createWaveform(
                longArrayOf(0, 26, 20, 26, 20, 26),
                intArrayOf(0, a, 0, (a * 0.78).toInt().coerceAtLeast(1), 0, (a * 0.58).toInt().coerceAtLeast(1)), -1)
            style == "triple_tap" -> VibrationEffect.createWaveform(
                longArrayOf(0, 28, 38, 28, 38, 28),
                intArrayOf(0, a, 0, (a * 0.82).toInt().coerceAtLeast(1), 0, (a * 0.65).toInt().coerceAtLeast(1)), -1)
            style == "waveform" -> VibrationEffect.createWaveform(
                longArrayOf(0, duration, 35, duration / 2),
                intArrayOf(0, a, 0, (a * 0.65).toInt().coerceAtLeast(1)), -1)
            style.startsWith("primitive_") && Build.VERSION.SDK_INT >= 30 -> {
                val primitive = style.removePrefix("primitive_").toIntOrNull()
                if (primitive != null && v.arePrimitivesSupported(primitive).firstOrNull() == true)
                    VibrationEffect.startComposition().addPrimitive(primitive, (strength / 100f).coerceIn(0.1f, 1f)).compose()
                else VibrationEffect.createOneShot(duration, a)
            }
            else -> VibrationEffect.createOneShot(duration, a)
        }
    }

    private fun createSustainEffect(style: String, amplitude: Int): VibrationEffect {
        val a = amplitude.coerceIn(1, 255)
        return when (style) {
            "soft_pulse" -> VibrationEffect.createWaveform(
                longArrayOf(0, 500, 220, 500),
                intArrayOf(0, (a * 0.55).toInt().coerceAtLeast(1), 0, a), 0)
            "slow_pulse" -> VibrationEffect.createWaveform(
                longArrayOf(0, 800, 350),
                intArrayOf(0, a, 0), 0)
            "sine_wave" -> createSineWaveform(a, 1, 0)
            else -> VibrationEffect.createWaveform(longArrayOf(0, 1000), intArrayOf(0, a), 0)
        }
    }

    private fun createSineWaveform(amplitude: Int, cycles: Int, repeatIndex: Int): VibrationEffect {
        val stepsPerCycle = 24
        val totalSteps = stepsPerCycle * cycles.coerceAtLeast(1)
        val timings = LongArray(totalSteps) { 50L }
        val amplitudes = IntArray(totalSteps) { index ->
            val phase = 2.0 * PI * (index % stepsPerCycle) / stepsPerCycle - PI / 2.0
            (amplitude * ((kotlin.math.sin(phase) + 1.0) / 2.0)).toInt().coerceIn(0, 255)
        }
        return VibrationEffect.createWaveform(timings, amplitudes, repeatIndex)
    }

    private fun stopCapture() {
        try { MelodyEngine.persistSession(this) } catch (_: Exception) {}
        running = false
        isCapturing = false
        try { audioRecord?.stop() } catch (_: Exception) {}
        try { captureThread?.join(500) } catch (_: Exception) {}
        captureThread = null
        try { audioRecord?.release() } catch (_: Exception) {}
        audioRecord = null
        try { projection?.stop() } catch (_: Exception) {}
        projection = null
        try { vibrator?.cancel() } catch (_: Exception) {}
        vibrator = null
        stopForeground(STOP_FOREGROUND_REMOVE)
    }
    override fun onDestroy() { stopCapture(); super.onDestroy() }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val channel = NotificationChannel(CHANNEL_ID, "BassTouch audio capture", NotificationManager.IMPORTANCE_LOW)
                .apply { description = "BassTouch is analyzing audio playback." }
            (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).createNotificationChannel(channel)
        }
    }
    private fun buildNotification(): Notification {
        val builder = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL_ID) else {
            @Suppress("DEPRECATION") Notification.Builder(this)
        }
        return builder.setContentTitle("BassTouch is active").setContentText("Analyzing configurable frequency bands")
            .setSmallIcon(android.R.drawable.ic_media_play).setOngoing(true).build()
    }
}

private object BassFft {
    fun levels(input: ShortArray, sampleRate: Int, prefs: android.content.SharedPreferences, analysisOnly: Boolean = false): DoubleArray {
        val n = input.size
        val real = DoubleArray(n); val imag = DoubleArray(n)
        var mean = 0.0
        for (sample in input) mean += sample.toDouble()
        mean /= n
        for (i in 0 until n) {
            val window = 0.5 * (1.0 - cos(2.0 * PI * i / (n - 1)))
            real[i] = ((input[i] - mean) / 32768.0) * window
        }
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
            j = j xor bit
            if (i < j) {
                val tr = real[i]; real[i] = real[j]; real[j] = tr
                val ti = imag[i]; imag[i] = imag[j]; imag[j] = ti
            }
        }
        var len = 2
        while (len <= n) {
            val angle = -2.0 * PI / len
            val wrLen = cos(angle); val wiLen = kotlin.math.sin(angle)
            var start = 0
            while (start < n) {
                var wr = 1.0; var wi = 0.0
                for (k in 0 until len / 2) {
                    val uR = real[start + k]; val uI = imag[start + k]
                    val vR = real[start + k + len / 2] * wr - imag[start + k + len / 2] * wi
                    val vI = real[start + k + len / 2] * wi + imag[start + k + len / 2] * wr
                    real[start + k] = uR + vR; imag[start + k] = uI + vI
                    real[start + k + len / 2] = uR - vR; imag[start + k + len / 2] = uI - vI
                    val next = wr * wrLen - wi * wiLen
                    wi = wr * wiLen + wi * wrLen; wr = next
                }
                start += len
            }
            len = len shl 1
        }
        val baseLevels = BassSettings.profiles.map { band ->
            val first = ceil(BassSettings.low(prefs, band).toDouble() / n * n / sampleRate).toInt().coerceAtLeast(1)
            val last = floor(BassSettings.high(prefs, band).toDouble() * n / sampleRate).toInt().coerceAtMost(n / 2 - 1)
            if (last < first) return@map 0.0
            var energy = 0.0; var bins = 0
            for (bin in first..last) {
                val magnitude = sqrt(real[bin] * real[bin] + imag[bin] * imag[bin]) * 2.0 / n
                energy += magnitude * magnitude; bins++
            }
            val rms = if (bins > 0) sqrt(energy / bins) else 0.0
            val db = 20.0 * log10(rms + 1e-9)
            (((db + 72.0) / 72.0) * 100.0).coerceIn(0.0, 100.0)
        }.toDoubleArray()
        return if (analysisOnly) baseLevels else applyOutputSettings(baseLevels, prefs)
    }

    fun applyOutputSettings(baseLevels: DoubleArray, prefs: android.content.SharedPreferences): DoubleArray {
        val globalGain = prefs.getInt("global_gain", 100).coerceIn(0, 300) / 100.0
        return BassSettings.profiles.mapIndexed { index, band ->
            val base = baseLevels.getOrElse(index) { 0.0 }
            if (!BassSettings.enabled(prefs, band.id)) return@mapIndexed 0.0
            val smart = prefs.getString("operation_mode", "smart_beat") == "smart_beat" && prefs.getBoolean("band_${band.id}_smart_accepted", false)
            val rangeFactor = if (smart) 1.06 else 1.0
            val first = ceil(BassSettings.low(prefs, band).toDouble() / rangeFactor).toInt().coerceAtLeast(1)
            val last = floor(BassSettings.high(prefs, band).toDouble() * rangeFactor).toInt()
            // Band ranges have already been applied during the shared FFT pass.
            val smartGain = if (smart) prefs.getInt("band_${band.id}_smart_gain", 100).coerceIn(50, 200) / 100.0 else 1.0
            val gained = base * BassSettings.gain(prefs, band.id) / 100.0 * globalGain * smartGain * if (smart) 1.10 else 1.0
            val threshold = BassSettings.threshold(prefs, band.id).toDouble() * if (smart) 0.82 else 1.0
            val normalized = ((gained - threshold) / (100.0 - threshold).coerceAtLeast(1.0)).coerceIn(0.0, 1.0)
            normalized.pow((BassSettings.curve(prefs, band.id) * if (smart) 0.88f else 1.0f).coerceIn(0.25f, 3f).toDouble()).coerceIn(0.0, 1.0) * 100.0
        }.toDoubleArray()
    }
}
