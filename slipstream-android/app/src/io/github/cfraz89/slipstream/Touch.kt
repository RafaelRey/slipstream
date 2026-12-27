package io.github.cfraz89.slipstream

/** Panel pixels. */
fun interface Touch {
    /** False if there was nothing to take it. */
    fun touch(action: Int, pointer: Int, panelX: Float, panelY: Float): Boolean

    companion object {
        const val DOWN = 0
        const val UP = 1
        const val MOVE = 2
    }
}
