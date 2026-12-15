package com.basstouch.app

import android.Manifest
import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.RadioGroup
import android.widget.RadioButton
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable

class MainActivity : Activity() {
    private val requestCapture = 4101
    private val requestAudio = 4102
    private lateinit var statusText: TextView
    private lateinit var bassText: TextView
    private lateinit var bassBar: SeekBar
    private lateinit var intensityText: TextView
    private lateinit var intensityBar: SeekBar
    private lateinit var hapticSwitch: Switch
    private var receiverRegistered = false

    private val levelReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val level = intent?.getIntExtra(BassCaptureService.EXTRA_LEVEL, 0) ?: 0
            bassText.text = "$level%"
            bassBar.progress = level
            statusText.text = "در حال تحلیل صدای خروجی"
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.rgb(12, 14, 20)
        window.navigationBarColor = Color.rgb(12, 14, 20)
        window.decorView.systemUiVisibility = 0
        buildUi()
        registerLevelReceiver()
    }

    private fun buildUi() {
        val bg = Color.rgb(12, 14, 20)
        val panel = Color.rgb(25, 29, 39)
        val accent = Color.rgb(64, 210, 170)

        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(28), dp(22), dp(24))
            setBackgroundColor(bg)
        }

        val title = TextView(this).apply {
            text = "BassTouch"
            textSize = 30f
            setTextColor(Color.WHITE)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        }
        page.addView(title)

        val subtitle = TextView(this).apply {
            text = "Feel the low end."
            textSize = 14f
            setTextColor(Color.LTGRAY)
            setPadding(0, dp(4), 0, dp(24))
        }
        page.addView(subtitle)

        val statusCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(18), dp(22), dp(18), dp(22))
            background = rounded(panel, 18)
        }
        val statusCaption = TextView(this).apply {
            text = "BASS LEVEL"
            textSize = 12f
            setTextColor(Color.LTGRAY)
        }
        bassText = TextView(this).apply {
            text = "0%"
            textSize = 48f
            setTextColor(accent)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, dp(6), 0, dp(8))
        }
        bassBar = SeekBar(this).apply {
            max = 100
            progress = 0
            isEnabled = false
            progressTintList = android.content.res.ColorStateList.valueOf(accent)
            thumbTintList = android.content.res.ColorStateList.valueOf(accent)
        }
        statusText = TextView(this).apply {
            text = "آماده اتصال به صدای موسیقی"
            textSize = 13f
            setTextColor(Color.LTGRAY)
            setPadding(0, dp(12), 0, 0)
        }
        statusCard.addView(statusCaption)
        statusCard.addView(bassText)
        statusCard.addView(bassBar, LinearLayout.LayoutParams(-1, dp(32)))
        statusCard.addView(statusText)
        page.addView(statusCard, marginParams(top = 8, bottom = 22))

        val captureButton = Button(this).apply {
            text = "شروع دریافت صدای موسیقی"
            setTextColor(Color.rgb(5, 20, 17))
            background = rounded(accent, 14)
            setOnClickListener { beginCaptureFlow() }
        }
        page.addView(captureButton, LinearLayout.LayoutParams(-1, dp(52)))

        val stopButton = Button(this).apply {
            text = "توقف"
            setOnClickListener {
                stopService(Intent(this@MainActivity, BassCaptureService::class.java))
                statusText.text = "متوقف شده"
                bassText.text = "0%"
                bassBar.progress = 0
            }
        }
        page.addView(stopButton, marginParams(top = 8, bottom = 8).also { it.height = dp(48) })

        val modeLabel = TextView(this).apply {
            text = "حالت عملکرد"
            textSize = 15f
            setTextColor(Color.WHITE)
            setPadding(0, dp(8), 0, dp(8))
        }
        page.addView(modeLabel)
        val modePrefs = getSharedPreferences(BassCaptureService.PREFS, MODE_PRIVATE)
        val modeGroup = RadioGroup(this).apply {
            orientation = RadioGroup.HORIZONTAL
            setBackgroundColor(panel)
            setPadding(dp(6), dp(6), dp(6), dp(6))
        }
        val modeIds = listOf("manual" to "دستی", "smart_beat" to "اسمارت بیت", "smart_melody" to "ملودی")
        modeIds.forEachIndexed { index, pair ->
            val radio = RadioButton(this).apply {
                id = 5200 + index
                text = pair.second
                textSize = 11f
                setTextColor(Color.WHITE)
                buttonTintList = android.content.res.ColorStateList.valueOf(accent)
                isChecked = modePrefs.getString("operation_mode", "smart_beat") == pair.first
                layoutParams = RadioGroup.LayoutParams(0, dp(46), 1f)
            }
            modeGroup.addView(radio)
        }
        modeGroup.setOnCheckedChangeListener { _, checkedId ->
            val selected = modeIds.getOrNull(checkedId - 5200)?.first ?: "smart_beat"
            modePrefs.edit().putString("operation_mode", selected).apply()
            if (selected == "smart_melody") {
                modePrefs.edit().putBoolean(BassCaptureService.KEY_HAPTIC, true).apply()
                hapticSwitch.isChecked = true
                hapticSwitch.isEnabled = false
                startActivity(Intent(this@MainActivity, SmartMelodyActivity::class.java))
                return@setOnCheckedChangeListener
            }
            hapticSwitch.isEnabled = true
            intensityBar.isEnabled = true
        }
        page.addView(modeGroup, marginParams(bottom = 8))
        val melodyButton = Button(this).apply {
            text = "Smart Melody  •  استودیو ملودی"
            setOnClickListener { startActivity(Intent(this@MainActivity, SmartMelodyActivity::class.java)) }
        }
        page.addView(melodyButton, marginParams(top = 0, bottom = 8).also { it.height = dp(48) })

        val visualizerButton = Button(this).apply {
            text = "Equalizer  •  اکولایزر"
            setOnClickListener { startActivity(Intent(this@MainActivity, VisualizerActivity::class.java)) }
        }
        page.addView(visualizerButton, marginParams(top = 0, bottom = 8).also { it.height = dp(48) })

        val smartBeatButton = Button(this).apply {
            text = "Smart Beat  •  تشخیص ریتم"
            setOnClickListener { startActivity(Intent(this@MainActivity, SmartBeatActivity::class.java)) }
        }
        page.addView(smartBeatButton, marginParams(top = 0, bottom = 8).also { it.height = dp(48) })

        val settingsButton = Button(this).apply {
            text = "تنظیمات پیشرفته"
            setOnClickListener { startActivity(Intent(this@MainActivity, SettingsActivity::class.java)) }
        }
        page.addView(settingsButton, marginParams(top = 0, bottom = 18).also { it.height = dp(48) })

        val controls = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(16))
            background = rounded(panel, 18)
        }
        hapticSwitch = Switch(this).apply {
            text = "ویبره متناسب با بیس"
            textSize = 16f
            setTextColor(Color.WHITE)
            isChecked = true
            setOnCheckedChangeListener { _, checked ->
                getSharedPreferences(BassCaptureService.PREFS, MODE_PRIVATE)
                    .edit().putBoolean(BassCaptureService.KEY_HAPTIC, checked).apply()
            }
        }
        controls.addView(hapticSwitch)

        intensityText = TextView(this).apply {
            text = "شدت ویبره: 65%"
            textSize = 14f
            setTextColor(Color.LTGRAY)
            setPadding(0, dp(18), 0, dp(4))
        }
        intensityBar = SeekBar(this).apply {
            max = 100
            progress = getSharedPreferences(BassCaptureService.PREFS, MODE_PRIVATE)
                .getInt(BassCaptureService.KEY_INTENSITY, 65)
            progressTintList = android.content.res.ColorStateList.valueOf(accent)
            thumbTintList = android.content.res.ColorStateList.valueOf(accent)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    intensityText.text = "شدت ویبره: $progress%"
                    if (fromUser) getSharedPreferences(BassCaptureService.PREFS, MODE_PRIVATE)
                        .edit().putInt(BassCaptureService.KEY_INTENSITY, progress).apply()
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onStopTrackingTouch(seekBar: SeekBar?) {}
            })
        }
        controls.addView(intensityText)
        controls.addView(intensityBar)
        page.addView(controls)

        val note = TextView(this).apply {
            text = "نکته: اپ پخش‌کننده باید اجازه دریافت صدای خروجی را بدهد. بعضی اپ‌ها یا محتوای محافظت‌شده قابل Capture نیستند."
            textSize = 12f
            setTextColor(Color.GRAY)
            setPadding(dp(2), dp(18), dp(2), 0)
        }
        page.addView(note)

        setContentView(page)
        hapticSwitch.isChecked = getSharedPreferences(BassCaptureService.PREFS, MODE_PRIVATE)
            .getBoolean(BassCaptureService.KEY_HAPTIC, true)
        hapticSwitch.isEnabled = modePrefs.getString("operation_mode", "smart_beat") != "smart_melody"
    }

    private fun beginCaptureFlow() {
        if (getSharedPreferences(BassCaptureService.PREFS, MODE_PRIVATE)
                .getString("operation_mode", "smart_beat") == "smart_melody") {
            startActivity(Intent(this, SmartMelodyActivity::class.java))
            return
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), requestAudio)
            return
        }
        requestProjectionConsent()
    }

    private fun requestProjectionConsent() {
        val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        @Suppress("DEPRECATION")
        startActivityForResult(manager.createScreenCaptureIntent(), requestCapture)
    }

    @Deprecated("Handled for compatibility with the MediaProjection consent flow")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == requestCapture && resultCode == RESULT_OK && data != null) {
            val serviceIntent = Intent(this, BassCaptureService::class.java).apply {
                action = BassCaptureService.ACTION_START
                putExtra(BassCaptureService.EXTRA_RESULT_CODE, resultCode)
                putExtra(BassCaptureService.EXTRA_RESULT_DATA, data)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(serviceIntent)
            else startService(serviceIntent)
            statusText.text = "در حال راه‌اندازی تحلیلگر..."
        } else if (requestCode == requestCapture) {
            statusText.text = "مجوز دریافت صدا لغو شد"
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<out String>, grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == requestAudio) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                requestProjectionConsent()
            } else {
                statusText.text = "مجوز میکروفون/ضبط صدا لازم است"
            }
        }
    }

    private fun registerLevelReceiver() {
        val filter = IntentFilter(BassCaptureService.ACTION_LEVEL)
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(levelReceiver, filter, RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(levelReceiver, filter)
        }
        receiverRegistered = true
    }

    override fun onDestroy() {
        if (receiverRegistered) unregisterReceiver(levelReceiver)
        super.onDestroy()
    }

    private fun rounded(color: Int, radiusDp: Int): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radiusDp).toFloat()
        }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun marginParams(top: Int = 0, bottom: Int = 0): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = dp(top)
            bottomMargin = dp(bottom)
        }
}