package com.basstouch.app

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView

class VisualizerActivity : Activity() {
    private val bg = Color.rgb(12, 14, 20)
    private val panel = Color.rgb(25, 29, 39)
    private val accent = Color.rgb(64, 210, 170)
    private val muted = Color.rgb(155, 163, 178)
    private val green = Color.rgb(53, 212, 154)
    private val silent = Color.rgb(115, 124, 140)
    private val mergedColor = Color.rgb(245, 184, 75)
    private val distortionColor = Color.rgb(255, 92, 130)
    private val graphs = mutableMapOf<String, BandGraphView>()
    private lateinit var overall: TextView
    private lateinit var output: TextView
    private lateinit var melodyOutputGraph: MelodyOutputGraphView
    private lateinit var melodyOutputSummary: TextView
    private var receiverRegistered = false

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == MelodyEngine.ACTION_MELODY_HAPTIC) {
                val kind = intent.getStringExtra(MelodyEngine.EXTRA_MELODY_KIND).orEmpty()
                val duration = intent.getLongExtra(MelodyEngine.EXTRA_MELODY_DURATION, 0L)
                val strength = intent.getIntExtra(MelodyEngine.EXTRA_MELODY_STRENGTH, 0)
                melodyOutputGraph.push(kind, duration, strength)
                melodyOutputSummary.text = "خروجی آخر: ${kindLabel(kind)} • ${duration}ms • شدت ${strength}%"
                return
            }
            val levels = intent?.getIntArrayExtra(BassCaptureService.EXTRA_BANDS) ?: return
            val states = intent.getIntArrayExtra(BassCaptureService.EXTRA_HAPTIC_STATE) ?: IntArray(levels.size)
            val durations = intent.getLongArrayExtra(BassCaptureService.EXTRA_HAPTIC_DURATION) ?: LongArray(levels.size)
            val frameMs = intent.getLongExtra(BassCaptureService.EXTRA_FRAME_DURATION, 93L).coerceAtLeast(1L)
            val merged = intent.getIntExtra(BassCaptureService.EXTRA_MERGED_COUNT, 0)
            overall.text = "${levels.maxOrNull() ?: 0}%"
            var played = 0
            var mutedCount = 0
            BassSettings.profiles.forEachIndexed { index, band ->
                val state = states.getOrNull(index) ?: 0
                graphs[band.id]?.push(
                    levels.getOrNull(index) ?: 0,
                    state,
                    durations.getOrNull(index) ?: 0L,
                    frameMs
                )
                if (state == 1 || state == 2 || state == 4 || state == 6 || state == 7) played++
                if (state == 3 || state == 5) mutedCount++
            }
            output.text = when {
                merged > 1 -> "MERGED THUD 2  •  $merged BANDS"
                played > 0 && mutedCount > 0 -> "$played PLAYING  •  $mutedCount SILENCED"
                played > 0 -> "$played ACTIVE OUTPUT(S)"
                mutedCount > 0 -> "$mutedCount DETECTED  •  SILENCED"
                else -> "OUTPUT IDLE"
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = bg
        window.navigationBarColor = bg
        buildScreen()
    }

    private fun buildScreen() {
        val scroll = ScrollView(this).apply { setBackgroundColor(bg) }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(22), dp(18), dp(30))
            setBackgroundColor(bg)
        }
        scroll.addView(root)
        root.addView(TextView(this).apply {
            text = "BASSTOUCH  /  EQUALIZER"
            textSize = 12f
            letterSpacing = 0.14f
            setTextColor(accent)
            typeface = Typeface.DEFAULT_BOLD
        })
        root.addView(TextView(this).apply {
            text = "Live frequency map"
            textSize = 26f
            setTextColor(Color.WHITE)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setPadding(0, dp(5), 0, dp(2))
        })
        root.addView(TextView(this).apply {
            text = "نمودار بالا انرژی فرکانس را نشان می‌دهد؛ نوار پایین، زمان و طول واقعی خروجی ویبره را ثبت می‌کند."
            textSize = 12f
            setTextColor(muted)
            setPadding(0, 0, 0, dp(14))
        })

        val summary = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(16), dp(14), dp(16), dp(14))
            background = rounded(panel, 18)
        }
        summary.addView(TextView(this).apply {
            text = "OVERALL ENERGY"
            textSize = 11f
            setTextColor(muted)
        })
        overall = TextView(this).apply {
            text = "--%"
            textSize = 40f
            setTextColor(accent)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, dp(2), 0, dp(3))
        }
        summary.addView(overall)
        output = TextView(this).apply {
            text = "WAITING FOR AUDIO"
            textSize = 11f
            setTextColor(muted)
            typeface = Typeface.DEFAULT_BOLD
        }
        summary.addView(output)
        root.addView(summary, margin(bottom = 10))

        val melodyCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = rounded(panel, 15)
        }
        melodyCard.addView(TextView(this).apply {
            text = "SMART MELODY OUTPUT"
            textSize = 12f
            setTextColor(Color.WHITE)
            typeface = Typeface.DEFAULT_BOLD
        })
        melodyOutputGraph = MelodyOutputGraphView(this)
        melodyCard.addView(melodyOutputGraph, LinearLayout.LayoutParams(-1, dp(72)))
        melodyOutputSummary = TextView(this).apply {
            text = "در انتظار ویبره‌های Smart Melody"
            textSize = 11f
            setTextColor(muted)
            setPadding(0, dp(4), 0, 0)
        }
        melodyCard.addView(melodyOutputSummary)
        melodyCard.addView(TextView(this).apply {
            text = "سبز: بیس اصلی  •  آبی: بیس کشیده  •  کهربایی: اکسنت  •  بنفش: بافت فرعی"
            textSize = 10f
            setTextColor(muted)
            setPadding(0, dp(5), 0, 0)
        })
        root.addView(melodyCard, margin(bottom = 14))

        BassSettings.profiles.forEachIndexed { index, band ->
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(14), dp(12), dp(14), dp(12))
                background = rounded(panel, 15)
            }
            val header = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            header.addView(TextView(this).apply {
                text = band.title.uppercase()
                textSize = 13f
                setTextColor(Color.WHITE)
                typeface = Typeface.DEFAULT_BOLD
            }, LinearLayout.LayoutParams(0, -2, 1f))
            header.addView(TextView(this).apply {
                val p = BassSettings.prefs(this@VisualizerActivity)
                text = "${BassSettings.low(p, band)}–${BassSettings.high(p, band)} Hz"
                textSize = 11f
                setTextColor(muted)
            })
            card.addView(header)

            val graph = BandGraphView(this, listOf(
                Color.rgb(64, 210, 170), Color.rgb(90, 174, 245),
                Color.rgb(190, 145, 255), Color.rgb(245, 184, 75),
                Color.rgb(245, 115, 145)
            )[index], green, silent, mergedColor, distortionColor)
            graphs[band.id] = graph
            card.addView(graph, LinearLayout.LayoutParams(-1, dp(94)))

            val toggles = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(2), 0, 0)
            }
            val beatToggle = Switch(this).apply {
                text = "BEAT"
                textSize = 11f
                setTextColor(Color.WHITE)
                isChecked = BassSettings.beatEnabled(BassSettings.prefs(this@VisualizerActivity), band.id)
                setOnCheckedChangeListener { _, checked ->
                    BassSettings.prefs(this@VisualizerActivity).edit()
                        .putBoolean("band_${band.id}_beat_enabled", checked).apply()
                }
            }
            val sustainToggle = Switch(this).apply {
                text = "SUSTAIN"
                textSize = 11f
                setTextColor(Color.WHITE)
                isChecked = BassSettings.sustainEnabled(BassSettings.prefs(this@VisualizerActivity), band.id)
                setOnCheckedChangeListener { _, checked ->
                    BassSettings.prefs(this@VisualizerActivity).edit()
                        .putBoolean("band_${band.id}_sustain_enabled", checked).apply()
                }
            }
            toggles.addView(beatToggle, LinearLayout.LayoutParams(0, dp(44), 1f))
            toggles.addView(sustainToggle, LinearLayout.LayoutParams(0, dp(44), 1f))
            card.addView(toggles)

            val tailLabel = TextView(this).apply {
                textSize = 11f
                setTextColor(muted)
                setPadding(0, dp(1), 0, 0)
            }
            val tail = SeekBar(this).apply {
                max = 300
                progress = BassSettings.thud2Sustain(BassSettings.prefs(this@VisualizerActivity), band.id)
                progressTintList = android.content.res.ColorStateList.valueOf(accent)
                thumbTintList = android.content.res.ColorStateList.valueOf(accent)
                fun updateLabel(value: Int) { tailLabel.text = "THUD 2 TAIL  •  ${value} ms" }
                updateLabel(progress)
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(sb: SeekBar?, value: Int, fromUser: Boolean) {
                        updateLabel(value)
                        if (fromUser) BassSettings.prefs(this@VisualizerActivity).edit()
                            .putInt("band_${band.id}_thud2_sustain_ms", value).apply()
                    }
                    override fun onStartTrackingTouch(sb: SeekBar?) {}
                    override fun onStopTrackingTouch(sb: SeekBar?) {}
                })
            }
            card.addView(tailLabel)
            card.addView(tail)
            root.addView(card, margin(bottom = 10))
        }

        root.addView(TextView(this).apply {
            text = "GREEN = PLAYED   AMBER = MERGED   GREY = DETECTED / SILENCED\nEach bar uses the same shape; its length represents vibration duration."
            textSize = 10f
            setTextColor(muted)
            setPadding(dp(2), dp(6), dp(2), 0)
        })
        setContentView(scroll)
    }

    override fun onResume() {
        super.onResume()
        if (!receiverRegistered) {
            val filter = IntentFilter(BassCaptureService.ACTION_LEVEL).apply {
                addAction(MelodyEngine.ACTION_MELODY_HAPTIC)
            }
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(receiver, filter, RECEIVER_NOT_EXPORTED)
            else {
                @Suppress("DEPRECATION")
                registerReceiver(receiver, filter)
            }
            receiverRegistered = true
        }
    }

    override fun onPause() {
        if (receiverRegistered) {
            unregisterReceiver(receiver)
            receiverRegistered = false
        }
        super.onPause()
    }

    private fun kindLabel(kind: String): String = when (kind) {
        "bass" -> "ضرب اصلی بیس"
        "bass_sustain" -> "بیس کشیده"
        "accent" -> "اکسنت"
        "texture" -> "بافت فرعی"
        else -> kind.ifBlank { "ویبره" }
    }

    private fun rounded(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
    }

    private fun margin(top: Int = 0, bottom: Int = 0) = LinearLayout.LayoutParams(-1, -2).apply {
        topMargin = dp(top)
        bottomMargin = dp(bottom)
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
}

