package com.basstouch.app

import android.content.ComponentName
import android.content.Context
import android.media.session.MediaSessionManager
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs

data class MelodyEvent(val at: Long, val duration: Int, val strength: Int, val kind: String)
data class MelodyPattern(
    val id: String,
    val name: String,
    val parentId: String?,
    val generation: Int,
    val approved: Boolean,
    val selected: Boolean,
    val events: List<MelodyEvent>
)

object MelodyEngine {
    private const val STORE = "basstouch_melody_library"
    private const val LEARNING = "basstouch_learning_data"
    private var activeKey = ""
    private var previousEnergy = 0
    private var lastPulseAt = 0L
    private var frameCounter = 0
    private var trackStartPosition = 0L
    private var cachedPatternId = ""
    private var cachedPatternEvents: List<MelodyEvent> = emptyList()
    private var lastSelectedEventAt = -1L
    private var lastPlaybackPosition = -1L
    private val session = mutableListOf<String>()

    fun currentMedia(context: Context): Pair<String, String> {
        return try {
            val manager = context.getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager
            val sessions = manager.getActiveSessions(ComponentName(context, MediaAccessService::class.java))
            val controller = sessions.firstOrNull { it.playbackState?.state == android.media.session.PlaybackState.STATE_PLAYING }
                ?: sessions.firstOrNull()
            val metadata = controller?.metadata
            val title = metadata?.getString(android.media.MediaMetadata.METADATA_KEY_TITLE).orEmpty()
            val artist = metadata?.getString(android.media.MediaMetadata.METADATA_KEY_ARTIST).orEmpty()
            title to artist
        } catch (_: Exception) { "" to "" }
    }

    fun currentPlaybackPosition(context: Context): Long {
        return try {
            val manager = context.getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager
            val sessions = manager.getActiveSessions(ComponentName(context, MediaAccessService::class.java))
            val state = sessions.firstOrNull { it.playbackState?.state == android.media.session.PlaybackState.STATE_PLAYING }?.playbackState
                ?: return -1L
            val base = state.position
            if (base < 0L) -1L else base + (SystemClock.elapsedRealtime() - state.lastPositionUpdateTime).coerceAtLeast(0L)
        } catch (_: Exception) { -1L }
    }

    private fun trackIdentity(context: Context): Pair<String, String> {
        val prefs = BassSettings.prefs(context)
        val media = currentMedia(context)
        val manual = prefs.getString("melody_manual_title", "").orEmpty()
        val title = media.first.ifBlank { manual.ifBlank { "جلسه بدون نام" } }
        val artist = media.second.ifBlank { prefs.getString("melody_manual_artist", "").orEmpty() }
        return title to artist
    }

