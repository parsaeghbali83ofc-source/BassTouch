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
    private var lastHapticAt = 0L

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
                        applyHaptics(levels)
                        filled = 0
                    }
                }
            }
        }.apply { name = "BassTouch-AudioCapture"; start() }
    }

    private fun applyHaptics(levels: IntArray) {
        val prefs = BassSettings.prefs(this)
        if (!prefs.getBoolean(KEY_HAPTIC, true)) return
        val intensity = prefs.getInt(KEY_INTENSITY, 65).coerceIn(0, 100)
        val gain = prefs.getInt("global_gain", 100).coerceIn(0, 300)
        val adjusted = levels.map { (it * intensity / 100.0 * gain / 100.0).toInt().coerceIn(0, 100) }
        val selected = adjusted.indices.maxByOrNull { adjusted[it] } ?: return
        val scaled = adjusted[selected]
        if (scaled < 3) return
        val band = BassSettings.profiles[selected]
        val now = System.currentTimeMillis()
        if (now - lastHapticAt < BassSettings.cooldown(prefs, band.id)) return
        lastHapticAt = now
        val duration = BassSettings.duration(prefs, band.id).coerceIn(10, 250).toLong()
        val amplitude = (scaled * 2.55).toInt().coerceIn(1, 255)
        val v = vibrator ?: return
        try {
            val style = BassSettings.style(prefs, band)
            val effect = when {
                style == "waveform" -> VibrationEffect.createWaveform(longArrayOf(0, duration, 35, duration / 2),
                    intArrayOf(0, amplitude, 0, (amplitude * 0.65).toInt().coerceAtLeast(1)), -1)
                style.startsWith("primitive_") && Build.VERSION.SDK_INT >= 30 -> {
                    val primitive = style.removePrefix("primitive_").toIntOrNull()
                    if (primitive != null && v.arePrimitivesSupported(primitive).firstOrNull() == true)
                        VibrationEffect.startComposition().addPrimitive(primitive, (scaled / 100f).coerceIn(0.1f, 1f)).compose()
                    else VibrationEffect.createOneShot(duration, amplitude)
                }
                else -> VibrationEffect.createOneShot(duration, amplitude)
            }
            v.vibrate(effect)
        } catch (_: Exception) {
            try { v.vibrate(VibrationEffect.createOneShot(duration, VibrationEffect.DEFAULT_AMPLITUDE)) } catch (_: Exception) {}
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
            val base = (((db + 58.0) / 43.0) * 100.0).coerceIn(0.0, 100.0)
            val gained = base * BassSettings.gain(prefs, band.id) / 100.0 * globalGain
            val threshold = BassSettings.threshold(prefs, band.id).toDouble()
            val normalized = ((gained - threshold) / (100.0 - threshold).coerceAtLeast(1.0)).coerceIn(0.0, 1.0)
            normalized.pow(BassSettings.curve(prefs, band.id).coerceIn(0.25f, 3f)).coerceIn(0.0, 1.0) * 100.0
        }.toDoubleArray()
    }
}
