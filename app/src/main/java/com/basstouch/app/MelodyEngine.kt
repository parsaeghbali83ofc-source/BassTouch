package com.basstouch.app

import android.content.ComponentName
import android.content.Context
import android.media.session.MediaSessionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.roundToInt

data class MelodyEvent(val at: Long, val duration: Int, val strength: Int, val kind: String)
data class SelfHealingReport(
    val accuracyPercent: Int?,
    val samples: Int,
    val matched: Int,
    val corrections: Int,
    val correctionTotalMs: Long,
    val maxAdjustmentMs: Long
)

data class MelodyPattern(
    val id: String,
    val name: String,
    val parentId: String?,
    val generation: Int,
    val approved: Boolean,
    val selected: Boolean,
    val events: List<MelodyEvent>,
    val cycleDurationMs: Long = 0L
)

/**
 * Smart Melody consumes the exact five EQ values broadcast by BassCaptureService.
 * Session frames are stored as JSON objects (not JSON strings inside a JSON array).
 * The reader also accepts the old string-wrapped format so existing local sessions survive.
 */
object MelodyEngine {
    const val ACTION_MELODY_HAPTIC = "com.basstouch.app.ACTION_MELODY_HAPTIC"
    const val EXTRA_MELODY_KIND = "extra_melody_kind"
    const val EXTRA_MELODY_DURATION = "extra_melody_duration"
    const val EXTRA_MELODY_STRENGTH = "extra_melody_strength"
    private const val STORE = "basstouch_melody_library"
    private const val LEARNING = "basstouch_learning_data"
    private var activeKey = ""
    private var previousEnergy = 0
    private var sessionStartElapsed = 0L
    private var sessionStartPlayback = -1L
    private var lastPlayedEventAt = -1L
    private var lastPlaybackPosition = -1L
    private var cachedPatternId = ""
    private var cachedPatternEvents: List<MelodyEvent> = emptyList()
    private var cachedPatternCycleDuration = 2000L
    @Volatile private var liveEnergy = 0
    @Volatile private var liveBeatIntervalMs = 0L
    private var lastLiveOnsetAt = 0L
    private val liveOnsets = mutableListOf<Long>()
    @Volatile private var liveOnsetPlaybackPosition = -1L
    @Volatile private var liveOnsetSequence = 0L
    private var processedOnsetSequence = 0L
    private val secondaryTimingAdjustments = mutableMapOf<Long, Long>()
    private var selfHealingObserved = 0
    private var selfHealingMatched = 0
    private var selfHealingCorrections = 0
    private var selfHealingCorrectionTotalMs = 0L
    private var selfHealingMaxAdjustmentMs = 0L

    // Playback has its own clock and thread; it never depends on receiving the next FFT frame.
    private var playbackThread: HandlerThread? = null
    private var playbackHandler: Handler? = null
    private var playbackRunnable: Runnable? = null
    private var playbackExpectedKey = ""
    private var playbackPatternId = ""
    private var playbackAnchorPosition = -1L
    private var playbackLastPosition = -1L
    private var playbackLastEventAbsolute = -1L
    private var playbackLastTrackCheck = 0L
    private var playbackTrackMatches = false

    private val session = mutableListOf<JSONObject>()

    fun currentMedia(context: Context): Pair<String, String> = try {
        val manager = context.getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager
        val sessions = manager.getActiveSessions(ComponentName(context, MediaAccessService::class.java))
        val controller = sessions.firstOrNull { it.playbackState?.state == android.media.session.PlaybackState.STATE_PLAYING }
            ?: sessions.firstOrNull()
        val metadata = controller?.metadata
        metadata?.getString(android.media.MediaMetadata.METADATA_KEY_TITLE).orEmpty() to
            metadata?.getString(android.media.MediaMetadata.METADATA_KEY_ARTIST).orEmpty()
    } catch (_: Exception) { "" to "" }

    fun currentPlaybackPosition(context: Context): Long {
        return try {
            val manager = context.getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager
            val state = manager.getActiveSessions(ComponentName(context, MediaAccessService::class.java))
                .firstOrNull { it.playbackState?.state == android.media.session.PlaybackState.STATE_PLAYING }?.playbackState
            if (state == null || state.position < 0L) -1L else
                state.position + (SystemClock.elapsedRealtime() - state.lastPositionUpdateTime).coerceAtLeast(0L)
        } catch (_: Exception) { -1L }
    }

    private fun identity(context: Context): Pair<String, String> {
        val prefs = BassSettings.prefs(context)
        val media = currentMedia(context)
        return media.first.ifBlank { prefs.getString("melody_manual_title", "").orEmpty().ifBlank { "جلسه بدون نام" } } to
            media.second.ifBlank { prefs.getString("melody_manual_artist", "").orEmpty() }
    }

