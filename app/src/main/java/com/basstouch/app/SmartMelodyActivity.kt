package com.basstouch.app

import android.app.Activity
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
import android.widget.TextView

class SmartMelodyActivity : Activity() {
    private val bg = Color.rgb(12, 14, 20)
    private val panel = Color.rgb(25, 29, 39)
    private val accent = Color.rgb(64, 210, 170)
    private val muted = Color.rgb(155, 163, 178)
    private lateinit var titleInput: EditText
    private lateinit var artistInput: EditText
    private lateinit var trackLabel: TextView
    private lateinit var list: LinearLayout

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
        val metaButton = Button(this).apply {
            text = "فعال‌سازی تشخیص نام آهنگ"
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

        root.addView(Button(this).apply {
            text = "تولید ۳ برداشت از تحلیل زنده"
            setOnClickListener {
                prefs.edit().putString("melody_manual_title", titleInput.text.toString().trim())
                    .putString("melody_manual_artist", artistInput.text.toString().trim()).apply()
                val count = MelodyEngine.generateCandidates(this@SmartMelodyActivity)
                android.widget.Toast.makeText(this@SmartMelodyActivity,
                    if (count > 0) "سه برداشت ساخته شد" else "ابتدا چند ثانیه موسیقی را در حالت Smart Melody پخش کن",
                    android.widget.Toast.LENGTH_LONG).show()
                refreshPatterns()
            }
        }, params(bottom = 8))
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
    }

    private fun refreshTrack() {
        val prefs = BassSettings.prefs(this)
        val media = MelodyEngine.currentMedia(this)
        val title = media.first.ifBlank { prefs.getString("melody_manual_title", "").orEmpty() }
        val artist = media.second.ifBlank { prefs.getString("melody_manual_artist", "").orEmpty() }
        trackLabel.text = "آهنگ فعلی: " + (title.ifBlank { "در انتظار دریافت اطلاعات رسانه" }) +
            if (artist.isNotBlank()) " — $artist" else ""
        if (media.first.isNotBlank()) titleInput.setText(media.first)
        if (media.second.isNotBlank()) artistInput.setText(media.second)
    }

    private fun refreshPatterns() {
        if (!::list.isInitialized) return
        list.removeAllViews()
        val key = BassSettings.prefs(this).getString("melody_current_key", "").orEmpty()
        if (key.isBlank()) {
            list.addView(TextView(this).apply { text = "پس از شروع تحلیل زنده، برداشت‌ها اینجا نمایش داده می‌شوند."; setTextColor(muted) })
            return
        }
        val patterns = MelodyEngine.patterns(this, key)
        if (patterns.isEmpty()) {
            list.addView(TextView(this).apply { text = "هنوز ملودی ذخیره‌شده‌ای برای این آهنگ وجود ندارد."; setTextColor(muted) })
            return
        }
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
                setPadding(0, dp(4), 0, dp(8))
            })
            val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            actions.addView(Button(this@SmartMelodyActivity).apply {
                text = "پیش‌نمایش"
                setOnClickListener { MelodyEngine.preview(this@SmartMelodyActivity, pattern) }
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
                text = if (pattern.selected) "برای پخش انتخاب شده" else "انتخاب این ملودی برای پخش"
                isEnabled = !pattern.selected
                setOnClickListener {
                    MelodyEngine.selectPattern(this@SmartMelodyActivity, key, pattern.id)
                    refreshPatterns()
                }
            }, params(top = 5))
            list.addView(card, params(bottom = 9))
        }
    }

    private fun rounded(color: Int, radius: Int) = GradientDrawable().apply { setColor(color); cornerRadius = dp(radius).toFloat() }
    private fun params(bottom: Int = 0, top: Int = 0) = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(bottom); topMargin = dp(top) }
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
}
