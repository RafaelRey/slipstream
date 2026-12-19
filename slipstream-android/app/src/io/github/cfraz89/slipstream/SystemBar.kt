package io.github.cfraz89.slipstream

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.os.BatteryManager
import android.telephony.SignalStrength
import android.telephony.TelephonyCallback
import android.telephony.TelephonyDisplayInfo
import android.telephony.TelephonyManager
import android.util.Log
import kotlin.math.roundToInt

/**
 * Back and home buttons, signal, battery and temperature, drawn into the stream below the display
 * by the [Relay] so no app can cover it. Its touches never reach the display.
 */
object SystemBar {
    private const val TAG = "SlipstreamBar"
    const val KEYCODE_BACK = 4
    /** In the display's dp, so it scales with what it sits under. */
    private const val HEIGHT_DP = 40
    private const val MIN_HEIGHT = 32
    /** Percent. */
    const val KEY_SIZE = "system_bar_size"
    val BACKGROUND = Color.rgb(0x12, 0x14, 0x18)

    /**
     * [rect] in panel pixels; contents run from its top when [vertical], else from its left.
     * [embedded] when it sits inside the system bar.
     */
    data class Bar(val rect: Rect, val vertical: Boolean, val padding: Int, val embedded: Boolean = false) {
        val thickness get() = if (vertical) rect.width() else rect.height()
    }

    /** A view split between the display, the system bar at the bottom and the taskbar; null when hidden. */
    data class Layout(val display: Rect, val bar: Bar?, val taskbar: Bar?)

    /** [scale] as for [ScreenStream.density]. */
    fun layout(context: Context, view: Rect, address: String? = UnitSettings.current(context), scale: Int? = null): Layout {
        val display = Rect(view)
        val height = thickness(context, address, scale)
        val bar = if (height == 0) null else {
            display.bottom -= height
            Bar(Rect(view.left, display.bottom, view.right, view.bottom), false, padding(context, address, scale))
        }
        val taskbar = Taskbar.place(context, display, bar, address, scale)
        return Layout(display, bar, taskbar)
    }

    /** What [bar] leaves free between the buttons and the status, sized for their widest. */
    fun middle(context: Context, bar: Bar): Rect {
        val height = contentHeight(bar.thickness, bar.padding)
        val parts = parts(context)
        val text = Paint().apply { textSize = height * 0.36f }
        val small = Paint().apply { textSize = height * 0.28f }
        val gap = height * 0.4f
        var status = height * 0.5f
        if (Part.TEMPERATURE in parts) status += text.measureText("-00°C") + gap
        if (Part.BATTERY in parts) status += text.measureText("100%") + height * 0.15f + batteryWidth(height) + gap
        if (Part.SIGNAL in parts) status += signalWidth(height) + small.measureText("5G") + height * 0.12f + gap
        val start = if (Part.BUTTONS in parts) height * BUTTONS_END else height * 0.5f
        val r = bar.rect
        return Rect(r.left + start.roundToInt(), r.top, maxOf(r.left + start.roundToInt(), r.right - status.roundToInt()), r.bottom)
    }

    const val NONE = 0
    const val BACK = 1
    const val HOME = 2

    enum class Part(val pref: String, val title: String) {
        BUTTONS("system_bar_buttons", "System navigation"),
        SIGNAL("system_bar_signal", "Mobile signal"),
        BATTERY("system_bar_battery", "Phone battery"),
        TEMPERATURE("system_bar_temperature", "Ambient temperature"),
        ;

        fun shown(context: Context) = Variant.setting(context, pref, "true").toBoolean()

        fun setShown(context: Context, on: Boolean) {
            Variant.prefs(context).edit().putString(pref, on.toString()).commit()
        }
    }

    private const val PREF = "system_bar"

    fun isOn(context: Context) = Variant.setting(context, PREF, "true").toBoolean()

    fun setOn(context: Context, on: Boolean) {
        Variant.prefs(context).edit().putString(PREF, on.toString()).commit()
    }

    fun parts(context: Context) = Part.entries.filter { it.shown(context) }.toSet()

