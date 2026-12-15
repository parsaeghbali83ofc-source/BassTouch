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
        addSeek("شدت کلی ویبره", "تقویت خروجی؛ مقادیر بالاتر از ۱۰۰ زودتر به سقف سخت‌افزار می‌رسند", BassCaptureService.KEY_INTENSITY, 0, 150,
            prefs.getInt(BassCaptureService.KEY_INTENSITY, 65), "%")
        addSpinner("اندازه پنجره تحلیل FFT", listOf("2048", "4096", "8192"),
            prefs.getInt("fft_size", 4096).toString(), "fft_size")
        addSeek("هموارسازی زمانی", "درصد ماندگاری فریم قبلی", "smoothing", 0, 95,
            prefs.getInt("smoothing", 68), "%")
        addSeek("ضریب کلی ورودی", "تقویت یا تضعیف تمام باندها", "global_gain", 0, 300,
            prefs.getInt("global_gain", 100), "%")

        section("۲. باندهای فرکانسی و پاسخ مستقل")
        addText("برای هر باند، پاسخ ضرب (Beat) و پاسخ صدای شدید و ممتد (Sustain) را جداگانه تنظیم کن. در هر لحظه فقط یک الگو از موتور فیزیکی پخش می‌شود.")
        BassSettings.profiles.forEach { addBand(it) }

        section("۳. موتور ویبره گوشی")
        val amp = if (vibrator.hasAmplitudeControl()) "پشتیبانی می‌شود" else "پشتیبانی نمی‌شود؛ شدت ممکن است پله‌ای باشد"
        addInfo("کنترل دامنه ویبره", amp)
        addInfo("سخت‌افزار ویبره", if (vibrator.hasVibrator()) "در دسترس" else "در این دستگاه شناسایی نشد")
        addInfo("کنترل دامنه سخت‌افزاری", if (vibrator.hasAmplitudeControl()) "پشتیبانی می‌شود؛ دامنه تا سقف اندروید ۲۵۵" else "پشتیبانی نمی‌شود؛ دامنه‌های متفاوت ممکن است یکسان اجرا شوند")
        addText("الگوهای جدید با Waveform ساخته شده‌اند و برای موتورهای ویبره معمولی هم قابل استفاده‌اند. شدت واقعی همچنان به توان موتور و درایور گوشی محدود است.")
        addButton("کپی تنظیمات به‌صورت JSON") { copySettings() }
        addButton("بازگردانی همه تنظیمات به حالت اولیه", danger = true) {
            BassSettings.reset(this)
            root.removeAllViews()
            buildSettings()
        }
        addText("نسخه ۰.۷: دنباله Sustain مستقل برای Thud 2، تاریخچه خروجی و کنترل سریع Beat/Sustain در اکولایزر.")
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
        addSeekTo(card, "حداقل فاصله ضرب", "برای جلوگیری از تریگرهای خیلی نزدیک؛ ریتم را تعیین نمی‌کند", "band_${b.id}_cooldown", 60, 800,
            BassSettings.cooldown(prefs, b.id), "ms")

        sectionInline(card, "پاسخ به ضرب (Beat)")
        addPatternSpinner(card, "الگوی ضرب", beatStyles(), BassSettings.beatStyle(prefs, b), "band_${b.id}_beat_style")
        addSeekTo(card, "شدت ضرب", "شدت مستقل پاسخ به ضرب؛ تا ۱۵۰٪ ضریب تقویت", "band_${b.id}_beat_intensity", 0, 150,
            BassSettings.beatIntensity(prefs, b.id), "%")
        addSeekTo(card, "مدت ضرب", "مدت پالس اصلی؛ الگوهای چندضربه‌ای زمان‌بندی داخلی خودشان را دارند", "band_${b.id}_beat_duration", 10, 300,
            BassSettings.beatDuration(prefs, b.id), "ms")

        sectionInline(card, "پاسخ به صدای شدید و ممتد (Sustain)")
        val sustainSwitch = Switch(this).apply {
            text = "فعال بودن پاسخ ممتد"
            textSize = 14f
            setTextColor(white)
            isChecked = BassSettings.sustainEnabled(prefs, b.id)
            setOnCheckedChangeListener { _, checked ->
                prefs.edit().putBoolean("band_${b.id}_sustain_enabled", checked).apply()
            }
        }
        card.addView(sustainSwitch)
        addPatternSpinner(card, "الگوی صدای ممتد",
            listOf("یکنواخت" to "steady", "تپش نرم" to "soft_pulse", "تپش آهسته" to "slow_pulse", "موج سینوسی" to "sine_wave"),
            BassSettings.sustainStyle(prefs, b.id), "band_${b.id}_sustain_style")
        addSeekTo(card, "آستانه صدای ممتد", "سطحی که باید برای فعال شدن Sustain حفظ شود", "band_${b.id}_sustain_threshold", 10, 100,
            BassSettings.sustainThreshold(prefs, b.id), "%")
        addSeekTo(card, "شدت صدای ممتد", "شدت مستقل از پاسخ ضرب", "band_${b.id}_sustain_intensity", 0, 150,
            BassSettings.sustainIntensity(prefs, b.id), "%")
        addSeekTo(card, "زمان تشخیص ممتد", "صدا باید این مدت بالای آستانه بماند", "band_${b.id}_sustain_hold", 80, 2000,
            BassSettings.sustainHold(prefs, b.id), "ms")

        val testRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        testRow.addView(Button(this).apply {
            text = "تست Beat"
            setOnClickListener { testBeat(b) }
        }, LinearLayout.LayoutParams(0, dp(48), 1f))
        testRow.addView(Button(this).apply {
            text = "تست Sustain"
            setOnClickListener { testSustain(b) }
        }, LinearLayout.LayoutParams(0, dp(48), 1f))
        card.addView(testRow)
        root.addView(card, margin(top = 8, bottom = 10))
    }

    private fun testBeat(band: BandProfile) {
        if (!vibrator.hasVibrator()) return
        val style = BassSettings.beatStyle(prefs, band)
        val intensity = BassSettings.beatIntensity(prefs, band.id).coerceIn(0, 150)
        val global = prefs.getInt(BassCaptureService.KEY_INTENSITY, 65).coerceIn(0, 150)
        val strength = (global * intensity / 100.0).toInt().coerceIn(0, 100)
        val amplitude = (strength * 2.55).toInt().coerceIn(1, 255)
        val duration = BassSettings.beatDuration(prefs, band.id).coerceIn(10, 300).toLong()
        try {
            vibrator.vibrate(testBeatEffect(style, duration, amplitude))
        } catch (_: Exception) {
            vibrator.vibrate(android.os.VibrationEffect.createOneShot(duration, android.os.VibrationEffect.DEFAULT_AMPLITUDE))
        }
    }

    private fun testBeatEffect(style: String, duration: Long, amplitude: Int): android.os.VibrationEffect {
        val a = amplitude.coerceIn(1, 255)
        return when {
            style == "thud2" -> android.os.VibrationEffect.createWaveform(
                longArrayOf(0, 26, 20, 26, 20, 26),
                intArrayOf(0, a, 0, (a * 0.78).toInt().coerceAtLeast(1), 0, (a * 0.58).toInt().coerceAtLeast(1)), -1)
            style == "triple_tap" -> android.os.VibrationEffect.createWaveform(
                longArrayOf(0, 28, 38, 28, 38, 28),
                intArrayOf(0, a, 0, (a * 0.82).toInt().coerceAtLeast(1), 0, (a * 0.65).toInt().coerceAtLeast(1)), -1)
            style == "waveform" -> android.os.VibrationEffect.createWaveform(
                longArrayOf(0, duration, 35, duration / 2),
                intArrayOf(0, a, 0, (a * 0.65).toInt().coerceAtLeast(1)), -1)
            style.startsWith("primitive_") && Build.VERSION.SDK_INT >= 30 -> {
                val primitive = style.removePrefix("primitive_").toIntOrNull()
                if (primitive != null && vibrator.arePrimitivesSupported(primitive).firstOrNull() == true)
                    android.os.VibrationEffect.startComposition().addPrimitive(primitive, (a / 255f).coerceIn(0.1f, 1f)).compose()
                else android.os.VibrationEffect.createOneShot(duration, a)
            }
            else -> android.os.VibrationEffect.createOneShot(duration, a)
        }
    }

    private fun testSustain(band: BandProfile) {
        if (!vibrator.hasVibrator()) return
        val intensity = BassSettings.sustainIntensity(prefs, band.id).coerceIn(0, 150)
        val global = prefs.getInt(BassCaptureService.KEY_INTENSITY, 65).coerceIn(0, 150)
        val amplitude = (global * intensity / 100.0 * 2.55).toInt().coerceIn(1, 255)
        val style = BassSettings.sustainStyle(prefs, band.id)
        val effect = when (style) {
            "soft_pulse" -> android.os.VibrationEffect.createWaveform(longArrayOf(0, 450, 180, 450), intArrayOf(0, (amplitude * 0.55).toInt(), 0, amplitude), -1)
            "slow_pulse" -> android.os.VibrationEffect.createWaveform(longArrayOf(0, 700, 300), intArrayOf(0, amplitude, 0), -1)
            "sine_wave" -> createSineWaveform(amplitude, 2)
            else -> android.os.VibrationEffect.createOneShot(1200, amplitude)
        }
        vibrator.vibrate(effect)
    }

    private fun createSineWaveform(amplitude: Int, cycles: Int): android.os.VibrationEffect {
        val stepsPerCycle = 24
        val totalSteps = stepsPerCycle * cycles.coerceAtLeast(1)
        val timings = LongArray(totalSteps) { 50L }
        val amplitudes = IntArray(totalSteps) { index ->
            val phase = 2.0 * Math.PI * (index % stepsPerCycle) / stepsPerCycle - Math.PI / 2.0
            (amplitude * ((kotlin.math.sin(phase) + 1.0) / 2.0)).toInt().coerceIn(0, 255)
        }
        return android.os.VibrationEffect.createWaveform(timings, amplitudes, -1)
    }

    private fun beatStyles(): List<Pair<String, String>> {
        val options = availableStyles().toMutableList()
        options.add("Triple" to "triple_tap")
        options.add("Thud 2 (Dynamic)" to "thud2")
        return options
    }

    private fun sectionInline(target: LinearLayout, text: String) {
        target.addView(TextView(this).apply {
            this.text = text; textSize = 14f; setTextColor(accent)
            typeface = Typeface.DEFAULT_BOLD; setPadding(0, dp(14), 0, dp(5))
        })
    }

    private fun addPatternSpinner(target: LinearLayout, label: String, options: List<Pair<String, String>>, current: String, key: String) {
        addInlineText(target, label)
        val spinner = Spinner(this)
        spinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, options.map { it.first })
        spinner.setSelection(options.indexOfFirst { it.second == current }.coerceAtLeast(0))
        spinner.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {}
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) {
                prefs.edit().putString(key, options[position].second).apply()
            }
        }
        target.addView(spinner)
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
        json.put("global_intensity", prefs.getInt(BassCaptureService.KEY_INTENSITY, 65))
        json.put("capture_media", prefs.getBoolean("capture_media", true))
        json.put("capture_game", prefs.getBoolean("capture_game", true))
        val bands = JSONArray()
        BassSettings.profiles.forEach { b ->
            bands.put(JSONObject().apply {
                put("id", b.id); put("enabled", BassSettings.enabled(prefs, b.id))
                put("low_hz", BassSettings.low(prefs, b)); put("high_hz", BassSettings.high(prefs, b))
                put("gain", BassSettings.gain(prefs, b.id)); put("threshold", BassSettings.threshold(prefs, b.id))
                put("beat_sensitivity", BassSettings.beatSensitivity(prefs, b.id))
                put("curve", BassSettings.curve(prefs, b.id))
                put("beat_enabled", BassSettings.beatEnabled(prefs, b.id))
                put("beat_style", BassSettings.beatStyle(prefs, b))
                put("beat_intensity", BassSettings.beatIntensity(prefs, b.id))
                put("thud2_sustain_ms", BassSettings.thud2Sustain(prefs, b.id))
                put("beat_duration_ms", BassSettings.beatDuration(prefs, b.id))
                put("cooldown_ms", BassSettings.cooldown(prefs, b.id))
                put("sustain_enabled", BassSettings.sustainEnabled(prefs, b.id))
                put("sustain_threshold", BassSettings.sustainThreshold(prefs, b.id))
                put("sustain_intensity", BassSettings.sustainIntensity(prefs, b.id))
                put("sustain_style", BassSettings.sustainStyle(prefs, b.id))
                put("sustain_hold_ms", BassSettings.sustainHold(prefs, b.id))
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
