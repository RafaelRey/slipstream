package io.github.cfraz89.slipstream

import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import android.view.KeyEvent

/** Switchgear keys in Slipstream mode, through the profile's mapping. */
object Switchgear {
    /** The device releases select within a few ms, too fast for the press to show. */
    private const val SELECT_HOLD_MS = 150L
    /** As long a hold as the switchgear's. */
    private const val CENTRE_HOLD_MS = 600L
    private var centreHold: Runnable? = null
    /** The remote's centre fired as held, so its release is ignored. */
    private var centreHeld = false

    /** Serialises keys from the core's threads. */
    private val handler = Handler(HandlerThread("slipstream-switchgear").apply { start() }.looper)
    /** For [presses]; set before each press. */
    private var context: Context? = null
    private val presses = Presses(handler) { action, down -> context?.let { perform(it, action, down) } }

    fun key(context: Context, code: Int, down: Boolean) {
        handler.post {
            this.context = context.applicationContext
            val input = Input.of(code)
            if (input == null) {
                DeviceDisplay.key(context, code, down)
            } else {
                presses.press(Mappings.active(context), input, down)
            }
        }
    }

    /** Unmapped. The d-pad and back come from the remote's own input device. */
    fun remote(context: Context, code: Int, down: Boolean) {
        handler.post {
            if (code == KeyEvent.KEYCODE_BACK && down) ScreenStream.current?.cue(true)
            if (code == KeyEvent.KEYCODE_DPAD_CENTER) {
                centre(context, down)
                return@post
            }
            val action = when (code) {
                KeyEvent.KEYCODE_DPAD_UP -> Action.UP
                KeyEvent.KEYCODE_DPAD_DOWN -> Action.DOWN
                KeyEvent.KEYCODE_DPAD_LEFT -> Action.LEFT
                KeyEvent.KEYCODE_DPAD_RIGHT -> Action.RIGHT
                KeyEvent.KEYCODE_DPAD_CENTER -> Action.SELECT
                KeyEvent.KEYCODE_BACK -> Action.BACK
                KeyEvent.KEYCODE_HOME -> Action.HOME
                else -> null
            }
            if (action != null && HomeFocus.claims(context, action, down)) return@post
            DeviceDisplay.key(context, code, down)
        }
    }

    /** The remote's centre: held, it brings the d-pad to the navbar; else it selects on release. */
    private fun centre(context: Context, down: Boolean) {
        centreHold?.let(handler::removeCallbacks)
        centreHold = null
        if (down) {
            centreHeld = false
            centreHold = Runnable {
                centreHold = null
                centreHeld = true
                HomeFocus.claims(context, Action.NAVBAR, true)
                HomeFocus.claims(context, Action.NAVBAR, false)
            }.also { handler.postDelayed(it, CENTRE_HOLD_MS) }
            return
        }
        if (centreHeld) return
        if (HomeFocus.claims(context, Action.SELECT, true)) {
            HomeFocus.claims(context, Action.SELECT, false)
            return
        }
        select(context, false)
    }

    private fun perform(context: Context, action: Action, down: Boolean) {
        if (HomeFocus.claims(context, action, down)) return
        when (action) {
            // Tab reaches everything in order, wrapping; arrows only reach neighbours.
            Action.NEXT -> DeviceDisplay.inject(KeyEvent.KEYCODE_TAB, down, 0)
            Action.PREVIOUS -> DeviceDisplay.inject(
                KeyEvent.KEYCODE_TAB, down, KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON,
            )
            Action.UP -> DeviceDisplay.key(context, KeyEvent.KEYCODE_DPAD_UP, down)
            Action.DOWN -> DeviceDisplay.key(context, KeyEvent.KEYCODE_DPAD_DOWN, down)
            Action.LEFT -> DeviceDisplay.key(context, KeyEvent.KEYCODE_DPAD_LEFT, down)
            Action.RIGHT -> DeviceDisplay.key(context, KeyEvent.KEYCODE_DPAD_RIGHT, down)
            Action.SELECT -> select(context, down)
            Action.BACK -> {
                if (down) ScreenStream.current?.cue(true)
                DeviceDisplay.key(context, KeyEvent.KEYCODE_BACK, down)
            }
            Action.HOME -> DeviceDisplay.key(context, KeyEvent.KEYCODE_HOME, down)
            Action.VOICE -> DeviceDisplay.key(context, KeyEvent.KEYCODE_VOICE_ASSIST, down)
            Action.NAVBAR, Action.NONE -> {}
        }
    }

    /** Sent on release, held [SELECT_HOLD_MS]. */
    private fun select(context: Context, down: Boolean) {
        if (down) return
        ScreenStream.current?.cue(false)
        DeviceDisplay.key(context, KeyEvent.KEYCODE_DPAD_CENTER, true)
        handler.postDelayed({ DeviceDisplay.key(context, KeyEvent.KEYCODE_DPAD_CENTER, false) }, SELECT_HOLD_MS)
    }
}