    fun processFrame(context: Context, levels: IntArray, vibrator: Vibrator?, playHaptics: Boolean = true) {
        val prefs = BassSettings.prefs(context)
        val identity = trackIdentity(context)
        val key = (identity.first + "|" + identity.second).lowercase().hashCode().toUInt().toString(16)
        prefs.edit().putString("melody_current_title", identity.first)
            .putString("melody_current_artist", identity.second).putString("melody_current_key", key).apply()
        if (key != activeKey) {
            persistSession(context)
            activeKey = key
            session.clear()
            trackStartPosition = prefs.getLong("session_start_$key", currentPlaybackPosition(context).coerceAtLeast(0L))
            prefs.edit().putLong("session_start_$key", trackStartPosition).apply()
            cachedPatternId = ""
            cachedPatternEvents = emptyList()
            lastSelectedEventAt = -1L
            lastPlaybackPosition = -1L
            val saved = prefs.getString("session_$key", "[]") ?: "[]"
            try { val arr = JSONArray(saved); for (i in 0 until arr.length()) session.add(arr.getString(i)) } catch (_: Exception) {}
            previousEnergy = 0
            lastPulseAt = 0L
        }
        val energy = if (levels.isEmpty()) 0 else
            ((levels.getOrElse(0) { 0 } * 1.35 + levels.getOrElse(1) { 0 } * 1.15 +
                levels.getOrElse(2) { 0 } + levels.getOrElse(3) { 0 } * 0.8 +
                levels.getOrElse(4) { 0 } * 0.65) / 4.95).toInt().coerceIn(0, 100)
        val delta = energy - previousEnergy
        val now = System.currentTimeMillis()
        val adaptation = prefs.getInt("melody_adaptation", 60).coerceIn(0, 100) / 100.0
        val threshold = (12 - adaptation * 5).toInt()
        val bandSnapshot = JSONArray()
        levels.forEach { bandSnapshot.put(it.coerceIn(0, 100)) }
        val record = JSONObject().put("e", energy).put("d", delta)
            .put("b", levels.getOrElse(0) { 0 }).put("h", levels.getOrElse(4) { 0 })
            .put("bands", bandSnapshot)
        session.add(record.toString())
        if (session.size > 12000) session.removeAt(0)
        frameCounter++
        if (frameCounter % 8 == 0) persistSession(context)

        if (playHaptics && prefs.getString("operation_mode", "smart_beat") != "smart_melody" &&
            prefs.getBoolean(BassCaptureService.KEY_HAPTIC, true) && vibrator != null) {
            val activeId = prefs.getString("active_pattern_$key", "").orEmpty()
            val playbackPosition = currentPlaybackPosition(context)
            if (activeId.isNotBlank() && playbackPosition >= 0L) {
                if (activeId != cachedPatternId) {
                    cachedPatternId = activeId
                    cachedPatternEvents = patterns(context, key).firstOrNull { it.id == activeId }?.events ?: emptyList()
                    lastSelectedEventAt = -1L
                }
                if (lastPlaybackPosition >= 0L && playbackPosition + 180L < lastPlaybackPosition) lastSelectedEventAt = -1L
                val due = cachedPatternEvents.firstOrNull { it.at > lastSelectedEventAt && it.at in (playbackPosition - 85L)..(playbackPosition + 65L) }
                if (due != null) {
                    val intensity = prefs.getInt(BassCaptureService.KEY_INTENSITY, 65).coerceIn(0, 150)
                    try {
                        vibrator.cancel()
                        vibrator.vibrate(VibrationEffect.createOneShot(due.duration.toLong(),
                            (due.strength * intensity / 65.0 * 2.55).toInt().coerceIn(1, 255)))
                        lastSelectedEventAt = due.at
                    } catch (_: Exception) {}
                }
                lastPlaybackPosition = playbackPosition
            } else {
                val onset = delta >= threshold
                val silenceFloor = (8 - adaptation * 3).toInt()
                if (energy >= silenceFloor && now - lastPulseAt >= 105L) {
                    val strength = (energy * (0.50 + adaptation * 0.35)).toInt().coerceIn(12, 100)
                    val duration = when {
                        onset && energy > 42 -> 28
                        onset -> 20
                        energy > 58 -> 92
                        energy > 30 && now - lastPulseAt > 250L -> 52
                        else -> 0
                    }
                    if (duration > 0) {
                        try {
                            vibrator.cancel()
                            vibrator.vibrate(VibrationEffect.createOneShot(duration.toLong(),
                                (strength * prefs.getInt(BassCaptureService.KEY_INTENSITY, 65) / 65.0 * 2.55).toInt().coerceIn(1, 255)))
                            lastPulseAt = now
                        } catch (_: Exception) {}
                    }
                }
            }
        }
        previousEnergy = energy
    }

    @Synchronized fun persistSession(context: Context) {
        if (activeKey.isBlank() || session.isEmpty()) return
        val arr = JSONArray()
        session.forEach { arr.put(it) }
        context.getSharedPreferences(LEARNING, Context.MODE_PRIVATE).edit()
            .putString("session_$activeKey", arr.toString()).apply()
        // Keep a mirrored pointer in the settings store for the studio UI.
        BassSettings.prefs(context).edit().putString("session_$activeKey", arr.toString()).apply()
    }

    fun analysisFrameCount(context: Context): Int {
        val prefs = BassSettings.prefs(context)
        val key = prefs.getString("melody_current_key", "").orEmpty()
        val raw = prefs.getString("session_$key", "[]") ?: "[]"
        return try { JSONArray(raw).length() } catch (_: Exception) { 0 }
    }

    fun latestBandSummary(context: Context): String {
        val prefs = BassSettings.prefs(context)
        val key = prefs.getString("melody_current_key", "").orEmpty()
        val raw = prefs.getString("session_$key", "[]") ?: "[]"
        val frames = try { JSONArray(raw) } catch (_: Exception) { JSONArray() }
        if (frames.length() == 0) return "EQ: —"
        val last = try { frames.getJSONObject(frames.length() - 1) } catch (_: Exception) { return "EQ: —" }
        val bands = last.optJSONArray("bands") ?: return "EQ: در انتظار فریم جدید"
        val names = listOf("Sub", "Bass", "Low-mid", "High-mid", "High")
        return names.mapIndexed { i, name -> "$name ${bands.optInt(i)}" }.joinToString(" • ")
    }

