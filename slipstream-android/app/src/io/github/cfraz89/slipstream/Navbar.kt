package io.github.cfraz89.slipstream

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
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
import io.github.cfraz89.slipstream.launcher.Weather
import kotlin.math.roundToInt

/** Back and home, the taskbar, signal, battery and temperature, on the navbar and status bar: their layout, settings and status. */
object Navbar {
    private const val TAG = "SlipstreamBar"
    const val KEYCODE_BACK = 4
    /** In the display's dp, so it scales with what it sits under; with [PADDING_DP], a 3-button nav bar's 48dp. */
    private const val HEIGHT_DP = 44
    private const val PADDING_DP = 2
    /** Percent. */
    const val KEY_SIZE = "system_bar_size"
    private const val KEY_EDGE = "navbar_edge"
    val BACKGROUND = Color.rgb(0x12, 0x14, 0x18)

    enum class Edge(val title: String) {
        /** [BOTTOM] of a portrait display, [LEFT] of a landscape one. */
        AUTO("Auto"),
        BOTTOM("Bottom"),
        LEFT("Left"),
        RIGHT("Right"),
        TOP("Top"),
        ;

        val pref get() = name.lowercase()
    }

    fun edge(context: Context): Edge {
        val pref = Profiles.setting(context, KEY_EDGE, "")
        return Edge.entries.firstOrNull { it.pref == pref } ?: Edge.BOTTOM
    }

    fun setEdge(context: Context, edge: Edge) {
        Profiles.prefs(context).edit().putString(KEY_EDGE, edge.pref).commit()
    }

    /**
     * [NAVBAR] docks along an [Edge]; [STATUS], the slim one, spans the top. [height] in the display's
     * dp, at least [least] px.
     */
    enum class Kind(val title: String, val height: Int, val least: Int, val keyOn: String, val keySize: String) {
        NAVBAR("Navbar", HEIGHT_DP + 2 * PADDING_DP, 32, "system_bar", KEY_SIZE),
        STATUS("Status bar", 22, 12, "status_bar", "status_bar_size"),
    }

    /**
     * [rect] in panel pixels; contents run from its top when [vertical], else from its left.
     * [padding] is across it, either side of the contents.
     */
    data class Bar(val rect: Rect, val vertical: Boolean, val padding: Int, val kind: Kind = Kind.NAVBAR) {
        val thickness get() = if (vertical) rect.width() else rect.height()
        val length get() = if (vertical) rect.height() else rect.width()
    }

    /** A view split between apps and the bars, null when hidden; [display] is [apps] unless [DeviceDisplay.barsInDisplay]. */
    data class Layout(val display: Rect, val bar: Bar?, val status: Bar?, val apps: Rect) {
        val bars get() = listOfNotNull(bar, status)
    }

    /** [scale] as for [ScreenStream.density]. */
    fun layout(context: Context, view: Rect, address: String? = DevicePrefs.current(context), scale: Int? = null): Layout {
        val apps = Rect(view)
        val padding = padding(context, address, scale)
        val top = thickness(context, Kind.STATUS, address, scale)
        apps.top += top
        val status = if (top == 0) null else {
            Bar(Rect(view.left, view.top, view.right, apps.top), vertical = false, padding, Kind.STATUS)
        }
        val thickness = thickness(context, Kind.NAVBAR, address, scale)
        val margin = dockMargin(context, address, scale)
        val strip = thickness + 2 * margin
        val bar = if (thickness == 0) null else {
            val edge = placed(edge(context), view.width(), view.height())
            val dock = Rect(apps)
            when (edge) {
                Edge.TOP -> { apps.top += strip; dock.bottom = apps.top }
                Edge.LEFT -> { apps.left += strip; dock.right = apps.left }
                Edge.RIGHT -> { apps.right -= strip; dock.left = apps.right }
                else -> { apps.bottom -= strip; dock.top = apps.bottom }
            }
            dock.inset(margin, margin)
            Bar(dock, edge == Edge.LEFT || edge == Edge.RIGHT, padding)
        }
        return Layout(if (DeviceDisplay.barsInDisplay(context)) Rect(view) else Rect(apps), bar, status, apps)
    }

    /** A module on a bar; [TASKBAR] and [SPACER] take the room the others leave. */
    enum class Part(val pref: String, val title: String) {
        BUTTONS("system_bar_buttons", "Navigation buttons"),
        TASKBAR("taskbar", "Taskbar"),
        SIGNAL("system_bar_signal", "Mobile signal"),
        BATTERY("system_bar_battery", "Phone battery"),
        TEMPERATURE("system_bar_temperature", "Ambient temperature"),
        CLOCK("navbar_clock", "Clock"),
        SPACER("navbar_spacer", "Spacer"),
        ;

        val flexible get() = this == TASKBAR || this == SPACER

        /** Spaced from its status neighbours and the bar's ends. */
        val status get() = !flexible && this != BUTTONS

        /** Seeds the default order while none is saved. */
        fun shown(context: Context) = Profiles.setting(context, pref, "true").toBoolean()

        /** The taskbar is drawn by the launcher, so only with the bars in the display. */
        fun offered(context: Context) = this != TASKBAR || DeviceDisplay.barsInDisplay(context)
    }

    private const val KEY_MODULES = "bar_modules"