    @Synchronized
    fun processFrame(context: Context, levels: IntArray, vibrator: Vibrator?, playHaptics: Boolean = true) {
        val prefs = BassSettings.prefs(context)
        val name = identity(context)
        val key = (name.first + "|" + name.second).lowercase().hashCode().toUInt().toString(16)
        val playback = currentPlaybackPosition(context)
        if (key != activeKey) {
            if (playbackPatternId.isNotBlank() && selfHealingObserved > 0)
                saveSelfHealingReport(context, playbackPatternId)
            persistSession(context)
            activeKey = key
            session.clear()
            session.addAll(readSession(context, key))
            previousEnergy = session.lastOrNull()?.optInt("e") ?: 0
            val lastSavedAt = session.lastOrNull()?.optLong("t", 0L) ?: 0L
            sessionStartElapsed = SystemClock.elapsedRealtime() - lastSavedAt
            sessionStartPlayback = playback.takeIf { it >= 0L }?.minus(lastSavedAt)?.coerceAtLeast(0L) ?: -1L
            lastPlayedEventAt = -1L
            lastPlaybackPosition = -1L
            cachedPatternId = ""
            cachedPatternEvents = emptyList()
            liveEnergy = 0
            liveBeatIntervalMs = 0L
            lastLiveOnsetAt = 0L
            liveOnsets.clear()
            liveOnsetPlaybackPosition = -1L
            liveOnsetSequence = 0L
            processedOnsetSequence = 0L
            secondaryTimingAdjustments.clear()
            selfHealingObserved = 0
            selfHealingMatched = 0
            selfHealingCorrections = 0
            selfHealingCorrectionTotalMs = 0L
            selfHealingMaxAdjustmentMs = 0L
        }
        prefs.edit()
            .putString("melody_current_title", name.first)
            .putString("melody_current_artist", name.second)
            .putString("melody_current_key", key)
            .apply()

        val safeBands = IntArray(5) { i -> levels.getOrElse(i) { 0 }.coerceIn(0, 100) }
        val channelMask = prefs.getInt("melody_eq_channel_mask", 31).coerceIn(0, 31)
        val weights = doubleArrayOf(1.35, 1.15, 1.0, 0.8, 0.65)
        val activeWeight = weights.indices.filter { (channelMask and (1 shl it)) != 0 }
            .sumOf { weights[it] }
        val energy = if (activeWeight <= 0.0) 0 else
            (weights.indices.filter { (channelMask and (1 shl it)) != 0 }
                .sumOf { safeBands[it] * weights[it] } / activeWeight)
                .toInt().coerceIn(0, 100)
        val delta = energy - previousEnergy
        val elapsed = (SystemClock.elapsedRealtime() - sessionStartElapsed).coerceAtLeast(0L)
        val relativePosition = if (playback >= 0L && sessionStartPlayback >= 0L)
            (playback - sessionStartPlayback).coerceAtLeast(0L) else elapsed
        val bandsJson = JSONArray()
        safeBands.forEach { bandsJson.put(it) }
        session.add(JSONObject()
            .put("t", relativePosition)
            .put("e", energy)
            .put("d", delta)
            .put("b", safeBands[0])
            .put("h", safeBands[4])
            .put("bands", bandsJson))
        if (session.size > 12000) session.removeAt(0)
        previousEnergy = energy
        updateLiveRhythm(energy, delta, playback)
        adaptSecondaryTiming(context, playback)

        // Persist frequently enough that the studio's live counters do not lag.
        if (session.size % 4 == 0) persistSession(context)
        // Playback is intentionally not called here. The independent scheduler owns output.
    }

    private fun updateLiveRhythm(energy: Int, delta: Int, playbackPosition: Long) {
        liveEnergy = energy.coerceIn(0, 100)
        val now = SystemClock.elapsedRealtime()
        if (energy >= 12 && delta >= 7 && now - lastLiveOnsetAt >= 180L) {
            if (lastLiveOnsetAt > 0L) {
                val interval = now - lastLiveOnsetAt
                if (interval in 300L..1200L) {
                    liveOnsets.add(interval)
                    while (liveOnsets.size > 7) liveOnsets.removeAt(0)
                    val sorted = liveOnsets.sorted()
                    val median = sorted[sorted.size / 2]
                    liveBeatIntervalMs = if (liveBeatIntervalMs == 0L) median
                        else (liveBeatIntervalMs * 0.65 + median * 0.35).toLong()
                }
            }
            lastLiveOnsetAt = now
            if (playbackPosition >= 0L) {
                liveOnsetPlaybackPosition = playbackPosition
                liveOnsetSequence++
            }
        }
    }

    /**
     * Low-gain online correction: bass anchors remain immutable; only upper/mid accents
     * may drift by at most 90 ms toward a nearby real onset. No regeneration is performed.
     */
    private fun adaptSecondaryTiming(context: Context, playbackPosition: Long) {
        if (playbackPosition < 0L || liveOnsetSequence == processedOnsetSequence) return
        processedOnsetSequence = liveOnsetSequence
        val prefs = BassSettings.prefs(context)
        if (!prefs.getBoolean("melody_self_healing_enabled", true)) return
        if (playbackPatternId.isBlank() || playbackAnchorPosition < 0L ||
            cachedPatternEvents.isEmpty()) return

        val baseCycle = cachedPatternCycleDuration.coerceAtLeast(1200L)
        val adaptation = prefs.getInt("melody_adaptation", 60).coerceIn(0, 100) / 100.0
        val tempoScale = if (adaptation > 0.0 && liveBeatIntervalMs > 0L)
            (liveBeatIntervalMs.toDouble() / (baseCycle / 4L).coerceAtLeast(1L))
                .coerceIn(0.75, 1.30) else 1.0
        val effectiveCycle = (baseCycle * tempoScale).toLong().coerceAtLeast(900L)
        val observedAt = liveOnsetPlaybackPosition
        val cycleIndex = ((observedAt - playbackAnchorPosition).coerceAtLeast(0L) / effectiveCycle)

        // Keep the main bass pulse as a fixed reference, but search secondary events
        // independently so a nearby bass anchor cannot prevent their correction.
        var nearestAnyError = Long.MAX_VALUE
        var nearestPrimaryError = Long.MAX_VALUE
        var nearestSecondary: MelodyEvent? = null
        var nearestSecondaryError = Long.MAX_VALUE
        for (cycle in (cycleIndex - 1L).coerceAtLeast(0L)..(cycleIndex + 1L)) {
            for (event in cachedPatternEvents) {
                val occurrence = playbackAnchorPosition + cycle * effectiveCycle +
                    (event.at * tempoScale).toLong() +
                    if (event.kind == "accent" || event.kind == "texture")
                        (secondaryTimingAdjustments[event.at] ?: 0L) else 0L
                val error = observedAt - occurrence
                if (abs(error) < abs(nearestAnyError)) nearestAnyError = error
                if (event.kind == "accent" || event.kind == "texture") {
                    if (abs(error) < abs(nearestSecondaryError)) {
                        nearestSecondary = event
                        nearestSecondaryError = error
                    }
                } else if (abs(error) < abs(nearestPrimaryError)) {
                    nearestPrimaryError = error
                }
            }
        }

        selfHealingObserved++
        if (abs(nearestAnyError) <= 220L) selfHealingMatched++

        // Stronger but bounded correction: 28% of the measured phase error,
        // up to +/-180ms. Ignore tiny errors to avoid jitter.
        val secondaryDistance = abs(nearestSecondaryError)
        val primaryDistance = abs(nearestPrimaryError)
        val primaryIsClearAnchor = primaryDistance <= 55L
        if (nearestSecondary != null && secondaryDistance in 18L..240L &&
            (!primaryIsClearAnchor || secondaryDistance < primaryDistance)) {
            val current = secondaryTimingAdjustments[nearestSecondary.at] ?: 0L
            val correction = (nearestSecondaryError * 0.28).toLong()
            val updated = (current + correction).coerceIn(-180L, 180L)
            if (updated != current) {
                secondaryTimingAdjustments[nearestSecondary.at] = updated
                selfHealingCorrections++
                selfHealingCorrectionTotalMs += abs(updated - current)
                selfHealingMaxAdjustmentMs = maxOf(selfHealingMaxAdjustmentMs, abs(updated))
                saveSelfHealingReport(context, playbackPatternId)
            }
        }
        if (selfHealingObserved % 3 == 0) saveSelfHealingReport(context, playbackPatternId)
    }

