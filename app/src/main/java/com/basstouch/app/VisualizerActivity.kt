package com.basstouch.app

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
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
import android.widget.TextView
import android.content.Intent

class VisualizerActivity : Activity() {
    private val bg = Color.rgb(12, 14, 20)
    private val panel = Color.rgb(25, 29, 39)
    private val accent = Color.rgb(64, 210, 170)
    private val muted = Color.rgb(155, 163, 178)
    private val green = Color.rgb(53, 212, 154)
    private val amber = Color.rgb(245, 184, 75)
    private val inactive = Color.rgb(135, 143, 157)
    private val traces = mutableMapOf<String, FrequencyTraceView>()
    private val markers = mutableMapOf<String, TextView>()
    private lateinit var overall: TextView
    private lateinit var output: TextView
    private var receiverRegistered = false

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val levels = intent?.getIntArrayExtra(BassCaptureService.EXTRA_BANDS) ?: return
            val states = intent.getIntArrayExtra(BassCaptureService.EXTRA_HAPTIC_STATE) ?: IntArray(levels.size)
            val merged = intent.getIntExtra(BassCaptureService.EXTRA_MERGED_COUNT, 0)
            overall.text = "${levels.maxOrNull() ?: 0}%"
            var activeBeats = 0
            var sustainCount = 0
            BassSettings.profiles.forEachIndexed { index, band ->
                val level = levels.getOrNull(index) ?: 0
                val state = states.getOrNull(index) ?: 0
                traces[band.id]?.push(level)
                val marker = markers[band.id] ?: return@forEachIndexed
                when (state) {
                    1 -> { marker.text = "BEAT  •  PLAYED"; marker.setTextColor(green); activeBeats++ }
                    2 -> { marker.text = "MERGED  •  PLAYED"; marker.setTextColor(green); activeBeats++ }
                    3 -> { marker.text = "DETECTED  •  NOT PLAYED"; marker.setTextColor(inactive) }
                    4 -> { marker.text = "SUSTAIN  •  ACTIVE"; marker.setTextColor(green); sustainCount++ }
                    5 -> { marker.text = "SUSTAIN  •  WAITING"; marker.setTextColor(amber); sustainCount++ }
                    else -> { marker.text = "IDLE"; marker.setTextColor(muted) }
                }
            }
            output.text = when {
                merged > 1 && activeBeats > 1 -> "DYNAMIC THUD 2  •  $activeBeats HITS"
                activeBeats == 1 -> "BEAT OUTPUT  •  1 HIT"
                sustainCount > 0 -> "SUSTAIN OUTPUT  •  $sustainCount BAND(S)"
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
            text = "LIVE VISUALIZER"
            textSize = 12f
            letterSpacing = 0.16f
            setTextColor(accent)
            typeface = Typeface.DEFAULT_BOLD
        })
        root.addView(TextView(this).apply {
            text = "Frequency response"
            textSize = 27f
            setTextColor(Color.WHITE)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setPadding(0, dp(5), 0, dp(2))
        })
        root.addView(TextView(this).apply {
            text = "هر خط، سطح زنده یک باند فرکانسی را نشان می‌دهد. نشانگر زیر آن می‌گوید سیگنال واقعاً به موتور رسیده یا نه."
            textSize = 12f
            setTextColor(muted)
            setPadding(0, 0, 0, dp(16))
        })

        val summary = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(16), dp(16), dp(16), dp(16))
            background = rounded(panel, 18)
        }
        summary.addView(TextView(this).apply {
            text = "OVERALL ENERGY"
            textSize = 11f
            setTextColor(muted)
        })
        overall = TextView(this).apply {
            text = "--%"
            textSize = 42f
            setTextColor(accent)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, dp(2), 0, dp(4))
        }
        summary.addView(overall)
        output = TextView(this).apply {
            text = "WAITING FOR AUDIO"
            textSize = 11f
            setTextColor(muted)
            typeface = Typeface.DEFAULT_BOLD
        }
        summary.addView(output)
        root.addView(summary, margin(bottom = 14))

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
                val prefs = BassSettings.prefs(this@VisualizerActivity)
                text = "${BassSettings.low(prefs, band)}–${BassSettings.high(prefs, band)} Hz"
                textSize = 11f
                setTextColor(muted)
            })
            card.addView(header)
            val trace = FrequencyTraceView(this, listOf(
                Color.rgb(64, 210, 170), Color.rgb(90, 174, 245),
                Color.rgb(190, 145, 255), Color.rgb(245, 184, 75),
                Color.rgb(245, 115, 145)
            )[index])
            traces[band.id] = trace
            card.addView(trace, LinearLayout.LayoutParams(-1, dp(66)))
            val marker = TextView(this).apply {
                text = "IDLE"
                textSize = 10f
                letterSpacing = 0.08f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(muted)
                setPadding(0, dp(5), 0, 0)
            }
            markers[band.id] = marker
            card.addView(marker)
            root.addView(card, margin(bottom = 9))
        }

        val legend = TextView(this).apply {
            text = "GREEN  = played   •   GREY  = detected but not played   •   AMBER  = waiting behind Beat"
            textSize = 10f
            setTextColor(muted)
            setPadding(dp(2), dp(6), dp(2), 0)
        }
        root.addView(legend)
        setContentView(scroll)
    }

    override fun onResume() {
        super.onResume()
        if (!receiverRegistered) {
            val filter = IntentFilter(BassCaptureService.ACTION_LEVEL)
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

private class FrequencyTraceView(context: Context, private val traceColor: Int) : View(context) {
    private val values = IntArray(72)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = traceColor
        strokeWidth = 3.2f
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = traceColor
        alpha = 32
        style = Paint.Style.FILL
    }
    private val grid = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(54, 61, 76)
        strokeWidth = 1f
    }

    fun push(level: Int) {
        System.arraycopy(values, 1, values, 0, values.size - 1)
        values[values.lastIndex] = level.coerceIn(0, 100)
        postInvalidateOnAnimation()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val left = 2f
        val right = width - 2f
        val top = 7f
        val bottom = height - 7f
        for (i in 1..3) {
            val y = top + (bottom - top) * i / 4f
            canvas.drawLine(left, y, right, y, grid)
        }
        val path = Path()
        val step = (right - left) / (values.size - 1)
        values.forEachIndexed { index, value ->
            val x = left + index * step
            val y = bottom - (value / 100f) * (bottom - top)
            if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        canvas.drawPath(path, line)
        val area = Path(path)
        area.lineTo(right, bottom)
        area.lineTo(left, bottom)
        area.close()
        canvas.drawPath(area, fill)
    }
}
