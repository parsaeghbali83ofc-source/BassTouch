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
    fun low(p: SharedPreferences, b: BandProfile) = p.getInt("band_${b.id}_low", b.defaultLow)
    fun high(p: SharedPreferences, b: BandProfile) = p.getInt("band_${b.id}_high", b.defaultHigh)
    fun gain(p: SharedPreferences, id: String) = p.getInt("band_${id}_gain", 100)
    fun threshold(p: SharedPreferences, id: String) = p.getInt("band_${id}_threshold", 8)
    fun beatSensitivity(p: SharedPreferences, id: String) = p.getInt("band_${id}_beat_sensitivity", 7)
    fun curve(p: SharedPreferences, id: String) = p.getInt("band_${id}_curve", 100) / 100f
    fun style(p: SharedPreferences, b: BandProfile) = p.getString("band_${b.id}_style", b.defaultStyle) ?: b.defaultStyle
    fun duration(p: SharedPreferences, id: String) = p.getInt("band_${id}_duration", 55)
    fun cooldown(p: SharedPreferences, id: String) = p.getInt("band_${id}_cooldown", 85)

    fun reset(context: Context) {
        prefs(context).edit().clear().apply()
    }
}