    @Synchronized
    fun selfHealingReport(context: Context, patternId: String): SelfHealingReport {
        if (patternId.isBlank()) return SelfHealingReport(null, 0, 0, 0, 0L, 0L)
        if (patternId == playbackPatternId) return buildSelfHealingReport()
        return readSavedSelfHealingReport(context, patternId)
    }

    private fun readSavedSelfHealingReport(context: Context, patternId: String): SelfHealingReport {
        val raw = BassSettings.prefs(context).getString("melody_self_healing_report_$patternId", null)
            ?: return SelfHealingReport(null, 0, 0, 0, 0L, 0L)
        return try {
            val json = JSONObject(raw)
            val samples = json.optInt("samples", 0)
            val matched = json.optInt("matched", 0)
            SelfHealingReport(
                if (samples > 0) (matched * 100.0 / samples).toInt() else null,
                samples, matched, json.optInt("corrections", 0),
                json.optLong("correctionTotalMs", 0L), json.optLong("maxAdjustmentMs", 0L)
            )
        } catch (_: Exception) { SelfHealingReport(null, 0, 0, 0, 0L, 0L) }
    }

    private fun buildSelfHealingReport() = SelfHealingReport(
        if (selfHealingObserved > 0) (selfHealingMatched * 100.0 / selfHealingObserved).toInt() else null,
        selfHealingObserved, selfHealingMatched, selfHealingCorrections,
        selfHealingCorrectionTotalMs, selfHealingMaxAdjustmentMs
    )

    private fun saveSelfHealingReport(context: Context, patternId: String) {
        if (patternId.isBlank()) return
        val report = buildSelfHealingReport()
        val json = JSONObject()
            .put("samples", report.samples)
            .put("matched", report.matched)
            .put("corrections", report.corrections)
            .put("correctionTotalMs", report.correctionTotalMs)
            .put("maxAdjustmentMs", report.maxAdjustmentMs)
        val offsets = JSONObject()
        secondaryTimingAdjustments.forEach { (at, offset) -> offsets.put(at.toString(), offset) }
        BassSettings.prefs(context).edit()
            .putString("melody_self_healing_report_$patternId", json.toString())
            .putString("melody_self_healing_offsets_$patternId", offsets.toString())
            .apply()
    }

    fun selfHealingStatus(context: Context): String {
        if (!BassSettings.prefs(context).getBoolean("melody_self_healing_enabled", true))
            return "خودترمیمی خاموش"
        val report = buildSelfHealingReport()
        if (report.samples < 3) return "خودترمیمی: در حال جمع‌آوری نمونه"
        return "هم‌زمانی تشخیص‌ها: ${report.accuracyPercent}% • نمونه: ${report.samples}"
    }

    private fun startPlaybackScheduler(context: Context, key: String, id: String) {
        if (playbackPatternId.isNotBlank()) saveSelfHealingReport(context, playbackPatternId)
        stopPlaybackScheduler()
        playbackExpectedKey = key
        playbackPatternId = id
        val savedReport = readSavedSelfHealingReport(context, id)
        selfHealingObserved = savedReport.samples
        selfHealingMatched = savedReport.matched
        selfHealingCorrections = savedReport.corrections
        selfHealingCorrectionTotalMs = savedReport.correctionTotalMs
        selfHealingMaxAdjustmentMs = savedReport.maxAdjustmentMs
        secondaryTimingAdjustments.clear()
        val savedOffsets = BassSettings.prefs(context)
            .getString("melody_self_healing_offsets_$id", null)
        if (!savedOffsets.isNullOrBlank()) {
            try {
                val offsets = JSONObject(savedOffsets)
                val keys = offsets.keys()
                while (keys.hasNext()) {
                    val keyAt = keys.next()
                    keyAt.toLongOrNull()?.let { at ->
                        secondaryTimingAdjustments[at] = offsets.optLong(keyAt, 0L).coerceIn(-180L, 180L)
                    }
                }
            } catch (_: Exception) { secondaryTimingAdjustments.clear() }
        }
        playbackAnchorPosition = -1L
        playbackLastPosition = -1L
        playbackLastEventAbsolute = -1L
        playbackLastTrackCheck = 0L
        playbackTrackMatches = false
        val thread = HandlerThread("BassTouch-Melody-Playback").apply { start() }
        val handler = Handler(thread.looper)
        playbackThread = thread
        playbackHandler = handler
        val appContext = context.applicationContext
        val task = object : Runnable {
            override fun run() {
                runPlaybackTick(appContext)
                playbackHandler?.postDelayed(this, 24L)
            }
        }
        playbackRunnable = task
        handler.post(task)
    }

