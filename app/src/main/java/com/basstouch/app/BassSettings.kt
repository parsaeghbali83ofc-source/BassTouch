package com.basstouch.app

import android.content.Context
import android.content.SharedPreferences

data class BandProfile(
    val id: String,
    val title: String,
    val defaultLow: Int,
    val defaultHigh: Int,
    val defaultStyle: String
)

object BassSettings {
    const val PREFS = "basstouch_settings"
    val profiles = listOf(
        BandProfile("sub", "Sub-bass", 20, 60, "thud"),
        BandProfile("bass", "Bass", 60, 150, "click"),
        BandProfile("lowmid", "Low-mid", 150, 400, "tick"),
        BandProfile("mid", "Mid", 400, 2000, "quick_rise"),
        BandProfile("high", "High", 2000, 8000, "waveform")
    )

    fun prefs(context: Context): SharedPreferences =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun enabled(p: SharedPreferences, id: String) = p.getBoolean("band_${id}_enabled", true)
    fun beatEnabled(p: SharedPreferences, id: String) = p.getBoolean("band_${id}_beat_enabled", true)
    fun thud2Sustain(p: SharedPreferences, id: String): Int {
        val default = when (id) { "sub" -> 120; "bass" -> 70; else -> 0 }
        return p.getInt("band_${id}_thud2_sustain_ms", default).coerceIn(0, 300)
    }
    fun low(p: SharedPreferences, b: BandProfile) = p.getInt("band_${b.id}_low", b.defaultLow)
    fun high(p: SharedPreferences, b: BandProfile) = p.getInt("band_${b.id}_high", b.defaultHigh)
    fun gain(p: SharedPreferences, id: String) = p.getInt("band_${id}_gain", 100)
    fun threshold(p: SharedPreferences, id: String) = p.getInt("band_${id}_threshold", 8)
    fun beatSensitivity(p: SharedPreferences, id: String) = p.getInt("band_${id}_beat_sensitivity", 7)
    fun curve(p: SharedPreferences, id: String) = p.getInt("band_${id}_curve", 100) / 100f

    // Keep v0.3's style and duration as the migration defaults for Beat mode.
    fun style(p: SharedPreferences, b: BandProfile) = p.getString("band_${b.id}_style", b.defaultStyle) ?: b.defaultStyle
    fun beatStyle(p: SharedPreferences, b: BandProfile) =
        p.getString("band_${b.id}_beat_style", style(p, b)) ?: style(p, b)
    fun beatIntensity(p: SharedPreferences, id: String) = p.getInt("band_${id}_beat_intensity", 100)
    fun duration(p: SharedPreferences, id: String) = p.getInt("band_${id}_duration", 55)
    fun beatDuration(p: SharedPreferences, id: String) = p.getInt("band_${id}_beat_duration", duration(p, id))
    fun cooldown(p: SharedPreferences, id: String) = p.getInt("band_${id}_cooldown", 85)

    fun sustainEnabled(p: SharedPreferences, id: String) = p.getBoolean("band_${id}_sustain_enabled", false)
    fun sustainThreshold(p: SharedPreferences, id: String) = p.getInt("band_${id}_sustain_threshold", 70)
    fun sustainIntensity(p: SharedPreferences, id: String) = p.getInt("band_${id}_sustain_intensity", 45)
    fun sustainStyle(p: SharedPreferences, id: String) = p.getString("band_${id}_sustain_style", "steady") ?: "steady"
    fun sustainHold(p: SharedPreferences, id: String) = p.getInt("band_${id}_sustain_hold", 220)

    fun reset(context: Context) {
        prefs(context).edit().clear().apply()
    }
}
