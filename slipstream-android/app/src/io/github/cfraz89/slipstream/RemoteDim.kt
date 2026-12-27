package io.github.cfraz89.slipstream

import android.animation.ValueAnimator
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
import androidx.core.animation.doOnEnd
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ListItem
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SliderState
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import kotlin.math.pow
import kotlin.math.roundToInt
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import io.github.cfraz89.slipstream.ui.R

/** While [live], sets the backlight from [LuxCurve], lowered after [timeout] untouched. */
class RemoteDim(private val activity: Activity, private val live: () -> Boolean) {
    companion object {
        private const val FLOOR = 1 / 255f
        private const val KEY_ON = "remote_dim_on"
        private const val KEY_IDLE = "remote_idle_brightness"
        private const val KEY_TIMEOUT = "remote_dim_timeout"
        private const val DIM_MS = 1_000
        private const val WAKE_MS = 150
        private const val FOLLOW_MS = 500
        /** Between the system's curve and ours. */
        private const val ENTER_MS = 1_000
        private const val KEY_AUTO = "remote_brightness_auto"
        private const val KEY_ADJUST = "remote_brightness_adjust"
        private const val KEY_FIXED = "remote_brightness"
        private const val IDLE_MIN = 5f
        private const val IDLE_MAX = 90f
        private const val DEFAULT_IDLE = 33
        private const val DEFAULT_FIXED = 50
        /** Adjustment's multiplier at either end; the slider runs -1 to 1 on a log scale. */
        private const val ADJUST_SPAN = 4f
        /** Seconds. */
        private val TIMEOUTS = listOf(5, 10, 15, 30, 60)
        private const val DEFAULT_TIMEOUT = 10

        fun on(context: Context): Boolean = Profiles.setting(context, KEY_ON, "true") == "true"

        fun auto(context: Context): Boolean = Profiles.setting(context, KEY_AUTO, "true") == "true"

        fun adjust(context: Context): Float =
            Profiles.setting(context, KEY_ADJUST, "").toFloatOrNull()?.coerceIn(-1f, 1f) ?: 0f

        /** Percent, on the system slider's perceptual scale. */
        fun fixed(context: Context): Int =
            Profiles.setting(context, KEY_FIXED, "").toIntOrNull()?.coerceIn(1, 100) ?: DEFAULT_FIXED

        /** Percent of the active level, perceptually. */
        fun idle(context: Context): Int =
            Profiles.setting(context, KEY_IDLE, "").toIntOrNull()?.coerceIn(IDLE_MIN.toInt(), IDLE_MAX.toInt())
                ?: DEFAULT_IDLE

        private fun multiplier(adjust: Float) = ADJUST_SPAN.pow(adjust)

        private fun adjustName(adjust: Float): String {
            val percent = ((multiplier(adjust) - 1) * 100).roundToInt()
            return if (percent > 0) "+$percent%" else "$percent%"
        }

        /**
         * The backlight to hold, or null to leave it to the system: the [active] level, else [system]'s
         * while [Mode.DIMMED], which scales it by [idle].
         */
        fun target(mode: Mode, live: Boolean, active: Float?, system: Float, idle: Float): Float? = when {
            mode == Mode.OFF || !live -> null
            mode == Mode.DIMMED -> ((active ?: system) * idle).coerceAtLeast(FLOOR)
            else -> active?.coerceAtLeast(FLOOR)
        }

        /** Backlight fraction for a perceptual percent; approximates the system slider's gamma. */
        private fun linear(percent: Int) = (percent / 100f).pow(2.2f)

        /** Undimmed, for [lux]; null leaves it to the system. */
        private fun active(context: Context, lux: Double): Float? = when {
            !auto(context) -> linear(fixed(context))
            lux.isNaN() -> null
            else -> (LuxCurve.brightness(lux) * multiplier(adjust(context))).coerceAtMost(1f)
        }

        /** What the display shows unoverridden; adaptive brightness keeps the setting current. */
        private fun systemBrightness(context: Context): Float {
            val resolver = context.contentResolver
            return runCatching { Settings.System.getFloat(resolver, "screen_brightness_float") }
                .getOrElse { Settings.System.getInt(resolver, Settings.System.SCREEN_BRIGHTNESS, 128) / 255f }
                .coerceIn(FLOOR, 1f)
        }

        private tailrec fun Context.activity(): Activity? =
            this as? Activity ?: (this as? ContextWrapper)?.baseContext?.activity()

        /** Smoothed, while composed; NaN until the first reading or without a sensor. */
        @Composable
        private fun ambientLux(): Double {
            val context = LocalContext.current
            var lux by remember { mutableDoubleStateOf(Double.NaN) }
            DisposableEffect(Unit) {
                val sensors = context.getSystemService(SensorManager::class.java)
                val smoother = LuxCurve.Smoother()
                val listener = object : SensorEventListener {
                    override fun onSensorChanged(event: SensorEvent) {
                        if (smoother.add(event.values[0])) lux = smoother.lux
                    }

                    override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) {}
                }
                sensors.getDefaultSensor(Sensor.TYPE_LIGHT)?.let {
                    sensors.registerListener(listener, it, SensorManager.SENSOR_DELAY_NORMAL)
                }
                onDispose { sensors.unregisterListener(listener) }
            }
            return lux
        }