    fun analysisActiveFrameCount(context: Context): Int {
        val prefs = BassSettings.prefs(context)
        val key = prefs.getString("melody_current_key", "").orEmpty()
        val raw = prefs.getString("session_$key", "[]") ?: "[]"
        val frames = try { JSONArray(raw) } catch (_: Exception) { JSONArray() }
        var active = 0
        for (i in 0 until frames.length()) {
            val energy = try { frames.getJSONObject(i).optInt("e") } catch (_: Exception) { 0 }
            if (energy >= 3) active++
        }
        return active
    }

    fun generationDiagnostics(context: Context): String {
        val prefs = BassSettings.prefs(context)
        val key = prefs.getString("melody_current_key", "").orEmpty()
        val raw = prefs.getString("session_$key", "[]") ?: "[]"
        val frames = try { JSONArray(raw) } catch (_: Exception) { JSONArray() }
        var peak = 0
        var sum = 0L
        var active = 0
        var peakBass = 0
        var peakHigh = 0
        for (i in 0 until frames.length()) {
            val f = try { frames.getJSONObject(i) } catch (_: Exception) { continue }
            val e = f.optInt("e")
            peak = maxOf(peak, e)
            sum += e
            if (e > 0) active++
            peakBass = maxOf(peakBass, f.optInt("b"))
            peakHigh = maxOf(peakHigh, f.optInt("h"))
        }
        val events = extractEvents(frames, prefs.getInt("melody_adaptation", 60), prefs.getLong("session_start_$key", 0L)).size
        val average = if (frames.length() > 0) sum / frames.length() else 0
        return "فریم: ${frames.length()} • انرژی اوج: $peak • میانگین: $average • فریم فعال: $active • بیس/زیر: $peakBass/$peakHigh • رویداد: $events"
    }

    fun generateCandidates(context: Context): Int {
        val prefs = BassSettings.prefs(context)
        val key = prefs.getString("melody_current_key", "").orEmpty()
        if (key.isBlank()) return 0
        val raw = prefs.getString("session_$key", "[]") ?: "[]"
        val frames = try { JSONArray(raw) } catch (_: Exception) { JSONArray() }
        if (frames.length() < 5) return 0
        val base = extractEvents(frames, prefs.getInt("melody_adaptation", 60), prefs.getLong("session_start_$key", 0L))
        if (base.isEmpty()) return 0
        val library = readLibrary(context)
        val list = library.optJSONArray(key) ?: JSONArray()
        val generation = 1
        list.put(patternJson("A", null, generation, base))
        list.put(patternJson("B", null, generation, transform(base, 1.12, 0.92, "B")))
        list.put(patternJson("C", null, generation, transform(base, 0.86, 1.08, "C")))
        library.put(key, list)
        writeLibrary(context, library)
        return 3
    }

    private fun extractEvents(frames: JSONArray, adaptation: Int, startAt: Long): List<MelodyEvent> {
        val events = mutableListOf<MelodyEvent>()
        var previous = 0
        val step = 93L
        var peakEnergy = 0
        for (i in 0 until frames.length()) {
            peakEnergy = maxOf(peakEnergy, try { frames.getJSONObject(i).optInt("e") } catch (_: Exception) { 0 })
        }
        // Do not reject a valid but quiet recording just because its absolute
        // energy sits below the fixed silence floor.
        if (peakEnergy < 4) return emptyList()
        val fixedSilence = 9 - adaptation / 20
        val silenceFloor = minOf(fixedSilence, maxOf(3, (peakEnergy * 0.14).toInt()))
        for (i in 0 until frames.length()) {
            val frame = try { frames.getJSONObject(i) } catch (_: Exception) { continue }
            val energy = frame.optInt("e")
            val delta = frame.optInt("d")
            val bass = frame.optInt("b")
            val high = frame.optInt("h")
            if (energy < silenceFloor) { previous = energy; continue }
            val kind = when {
                delta > 9 -> "short"
                energy > 58 && energy >= previous - 2 -> "long"
                energy > 28 -> "staccato"
                else -> "short"
            }
            val duration = when (kind) { "long" -> 110; "staccato" -> 42; else -> 22 }
            val strength = (energy * 0.68 + bass * 0.18 + high * 0.14).toInt().coerceIn(12, 100)
            if (events.isEmpty() || startAt + i * step - events.last().at >= 70L) {
                events.add(MelodyEvent(startAt + i * step, duration, strength, kind))
            }
            previous = energy
        }
        return events.take(900)
    }

    private fun transform(source: List<MelodyEvent>, strengthFactor: Double, durationFactor: Double, suffix: String): List<MelodyEvent> =
        source.map { it.copy(duration = (it.duration * durationFactor).toInt().coerceIn(15, 180),
            strength = (it.strength * strengthFactor).toInt().coerceIn(8, 100)) }