    private fun stopPlaybackScheduler() {
        playbackRunnable?.let { playbackHandler?.removeCallbacks(it) }
        playbackRunnable = null
        playbackHandler = null
        playbackThread?.quitSafely()
        playbackThread = null
        playbackExpectedKey = ""
        playbackPatternId = ""
        playbackAnchorPosition = -1L
        playbackLastPosition = -1L
        playbackLastEventAbsolute = -1L
        playbackTrackMatches = false
    }

    @Synchronized
    private fun runPlaybackTick(context: Context) {
        val prefs = BassSettings.prefs(context)
        val activeId = prefs.getString("active_pattern_$playbackExpectedKey", "").orEmpty()
        if (playbackExpectedKey.isBlank() || activeId.isBlank() || activeId != playbackPatternId) return
        if (prefs.getString("operation_mode", "smart_beat") != "smart_melody" ||
            !prefs.getBoolean(BassCaptureService.KEY_HAPTIC, true)) return

        val now = SystemClock.elapsedRealtime()
        if (now - playbackLastTrackCheck >= 750L) {
            playbackLastTrackCheck = now
            val media = identity(context)
            val currentKey = (media.first + "|" + media.second).lowercase().hashCode().toUInt().toString(16)
            playbackTrackMatches = currentKey == playbackExpectedKey
            if (!playbackTrackMatches) {
                try { getPlaybackVibrator(context).cancel() } catch (_: Exception) {}
                playbackAnchorPosition = -1L
                playbackLastPosition = -1L
                playbackLastEventAbsolute = -1L
            }
        }
        if (!playbackTrackMatches) return

        val position = currentPlaybackPosition(context)
        // A paused/stopped player has no advancing MediaSession clock. Wait without vibrating.
        if (position < 0L) {
            playbackLastPosition = -1L
            return
        }
        if (playbackAnchorPosition < 0L) {
            playbackAnchorPosition = position
            playbackLastPosition = position
            playbackLastEventAbsolute = -1L
        } else if (playbackLastPosition >= 0L &&
            (position < playbackLastPosition - 250L || position - playbackLastPosition > 1500L)) {
            // A seek or track-position discontinuity starts a fresh phrase at the new position.
            playbackAnchorPosition = position
            playbackLastEventAbsolute = -1L
        }
        playbackLastPosition = position
        val elapsed = (position - playbackAnchorPosition).coerceAtLeast(0L)

        if (playbackPatternId != cachedPatternId) {
            val pattern = patterns(context, playbackExpectedKey).firstOrNull { it.id == playbackPatternId }
                ?: return
            cachedPatternId = pattern.id
            cachedPatternCycleDuration = pattern.cycleDurationMs.takeIf { it > 0L }
                ?: inferCycleDuration(pattern.events)
            // Normalize legacy full-session event times into the new repeating phrase.
            cachedPatternEvents = pattern.events
                .map { it.copy(at = it.at % cachedPatternCycleDuration) }
                .sortedBy { it.at }
            secondaryTimingAdjustments.clear()
            val savedReport = readSavedSelfHealingReport(context, playbackPatternId)
            selfHealingObserved = savedReport.samples
            selfHealingMatched = savedReport.matched
            selfHealingCorrections = savedReport.corrections
            selfHealingCorrectionTotalMs = savedReport.correctionTotalMs
            selfHealingMaxAdjustmentMs = savedReport.maxAdjustmentMs
            processedOnsetSequence = liveOnsetSequence
            playbackLastEventAbsolute = -1L
        }
        if (cachedPatternEvents.isEmpty()) return

        val baseCycle = cachedPatternCycleDuration.coerceAtLeast(1200L)
        val baseBeat = (baseCycle / 4L).coerceAtLeast(1L)
        val adaptation = prefs.getInt("melody_adaptation", 60).coerceIn(0, 100) / 100.0
        val tempoScale = if (adaptation > 0.0 && liveBeatIntervalMs > 0L)
            (liveBeatIntervalMs.toDouble() / baseBeat).coerceIn(0.75, 1.30) else 1.0
        val effectiveCycle = (baseCycle * tempoScale).toLong().coerceAtLeast(900L)
        val currentCycle = elapsed / effectiveCycle
        val candidates = mutableListOf<Pair<Long, MelodyEvent>>()
        for (cycle in currentCycle..(currentCycle + 1L)) {
            for (event in cachedPatternEvents) {
                val adjustment = if (event.kind == "bass" || event.kind == "bass_sustain") 0L
                    else secondaryTimingAdjustments[event.at] ?: 0L
                val at = cycle * effectiveCycle + (event.at * tempoScale).toLong() + adjustment
                if (at > playbackLastEventAbsolute) candidates.add(at to event)
            }
        }
        candidates.sortBy { it.first }

        // Skip stale events instead of firing a burst after a slow frame or scheduler pause.
        candidates.filter { it.first < elapsed - 100L }.forEach {
            playbackLastEventAbsolute = maxOf(playbackLastEventAbsolute, it.first)
        }
        val due = candidates.firstOrNull {
            it.first > playbackLastEventAbsolute && it.first >= elapsed - 100L && it.first <= elapsed + 45L
        } ?: return

        val energyFactor = (1.0 - adaptation) + adaptation * (0.30 + 0.70 * liveEnergy / 100.0)
        val intensity = prefs.getInt(BassCaptureService.KEY_INTENSITY, 65).coerceIn(0, 150)
        val amplitude = (due.second.strength * intensity / 65.0 * energyFactor * 2.55)
            .toInt().coerceIn(1, 255)
        try {
            getPlaybackVibrator(context).apply {
                cancel()
                vibrate(VibrationEffect.createOneShot(
                    due.second.duration.toLong().coerceIn(10L, 320L), amplitude
                ))
            }
            context.sendBroadcast(android.content.Intent(ACTION_MELODY_HAPTIC).apply {
                setPackage(context.packageName)
                putExtra(EXTRA_MELODY_KIND, due.second.kind)
                putExtra(EXTRA_MELODY_DURATION, due.second.duration.toLong().coerceIn(10L, 320L))
                putExtra(EXTRA_MELODY_STRENGTH, due.second.strength)
            })
            playbackLastEventAbsolute = due.first
        } catch (_: Exception) {
            playbackLastEventAbsolute = due.first
        }
    }