        fun timeout(context: Context): Int =
            Profiles.setting(context, KEY_TIMEOUT, "").toIntOrNull()?.takeIf { it in TIMEOUTS } ?: DEFAULT_TIMEOUT

        private fun timeoutName(seconds: Int) = if (seconds < 60) "$seconds seconds" else "${seconds / 60} minute"

        @Composable
        fun SettingsRows(onChange: () -> Unit) {
            val context = LocalContext.current
            fun put(key: String, value: Any) {
                Profiles.prefs(context).edit().putString(key, value.toString()).apply()
                onChange()
            }
            val auto = auto(context)
            val lux = ambientLux()
            ListItem(
                checked = auto,
                onCheckedChange = { put(KEY_AUTO, it) },
                leadingContent = { GlyphBadge(R.drawable.ic_sl_brightness_auto) },
                trailingContent = { RowSwitch(auto) },
                shapes = ListItemDefaults.segmentShapes(),
                colors = ListItemDefaults.segmentColors(),
            ) { Text("Auto brightness") }
            if (auto) {
                SliderRow(
                    "Adjustment", true, adjust(context), -1f..1f, centered = true,
                    label = { adjustName(it) },
                    preview = { if (lux.isNaN()) null else LuxCurve.brightness(lux) * multiplier(it) },
                ) { put(KEY_ADJUST, it) }
            } else {
                SliderRow(
                    "Brightness", true, fixed(context).toFloat(), 1f..100f,
                    label = { "${it.roundToInt()}%" },
                    preview = { linear(it.roundToInt()) },
                ) { put(KEY_FIXED, it.roundToInt()) }
            }
            val on = on(context)
            ListItem(
                checked = on,
                onCheckedChange = {
                    Profiles.prefs(context).edit().putString(KEY_ON, it.toString()).apply()
                    onChange()
                },
                leadingContent = { GlyphBadge(R.drawable.ic_sl_brightness) },
                trailingContent = { RowSwitch(on) },
                shapes = ListItemDefaults.segmentShapes(),
                colors = ListItemDefaults.segmentColors(),
            ) { Text("Dim when idle") }
            SliderRow(
                "Idle brightness", on, idle(context).toFloat(), IDLE_MIN..IDLE_MAX,
                label = { "${it.roundToInt()}%" },
                preview = { (active(context, lux) ?: systemBrightness(context)) * linear(it.roundToInt()) },
            ) { put(KEY_IDLE, it.roundToInt()) }
            ChoiceRow(R.drawable.ic_sl_clock, "Dim after", KEY_TIMEOUT, TIMEOUTS, timeout(context), ::timeoutName, on, onChange)
        }

        /** Thick track and bar thumb, like the system brightness slider. */
        @OptIn(ExperimentalMaterial3Api::class)
        @Composable
        private fun SliderRow(
            title: String,
            enabled: Boolean,
            value: Float,
            range: ClosedFloatingPointRange<Float>,
            centered: Boolean = false,
            label: (Float) -> String,
            preview: (Float) -> Float?,
            onDone: (Float) -> Unit,
        ) {
            val state = remember(title) { SliderState(value.coerceIn(range), 0, range) }
            val interaction = remember { MutableInteractionSource() }
            val window = LocalContext.current.activity()?.window
            fun show(level: Float?) {
                window?.let { it.attributes = it.attributes.apply { screenBrightness = level ?: BRIGHTNESS_OVERRIDE_NONE } }
            }
            DisposableEffect(Unit) { onDispose { show(null) } }
            ListItem(
                enabled = enabled,
                leadingContent = { Spacer(Modifier.size(40.dp)) },
                supportingContent = {
                    Slider(
                        state = state,
                        onValueChange = {
                            state.value = it
                            preview(it)?.let { level -> show(level.coerceIn(FLOOR, 1f)) }
                        },
                        onValueChangeFinished = {
                            show(null)
                            onDone(state.value)
                        },
                        enabled = enabled,
                        interactionSource = interaction,
                        modifier = Modifier.padding(top = 8.dp),
                        thumb = {
                            SliderDefaults.Thumb(interaction, enabled = enabled, thumbSize = DpSize(4.dp, 52.dp))
                        },
                        track = {
                            val modifier = Modifier.height(36.dp)
                            if (centered) {
                                SliderDefaults.CenteredTrack(
                                    state,
                                    modifier,
                                    enabled = enabled,
                                    drawStopIndicator = null,
                                    thumbTrackGapSize = 6.dp,
                                    trackInsideCornerSize = 4.dp,
                                )
                            } else {
                                SliderDefaults.Track(
                                    state,
                                    modifier,
                                    enabled = enabled,
                                    drawStopIndicator = null,
                                    thumbTrackGapSize = 6.dp,
                                    trackInsideCornerSize = 4.dp,
                                )
                            }
                        },
                    )
                },
                shapes = ListItemDefaults.segmentShapes(),
                colors = ListItemDefaults.segmentColors(),
            ) {
                Row {
                    Text(title, Modifier.weight(1f))
                    Text(label(state.value))
                }
            }
        }

