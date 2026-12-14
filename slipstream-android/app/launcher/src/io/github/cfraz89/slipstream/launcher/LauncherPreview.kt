package io.github.cfraz89.slipstream.launcher

import java.util.concurrent.CopyOnWriteArraySet

object LauncherPreview {
    /** Set by the preview, so back closes it at once. */
    @Volatile var onExit: (() -> Unit)? = null

    /** Null outside a preview. */
    @Volatile var profile: String? = null

    /** Told the previewed [profile] once the home screen has drawn with its wallpaper. */
    val drawn = CopyOnWriteArraySet<(String) -> Unit>()
}
