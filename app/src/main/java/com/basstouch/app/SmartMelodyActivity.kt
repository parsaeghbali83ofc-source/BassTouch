package com.basstouch.app

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView

class SmartMelodyActivity : Activity() {
    private val bg = Color.rgb(12, 14, 20)
    private val panel = Color.rgb(25, 29, 39)
    private val accent = Color.rgb(64, 210, 170)
    private val muted = Color.rgb(155, 163, 178)
    private lateinit var titleInput: EditText
    private lateinit var artistInput: EditText
    private lateinit var trackLabel: TextView
    private lateinit var analysisLabel: TextView
    private lateinit var generateButton: Button
    private val requestCapture = 7710
    private val requestAudio = 7711
    private val uiHandler = Handler(Looper.getMainLooper())
    private val refreshTask = object : Runnable {
        override fun run() {
            refreshTrack()
            refreshAnalysis()
            refreshPatternReports()
            val key = BassSettings.prefs(this@SmartMelodyActivity).getString("melody_current_key", "").orEmpty()
            if (key != renderedPatternKey) refreshPatterns()
            uiHandler.postDelayed(this, 1000L)
        }
    }
    private lateinit var list: LinearLayout
    private val patternReportViews = mutableMapOf<String, TextView>()
    private var renderedPatternKey = ""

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
            text = "BASSTOUCH  /  SMART MELODY"
            textSize = 12f
            letterSpacing = .13f
            setTextColor(accent)
            typeface = Typeface.DEFAULT_BOLD
        })
        root.addView(TextView(this).apply {
            text = "Melody Studio"
            textSize = 27f
            setTextColor(Color.WHITE)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setPadding(0, dp(5), 0, dp(5))
        })
        root.addView(TextView(this).apply {
            text = "به‌جای تقلید تک‌تک ضرب‌ها، یک الگوی لمسی پیوسته از انرژی، ضرب‌ها، بیس، صداهای زیر و سکوت‌ها ساخته می‌شود."
            textSize = 12f
            setTextColor(muted)
            setPadding(0, 0, 0, dp(16))
        })

        val prefs = BassSettings.prefs(this)
        root.addView(Button(this).apply {
            text = "تنظیم کانال‌های صوتی اسمارت"
            setOnClickListener { showChannelSelection() }
        }, params(bottom = 8))
        root.addView(Button(this).apply {
            text = "اتصال به موسیقی و شروع تحلیل"
            setOnClickListener { connectAndAnalyze() }
        }, params(bottom = 8))
        val metaButton = Button(this).apply {
            text = "تشخیص خودکار نام آهنگ (اختیاری)"
            setOnClickListener { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
        }
        root.addView(metaButton, params(bottom = 8))
        trackLabel = TextView(this).apply {
            text = "آهنگ فعلی: در انتظار دریافت اطلاعات رسانه"
            textSize = 14f
            setTextColor(accent)
            setPadding(0, dp(8), 0, dp(8))
        }
        root.addView(trackLabel)
        analysisLabel = TextView(this).apply { text = "تحلیل: هنوز صدایی دریافت نشده"; textSize = 12f; setTextColor(muted); setPadding(0, 0, 0, dp(12)) }
        root.addView(analysisLabel)
        titleInput = EditText(this).apply {
            hint = "نام آهنگ (در صورت تشخیص‌ندادن خودکار)"
            setText(prefs.getString("melody_manual_title", ""))
            setTextColor(Color.WHITE)
            setHintTextColor(muted)
            setSingleLine(true)
            background = rounded(panel, 12)
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        root.addView(titleInput, params(bottom = 8))
        artistInput = EditText(this).apply {
            hint = "نام هنرمند (اختیاری)"
            setText(prefs.getString("melody_manual_artist", ""))
            setTextColor(Color.WHITE)
            setHintTextColor(muted)
            setSingleLine(true)
            background = rounded(panel, 12)
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        root.addView(artistInput, params(bottom = 12))
        root.addView(Button(this).apply {
            text = "ذخیره نام آهنگ"
            setOnClickListener {
                prefs.edit().putString("melody_manual_title", titleInput.text.toString().trim())
                    .putString("melody_manual_artist", artistInput.text.toString().trim()).apply()
                refreshTrack()
            }
        }, params(bottom = 14))

        val adaptLabel = TextView(this).apply {
            text = "تطبیق با انرژی موسیقی: ${prefs.getInt("melody_adaptation", 60)}%"
            textSize = 13f
            setTextColor(Color.WHITE)
        }
        root.addView(adaptLabel)
        root.addView(Switch(this).apply {
            text = "خودترمیمی فعال ضرب‌های فرعی"
            textSize = 13f
            setTextColor(Color.WHITE)
            isChecked = prefs.getBoolean("melody_self_healing_enabled", true)
            setOnCheckedChangeListener { _, checked ->
                prefs.edit().putBoolean("melody_self_healing_enabled", checked).apply()
            }
        }, params(bottom = 10))
        root.addView(TextView(this).apply {
            text = "ضرب‌های اصلی لنگر می‌مانند؛ خودترمیمی با مداخله قوی‌تر، زمان‌بندی اکسنت‌ها و بافت‌های فرعی را پیوسته اصلاح می‌کند."
            textSize = 11f
            setTextColor(muted)
            setPadding(0, 0, 0, dp(8))
        })
        root.addView(SeekBar(this).apply {
            max = 100
            progress = prefs.getInt("melody_adaptation", 60).coerceIn(0, 100)
            progressTintList = android.content.res.ColorStateList.valueOf(accent)
            thumbTintList = android.content.res.ColorStateList.valueOf(accent)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, value: Int, fromUser: Boolean) {
                    adaptLabel.text = "تطبیق با انرژی موسیقی: $value%"
                    if (fromUser) prefs.edit().putInt("melody_adaptation", value).apply()
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        }, params(bottom = 12))

        generateButton = Button(this).apply {
            text = "تولید ۳ برداشت"
            setOnClickListener {
                prefs.edit().putString("melody_manual_title", titleInput.text.toString().trim())
                    .putString("melody_manual_artist", artistInput.text.toString().trim()).apply()
                MelodyEngine.persistSession(this@SmartMelodyActivity)
                val frames = MelodyEngine.analysisFrameCount(this@SmartMelodyActivity)
                val count = MelodyEngine.generateCandidates(this@SmartMelodyActivity)
                android.widget.Toast.makeText(this@SmartMelodyActivity,
                    if (count > 0) "سه برداشت ساخته شد" else "فریم‌ها ثبت شده‌اند، اما رویداد صوتی قابل استخراج نیست. ${MelodyEngine.generationDiagnostics(this@SmartMelodyActivity)}",
                    android.widget.Toast.LENGTH_LONG).show()
                refreshPatterns()
                refreshAnalysis()
            }
        }
        root.addView(generateButton, params(bottom = 8))
        root.addView(TextView(this).apply {
            text = "نسخه تأییدشده، مبنای ساخت دو برداشت قوی‌تر و ملایم‌تر می‌شود. داده‌های تحلیل و کتابخانه ملودی جداگانه و فقط روی گوشی ذخیره می‌شوند."
            textSize = 11f
            setTextColor(muted)
            setPadding(0, dp(4), 0, dp(14))
        })
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(list)
        setContentView(scroll)
    }

    override fun onResume() {
        super.onResume()
        refreshTrack()
        refreshPatterns()
        uiHandler.removeCallbacks(refreshTask)
        uiHandler.post(refreshTask)
    }

    override fun onPause() {
        uiHandler.removeCallbacks(refreshTask)
        super.onPause()
    }

    private fun showChannelSelection() {
        val names = arrayOf("Sub-bass", "Bass", "Low-mid", "High-mid", "High")
        val selected = BooleanArray(5) { (MelodyEngine.channelMask(this) and (1 shl it)) != 0 }
        AlertDialog.Builder(this)
            .setTitle("کانال‌های ورودی Smart Melody")
            .setMessage("اسمارت فقط کانال‌های انتخاب‌شده را برای ساخت ملودی تحلیل می‌کند. می‌توانی چند کانال یا حتی همه را فعال کنی.")
            .setMultiChoiceItems(names, selected) { _, which, isChecked ->
                selected[which] = isChecked
            }
            .setPositiveButton("ذخیره") { _, _ ->
                var mask = 0
                selected.forEachIndexed { index, enabled ->
                    if (enabled) mask = mask or (1 shl index)
                }
                MelodyEngine.setChannelMask(this, mask)
                refreshAnalysis()
                android.widget.Toast.makeText(
                    this,
                    if (mask == 0) "همه کانال‌ها خاموش‌اند؛ برای ساخت ملودی حداقل یک کانال را روشن کن."
                    else "کانال‌های ورودی اسمارت ذخیره شدند.",
                    android.widget.Toast.LENGTH_SHORT
                ).show()
            }
            .setNegativeButton("انصراف", null)
            .show()
    }

    private fun connectAndAnalyze() {
        val prefs = BassSettings.prefs(this)
        prefs.edit().putString("operation_mode", "smart_melody").putBoolean(BassCaptureService.KEY_HAPTIC, true).apply()
        val previousKey = prefs.getString("melody_current_key", "").orEmpty()
        if (previousKey.isNotBlank()) MelodyEngine.clearSelection(this, previousKey)
        if (BassCaptureService.isCapturing) {
            analysisLabel.text = "به دریافت صوت فعال متصل شدی؛ موسیقی را پخش کن."
            refreshAnalysis()
            return
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), requestAudio)
            return
        }
        requestCapturePermission()
    }

    private fun requestCapturePermission() {
        val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        @Suppress("DEPRECATION")
        startActivityForResult(manager.createScreenCaptureIntent(), requestCapture)
    }

    @Deprecated("MediaProjection consent callback")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == requestCapture && resultCode == RESULT_OK && data != null) {
            val serviceIntent = Intent(this, BassCaptureService::class.java).apply {
                action = BassCaptureService.ACTION_START
                putExtra(BassCaptureService.EXTRA_RESULT_CODE, resultCode)
                putExtra(BassCaptureService.EXTRA_RESULT_DATA, data)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(serviceIntent) else startService(serviceIntent)
            analysisLabel.text = "اتصال برقرار شد؛ حالا موسیقی را پخش کن."
        } else if (requestCode == requestCapture) {
            analysisLabel.text = "مجوز دریافت صدای موسیقی داده نشد."
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == requestAudio && grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) requestCapturePermission()
        else if (requestCode == requestAudio) analysisLabel.text = "برای دریافت صدای موسیقی، مجوز ضبط صدا لازم است."
    }

    private fun refreshAnalysis() {
        val frames = MelodyEngine.analysisFrameCount(this)
        val active = MelodyEngine.analysisActiveFrameCount(this)
        val captureState = if (BassCaptureService.isCapturing) "دریافت متصل" else "دریافت قطع است"
        analysisLabel.text = "$captureState • کل فریم‌ها: $frames • فریم‌های دارای سیگنال: $active\n${MelodyEngine.latestBandSummary(this)}"
        // Keep generation available once frames exist so a failed signal detector
        // can still report diagnostics instead of leaving the only test action greyed out.
        generateButton.isEnabled = frames >= 5
        generateButton.alpha = if (generateButton.isEnabled) 1f else 0.55f
    }

    private fun refreshTrack() {
        val prefs = BassSettings.prefs(this)
        val media = MelodyEngine.currentMedia(this)
        val title = media.first.ifBlank { prefs.getString("melody_manual_title", "").orEmpty() }
        val artist = media.second.ifBlank { prefs.getString("melody_manual_artist", "").orEmpty() }
        trackLabel.text = "آهنگ فعلی: " + (title.ifBlank { "در انتظار دریافت اطلاعات رسانه" }) +
            if (artist.isNotBlank()) " — $artist" else ""
        if (media.first.isNotBlank() && !titleInput.hasFocus()) titleInput.setText(media.first)
        if (media.second.isNotBlank() && !artistInput.hasFocus()) artistInput.setText(media.second)
    }

    private fun refreshPatterns() {
        if (!::list.isInitialized) return
        list.removeAllViews()
        val key = BassSettings.prefs(this).getString("melody_current_key", "").orEmpty()
        renderedPatternKey = key
        if (key.isBlank()) {
            list.addView(TextView(this).apply { text = "پس از شروع تحلیل زنده، برداشت‌ها اینجا نمایش داده می‌شوند."; setTextColor(muted) })
            return
        }
        val patterns = MelodyEngine.patterns(this, key)
        if (patterns.isEmpty()) {
            list.addView(TextView(this).apply { text = "هنوز ملودی ذخیره‌شده‌ای برای این آهنگ وجود ندارد."; setTextColor(muted) })
            return
        }
        patternReportViews.clear()
        patterns.forEach { pattern ->
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(14), dp(13), dp(14), dp(13))
                background = rounded(panel, 15)
            }
            card.addView(TextView(this).apply {
                text = "${pattern.name}  •  نسل ${pattern.generation}" + if (pattern.selected) "  ✓ انتخاب‌شده برای پخش" else if (pattern.approved) "  ✓ تأییدشده" else ""
                textSize = 16f
                setTextColor(if (pattern.approved) accent else Color.WHITE)
                typeface = Typeface.DEFAULT_BOLD
            })
            card.addView(TextView(this).apply {
                text = "${pattern.events.size} رویداد لمسی" + (pattern.parentId?.let { "  •  مشتق از نسخه قبلی" } ?: "  •  برداشت اولیه")
                textSize = 11f
                setTextColor(muted)
                setPadding(0, dp(4), 0, dp(5))
            })
            val reportView = TextView(this).apply {
                textSize = 11f
                setTextColor(Color.rgb(185, 198, 214))
                setPadding(0, 0, 0, dp(10))
            }
            patternReportViews[pattern.id] = reportView
            card.addView(reportView)
            reportView.text = formatSelfHealingReport(pattern.id)
            val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            actions.addView(Button(this@SmartMelodyActivity).apply {
                text = "انتخاب و اجرای همگام"
                setOnClickListener {
                    MelodyEngine.selectPattern(this@SmartMelodyActivity, key, pattern.id)
                    android.widget.Toast.makeText(
                        this@SmartMelodyActivity,
                        "الگو انتخاب شد؛ با پخش آهنگ، اجرای همگام شروع می‌شود.",
                        android.widget.Toast.LENGTH_SHORT
                    ).show()
                    refreshPatterns()
                }
            }, LinearLayout.LayoutParams(0, dp(44), 1f))
            actions.addView(Button(this@SmartMelodyActivity).apply {
                text = if (pattern.approved) "تأیید شد" else "تأیید + تکامل"
                isEnabled = !pattern.approved
                setOnClickListener {
                    val count = MelodyEngine.approveAndEvolve(this@SmartMelodyActivity, key, pattern.id)
                    android.widget.Toast.makeText(this@SmartMelodyActivity, "دو برداشت تازه ساخته شد", android.widget.Toast.LENGTH_SHORT).show()
                    refreshPatterns()
                }
            }, LinearLayout.LayoutParams(0, dp(44), 1f))
            actions.addView(Button(this@SmartMelodyActivity).apply {
                text = "حذف"
                setOnClickListener { MelodyEngine.deletePattern(this@SmartMelodyActivity, key, pattern.id); refreshPatterns() }
            }, LinearLayout.LayoutParams(0, dp(44), 1f))
            card.addView(actions)
            card.addView(Button(this@SmartMelodyActivity).apply {
                text = "توقف پخش"
                setOnClickListener { MelodyEngine.stopPlayback(this@SmartMelodyActivity) }
            }, params(top = 5))
            list.addView(card, params(bottom = 9))
        }
    }

    private fun refreshPatternReports() {
        if (patternReportViews.isEmpty()) return
        patternReportViews.forEach { (id, view) -> view.text = formatSelfHealingReport(id) }
    }

    private fun formatSelfHealingReport(patternId: String): String {
        val report = MelodyEngine.selfHealingReport(this, patternId)
        val accuracy = report.accuracyPercent?.let { "$it%" } ?: "هنوز داده کافی نیست"
        val correctionText = if (report.corrections == 0) "هنوز اصلاحی ثبت نشده" else
            "${report.corrections} اصلاح • مجموع جابه‌جایی ${report.correctionTotalMs}ms • بیشینه ${report.maxAdjustmentMs}ms"
        return "دقت تقریبی هم‌زمانی: $accuracy  •  نمونه: ${report.samples}\n$correctionText"
    }

    private fun rounded(color: Int, radius: Int) = GradientDrawable().apply { setColor(color); cornerRadius = dp(radius).toFloat() }
    private fun params(bottom: Int = 0, top: Int = 0) = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(bottom); topMargin = dp(top) }
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
}