    private fun getPlaybackVibrator(context: Context): Vibrator =
        if (Build.VERSION.SDK_INT >= 31)
            (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager).defaultVibrator
        else {
            @Suppress("DEPRECATION")
            context.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
        }

    private fun inferCycleDuration(events: List<MelodyEvent>): Long {
        if (events.isEmpty()) return 2000L
        val intervals = events.sortedBy { it.at }.zipWithNext { a, b -> b.at - a.at }
            .filter { it in 250L..1200L }.sorted()
        val beat = if (intervals.isEmpty()) 500L else intervals[intervals.size / 2]
        return beat.coerceIn(320L, 1000L) * 4L
    }

    @Synchronized
    fun persistSession(context: Context) {
        if (activeKey.isBlank() || session.isEmpty()) return
        val array = JSONArray()
        session.forEach { array.put(it) }
        val value = array.toString()
        context.getSharedPreferences(LEARNING, Context.MODE_PRIVATE).edit()
            .putString("session_$activeKey", value).apply()
        BassSettings.prefs(context).edit().putString("session_$activeKey", value).apply()
    }

    private fun readSession(context: Context, key: String): List<JSONObject> {
        val prefs = BassSettings.prefs(context)
        val raw = prefs.getString("session_$key", null)
            ?: context.getSharedPreferences(LEARNING, Context.MODE_PRIVATE).getString("session_$key", "[]")
            ?: "[]"
        val array = try { JSONArray(raw) } catch (_: Exception) { JSONArray() }
        val result = mutableListOf<JSONObject>()
        for (i in 0 until array.length()) {
            val item = array.opt(i)
            val frame = when (item) {
                is JSONObject -> item
                is String -> try { JSONObject(item) } catch (_: Exception) { null }
                else -> null
            }
            if (frame != null) {
                if (!frame.has("t")) frame.put("t", i * 93L)
                result.add(frame)
            }
        }
        return result
    }

    private fun currentFrames(context: Context): List<JSONObject> {
        val key = BassSettings.prefs(context).getString("melody_current_key", "").orEmpty()
        if (key.isBlank()) return emptyList()
        return if (key == activeKey && session.isNotEmpty()) session.toList() else readSession(context, key)
    }

    fun analysisFrameCount(context: Context): Int = synchronized(this) { currentFrames(context).size }

    fun analysisActiveFrameCount(context: Context): Int = synchronized(this) {
        currentFrames(context).count { it.optInt("e") >= 3 }
    }

    fun channelMask(context: Context): Int =
        BassSettings.prefs(context).getInt("melody_eq_channel_mask", 31).coerceIn(0, 31)

    fun setChannelMask(context: Context, mask: Int) {
        BassSettings.prefs(context).edit().putInt("melody_eq_channel_mask", mask and 31).apply()
    }

    fun latestBandSummary(context: Context): String = synchronized(this) {
        val last = currentFrames(context).lastOrNull() ?: return@synchronized "EQ: —"
        val bands = last.optJSONArray("bands") ?: return@synchronized "EQ: داده باند موجود نیست"
        val names = listOf("Sub", "Bass", "Low-mid", "High-mid", "High")
        val mask = channelMask(context)
        names.mapIndexedNotNull { i, name ->
            if ((mask and (1 shl i)) != 0) "$name ${bands.optInt(i)}" else null
        }.joinToString(" • ").ifBlank { "هیچ کانال صوتی برای اسمارت فعال نیست" }
    }

    fun generationDiagnostics(context: Context): String = synchronized(this) {
        val frames = currentFrames(context)
        val peak = frames.maxOfOrNull { it.optInt("e") } ?: 0
        val active = frames.count { it.optInt("e") >= 3 }
        val bass = frames.maxOfOrNull { it.optInt("b") } ?: 0
        val high = frames.maxOfOrNull { it.optInt("h") } ?: 0
        val events = extractEvents(frames, BooleanArray(5) { (channelMask(context) and (1 shl it)) != 0 })
        "فریم: ${frames.size} • انرژی اوج: $peak • فریم فعال: $active • بیس/زیر: $bass/$high • رویداد: ${events.size}"
    }