    fun modules(context: Context): BarModules {
        val saved = Profiles.prefs(context).getString(KEY_MODULES, null)
        val held = if (saved == null) {
            BarModules.DEFAULT.mapValues { (_, modules) -> modules.filter { it.shown(context) } }
        } else {
            BarModules.parse(saved)
        }
        return BarModules(
            // Without a taskbar, its room stays.
            held.mapValues { (_, modules) -> modules.map { if (it.offered(context)) it else Part.SPACER } },
            Kind.entries.filter { Profiles.setting(context, it.keyOn, "true").toBoolean() }.toSet(),
        )
    }

    fun setModules(context: Context, modules: BarModules) {
        Profiles.prefs(context).edit().apply {
            putString(KEY_MODULES, modules.format())
            Kind.entries.forEach { putString(it.keyOn, (it in modules.on).toString()) }
        }.commit()
    }

    /** Across the grip an immersive app leaves of the bar. */
    private const val GRIP_DP = 20

    /** Along [bar]'s edge of [view], [GRIP_DP] deep; in [view]'s coordinates. */
    fun grip(context: Context, bar: Bar, view: Rect): Rect {
        val depth = (GRIP_DP * ScreenStream.density(context, DevicePrefs.current(context), null) / 160f).roundToInt()
        val r = bar.rect
        return Rect(view).apply {
            when {
                bar.vertical && r.centerX() < view.centerX() -> right = left + depth
                bar.vertical -> left = right - depth
                r.centerY() < view.centerY() -> bottom = top + depth
                else -> top = bottom - depth
            }
        }
    }

    /** Percent. */
    val SIZES = 50..300
    const val SIZE_STEP = 25

    fun size(context: Context, kind: Kind): Int =
        (Profiles.setting(context, kind.keySize, "100").toIntOrNull() ?: 100).coerceIn(SIZES.first, SIZES.last)

    fun setSize(context: Context, kind: Kind, size: Int) {
        Profiles.prefs(context).edit().putString(kind.keySize, size.coerceIn(SIZES.first, SIZES.last).toString()).apply()
    }

    /** Panel pixels, [padding] included; 0 when hidden. */
    private fun thickness(context: Context, kind: Kind, address: String?, scale: Int?): Int {
        if (!SlipstreamMode.isOn(context) || modules(context).shown(kind).isEmpty()) return 0
        return thicknessAt(context, kind, size(context, kind), address, scale)
    }

    /** At [size] percent, in panel pixels. */
    fun thicknessAt(
        context: Context, kind: Kind, size: Int, address: String? = DevicePrefs.current(context), scale: Int? = null,
    ): Int {
        val padding = 2 * padding(context, address, scale)
        val content = (kind.height - 2 * PADDING_DP) * ScreenStream.density(context, address, scale) / 160f * size / 100
        return maxOf(kind.least, content.roundToInt() + padding)
    }

    /** [edge] on a [width] by [height] screen, [Edge.AUTO] resolved. */
    fun placed(edge: Edge, width: Int, height: Int): Edge =
        edge.takeUnless { it == Edge.AUTO } ?: if (height > width) Edge.BOTTOM else Edge.LEFT

    /** Above and below the contents, in panel pixels. */
    fun padding(context: Context, address: String? = DevicePrefs.current(context), scale: Int? = null): Int =
        (PADDING_DP * ScreenStream.density(context, address, scale) / 160f).roundToInt()

    /** Around the navbar, which floats as a dock. */
    private const val DOCK_MARGIN_DP = 6

    fun dockMargin(context: Context, address: String? = DevicePrefs.current(context), scale: Int? = null): Int =
        (DOCK_MARGIN_DP * ScreenStream.density(context, address, scale) / 160f).roundToInt()

    /** [bar] with its margin, as [layout] took it off the view. */
    fun strip(context: Context, bar: Bar) = Rect(bar.rect).apply {
        if (bar.kind == Kind.NAVBAR) dockMargin(context).let { inset(-it, -it) }
    }

    private const val SCREEN_CORNER_DP = 16

    /** Of the screen's top corners, which the status bar rounds. */
    fun screenCorner(context: Context): Float = SCREEN_CORNER_DP * ScreenStream.density(context) / 160f

    /** A dock's corner radius for its [thickness]. */
    fun corner(thickness: Int) = thickness * 0.3f

    fun contentHeight(barHeight: Int, padding: Int) = maxOf(1, barHeight - 2 * padding)

    /** [signal] is 0-4, null without service. */
    data class Status(
        val battery: Int?,
        val charging: Boolean,
        val temperature: String?,
        val signal: Int? = null,
        val network: String? = null,
    )

    /** Cached so drawing doesn't wait on the network. */
    @Volatile private var temperature: Loadable<String> = Loadable.Loading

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
            if (level < 0) null else level * 100 / scale, charging, temperature.getOrNull(),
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
        temperature = temperature.updatedBy(Weather.now(context).map { "${it.temperature}${it.unit}" })
    }

    val FOREGROUND = Color.rgb(0xe2, 0xe2, 0xe9)

    fun signalWidth(height: Int) = 4 * height * 0.075f + 3 * height * 0.045f

    fun batteryWidth(height: Int): Float {
        val bodyHeight = height * 0.32f
        return bodyHeight * 1.9f + bodyHeight * 0.14f + height * 0.04f / 2
    }

    /** Returns its width. */
    fun drawSignal(canvas: Canvas, right: Float, y: Float, height: Int, level: Int?, color: Int): Float {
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
    fun drawBattery(canvas: Canvas, right: Float, y: Float, height: Int, status: Status, color: Int): Float {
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
}