    /** Panel pixels, [padding] included; 0 when hidden. */
    private fun thickness(context: Context, address: String?, scale: Int?): Int {
        if (!Variant.showsAndroid(context) || !isOn(context) || parts(context).isEmpty()) return 0
        val size = Variant.setting(context, KEY_SIZE, "100").toIntOrNull() ?: 100
        val content = HEIGHT_DP * ScreenStream.density(context, address, scale) / 160f * size / 100
        return maxOf(MIN_HEIGHT, content.roundToInt() + 2 * padding(context, address, scale))
    }

    /** Above and below the contents, in panel pixels. */
    private fun padding(context: Context, address: String?, scale: Int?): Int =
        (PADDING_DP * ScreenStream.density(context, address, scale) / 160f).roundToInt()

    private const val PADDING_DP = 2

    private fun contentHeight(barHeight: Int, padding: Int) = maxOf(1, barHeight - 2 * padding)

    /** [signal] is 0-4, null without service. */
    data class Status(
        val battery: Int?,
        val charging: Boolean,
        val temperature: String?,
        val signal: Int? = null,
        val network: String? = null,
    )

    /** Cached so drawing doesn't wait on the network. */
    @Volatile private var temperature: String? = null

    @Volatile private var signal: Int? = null
    /** NSA 5G, which reports as LTE. */
    @Volatile private var nrOverride = false
    private var listening = false