        @Composable
        private fun ChoiceRow(
            icon: Int,
            title: String,
            key: String,
            options: List<Int>,
            value: Int,
            name: (Int) -> String,
            enabled: Boolean,
            onChange: () -> Unit,
        ) {
            val context = LocalContext.current
            var choosing by remember { mutableStateOf(false) }
            ListItem(
                onClick = { choosing = true },
                enabled = enabled,
                leadingContent = { GlyphBadge(icon, muted = !enabled) },
                supportingContent = { Text(name(value)) },
                trailingContent = { Chevron() },
                shapes = ListItemDefaults.segmentShapes(),
                colors = ListItemDefaults.segmentColors(),
            ) { Text(title) }
            if (choosing) {
                ChoiceDialog(title, options.map(name), options.indexOf(value), { choosing = false }) {
                    Profiles.prefs(context).edit().putString(key, options[it].toString()).apply()
                    choosing = false
                    onChange()
                }
            }
        }
    }

    private val main = Handler(Looper.getMainLooper())
    private val sensors by lazy { activity.getSystemService(SensorManager::class.java) }
    private val ambient = LuxCurve.Smoother()
    enum class Mode { OFF, BRIGHT, DIMMED }

    private var mode = Mode.OFF
    private val running get() = mode != Mode.OFF
    /** Holding the backlight; otherwise the system sets it. */
    private var overriding = false
    private var ramp: ValueAnimator? = null

    private val dim: Runnable = Runnable {
        if (running && on(activity)) {
            mode = Mode.DIMMED
            apply(DIM_MS)
        }
    }

    private val light = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            if (ambient.add(event.values[0])) apply(FOLLOW_MS)
        }

        override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) {}
    }

    fun start() {
        mode = Mode.BRIGHT
        sensors.getDefaultSensor(Sensor.TYPE_LIGHT)?.let {
            sensors.registerListener(light, it, SensorManager.SENSOR_DELAY_NORMAL)
        }
        refresh()
    }

    fun stop() {
        mode = Mode.OFF
        sensors.unregisterListener(light)
        main.removeCallbacks(dim)
        release(0)
    }

    fun touched() {
        if (!running) return
        main.removeCallbacks(dim)
        if (mode == Mode.DIMMED) {
            mode = Mode.BRIGHT
            apply(WAKE_MS)
        }
        main.postDelayed(dim, timeout(activity) * 1000L)
    }

    /** For when [live] changes. */
    fun refresh() {
        if (!running) return
        main.removeCallbacks(dim)
        mode = Mode.BRIGHT
        apply(ENTER_MS)
        main.postDelayed(dim, timeout(activity) * 1000L)
    }

    /** Auto without a light sensor leaves the system level, dimming from it. */
    private fun apply(ms: Int) {
        val to = target(mode, live(), active(activity, ambient.lux), systemBrightness(activity), linear(idle(activity)))
            ?: return release(ENTER_MS)
        overriding = true
        animate(current(), to, ms)
    }

    private fun release(ms: Int) {
        if (!overriding) return
        overriding = false
        animate(current(), systemBrightness(activity), ms) { setBrightness(BRIGHTNESS_OVERRIDE_NONE) }
    }

    private fun animate(from: Float, to: Float, ms: Int, end: () -> Unit = {}) {
        ramp?.let { ramp = null; it.cancel() }
        if (ms == 0) return end()
        ramp = ValueAnimator.ofFloat(from, to).apply {
            duration = ms.toLong()
            addUpdateListener { setBrightness(it.animatedValue as Float) }
            doOnEnd { if (ramp === it) end() }
            start()
        }
    }

    private fun current(): Float =
        activity.window.attributes.screenBrightness.takeIf { it >= 0 } ?: systemBrightness(activity)

    private fun setBrightness(value: Float) {
        val window = activity.window
        window.attributes = window.attributes.apply { screenBrightness = value }
    }
}
