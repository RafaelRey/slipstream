package io.github.cfraz89.slipstream

import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import android.view.KeyEvent

/** Switchgear keys in Slipstream mode, through the profile's mapping. */
object Switchgear {
    /** The unit releases select within a few ms, too fast for the press to show. */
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
                Variant.key(context, code, down)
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
            if (action != null && Variant.homeKey(context, action, down)) return@post
            Variant.key(context, code, down)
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
                Variant.homeKey(context, Action.NAVBAR, true)
                Variant.homeKey(context, Action.NAVBAR, false)
            }.also { handler.postDelayed(it, CENTRE_HOLD_MS) }
            return
        }
        if (centreHeld) return
        if (Variant.homeKey(context, Action.SELECT, true)) {
            Variant.homeKey(context, Action.SELECT, false)
            return
        }
        select(context, false)
    }

    private fun perform(context: Context, action: Action, down: Boolean) {
        if (Variant.homeKey(context, action, down)) return
        when (action) {
            // Tab reaches everything in order, wrapping; arrows only reach neighbours.
            Action.NEXT -> Variant.inject(KeyEvent.KEYCODE_TAB, down, 0)
            Action.PREVIOUS -> Variant.inject(
                KeyEvent.KEYCODE_TAB, down, KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON,
            )
            Action.UP -> Variant.key(context, KeyEvent.KEYCODE_DPAD_UP, down)
            Action.DOWN -> Variant.key(context, KeyEvent.KEYCODE_DPAD_DOWN, down)
            Action.LEFT -> Variant.key(context, KeyEvent.KEYCODE_DPAD_LEFT, down)
            Action.RIGHT -> Variant.key(context, KeyEvent.KEYCODE_DPAD_RIGHT, down)
            Action.SELECT -> select(context, down)
            Action.BACK -> {
                if (down) ScreenStream.current?.cue(true)
                Variant.key(context, KeyEvent.KEYCODE_BACK, down)
            }
            Action.HOME -> Variant.key(context, KeyEvent.KEYCODE_HOME, down)
            Action.VOICE -> Variant.key(context, KeyEvent.KEYCODE_VOICE_ASSIST, down)
            Action.GAMEPAD_1 -> Variant.key(context, KeyEvent.KEYCODE_BUTTON_1, down)
            Action.GAMEPAD_2 -> Variant.key(context, KeyEvent.KEYCODE_BUTTON_2, down)
            Action.GAMEPAD_3 -> Variant.key(context, KeyEvent.KEYCODE_BUTTON_3, down)
            Action.GAMEPAD_4 -> Variant.key(context, KeyEvent.KEYCODE_BUTTON_4, down)
            Action.GAMEPAD_5 -> Variant.key(context, KeyEvent.KEYCODE_BUTTON_5, down)
            Action.GAMEPAD_6 -> Variant.key(context, KeyEvent.KEYCODE_BUTTON_6, down)
            Action.GAMEPAD_7 -> Variant.key(context, KeyEvent.KEYCODE_BUTTON_7, down)
            Action.GAMEPAD_8 -> Variant.key(context, KeyEvent.KEYCODE_BUTTON_8, down)
            Action.NAVBAR, Action.NONE -> {}
        }
    }

    /** Sent on release, held [SELECT_HOLD_MS]. */
    private fun select(context: Context, down: Boolean) {
        if (down) return
        ScreenStream.current?.cue(false)
        Variant.key(context, KeyEvent.KEYCODE_DPAD_CENTER, true)
        handler.postDelayed({ Variant.key(context, KeyEvent.KEYCODE_DPAD_CENTER, false) }, SELECT_HOLD_MS)
    }
}