    @Synchronized
    fun generateCandidates(context: Context): Int {
        val key = BassSettings.prefs(context).getString("melody_current_key", "").orEmpty()
        if (key.isBlank()) return 0
        val frames = currentFrames(context)
        if (frames.size < 5) return 0
        val sourceEvents = extractEvents(frames, BooleanArray(5) { (channelMask(context) and (1 shl it)) != 0 })
        if (sourceEvents.isEmpty()) return 0
        val (sparseEvents, cycleDuration) = composeLoop(sourceEvents, "sparse")
        val (rhythmicEvents, _) = composeLoop(sourceEvents, "rhythmic", cycleDuration)
        val (expressiveEvents, _) = composeLoop(sourceEvents, "expressive", cycleDuration)

        val library = readLibrary(context)
        val existing = library.optJSONArray(key) ?: JSONArray()
        val retained = JSONArray()
        for (i in 0 until existing.length()) {
            val item = existing.optJSONObject(i) ?: continue
            if (item.optBoolean("approved") || item.optInt("generation", 1) > 1) retained.put(item)
        }
        retained.put(patternJson("A", null, 1, sparseEvents, cycleDuration))
        retained.put(patternJson("B", null, 1, rhythmicEvents, cycleDuration))
        retained.put(patternJson("C", null, 1, expressiveEvents, cycleDuration))
        library.put(key, retained)
        writeLibrary(context, library)
        return 3
    }

    /**
     * Convert EQ frames into semantic haptic events.
     * Sustained bass is represented as one longer event; transients in the upper bands
     * remain short accents instead of every active FFT frame becoming a pulse.
     */
    private fun composeLoop(
        source: List<MelodyEvent>,
        style: String,
        forcedCycleDuration: Long? = null
    ): Pair<List<MelodyEvent>, Long> {
        if (source.isEmpty()) return emptyList<MelodyEvent>() to (forcedCycleDuration ?: 2000L)
        val strongBass = source.filter { it.kind == "bass" || it.kind == "bass_sustain" }
            .sortedBy { it.at }
        val intervals = strongBass.zipWithNext { a, b -> b.at - a.at }
            .filter { it in 280L..1200L }.sorted()
        val beatMs = (if (intervals.isEmpty()) 500L else intervals[intervals.size / 2])
            .coerceIn(320L, 1000L)
        val cycleDuration = (forcedCycleDuration ?: beatMs * 4L).coerceIn(1280L, 4000L)
        val step = (cycleDuration / 16L).coerceAtLeast(60L)

        val selected = when (style) {
            "sparse" -> source.filter { event ->
                event.kind == "bass" || event.kind == "bass_sustain" ||
                    (event.kind == "accent" && event.strength >= 58)
            }
            "rhythmic" -> source
            else -> source.filter { event ->
                event.kind == "bass_sustain" || event.kind == "bass" ||
                    event.kind == "accent" || event.kind == "texture"
            }
        }
        val slots = Array(16) { mutableListOf<MelodyEvent>() }
        selected.forEach { event ->
            val slot = (((event.at % cycleDuration).toDouble() / step).roundToInt()).coerceIn(0, 15)
            slots[slot].add(event)
        }

        val composed = slots.mapIndexedNotNull { index, items ->
            if (items.isEmpty()) return@mapIndexedNotNull null
            val strongest = items.maxByOrNull { it.strength }!!
            val sustained = items.filter { it.kind == "bass_sustain" }.maxByOrNull { it.duration }
            val duration = when {
                sustained != null -> sustained.duration.coerceIn(90, 320)
                style == "sparse" -> if (strongest.strength >= 72) 145 else 85
                style == "rhythmic" -> strongest.duration.coerceIn(28, 180)
                else -> when (strongest.kind) {
                    "bass" -> 150
                    "accent" -> 95
                    "texture" -> 65
                    else -> strongest.duration.coerceIn(35, 150)
                }
            }
            val strength = when (style) {
                "sparse" -> (strongest.strength * 1.12).toInt().coerceIn(18, 100)
                "rhythmic" -> (items.map { it.strength }.average() * 0.62 +
                    strongest.strength * 0.38).toInt().coerceIn(10, 100)
                else -> (strongest.strength * if (sustained != null) 1.08 else 0.92)
                    .toInt().coerceIn(12, 100)
            }
            MelodyEvent(index * step, duration, strength, sustained?.kind ?: strongest.kind)
        }.toMutableList()

        when (style) {
            // A: preserve only strong anchors and leave large intentional gaps.
            "sparse" -> {
                val filtered = composed.filter { event ->
                    val slot = (event.at / step).toInt()
                    val beatSlot = slot % 4 == 0
                    beatSlot || (event.kind == "bass_sustain" && event.strength >= 55) ||
                        (event.strength >= 82 && slot % 2 == 0)
                }
                return filtered to cycleDuration
            }
            // B: retain more subdivisions, but cap density and enforce breathing room.
            "rhythmic" -> {
                val spaced = mutableListOf<MelodyEvent>()
                composed.sortedByDescending { it.strength }.forEach { candidate ->
                    if (spaced.none { abs(it.at - candidate.at) < 75L }) spaced.add(candidate)
                }
                return spaced.sortedBy { it.at }.take(13) to cycleDuration
            }
            // C: let sustained tones and accents define the phrase; soft detail is secondary.
            else -> {
                return composed.filter { it.kind == "bass_sustain" || it.kind == "bass" ||
                    it.strength >= 48 }.sortedBy { it.at }.take(11) to cycleDuration
            }
        }
    }

