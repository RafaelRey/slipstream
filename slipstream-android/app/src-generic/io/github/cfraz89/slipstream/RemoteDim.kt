package io.github.cfraz89.slipstream

import android.animation.ValueAnimator
import android.app.Activity
import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
import androidx.core.animation.doOnEnd
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
        private const val KEY_LEVEL = "remote_dim"
        private const val KEY_TIMEOUT = "remote_dim_timeout"
        private const val DIM_MS = 1_000
        private const val WAKE_MS = 150
        private const val FOLLOW_MS = 500
        /** Between the system's curve and ours. */
        private const val ENTER_MS = 1_000
        /** Percent darker. */
        private val LEVELS = listOf(50, 75, 90)
        private const val DEFAULT_LEVEL = 75
        /** Seconds. */
        private val TIMEOUTS = listOf(5, 10, 15, 30, 60)
        private const val DEFAULT_TIMEOUT = 10

        fun on(context: Context): Boolean = Variant.setting(context, KEY_ON, "true") == "true"

        fun level(context: Context): Int =
            Variant.setting(context, KEY_LEVEL, "").toIntOrNull()?.takeIf { it in LEVELS } ?: DEFAULT_LEVEL

        fun timeout(context: Context): Int =
            Variant.setting(context, KEY_TIMEOUT, "").toIntOrNull()?.takeIf { it in TIMEOUTS } ?: DEFAULT_TIMEOUT

        private fun timeoutName(seconds: Int) = if (seconds < 60) "$seconds seconds" else "${seconds / 60} minute"

        @Composable
        fun SettingsRows(onChange: () -> Unit) {
            val context = LocalContext.current
            val on = on(context)
            ListItem(
                checked = on,
                onCheckedChange = {
                    Variant.prefs(context).edit().putString(KEY_ON, it.toString()).apply()
                    onChange()
                },
                leadingContent = { GlyphBadge(R.drawable.ic_sl_brightness) },
                trailingContent = { RowSwitch(on) },
                colors = ListItemDefaults.onCard(),
            ) { Text("Dim when idle") }
            ChoiceRow(R.drawable.ic_sl_brightness, "Dim amount", KEY_LEVEL, LEVELS, level(context), { "$it%" }, on, onChange)
            ChoiceRow(R.drawable.ic_sl_clock, "Dim after", KEY_TIMEOUT, TIMEOUTS, timeout(context), ::timeoutName, on, onChange)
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
                colors = ListItemDefaults.onCard(),
            ) { Text(title) }
            if (choosing) {
                ChoiceDialog(title, options.map(name), options.indexOf(value), { choosing = false }) {
                    Variant.prefs(context).edit().putString(key, options[it].toString()).apply()
                    choosing = false
                    onChange()
                }
            }
        }
    }

    private val main = Handler(Looper.getMainLooper())
    private val sensors by lazy { activity.getSystemService(SensorManager::class.java) }
    private val ambient = LuxCurve.Smoother()
    private var running = false
    private var dimmed = false
    /** Holding the backlight; otherwise the system sets it. */
    private var overriding = false
    private var ramp: ValueAnimator? = null

    private val dim: Runnable = Runnable {
        if (on(activity)) {
            dimmed = true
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
        running = true
        sensors.getDefaultSensor(Sensor.TYPE_LIGHT)?.let {
            sensors.registerListener(light, it, SensorManager.SENSOR_DELAY_NORMAL)
        }
        refresh()
    }

    fun stop() {
        running = false
        sensors.unregisterListener(light)
        main.removeCallbacks(dim)
        dimmed = false
        release(0)
    }

    fun touched() {
        if (!running) return
        main.removeCallbacks(dim)
        if (dimmed) {
            dimmed = false
            apply(WAKE_MS)
        }
        main.postDelayed(dim, timeout(activity) * 1000L)
    }

    /** For when [live] changes. */
    fun refresh() {
        if (!running) return
        main.removeCallbacks(dim)
        dimmed = false
        apply(ENTER_MS)
        main.postDelayed(dim, timeout(activity) * 1000L)
    }

    /** Without a light sensor, only dims, from the system level. */
    private fun apply(ms: Int) {
        val lux = ambient.lux
        if (!live() || (lux.isNaN() && !dimmed)) return release(ENTER_MS)
        val base = if (lux.isNaN()) systemBrightness() else LuxCurve.brightness(lux)
        val target = if (dimmed) base * (1 - level(activity) / 100f) else base
        overriding = true
        animate(current(), target.coerceAtLeast(FLOOR), ms)
    }

    private fun release(ms: Int) {
        if (!overriding) return
        overriding = false
        animate(current(), systemBrightness(), ms) { setBrightness(BRIGHTNESS_OVERRIDE_NONE) }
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
        activity.window.attributes.screenBrightness.takeIf { it >= 0 } ?: systemBrightness()

    private fun setBrightness(value: Float) {
        val window = activity.window
        window.attributes = window.attributes.apply { screenBrightness = value }
    }

    /** What the display shows unoverridden; adaptive brightness keeps the setting current. */
    private fun systemBrightness(): Float {
        val resolver = activity.contentResolver
        return runCatching { Settings.System.getFloat(resolver, "screen_brightness_float") }
            .getOrElse { Settings.System.getInt(resolver, Settings.System.SCREEN_BRIGHTNESS, 128) / 255f }
            .coerceIn(FLOOR, 1f)
    }
}
