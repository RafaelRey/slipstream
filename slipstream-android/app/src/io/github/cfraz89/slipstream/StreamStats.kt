package io.github.cfraz89.slipstream

import java.util.Locale

/** A stream's frames and touches between log lines. Times in ms, on any one clock. */
class StreamStats(private var since: Long) {
    private var drawn = 0
    private var encoded = 0
    private var lastEncoded = since
    private var encodedGap = 0L
    private var presses = 0
    private var lost = 0
    private var slowestTouch = 0L
    /** The last finger lifted, until the display draws again. */
    private var lifted: Long? = null
    private var slowestAnswer = 0L

    /** The display drew a frame. */
    @Synchronized
    fun drawn(now: Long) {
        drawn++
        lifted?.let { slowestAnswer = maxOf(slowestAnswer, now - it) }
        lifted = null
    }

    @Synchronized
    fun encoded(now: Long) {
        encoded++
        encodedGap = maxOf(encodedGap, now - lastEncoded)
        lastEncoded = now
    }

    /** [delivered] to the display, from [from] to [now]. */
    @Synchronized
    fun touch(action: Int, delivered: Boolean, from: Long, now: Long) {
        if (action == Touch.DOWN) presses++
        if (!delivered) lost++
        slowestTouch = maxOf(slowestTouch, now - from)
        if (action == Touch.UP && delivered) lifted = now
    }

    /** What happened since the last call. */
    @Synchronized
    fun take(now: Long): String {
        val seconds = maxOf(now - since, 1) / 1000f
        fun rate(count: Int) = String.format(Locale.ROOT, "%.1f", count / seconds)
        val frames = "display ${rate(drawn)} fps, encoder ${rate(encoded)} fps, longest gap $encodedGap ms"
        val waiting = lifted?.let { ", unanswered for ${now - it} ms" }.orEmpty()
        val touches = if (presses == 0 && lost == 0 && slowestTouch == 0L && waiting.isEmpty()) {
            "no touches"
        } else {
            "$presses presses, $lost touch events lost, slowest delivery $slowestTouch ms, " +
                "slowest redraw after a lift $slowestAnswer ms$waiting"
        }
        since = now
        drawn = 0
        encoded = 0
        encodedGap = 0
        presses = 0
        lost = 0
        slowestTouch = 0
        slowestAnswer = 0
        return "$frames; $touches"
    }
}