private class BandGraphView(
    context: Context,
    private val traceColor: Int,
    private val playedColor: Int,
    private val silentColor: Int,
    private val mergedColor: Int,
    private val distortionColor: Int
) : View(context) {
    private data class HapticMark(
        var ageFrames: Int,
        var durationMs: Long,
        val played: Boolean,
        val merged: Boolean = false,
        var ongoing: Boolean = false
    )

    private val values = IntArray(72)
    private val marks = mutableListOf<HapticMark>()
    private var activeContinuous: HapticMark? = null
    private var lastFrameMs = 93L
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = traceColor
        strokeWidth = 3.2f
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = traceColor
        alpha = 30
        style = Paint.Style.FILL
    }
    private val grid = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(54, 61, 76)
        strokeWidth = 1f
    }
    private val playedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = playedColor; style = Paint.Style.FILL }
    private val silentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = silentColor; style = Paint.Style.FILL }
    private val mergedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = mergedColor; style = Paint.Style.FILL }
    private val distortionPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = distortionColor; style = Paint.Style.FILL }

    fun push(level: Int, state: Int, durationMs: Long, frameMs: Long) {
        lastFrameMs = frameMs.coerceAtLeast(1L)
        System.arraycopy(values, 1, values, 0, values.size - 1)
        values[values.lastIndex] = level.coerceIn(0, 100)
        marks.forEach { it.ageFrames++ }
        marks.removeAll { !it.ongoing && it.ageFrames > values.size }

        when (state) {
            1, 2, 3, 6, 7 -> {
                activeContinuous?.ongoing = false
                activeContinuous = null
                val isPlayed = state == 1 || state == 2 || state == 6 || state == 7
                marks.add(HapticMark(0, durationMs.coerceAtLeast(frameMs), isPlayed, state == 6 || state == 7))
            }
            4, 5 -> {
                val isPlayed = state == 4
                if (activeContinuous == null || activeContinuous?.played != isPlayed) {
                    activeContinuous?.ongoing = false
                    activeContinuous = HapticMark(0, frameMs, isPlayed, false, true)
                    marks.add(activeContinuous!!)
                } else {
                    activeContinuous?.durationMs = (activeContinuous?.durationMs ?: 0L) + frameMs
                    activeContinuous?.ageFrames = 0
                }
            }
            else -> {
                activeContinuous?.ongoing = false
                activeContinuous = null
            }
        }
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val left = 2f
        val right = width - 2f
        val top = dp(5).toFloat()
        val waveBottom = height - dp(27).toFloat()
        for (i in 1..3) {
            val y = top + (waveBottom - top) * i / 4f
            canvas.drawLine(left, y, right, y, grid)
        }
        val path = Path()
        val step = (right - left) / (values.size - 1)
        values.forEachIndexed { index, value ->
            val x = left + index * step
            val y = waveBottom - (value / 100f) * (waveBottom - top)
            if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        canvas.drawPath(path, line)
        val area = Path(path)
        area.lineTo(right, waveBottom)
        area.lineTo(left, waveBottom)
        area.close()
        canvas.drawPath(area, fill)

        val laneTop = height - dp(19).toFloat()
        val laneBottom = height - dp(8).toFloat()
        canvas.drawLine(left, laneTop - dp(3), right, laneTop - dp(3), grid)
        marks.forEach { mark ->
            val xRight = if (mark.ongoing) right else right - mark.ageFrames * step
            val barWidth = (mark.durationMs.toFloat() / lastFrameMs.toFloat() * step).coerceAtLeast(dp(3).toFloat())
            val xLeft = (xRight - barWidth).coerceAtLeast(left)
            val paint = when { mark.merged && mark.durationMs <= 140L -> distortionPaint; mark.merged -> mergedPaint; mark.played -> playedPaint; else -> silentPaint }
            canvas.drawRoundRect(xLeft, laneTop, xRight.coerceAtLeast(xLeft + dp(2)), laneBottom, dp(3).toFloat(), dp(3).toFloat(), paint)
        }
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
}


private class MelodyOutputGraphView(context: Context) : View(context) {
    private data class Mark(val time: Long, val durationMs: Long, val kind: String, val strength: Int)
    private val marks = mutableListOf<Mark>()
    private val grid = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(54, 61, 76)
        strokeWidth = 1f
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(155, 163, 178)
        textSize = dp(9).toFloat()
    }
    private val paints = mapOf(
        "bass" to Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(64, 210, 170) },
        "bass_sustain" to Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(90, 174, 245) },
        "accent" to Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(245, 184, 75) },
        "texture" to Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(190, 145, 255) }
    )

    fun push(kind: String, durationMs: Long, strength: Int) {
        val now = android.os.SystemClock.elapsedRealtime()
        marks.add(Mark(now, durationMs.coerceIn(10L, 320L), kind, strength.coerceIn(0, 100)))
        marks.removeAll { now - it.time > 8000L }
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val left = dp(2).toFloat()
        val right = width - dp(2).toFloat()
        val top = dp(5).toFloat()
        val bottom = height - dp(5).toFloat()
        for (i in 1..3) {
            val x = left + (right - left) * i / 4f
            canvas.drawLine(x, top, x, bottom, grid)
        }
        canvas.drawLine(left, bottom, right, bottom, grid)
        val now = android.os.SystemClock.elapsedRealtime()
        marks.removeAll { now - it.time > 8000L }
        marks.forEach { mark ->
            val age = (now - mark.time).coerceAtLeast(0L)
            val x = right - age / 8000f * (right - left)
            val barWidth = (mark.durationMs / 8000f * (right - left)).coerceAtLeast(dp(5).toFloat())
            val barHeight = dp(8) + (bottom - top - dp(8)) * mark.strength / 100f
            val paint = paints[mark.kind] ?: paints.getValue("texture")
            canvas.drawRoundRect(
                (x - barWidth).coerceAtLeast(left), bottom - barHeight,
                x.coerceAtLeast(left + dp(2)), bottom, dp(3).toFloat(), dp(3).toFloat(), paint
            )
        }
        if (marks.isEmpty()) canvas.drawText("NO SMART MELODY OUTPUT YET", left, height / 2f, textPaint)
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
}