    private fun extractEvents(frames: List<JSONObject>, enabled: BooleanArray): List<MelodyEvent> {
        if (frames.isEmpty() || enabled.size < 5 || enabled.none { it }) return emptyList()
        val weights = doubleArrayOf(1.35, 1.15, 1.0, 0.8, 0.65)
        val selectedWeight = weights.indices.filter { enabled[it] }.sumOf { weights[it] }
        val values = frames.map { frame ->
            val bands = frame.optJSONArray("bands")
            IntArray(5) { i -> if (enabled[i]) bands?.optInt(i) ?: 0 else 0 }
        }
        val energies = values.map { bands ->
            (weights.indices.filter { enabled[it] }.sumOf { bands[it] * weights[it] } /
                selectedWeight).toInt().coerceIn(0, 100)
        }
        val peakEnergy = energies.maxOrNull() ?: 0
        if (peakEnergy < 3) return emptyList()
        val bandPeaks = IntArray(5) { band ->
            if (enabled[band]) values.maxOfOrNull { it[band] } ?: 0 else 0
        }
        val energyFloor = maxOf(5, (peakEnergy * 0.18).toInt())
        val bassFloor = maxOf(10, (maxOf(bandPeaks[0], bandPeaks[1]) * 0.30).toInt())
        val highFloor = maxOf(12, (bandPeaks[4] * 0.34).toInt())
        val events = mutableListOf<MelodyEvent>()
        var lastTransientAt = -1000L
        var sustainStart = -1L
        var sustainPeak = 0
        var sustainFrames = 0
        var previousEnergy = 0

        fun closeSustain(endAt: Long) {
            if (sustainStart >= 0L && sustainFrames >= 3) {
                val duration = (endAt - sustainStart).toInt().coerceIn(90, 320)
                events.add(MelodyEvent(sustainStart, duration,
                    sustainPeak.coerceIn(18, 100), "bass_sustain"))
            }
            sustainStart = -1L
            sustainPeak = 0
            sustainFrames = 0
        }

        frames.forEachIndexed { index, frame ->
            val at = frame.optLong("t", index * 93L).coerceAtLeast(0L)
            val energy = energies[index]
            val delta = energy - previousEnergy
            val bands = values[index]
            val sub = bands[0]
            val bass = bands[1]
            val lowMid = bands[2]
            val highMid = bands[3]
            val high = bands[4]
            val bassLevel = maxOf(sub, bass)
            val hasBass = enabled[0] || enabled[1]
            val hasHigh = enabled[4]
            val hasMid = enabled[2] || enabled[3]

            val sustainedBass = hasBass && bassLevel >= bassFloor &&
                energy >= energyFloor && delta > -9
            if (sustainedBass) {
                if (sustainStart < 0L) sustainStart = at
                sustainFrames++
                sustainPeak = maxOf(sustainPeak, (bassLevel * 0.72 + energy * 0.28).toInt())
            } else {
                closeSustain(at)
            }

            val rising = delta >= 5
            val localPeak = energy >= previousEnergy + 2
            val bassHit = hasBass && bassLevel >= bassFloor && rising && localPeak &&
                at - lastTransientAt >= 90L
            val highTransient = hasHigh && high >= highFloor && rising &&
                at - lastTransientAt >= 90L
            val midTexture = hasMid &&
                (highMid >= maxOf(14, (bandPeaks[3] * 0.38).toInt()) ||
                    lowMid >= maxOf(16, (bandPeaks[2] * 0.42).toInt())) &&
                rising && energy >= energyFloor && at - lastTransientAt >= 110L

            if (bassHit || highTransient || midTexture) {
                val kind = when {
                    bassHit -> "bass"
                    highTransient -> "accent"
                    else -> "texture"
                }
                val duration = when (kind) {
                    "bass" -> 105
                    "accent" -> 38
                    else -> 58
                }
                val weighted = when (kind) {
                    "bass" -> bassLevel * 0.68 + energy * 0.32
                    "accent" -> high * 0.72 + energy * 0.28
                    else -> (lowMid + highMid) * 0.42 + energy * 0.16
                }
                events.add(MelodyEvent(at, duration, weighted.toInt().coerceIn(12, 100), kind))
                lastTransientAt = at
            }
            previousEnergy = energy
        }
        closeSustain(frames.last().optLong("t", frames.size * 93L))
        return events.sortedBy { it.at }.take(900)
    }

    private fun transform(source: List<MelodyEvent>, strengthFactor: Double, durationFactor: Double): List<MelodyEvent> =
        source.map { it.copy(
            duration = (it.duration * durationFactor).toInt().coerceIn(15, 180),
            strength = (it.strength * strengthFactor).toInt().coerceIn(8, 100)
        ) }

    @Synchronized
    fun approveAndEvolve(context: Context, key: String, id: String): Int {
        val library = readLibrary(context)
        val list = library.optJSONArray(key) ?: return 0
        var chosen: JSONObject? = null
        for (i in 0 until list.length()) {
            val item = list.optJSONObject(i) ?: continue
            val selected = item.optString("id") == id
            item.put("selected", selected)
            if (selected) {
                item.put("approved", true)
                chosen = item
            }
        }
        val parent = chosen ?: return 0
        BassSettings.prefs(context).edit().putString("active_pattern_$key", id).apply()
        val alreadyEvolved = (0 until list.length()).any {
            list.optJSONObject(it)?.optString("parent") == id
        }
        if (!alreadyEvolved) {
            val events = readEvents(parent)
            val generation = parent.optInt("generation", 1) + 1
            val cycleDuration = parent.optLong("cycleDurationMs", inferCycleDuration(events))
            list.put(patternJson("قوی‌تر", id, generation, transform(events, 1.20, 1.10), cycleDuration))
            list.put(patternJson("ملایم‌تر", id, generation, transform(events, 0.82, 0.88), cycleDuration))
        }
        library.put(key, list)
        writeLibrary(context, library)
        startPlaybackScheduler(context, key, id)
        return 2
    }

