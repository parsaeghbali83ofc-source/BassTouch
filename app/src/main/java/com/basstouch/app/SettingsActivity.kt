package com.basstouch.app

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Intent
import android.content.IntentFilter
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Vibrator
import android.os.VibratorManager
import android.view.Gravity
import android.view.View
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject

class SettingsActivity : Activity() {
    private val bg = Color.rgb(12, 14, 20)
    private val panel = Color.rgb(25, 29, 39)
    private val accent = Color.rgb(64, 210, 170)
    private val white = Color.WHITE
    private val muted = Color.LTGRAY
    private lateinit var root: LinearLayout
    private val liveMeters = mutableMapOf<String, TextView>()
    private var meterReceiverRegistered = false
    private val meterReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val values = intent?.getIntArrayExtra(BassCaptureService.EXTRA_BANDS) ?: return
            BassSettings.profiles.forEachIndexed { index, band ->
                liveMeters[band.id]?.text = "سطح زنده: ${values.getOrNull(index) ?: 0}%"
            }
        }
    }
    private val prefs by lazy { BassSettings.prefs(this) }
    private val vibrator: Vibrator by lazy {
        if (Build.VERSION.SDK_INT >= 31) {
            (getSystemService(VIBRATOR_MANAGER_SERVICE) as VibratorManager).defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            getSystemService(VIBRATOR_SERVICE) as Vibrator
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "تنظیمات پیشرفته"
        val scroll = ScrollView(this).apply { setBackgroundColor(bg) }
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(20), dp(18), dp(32))
            setBackgroundColor(bg)
        }
        scroll.addView(root)
        setContentView(scroll)
        buildSettings()
    }

    override fun onResume() {
        super.onResume()
        if (!meterReceiverRegistered) {
            val filter = IntentFilter(BassCaptureService.ACTION_LEVEL)
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(meterReceiver, filter, RECEIVER_NOT_EXPORTED)
            else {
                @Suppress("DEPRECATION")
                registerReceiver(meterReceiver, filter)
            }
            meterReceiverRegistered = true
        }
    }

    override fun onPause() {
        if (meterReceiverRegistered) {
            unregisterReceiver(meterReceiver)
            meterReceiverRegistered = false
        }
        super.onPause()
    }

    private fun buildSettings() {
        addTitle("تنظیمات پیشرفته")
        addText("تغییرات بلافاصله ذخیره می‌شوند و برای اجرای بعدی هم باقی می‌مانند.")

        section("۱. ورودی صدا")
        addSwitch("دریافت صدای Media", prefs.getBoolean("capture_media", true), "capture_media")
        addSwitch("دریافت صدای Game", prefs.getBoolean("capture_game", true), "capture_game")
        addSwitch("فعال بودن موتور ویبره", prefs.getBoolean(BassCaptureService.KEY_HAPTIC, true), BassCaptureService.KEY_HAPTIC)
        addSeek("شدت کلی ویبره", "ضریب نهایی شدت خروجی", BassCaptureService.KEY_INTENSITY, 0, 100,
            prefs.getInt(BassCaptureService.KEY_INTENSITY, 65), "%")
        addSpinner("اندازه پنجره تحلیل FFT", listOf("2048", "4096", "8192"),
            prefs.getInt("fft_size", 4096).toString(), "fft_size")
        addSeek("هموارسازی زمانی", "درصد ماندگاری فریم قبلی", "smoothing", 0, 95,
            prefs.getInt("smoothing", 68), "%")
        addSeek("ضریب کلی ورودی", "تقویت یا تضعیف تمام باندها", "global_gain", 0, 300,
            prefs.getInt("global_gain", 100), "%")

        section("۲. باندهای فرکانسی و پاسخ مستقل")
        addText("هر باند را جداگانه فعال کن، محدوده فرکانس و رفتار پاسخ آن را تغییر بده.")
        BassSettings.profiles.forEach { addBand(it) }

        section("۳. موتور ویبره گوشی")
        val amp = if (vibrator.hasAmplitudeControl()) "پشتیبانی می‌شود" else "پشتیبانی نمی‌شود؛ شدت ممکن است پله‌ای باشد"
        addInfo("کنترل دامنه ویبره", amp)
        addInfo("سخت‌افزار ویبره", if (vibrator.hasVibrator()) "در دسترس" else "در این دستگاه شناسایی نشد")
        addText("الگوهای Primitive فقط وقتی نمایش داده می‌شوند که خود گوشی از آن‌ها پشتیبانی کند. Waveform و One-shot گزینه‌های عمومی هستند.")
        addButton("کپی تنظیمات به‌صورت JSON") { copySettings() }
        addButton("بازگردانی همه تنظیمات به حالت اولیه", danger = true) {
            BassSettings.reset(this)
            root.removeAllViews()
            buildSettings()
        }
        addText("نسخه ۰.۳: تشخیص ضرب مستقل در هر باند فرکانسی؛ شدت پیوسته صدا به‌تنهایی ویبره ایجاد نمی‌کند.")
    }

    private fun addBand(b: BandProfile) {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(14), dp(14), dp(14))
            background = rounded(panel, 16)
        }
        val enabled = Switch(this).apply {
            text = b.title
            textSize = 17f
            setTextColor(white)
            isChecked = BassSettings.enabled(prefs, b.id)
            setOnCheckedChangeListener { _, checked ->
                prefs.edit().putBoolean("band_${b.id}_enabled", checked).apply()
            }
        }
        card.addView(enabled)
        val live = TextView(this).apply {
            text = "سطح زنده: --%"
            textSize = 12f
            setTextColor(accent)
            setPadding(0, dp(4), 0, dp(4))
        }
        liveMeters[b.id] = live
        card.addView(live)
        addInlineText(card, "محدوده فرکانس (Hz)")
        val range = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val low = numberInput(BassSettings.low(prefs, b).toString())
        val high = numberInput(BassSettings.high(prefs, b).toString())
        range.addView(low, LinearLayout.LayoutParams(0, dp(46), 1f))
        addInlineText(range, "تا")
        range.addView(high, LinearLayout.LayoutParams(0, dp(46), 1f))
        card.addView(range)
        val saveRange = {
            val lo = low.text.toString().toIntOrNull()?.coerceIn(1, 20000) ?: b.defaultLow
            val hi = high.text.toString().toIntOrNull()?.coerceIn(2, 22000) ?: b.defaultHigh
            if (hi > lo) prefs.edit().putInt("band_${b.id}_low", lo)
                .putInt("band_${b.id}_high", hi).apply()
            else {
                low.setText(b.defaultLow.toString()); high.setText(b.defaultHigh.toString())
            }
        }
        low.setOnFocusChangeListener { _, hasFocus -> if (!hasFocus) saveRange() }
        high.setOnFocusChangeListener { _, hasFocus -> if (!hasFocus) saveRange() }

        addSeekTo(card, "Gain", "ضریب تقویت این باند", "band_${b.id}_gain", 0, 300,
            BassSettings.gain(prefs, b.id), "%")
        addSeekTo(card, "Threshold", "حداقل سطح انرژی لازم برای تشخیص ضرب", "band_${b.id}_threshold", 0, 90,
            BassSettings.threshold(prefs, b.id), "%")
        addSeekTo(card, "Beat sensitivity", "حداقل جهش انرژی نسبت به زمینه؛ کمتر = حساس‌تر", "band_${b.id}_beat_sensitivity", 1, 40,
            BassSettings.beatSensitivity(prefs, b.id), "%")
        addSeekTo(card, "Response curve", "توان منحنی؛ 100 یعنی خطی", "band_${b.id}_curve", 25, 300,
            (BassSettings.curve(prefs, b.id) * 100).toInt(), "%")
        addSeekTo(card, "مدت پالس", "طول هر پاسخ لمسی", "band_${b.id}_duration", 10, 250,
            BassSettings.duration(prefs, b.id), "ms")
        addSeekTo(card, "حداقل فاصله ضرب", "برای جلوگیری از تریگرهای خیلی نزدیک؛ ریتم را تعیین نمی‌کند", "band_${b.id}_cooldown", 60, 800,
            BassSettings.cooldown(prefs, b.id), "ms")

        addInlineText(card, "الگوی ویبره")
        val styles = availableStyles()
        val spinner = Spinner(this)
        spinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, styles.map { it.first })
        val selected = styles.indexOfFirst { it.second == BassSettings.style(prefs, b) }.coerceAtLeast(0)
        spinner.setSelection(selected)
        spinner.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {}
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) {
                prefs.edit().putString("band_${b.id}_style", styles[position].second).apply()
            }
        }
        card.addView(spinner)
        val testButton = Button(this).apply {
            text = "آزمایش ویبره این باند"
            setOnClickListener { testBand(b) }
        }
        card.addView(testButton)
        root.addView(card, margin(top = 8, bottom = 10))
    }

    private fun testBand(band: BandProfile) {
        if (!vibrator.hasVibrator()) {
            android.widget.Toast.makeText(this, "ویبره در این دستگاه در دسترس نیست", android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        val duration = BassSettings.duration(prefs, band.id).coerceIn(10, 250).toLong()
        val style = BassSettings.style(prefs, band)
        val effect = try {
            when {
                style == "waveform" -> android.os.VibrationEffect.createWaveform(
                    longArrayOf(0, duration, 35, duration / 2),
                    intArrayOf(0, 180, 0, 110), -1
                )
                style.startsWith("primitive_") && Build.VERSION.SDK_INT >= 30 -> {
                    val primitive = style.removePrefix("primitive_").toIntOrNull()
                    if (primitive != null && vibrator.arePrimitivesSupported(primitive).firstOrNull() == true)
                        android.os.VibrationEffect.startComposition().addPrimitive(primitive, 0.8f).compose()
                    else android.os.VibrationEffect.createOneShot(duration, 180)
                }
                else -> android.os.VibrationEffect.createOneShot(duration, 180)
            }
        } catch (_: Exception) {
            android.os.VibrationEffect.createOneShot(duration, android.os.VibrationEffect.DEFAULT_AMPLITUDE)
        }
        vibrator.vibrate(effect)
    }

    private fun availableStyles(): List<Pair<String, String>> {
        val styles = mutableListOf("One-shot" to "oneshot", "Waveform" to "waveform")
        if (Build.VERSION.SDK_INT >= 30) {
            val primitives = listOf(
                "Click" to VibrationEffectId.CLICK,
                "Thud" to VibrationEffectId.THUD,
                "Tick" to VibrationEffectId.TICK,
                "Quick rise" to VibrationEffectId.QUICK_RISE,
                "Slow rise" to VibrationEffectId.SLOW_RISE,
                "Spin" to VibrationEffectId.SPIN
            )
            primitives.forEach { (name, id) ->
                if (try { vibrator.arePrimitivesSupported(id).firstOrNull() == true } catch (_: Exception) { false }) {
                    styles.add(name to "primitive_$id")
                }
            }
        }
        return styles
    }

    private fun addSwitch(label: String, initial: Boolean, key: String) {
        val s = Switch(this).apply {
            text = label; textSize = 16f; setTextColor(white); isChecked = initial
            setOnCheckedChangeListener { _, checked -> prefs.edit().putBoolean(key, checked).apply() }
        }
        root.addView(s, margin(top = 4, bottom = 4))
    }

    private fun addSpinner(label: String, options: List<String>, current: String, key: String) {
        addText(label)
        val spinner = Spinner(this)
        spinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, options)
        spinner.setSelection(options.indexOf(current).coerceAtLeast(0))
        spinner.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {}
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) {
                prefs.edit().putInt(key, options[position].toInt()).apply()
            }
        }
        root.addView(spinner)
    }

    private fun addSeek(label: String, hint: String, key: String, min: Int, max: Int, value: Int, unit: String) =
        addSeekTo(root, label, hint, key, min, max, value, unit)

    private fun addSeekTo(target: LinearLayout, label: String, hint: String, key: String,
                          min: Int, max: Int, value: Int, unit: String) {
        val title = TextView(this).apply { text = "$label: $value$unit"; textSize = 14f; setTextColor(white); setPadding(0, dp(10), 0, 0) }
        val description = TextView(this).apply { text = hint; textSize = 11f; setTextColor(muted) }
        val seek = SeekBar(this).apply {
            this.max = max - min
            progress = (value - min).coerceIn(0, this.max)
            progressTintList = android.content.res.ColorStateList.valueOf(accent)
            thumbTintList = android.content.res.ColorStateList.valueOf(accent)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                    val v = progress + min
                    title.text = "$label: $v$unit"
                    prefs.edit().putInt(key, v).apply()
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        }
        target.addView(title); target.addView(description); target.addView(seek)
    }

    private fun addInfo(label: String, value: String) {
        val t = TextView(this).apply { text = "$label: $value"; textSize = 13f; setTextColor(muted); setPadding(0, dp(5), 0, dp(5)) }
        root.addView(t)
    }

    private fun addTitle(text: String) {
        root.addView(TextView(this).apply {
            this.text = text; textSize = 25f; setTextColor(white)
            typeface = Typeface.DEFAULT_BOLD; setPadding(0, 0, 0, dp(8))
        })
    }

    private fun section(text: String) {
        root.addView(TextView(this).apply {
            this.text = text; textSize = 18f; setTextColor(accent)
            typeface = Typeface.DEFAULT_BOLD; setPadding(0, dp(22), 0, dp(8))
        })
    }

    private fun addText(text: String) {
        root.addView(TextView(this).apply { this.text = text; textSize = 12f; setTextColor(muted); setPadding(0, dp(4), 0, dp(8)) })
    }

    private fun addInlineText(target: LinearLayout, text: String) {
        target.addView(TextView(this).apply { this.text = text; textSize = 12f; setTextColor(muted); setPadding(0, dp(8), 0, dp(5)) })
    }

    private fun numberInput(value: String) = EditText(this).apply {
        setText(value); inputType = android.text.InputType.TYPE_CLASS_NUMBER
        setTextColor(white); setSingleLine(true); setPadding(dp(10), 0, dp(10), 0)
        background = rounded(Color.rgb(38, 43, 55), 8)
    }

    private fun addButton(label: String, danger: Boolean = false, action: () -> Unit) {
        val b = Button(this).apply {
            text = label; setTextColor(if (danger) white else Color.rgb(5, 20, 17))
            background = rounded(if (danger) Color.rgb(145, 55, 60) else accent, 12)
            setOnClickListener { action() }
        }
        root.addView(b, margin(top = 12, bottom = 5))
    }

    private fun copySettings() {
        val json = JSONObject()
        json.put("fft_size", prefs.getInt("fft_size", 4096))
        json.put("smoothing", prefs.getInt("smoothing", 68))
        json.put("global_gain", prefs.getInt("global_gain", 100))
        json.put("capture_media", prefs.getBoolean("capture_media", true))
        json.put("capture_game", prefs.getBoolean("capture_game", true))
        val bands = JSONArray()
        BassSettings.profiles.forEach { b ->
            bands.put(JSONObject().apply {
                put("id", b.id); put("enabled", BassSettings.enabled(prefs, b.id))
                put("low_hz", BassSettings.low(prefs, b)); put("high_hz", BassSettings.high(prefs, b))
                put("gain", BassSettings.gain(prefs, b.id)); put("threshold", BassSettings.threshold(prefs, b.id))
                put("beat_sensitivity", BassSettings.beatSensitivity(prefs, b.id))
                put("curve", BassSettings.curve(prefs, b.id)); put("style", BassSettings.style(prefs, b))
                put("duration_ms", BassSettings.duration(prefs, b.id)); put("cooldown_ms", BassSettings.cooldown(prefs, b.id))
            })
        }
        json.put("bands", bands)
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("BassTouch settings", json.toString(2)))
        android.widget.Toast.makeText(this, "تنظیمات به‌صورت JSON کپی شد", android.widget.Toast.LENGTH_SHORT).show()
    }

    private fun rounded(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color); cornerRadius = dp(radius).toFloat()
    }
    private fun margin(top: Int = 0, bottom: Int = 0) = LinearLayout.LayoutParams(-1, -2).apply {
        topMargin = dp(top); bottomMargin = dp(bottom)
    }
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
}

private object VibrationEffectId {
    val CLICK = android.os.VibrationEffect.Composition.PRIMITIVE_CLICK
    val THUD = android.os.VibrationEffect.Composition.PRIMITIVE_THUD
    val TICK = android.os.VibrationEffect.Composition.PRIMITIVE_TICK
    val QUICK_RISE = android.os.VibrationEffect.Composition.PRIMITIVE_QUICK_RISE
    val SLOW_RISE = android.os.VibrationEffect.Composition.PRIMITIVE_SLOW_RISE
    val SPIN = android.os.VibrationEffect.Composition.PRIMITIVE_SPIN
}
