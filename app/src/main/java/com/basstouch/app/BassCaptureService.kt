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
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
        const val PREFS = BassSettings.PREFS
        const val KEY_INTENSITY = "intensity"
        const val KEY_HAPTIC = "haptic_enabled"
        private const val CHANNEL_ID = "basstouch_capture"
        private const val NOTIFICATION_ID = 73
        private const val SAMPLE_RATE = 44100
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
        record.startRecording()
        captureThread = Thread {
            val samples = ShortArray(fftSize)
            val readBuffer = ShortArray(fftSize)
            val smooth = DoubleArray(BassSettings.profiles.size)
            val noiseFloor = DoubleArray(BassSettings.profiles.size)
            val peakSinceBeat = DoubleArray(BassSettings.profiles.size)
            val armed = BooleanArray(BassSettings.profiles.size) { true }
            val lastBeatAt = LongArray(BassSettings.profiles.size)
            val sustainSince = LongArray(BassSettings.profiles.size)
            val sustainActive = BooleanArray(BassSettings.profiles.size)
            val hapticState = HapticState()
            var filled = 0
            while (running) {
                val count = try { record.read(readBuffer, 0, readBuffer.size, AudioRecord.READ_BLOCKING) } catch (_: Exception) { -1 }
                if (count <= 0) { try { Thread.sleep(20) } catch (_: InterruptedException) {}; continue }
                var offset = 0
                while (offset < count && running) {
                    val copy = minOf(fftSize - filled, count - offset)
                    System.arraycopy(readBuffer, offset, samples, filled, copy)
                    filled += copy; offset += copy
                    if (filled == fftSize) {
                        val raw = BassFft.levels(samples, SAMPLE_RATE, prefs)
                        val factor = prefs.getInt("smoothing", 68).coerceIn(0, 95) / 100.0
                        val levels = IntArray(raw.size) { i ->
                            smooth[i] = smooth[i] * factor + raw[i] * (1.0 - factor)
                            smooth[i].toInt().coerceIn(0, 100)
                        }
                        sendBroadcast(Intent(ACTION_LEVEL).setPackage(packageName)
                            .putExtra(EXTRA_LEVEL, levels.maxOrNull() ?: 0).putExtra(EXTRA_BANDS, levels))
                        val beatLevels = IntArray(raw.size) { raw[it].toInt().coerceIn(0, 100) }
                        applyHaptics(beatLevels, noiseFloor, peakSinceBeat, armed, lastBeatAt,
                            sustainSince, sustainActive, hapticState)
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
        state: HapticState
    ) {
        val prefs = BassSettings.prefs(this)
        val v = vibrator ?: return
        if (!prefs.getBoolean(KEY_HAPTIC, true)) {
            if (state.activeSustainBand != -1) v.cancel()
            state.activeSustainBand = -1
            state.beatUntil = 0L
            return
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
                val sustainThreshold = BassSettings.sustainThreshold(prefs, band.id).coerceIn(1, 100).toDouble()
                if (level >= sustainThreshold) {
                    if (sustainSince[i] == 0L) sustainSince[i] = now
                    if (now - sustainSince[i] >= BassSettings.sustainHold(prefs, band.id).coerceIn(80, 2000)) {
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
            val threshold = BassSettings.threshold(prefs, band.id).toDouble()
            val sensitivity = prefs.getInt("band_${band.id}_beat_sensitivity", 7).coerceIn(1, 40).toDouble()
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
            val minInterval = BassSettings.cooldown(prefs, band.id).coerceIn(60, 800)
            if (armed[i] && level >= threshold.coerceAtLeast(3.0) &&
                prominence >= sensitivity && now - lastBeatAt[i] >= minInterval
            ) {
                armed[i] = false
                peakSinceBeat[i] = level
                lastBeatAt[i] = now
                val bandIntensity = BassSettings.beatIntensity(prefs, band.id).coerceIn(0, 150)
                val strength = (level * globalIntensity / 100.0 * bandIntensity / 100.0).toInt().coerceIn(0, 100)
                if (strength > 0) beatCandidates.add(i to strength)
            } else if (!armed[i] && level > peakSinceBeat[i]) {
                peakSinceBeat[i] = level
            }
        }

        // Beat events have priority; on a single-motor phone, two independent
        // haptic patterns cannot physically run at the same time.
        val selectedBeat = beatCandidates.maxByOrNull { it.second }
        if (selectedBeat != null) {
            val band = BassSettings.profiles[selectedBeat.first]
            val strength = selectedBeat.second
            val duration = BassSettings.beatDuration(prefs, band.id).coerceIn(10, 300).toLong()
            val amplitude = (strength * 2.55).toInt().coerceIn(1, 255)
            val style = BassSettings.beatStyle(prefs, band)
            try {
                v.vibrate(createBeatEffect(v, style, duration, amplitude, strength))
            } catch (_: Exception) {
                try { v.vibrate(VibrationEffect.createOneShot(duration, VibrationEffect.DEFAULT_AMPLITUDE)) } catch (_: Exception) {}
            }
            state.beatUntil = now + duration + 100L
            state.activeSustainBand = -1
            return
        }

        if (now < state.beatUntil) return

        // If several bands are sustained, the strongest one owns the actuator.
        val sustained = levels.indices
            .filter { sustainActive[it] }
            .maxByOrNull { levels[it] }

        if (sustained == null) {
            if (state.activeSustainBand != -1) {
                try { v.cancel() } catch (_: Exception) {}
                state.activeSustainBand = -1
            }
            return
        }

        if (state.activeSustainBand != sustained) {
            val band = BassSettings.profiles[sustained]
            val bandIntensity = BassSettings.sustainIntensity(prefs, band.id).coerceIn(0, 150)
            val strength = (levels[sustained] * globalIntensity / 100.0 * bandIntensity / 100.0)
                .toInt().coerceIn(0, 100)
            if (strength <= 0) {
                if (state.activeSustainBand != -1) v.cancel()
                state.activeSustainBand = -1
                return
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
    }

    private fun createBeatEffect(v: Vibrator, style: String, duration: Long, amplitude: Int, strength: Int): VibrationEffect {
        val a = amplitude.coerceIn(1, 255)
        return when {
            style == "double_tap" -> VibrationEffect.createWaveform(
                longArrayOf(0, duration.coerceAtMost(90), 55, duration.coerceAtMost(90)),
                intArrayOf(0, a, 0, (a * 0.78).toInt().coerceAtLeast(1)), -1)
            style == "triple_tap" -> VibrationEffect.createWaveform(
                longArrayOf(0, 28, 38, 28, 38, 28),
                intArrayOf(0, a, 0, (a * 0.82).toInt(), 0, (a * 0.65).toInt()), -1)
            style == "heartbeat" -> VibrationEffect.createWaveform(
                longArrayOf(0, 75, 65, 145),
                intArrayOf(0, a, 0, (a * 0.82).toInt().coerceAtLeast(1)), -1)
            style == "rising" || style == "quick_rise" -> VibrationEffect.createWaveform(
                longArrayOf(0, 35, 25, 85),
                intArrayOf(0, (a * 0.35).toInt().coerceAtLeast(1), 0, a), -1)
            style == "waveform" -> VibrationEffect.createWaveform(
                longArrayOf(0, 45, 50, 45), intArrayOf(0, a, 0, (a * 0.7).toInt().coerceAtLeast(1)), -1)
            style == "soft_tap" -> VibrationEffect.createOneShot(duration, (a * 0.45).toInt().coerceAtLeast(1))
            style == "thud" -> VibrationEffect.createOneShot(duration.coerceAtLeast(65), a)
            style == "tick" || style == "click" -> VibrationEffect.createOneShot(duration.coerceAtMost(45), a)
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
            else -> VibrationEffect.createWaveform(longArrayOf(0, 1000), intArrayOf(0, a), 0)
        }
    }

    private fun stopCapture() {
        running = false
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
    fun levels(input: ShortArray, sampleRate: Int, prefs: android.content.SharedPreferences): DoubleArray {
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
        val globalGain = prefs.getInt("global_gain", 100).coerceIn(0, 300) / 100.0
        return BassSettings.profiles.map { band ->
            if (!BassSettings.enabled(prefs, band.id)) return@map 0.0
            val first = ceil(BassSettings.low(prefs, band).toDouble() * n / sampleRate).toInt().coerceAtLeast(1)
            val last = floor(BassSettings.high(prefs, band).toDouble() * n / sampleRate).toInt().coerceAtMost(n / 2 - 1)
            if (last < first) return@map 0.0
            var energy = 0.0; var bins = 0
            for (bin in first..last) {
                val magnitude = sqrt(real[bin] * real[bin] + imag[bin] * imag[bin]) * 2.0 / n
                energy += magnitude * magnitude; bins++
            }
            val rms = if (bins > 0) sqrt(energy / bins) else 0.0
            val db = 20.0 * log10(rms + 1e-9)
            val base = (((db + 72.0) / 72.0) * 100.0).coerceIn(0.0, 100.0)
            val gained = base * BassSettings.gain(prefs, band.id) / 100.0 * globalGain
            val threshold = BassSettings.threshold(prefs, band.id).toDouble()
            val normalized = ((gained - threshold) / (100.0 - threshold).coerceAtLeast(1.0)).coerceIn(0.0, 1.0)
            normalized.pow(BassSettings.curve(prefs, band.id).coerceIn(0.25f, 3f).toDouble()).coerceIn(0.0, 1.0) * 100.0
        }.toDoubleArray()
    }
}