    /** Cheap. */
    fun status(context: Context): Status {
        val intent: Intent? = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val charging = (intent?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
        listen(context)
        return Status(
            if (level < 0) null else level * 100 / scale, charging, temperature,
            signal, network(context),
        )
    }

    /** Registers once, for the process's life. */
    @Synchronized
    private fun listen(context: Context) {
        if (listening) return
        listening = true
        val phone = context.getSystemService(TelephonyManager::class.java) ?: return
        signal = phone.signalStrength?.level
        val executor = context.mainExecutor
        try {
            phone.registerTelephonyCallback(executor, object : TelephonyCallback(), TelephonyCallback.SignalStrengthsListener {
                override fun onSignalStrengthsChanged(strength: SignalStrength) {
                    signal = strength.level
                }
            })
        } catch (e: SecurityException) {
            Log.w(TAG, "No signal strength: ${e.message}")
        }
        try {
            phone.registerTelephonyCallback(executor, object : TelephonyCallback(), TelephonyCallback.DisplayInfoListener {
                override fun onDisplayInfoChanged(info: TelephonyDisplayInfo) {
                    nrOverride = info.overrideNetworkType == TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NR_NSA ||
                        info.overrideNetworkType == TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NR_ADVANCED
                }
            })
        } catch (e: SecurityException) {
            Log.w(TAG, "No 5G indication: ${e.message}")
        }
    }

    /** Data network type, else voice. */
    private fun network(context: Context): String? {
        val type = try {
            val phone = context.getSystemService(TelephonyManager::class.java) ?: return null
            phone.dataNetworkType.takeIf { it != TelephonyManager.NETWORK_TYPE_UNKNOWN } ?: phone.voiceNetworkType
        } catch (_: SecurityException) {
            null
        }
        return when (type) {
            TelephonyManager.NETWORK_TYPE_NR -> "5G"
            TelephonyManager.NETWORK_TYPE_LTE, TelephonyManager.NETWORK_TYPE_IWLAN -> if (nrOverride) "5G" else "4G"
            TelephonyManager.NETWORK_TYPE_HSPAP -> "H+"
            TelephonyManager.NETWORK_TYPE_HSPA, TelephonyManager.NETWORK_TYPE_HSDPA,
            TelephonyManager.NETWORK_TYPE_HSUPA -> "H"
            TelephonyManager.NETWORK_TYPE_UMTS, TelephonyManager.NETWORK_TYPE_TD_SCDMA,
            TelephonyManager.NETWORK_TYPE_EVDO_0, TelephonyManager.NETWORK_TYPE_EVDO_A,
            TelephonyManager.NETWORK_TYPE_EVDO_B, TelephonyManager.NETWORK_TYPE_EHRPD -> "3G"
            TelephonyManager.NETWORK_TYPE_EDGE -> "E"
            TelephonyManager.NETWORK_TYPE_GPRS, TelephonyManager.NETWORK_TYPE_CDMA,
            TelephonyManager.NETWORK_TYPE_1xRTT, TelephonyManager.NETWORK_TYPE_GSM -> "G"
            else -> null
        }
    }

    /** Blocks. */
    fun refreshTemperature(context: Context) {
        Variant.temperature(context)?.let { temperature = it }
    }

    // In content heights from the left: button centres, then touch boundaries.
    private const val BACK_X = 1.2f
    private const val HOME_X = 3.2f
    private const val BUTTONS_SPLIT = 2.2f
    private const val BUTTONS_END = 4.2f

    private val FOREGROUND = Color.rgb(0xe2, 0xe2, 0xe9)

    fun render(bar: Bar, parts: Set<Part>, status: Status, pressed: Int = NONE): Bitmap {
        val image = Bitmap.createBitmap(bar.rect.width(), bar.rect.height(), Bitmap.Config.ARGB_8888)
        val height = contentHeight(bar.thickness, bar.padding)
        val canvas = Canvas(image)
        canvas.drawColor(BACKGROUND)
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = FOREGROUND
            textSize = height * 0.36f
        }
        val small = Paint(text).apply { textSize = height * 0.28f }
        val fg = FOREGROUND
        val width = image.width
        val y = bar.rect.height() / 2f
        val margin = height * 0.5f
        val baseline = y - (text.descent() + text.ascent()) / 2

        if (Part.BUTTONS in parts) {
            if (pressed != NONE) {
                val x = height * if (pressed == BACK) BACK_X else HOME_X
                val halfWidth = height * 0.9f
                val halfHeight = height * 0.38f
                val lit = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(0x3a, 0x3f, 0x4a) }
                canvas.drawRoundRect(x - halfWidth, y - halfHeight, x + halfWidth, y + halfHeight, halfHeight, halfHeight, lit)
            }
            val icon = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = fg }
            val glyph = height * 0.35f
            val backX = height * BACK_X
            val back = Path().apply {
                moveTo(backX - glyph * 0.6f, y)
                lineTo(backX + glyph * 0.5f, y - glyph * 0.6f)
                lineTo(backX + glyph * 0.5f, y + glyph * 0.6f)
                close()
            }
            canvas.drawPath(back, icon)
            val ring = Paint(icon).apply {
                style = Paint.Style.STROKE
                strokeWidth = height * 0.06f
            }
            canvas.drawCircle(height * HOME_X, y, glyph * 0.6f, ring)
        }

        // Laid out right to left; what reaches the buttons is left out.
        val gap = height * 0.4f
        val left = if (Part.BUTTONS in parts) height * BUTTONS_END else margin
        var right = width - margin
        fun place(itemWidth: Float, draw: (Float) -> Unit) {
            if (right - itemWidth < left) return
            draw(right)
            right -= itemWidth + gap
        }
        if (Part.TEMPERATURE in parts) {
            val temp = status.temperature ?: "-"
            val w = text.measureText(temp)
            place(w) { canvas.drawText(temp, it - w, baseline, text) }
        }

        if (Part.BATTERY in parts && status.battery != null) {
            val label = "${status.battery}%"
            val labelWidth = text.measureText(label)
            val labelGap = height * 0.15f
            place(labelWidth + labelGap + batteryWidth(height)) {
                canvas.drawText(label, it - labelWidth, baseline, text)
                drawBattery(canvas, it - labelWidth - labelGap, y, height, status, fg)
            }
        }

        if (Part.SIGNAL in parts) {
            val network = status.network?.takeIf { status.signal != null }
            val networkGap = height * 0.12f
            val networkWidth = network?.let { small.measureText(it) + networkGap } ?: 0f
            place(signalWidth(height) + networkWidth) {
                val signalLeft = it - signalWidth(height)
                drawSignal(canvas, it, y, height, status.signal, fg)
                network?.let { label ->
                    canvas.drawText(label, signalLeft - networkWidth, y - (small.descent() + small.ascent()) / 2, small)
                }
            }
        }
        return image
    }

    private fun signalWidth(height: Int) = 4 * height * 0.075f + 3 * height * 0.045f

    private fun batteryWidth(height: Int): Float {
        val bodyHeight = height * 0.32f
        return bodyHeight * 1.9f + bodyHeight * 0.14f + height * 0.04f / 2
    }

    /** Returns its width. */
    private fun drawSignal(canvas: Canvas, right: Float, y: Float, height: Int, level: Int?, color: Int): Float {
        val barsHeight = height * 0.38f
        val barWidth = height * 0.075f
        val space = height * 0.045f
        val bottom = y + barsHeight / 2
        val lit = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
        val dim = Paint(lit).apply { alpha = 0x50 }
        val width = 4 * barWidth + 3 * space
        val left = right - width
        val corner = barWidth * 0.3f
        for (i in 0 until 4) {
            val x = left + i * (barWidth + space)
            val top = bottom - barsHeight * (i + 1) / 4
            canvas.drawRoundRect(x, top, x + barWidth, bottom, corner, corner, if (level != null && i < level) lit else dim)
        }
        return width
    }

    /** Returns its width. */
    private fun drawBattery(canvas: Canvas, right: Float, y: Float, height: Int, status: Status, color: Int): Float {
        val bodyHeight = height * 0.32f
        val bodyWidth = bodyHeight * 1.9f
        val nub = bodyHeight * 0.14f
        val stroke = height * 0.04f
        val body = RectF(right - nub - bodyWidth, y - bodyHeight / 2, right - nub, y + bodyHeight / 2)
        val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            style = Paint.Style.STROKE
            strokeWidth = stroke
        }
        val solid = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
        val corner = bodyHeight * 0.2f
        canvas.drawRoundRect(body, corner, corner, outline)
        canvas.drawRect(right - nub, y - bodyHeight * 0.22f, right, y + bodyHeight * 0.22f, solid)
        val inset = stroke * 1.5f
        val level = (status.battery ?: 0).coerceIn(0, 100) / 100f
        val fill = RectF(body.left + inset, body.top + inset, body.left + inset + (body.width() - 2 * inset) * level, body.bottom - inset)
        if (fill.width() > 0) canvas.drawRect(fill, solid)
        if (status.charging) {
            // Cut out of the fill, then outlined.
            val cx = body.centerX()
            val h = bodyHeight * 1.1f
            val bolt = Path().apply {
                moveTo(cx + h * 0.12f, y - h / 2)
                lineTo(cx - h * 0.22f, y + h * 0.06f)
                lineTo(cx - h * 0.02f, y + h * 0.06f)
                lineTo(cx - h * 0.12f, y + h / 2)
                lineTo(cx + h * 0.22f, y - h * 0.06f)
                lineTo(cx + h * 0.02f, y - h * 0.06f)
                close()
            }
            canvas.drawPath(bolt, Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = BACKGROUND })
            canvas.drawPath(bolt, Paint(outline).apply { strokeWidth = stroke * 0.8f })
        }
        return right - body.left + stroke / 2
    }

    /**
     * Routes touches to [display] or the bar's buttons, which fire on release over the same button.
     * A pointer stays with whichever it went down on.
     */
    fun touch(
        display: Touch, bar: Bar, buttons: Boolean,
        back: Runnable, home: Runnable, shown: (Int) -> Unit = {},
    ): Touch = object : Touch {
        /** Per pointer; [OFF] for the bar outside the buttons. */
        private val pressed = IntArray(16)
        private val OFF = -1
        private val onDisplay = BooleanArray(16)
        private val r = bar.rect

        override fun touch(action: Int, pointer: Int, panelX: Float, panelY: Float) {
            val slot = Math.floorMod(pointer, pressed.size)
            val onBar = panelY >= r.top && panelY < r.bottom && panelX >= r.left && panelX < r.right
            val x = (panelX - r.left) / contentHeight(bar.thickness, bar.padding)
            val button = when {
                !onBar -> NONE
                !buttons -> OFF
                x < BUTTONS_SPLIT -> BACK
                x < BUTTONS_END -> HOME
                else -> OFF
            }
            if (action == Touch.DOWN) {
                onDisplay[slot] = !onBar
                pressed[slot] = button
                if (button == BACK || button == HOME) shown(button)
            }
            if (onDisplay[slot]) {
                display.touch(action, pointer, panelX, panelY)
                return
            }
            if (action == Touch.UP) {
                val down = pressed[slot]
                if ((down == BACK || down == HOME) && button == down) (if (down == BACK) back else home).run()
                if (down == BACK || down == HOME) shown(NONE)
                pressed[slot] = NONE
            }
        }
    }
}
