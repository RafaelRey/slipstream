package io.github.cfraz89.slipstream.launcher

/** Preferred widths in dp at the launcher's normal text size. */
internal val HomePart.overviewWidth: Float
    get() = when (this) {
        HomePart.CLOCK -> 184f
        HomePart.WEATHER -> 144f
        HomePart.MEDIA -> 300f
    }

internal data class OverviewLayout(val rows: List<List<HomePart>>, val scale: Float, val captions: Boolean)

private const val MIN_SCALE = 0.55f
private const val MAX_SCALE = 1.5f
private const val MIN_CAPTION_SCALE = 0.75f

/** Fit the visible parts in dp, keeping media controls at least [button] high. */
internal fun overviewLayout(
    visible: List<HomePart>,
    width: Float,
    height: Float,
    clock: Float,
    button: Float,
    gap: Float,
): OverviewLayout {
    val status = visible - HomePart.MEDIA
    val arrangements = buildList {
        add(listOf(visible))
        if (visible.size == 3) add(listOf(status, listOf(HomePart.MEDIA)))
        if (visible.size > 1) add(visible.map { listOf(it) })
    }
    fun fit(rows: List<List<HomePart>>, captions: Boolean): OverviewLayout {
        val widest = rows.maxOf { row ->
            // On a row of its own, media can shed skip buttons without shrinking the clock.
            if (row.singleOrNull() == HomePart.MEDIA) 200f
            else row.fold(0f) { width, part -> width + part.overviewWidth } + gap * (row.size - 1)
        }
        val count = rows.count { row -> row.any { it != HomePart.MEDIA } }
        val statusHeight = count * (clock + if (captions) 22f else 0f) + gap * (rows.size - 1)
        val media = rows.size > count
        val total = statusHeight + if (media) button else 0f
        val scale = minOf(width / widest, height / total)
        val available = if (media && count > 0) minOf(scale, (height - button) / statusHeight) else scale
        return OverviewLayout(rows, available, captions)
    }
    val detailed = arrangements.map { fit(it, true) }.maxBy { it.scale }
    val best = if (detailed.scale >= MIN_CAPTION_SCALE) detailed else arrangements.map { fit(it, false) }.maxBy { it.scale }
    return best.copy(scale = best.scale.coerceIn(MIN_SCALE, MAX_SCALE))
}
