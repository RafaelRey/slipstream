package io.github.cfraz89.slipstream

import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import android.view.KeyEvent

/** Switchgear keys in Slipstream mode, through the profile's mapping. */
object Switchgear {
    /** The unit releases select within a few ms, too fast for the press to show. */
    private const val SELECT_HOLD_MS = 150L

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
            if (code == KeyEvent.KEYCODE_DPAD_CENTER && !down) ScreenStream.current?.cue(false)
            Variant.key(context, code, down)
        }
    }

    private fun perform(context: Context, action: Action, down: Boolean) {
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
            Action.NONE -> {}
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
