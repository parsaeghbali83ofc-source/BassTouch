package com.basstouch.app

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

class SmartBeatActivity : Activity() {
    private val bg = Color.rgb(12, 14, 20)
    private val panel = Color.rgb(25, 29, 39)
    private val accent = Color.rgb(64, 210, 170)
    private val muted = Color.rgb(155, 163, 178)
    private val bpmViews = mutableMapOf<String, TextView>()
    private val confidenceViews = mutableMapOf<String, TextView>()
    private val actionButtons = mutableMapOf<String, Button>()
    private var registered = false

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val bpms = intent?.getIntArrayExtra(BassCaptureService.EXTRA_SMART_BPM) ?: return
            val confidence = intent.getIntArrayExtra(BassCaptureService.EXTRA_SMART_CONFIDENCE) ?: IntArray(bpms.size)
            BassSettings.profiles.forEachIndexed { index, band ->
                val bpm = bpms.getOrNull(index) ?: 0
                val conf = confidence.getOrNull(index) ?: 0
                bpmViews[band.id]?.text = if (bpm > 0) "$bpm BPM" else "در حال یادگیری ریتم..."
                confidenceViews[band.id]?.text = if (bpm > 0) "پایداری تخمین: $conf%" else "برای تخمین، چند ضرب لازم است."
                refreshButton(band.id, bpm)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = bg
        window.navigationBarColor = bg
        val scroll = ScrollView(this).apply { setBackgroundColor(bg) }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(22), dp(18), dp(28))
            setBackgroundColor(bg)
        }
        scroll.addView(root)
        root.addView(TextView(this).apply {
            text = "BASSTOUCH  /  SMART BEAT"
            textSize = 12f
            letterSpacing = 0.14f
            setTextColor(accent)
            typeface = Typeface.DEFAULT_BOLD
        })
        root.addView(TextView(this).apply {
            text = "Learn the rhythm"
            textSize = 26f
            setTextColor(Color.WHITE)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setPadding(0, dp(5), 0, dp(4))
        })
        root.addView(TextView(this).apply {
            text = "هر باند فرکانسی جداگانه بررسی می‌شود. پس از چند ضرب، تمپوی تخمینی را می‌بینی؛ فقط با تأیید تو، حساسیت و شدت پاسخ همان باند افزایش پیدا می‌کند."
            textSize = 12f
            setTextColor(muted)
            setPadding(0, 0, 0, dp(16))
        })

        BassSettings.profiles.forEach { band ->
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(14), dp(13), dp(14), dp(13))
                background = rounded(panel, 15)
            }
            val header = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
            }
            header.addView(TextView(this).apply {
                text = band.title.uppercase()
                textSize = 13f
                setTextColor(Color.WHITE)
                typeface = Typeface.DEFAULT_BOLD
            }, LinearLayout.LayoutParams(0, -2, 1f))
            header.addView(TextView(this).apply {
                val p = BassSettings.prefs(this@SmartBeatActivity)
                text = if (BassSettings.enabled(p, band.id) && BassSettings.beatEnabled(p, band.id)) "ACTIVE" else "DISABLED"
                textSize = 10f
                setTextColor(if (BassSettings.enabled(p, band.id) && BassSettings.beatEnabled(p, band.id)) accent else muted)
            })
            card.addView(header)
            val bpm = TextView(this).apply {
                text = "در انتظار تحلیل موسیقی"
                textSize = 24f
                setTextColor(accent)
                typeface = Typeface.DEFAULT_BOLD
                setPadding(0, dp(10), 0, dp(2))
            }
            bpmViews[band.id] = bpm
            card.addView(bpm)
            val confidence = TextView(this).apply {
                text = "برای تخمین، چند ضرب لازم است."
                textSize = 11f
                setTextColor(muted)
            }
            confidenceViews[band.id] = confidence
            card.addView(confidence)
            val button = Button(this).apply {
                text = "تأیید و تقویت این باند"
                setOnClickListener {
                    val prefs = BassSettings.prefs(this@SmartBeatActivity)
                    val bpmValue = bpmViews[band.id]?.text?.toString()?.substringBefore(" ")?.toIntOrNull() ?: 0
                    val acceptedKey = "band_" + band.id + "_smart_accepted"
                    val bpmKey = "band_" + band.id + "_smart_bpm"
                    if (prefs.getBoolean(acceptedKey, false)) {
                        prefs.edit().putBoolean(acceptedKey, false).apply()
                    } else if (bpmValue in 40..240) {
                        prefs.edit().putBoolean(acceptedKey, true).putInt(bpmKey, bpmValue).apply()
                    }
                    refreshButton(band.id, bpmValue)
                }
            }
            actionButtons[band.id] = button
            card.addView(button)
            root.addView(card, margin(bottom = 10))
            refreshButton(band.id, 0)
        }

        root.addView(TextView(this).apply {
            text = "پس از تأیید: در پنجره زمانی تمپوی ذخیره‌شده، حساسیت تشخیص بیشتر و شدت ضرب حدود ۲۵٪ بالاتر می‌رود. این حالت روی باندهای دیگر اثری ندارد."
            textSize = 11f
            setTextColor(muted)
            setPadding(dp(2), dp(6), dp(2), 0)
        })
        setContentView(scroll)
    }

    private fun refreshButton(id: String, bpm: Int) {
        val acceptedKey = "band_" + id + "_smart_accepted"
        val accepted = BassSettings.prefs(this).getBoolean(acceptedKey, false)
        val prefs = BassSettings.prefs(this)
        val bandActive = prefs.getBoolean("band_" + id + "_enabled", true) &&
            prefs.getBoolean("band_" + id + "_beat_enabled", true)
        actionButtons[id]?.apply {
            text = when {
                accepted -> "تقویت فعال است  •  لغو"
                !bandActive -> "ابتدا Beat این باند را در Equalizer فعال کن"
                else -> "تأیید و تقویت این باند"
            }
            isEnabled = accepted || (bandActive && bpm in 40..240)
        }
    }

    override fun onResume() {
        super.onResume()
        if (!registered) {
            val filter = IntentFilter(BassCaptureService.ACTION_LEVEL)
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(receiver, filter, RECEIVER_NOT_EXPORTED)
            else {
                @Suppress("DEPRECATION")
                registerReceiver(receiver, filter)
            }
            registered = true
        }
        BassSettings.profiles.forEach { refreshButton(it.id, 0) }
    }

    override fun onPause() {
        if (registered) {
            unregisterReceiver(receiver)
            registered = false
        }
        super.onPause()
    }

    private fun rounded(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
    }
    private fun margin(bottom: Int = 0) = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(bottom) }
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
}
