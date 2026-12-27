package io.github.cfraz89.slipstream

/** Which apps sit in home's docks, which take the keys, and which reopen. */
object Docking {
    /** Docked apps switched to, by when, sit with the others while they run; [graceMs] lets one start. */
    fun undocked(undocked: Map<String, Long>, running: Set<String>, now: Long, graceMs: Long) =
        undocked.filter { (app, at) -> app in running || now - at < graceMs }

    fun docked(app: String?, docks: Set<String>, undocked: Map<String, Long>) = app in docks && app !in undocked

    /** An app over home hides it, unless it's docked. */
    fun coversHome(top: String?, docks: Set<String>, undocked: Map<String, Long>, appId: String) =
        top != null && top != appId && !docked(top, docks, undocked)

    /**
     * With [keys] null, home takes them only when on [top] and every docked app takes them; otherwise
     * only home ([appId]) or that app does. Undocked apps always do; null leaves a task as it is.
     */
    fun focusable(home: Boolean, top: Boolean, app: String?, docked: Boolean, wasManaged: Boolean, keys: String?, appId: String) =
        when {
            home -> if (keys == null) top else keys == appId
            docked -> keys == null || keys == app
            wasManaged -> true
            else -> null
        }

    enum class Open { RAISE, LAUNCH, STARTING }

    /** A task already on the display is raised; one launched within [gapMs] is still starting. */
    fun open(onDisplay: Boolean, launchedAt: Long?, now: Long, gapMs: Long) = when {
        onDisplay -> Open.RAISE
        launchedAt != null && now - launchedAt < gapMs -> Open.STARTING
        else -> Open.LAUNCH
    }

    /** Docked apps out of view, while home shows, at most once each [gapMs]. */
    fun toReopen(
        docks: List<String>,
        undocked: Map<String, Long>,
        visible: Set<String>,
        homeShows: Boolean,
        reopened: Map<String, Long>,
        now: Long,
        gapMs: Long,
    ) = if (!homeShows) {
        emptyList()
    } else {
        docks.filter { it !in visible && it !in undocked && now - (reopened[it] ?: 0L) >= gapMs }
    }
}