    fun approveAndEvolve(context: Context, key: String, id: String): Int {
        val library = readLibrary(context)
        val list = library.optJSONArray(key) ?: return 0
        var selected: JSONObject? = null
        for (i in 0 until list.length()) {
            val item = list.optJSONObject(i) ?: continue
            if (item.optString("id") == id) { item.put("approved", true); selected = item }
            else item.put("approved", false).put("selected", false)
        }
        val parent = selected ?: return 0
        parent.put("selected", true)
        BassSettings.prefs(context).edit().putString("active_pattern_$key", id).apply()
        val events = readEvents(parent)
        val generation = parent.optInt("generation", 1) + 1
        list.put(patternJson("قوی‌تر", id, generation, transform(events, 1.20, 1.10, "strong")))
        list.put(patternJson("ملایم‌تر", id, generation, transform(events, 0.82, 0.88, "soft")))
        library.put(key, list)
        writeLibrary(context, library)
        context.getSharedPreferences(LEARNING, Context.MODE_PRIVATE).edit()
            .putString("last_approved_$key", id).putInt("last_generation_$key", generation).apply()
        return 2
    }

    fun patterns(context: Context, key: String): List<MelodyPattern> {
        val list = readLibrary(context).optJSONArray(key) ?: return emptyList()
        return (0 until list.length()).mapNotNull { i ->
            val item = list.optJSONObject(i) ?: return@mapNotNull null
            MelodyPattern(item.optString("id"), item.optString("name"), item.optString("parent").ifBlank { null },
                item.optInt("generation", 1), item.optBoolean("approved"), item.optBoolean("selected"), readEvents(item))
        }
    }

    fun selectPattern(context: Context, key: String, id: String) {
        val library = readLibrary(context)
        val list = library.optJSONArray(key) ?: return
        for (i in 0 until list.length()) {
            val item = list.optJSONObject(i) ?: continue
            item.put("selected", item.optString("id") == id)
        }
        writeLibrary(context, library)
        BassSettings.prefs(context).edit().putString("active_pattern_$key", id).apply()
    }

    fun deletePattern(context: Context, key: String, id: String) {
        val library = readLibrary(context)
        val old = library.optJSONArray(key) ?: return
        val next = JSONArray()
        for (i in 0 until old.length()) {
            val item = old.optJSONObject(i) ?: continue
            if (item.optString("id") != id) next.put(item)
        }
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
        val vibrator = if (Build.VERSION.SDK_INT >= 31)
            (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager).defaultVibrator
        else { @Suppress("DEPRECATION") context.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator }
        try { vibrator.cancel() } catch (_: Exception) {}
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
        events.forEach { event ->
            val at = (event.at - start).coerceAtLeast(cursor)
            val gap = at - cursor
            if (gap > 0) { timings.add(gap); amplitudes.add(0) }
            timings.add(event.duration.toLong())
            amplitudes.add((event.strength * 2.55).toInt().coerceIn(1, 255))
            cursor = at + event.duration
        }
        if (timings.isNotEmpty()) try {
            vibrator.cancel()
            vibrator.vibrate(VibrationEffect.createWaveform(timings.toLongArray(), amplitudes.toIntArray(), -1))
        } catch (_: Exception) {}
    }

    private fun patternJson(name: String, parent: String?, generation: Int, events: List<MelodyEvent>): JSONObject {
        val id = "m" + System.currentTimeMillis().toString() + (0..999).random().toString()
        val array = JSONArray()
        events.forEach { array.put(JSONObject().put("at", it.at).put("duration", it.duration).put("strength", it.strength).put("kind", it.kind)) }
        return JSONObject().put("id", id).put("name", name).put("parent", parent ?: "")
            .put("generation", generation).put("approved", false).put("selected", false).put("events", array)
    }

    private fun readEvents(item: JSONObject): List<MelodyEvent> {
        val arr = item.optJSONArray("events") ?: JSONArray()
        return (0 until arr.length()).mapNotNull { i ->
            val e = arr.optJSONObject(i) ?: return@mapNotNull null
            MelodyEvent(e.optLong("at"), e.optInt("duration"), e.optInt("strength"), e.optString("kind"))
        }
    }
    private fun readLibrary(context: Context): JSONObject = try {
        JSONObject(context.getSharedPreferences(STORE, Context.MODE_PRIVATE).getString("library", "{}") ?: "{}")
    } catch (_: Exception) { JSONObject() }
    private fun writeLibrary(context: Context, library: JSONObject) {
        context.getSharedPreferences(STORE, Context.MODE_PRIVATE).edit().putString("library", library.toString()).apply()
    }
}