    fun patterns(context: Context, key: String): List<MelodyPattern> {
        val list = readLibrary(context).optJSONArray(key) ?: return emptyList()
        return (0 until list.length()).mapNotNull { i ->
            val item = list.optJSONObject(i) ?: return@mapNotNull null
            MelodyPattern(
                item.optString("id"), item.optString("name"),
                item.optString("parent").ifBlank { null },
                item.optInt("generation", 1), item.optBoolean("approved"),
                item.optBoolean("selected"), readEvents(item),
                item.optLong("cycleDurationMs", inferCycleDuration(readEvents(item)))
            )
        }
    }

    @Synchronized
    fun selectPattern(context: Context, key: String, id: String) {
        val library = readLibrary(context)
        val list = library.optJSONArray(key) ?: return
        for (i in 0 until list.length()) {
            val item = list.optJSONObject(i) ?: continue
            item.put("selected", item.optString("id") == id)
        }
        library.put(key, list)
        writeLibrary(context, library)
        BassSettings.prefs(context).edit().putString("active_pattern_$key", id).apply()
        cachedPatternId = ""
        cachedPatternEvents = emptyList()
        cachedPatternCycleDuration = patternCycleDuration(context, key, id)
        startPlaybackScheduler(context, key, id)
    }

    private fun patternCycleDuration(context: Context, key: String, id: String): Long =
        patterns(context, key).firstOrNull { it.id == id }?.cycleDurationMs ?: 2000L

    @Synchronized
    fun clearSelection(context: Context, key: String) {
        if (key.isBlank()) return
        val library = readLibrary(context)
        val list = library.optJSONArray(key) ?: JSONArray()
        for (i in 0 until list.length()) {
            list.optJSONObject(i)?.put("selected", false)
        }
        library.put(key, list)
        writeLibrary(context, library)
        BassSettings.prefs(context).edit().remove("active_pattern_$key").apply()
        cachedPatternId = ""
        cachedPatternEvents = emptyList()
        lastPlayedEventAt = -1L
        lastPlaybackPosition = -1L
        stopPlayback(context)
    }

    @Synchronized
    fun deletePattern(context: Context, key: String, id: String) {
        val old = readLibrary(context).optJSONArray(key) ?: return
        val next = JSONArray()
        for (i in 0 until old.length()) {
            val item = old.optJSONObject(i) ?: continue
            if (item.optString("id") != id) next.put(item)
        }
        val library = readLibrary(context)
        library.put(key, next)
        writeLibrary(context, library)
        if (BassSettings.prefs(context).getString("active_pattern_$key", "") == id) {
            BassSettings.prefs(context).edit().remove("active_pattern_$key").apply()
            stopPlayback(context)
            cachedPatternId = ""
            cachedPatternEvents = emptyList()
        }
    }

    fun stopPlayback(context: Context) {
        if (playbackPatternId.isNotBlank() && selfHealingObserved > 0)
            saveSelfHealingReport(context, playbackPatternId)
        stopPlaybackScheduler()
        try { getPlaybackVibrator(context).cancel() } catch (_: Exception) {}
    }

    fun preview(context: Context, pattern: MelodyPattern) {
        val vibrator = if (Build.VERSION.SDK_INT >= 31)
            (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager).defaultVibrator
        else { @Suppress("DEPRECATION") context.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator }
        val events = pattern.events.take(240)
        if (events.isEmpty()) return
        val start = events.first().at
        val timings = mutableListOf<Long>()
        val amplitudes = mutableListOf<Int>()
        var cursor = 0L
        for (event in events) {
            val at = (event.at - start).coerceAtLeast(cursor)
            val gap = at - cursor
            if (gap > 0L) { timings.add(gap); amplitudes.add(0) }
            timings.add(event.duration.toLong().coerceIn(10L, 250L))
            amplitudes.add((event.strength * 2.55).toInt().coerceIn(1, 255))
            cursor = at + event.duration
        }
        if (timings.isNotEmpty()) try {
            vibrator.cancel()
            vibrator.vibrate(VibrationEffect.createWaveform(timings.toLongArray(), amplitudes.toIntArray(), -1))
        } catch (_: Exception) {}
    }

    private fun patternJson(
        name: String, parent: String?, generation: Int, events: List<MelodyEvent>,
        cycleDurationMs: Long = inferCycleDuration(events)
    ): JSONObject {
        val array = JSONArray()
        events.forEach { array.put(JSONObject()
            .put("at", it.at).put("duration", it.duration)
            .put("strength", it.strength).put("kind", it.kind)) }
        return JSONObject()
            .put("id", "m${System.currentTimeMillis()}${(0..999).random()}")
            .put("name", name).put("parent", parent ?: "")
            .put("generation", generation).put("approved", false)
            .put("selected", false).put("cycleDurationMs", cycleDurationMs)
            .put("events", array)
    }

    private fun readEvents(item: JSONObject): List<MelodyEvent> {
        val array = item.optJSONArray("events") ?: JSONArray()
        return (0 until array.length()).mapNotNull { i ->
            val event = array.optJSONObject(i) ?: return@mapNotNull null
            MelodyEvent(event.optLong("at"), event.optInt("duration"),
                event.optInt("strength"), event.optString("kind"))
        }
    }

    private fun readLibrary(context: Context): JSONObject = try {
        JSONObject(context.getSharedPreferences(STORE, Context.MODE_PRIVATE)
            .getString("library", "{}") ?: "{}")
    } catch (_: Exception) { JSONObject() }

    private fun writeLibrary(context: Context, library: JSONObject) {
        context.getSharedPreferences(STORE, Context.MODE_PRIVATE)
            .edit().putString("library", library.toString()).apply()
    }
}
