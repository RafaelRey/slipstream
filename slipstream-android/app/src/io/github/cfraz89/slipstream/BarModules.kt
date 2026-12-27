package io.github.cfraz89.slipstream

import io.github.cfraz89.slipstream.Navbar.Kind
import io.github.cfraz89.slipstream.Navbar.Part

/**
 * What each bar holds from its start, and whether it's [on]. A bar that's off keeps its modules, but
 * they're free for the other. Of the bars that are on, only one shows a module, except spacers.
 */
data class BarModules(val held: Map<Kind, List<Part>>, val on: Set<Kind>) {
    /** Empty while off; the navbar keeps a module both hold. */
    fun shown(kind: Kind): List<Part> {
        val modules = held[kind].orEmpty()
        return when {
            kind !in on -> emptyList()
            kind == Kind.STATUS -> modules.without(shown(Kind.NAVBAR))
            else -> modules
        }
    }

    fun shown(): Set<Part> = Kind.entries.flatMap(::shown).toSet()

    /** On no bar, and spacers. */
    fun available(): List<Part> = Part.entries.filter { it == Part.SPACER || it !in shown() }

    /** [modules] on [kind], taken off the other bar if that's on. */
    fun with(kind: Kind, modules: List<Part>) = copy(
        held = Kind.entries.associateWith {
            when (it) {
                kind -> modules
                in on -> shown(it).without(modules)
                else -> held[it].orEmpty()
            }
        },
    )

    /** Turned on, the status bar gives up for good what the navbar has. */
    fun turned(kind: Kind, on: Boolean): BarModules {
        val next = copy(on = if (on) this.on + kind else this.on - kind)
        return if (on) next.copy(held = next.held + (Kind.STATUS to next.settledStatus())) else next
    }

    private fun settledStatus() = if (Kind.STATUS in on) shown(Kind.STATUS) else held[Kind.STATUS].orEmpty()

    private fun List<Part>.without(others: List<Part>) = filter { it == Part.SPACER || it !in others }

    /** [held], as [parse] reads it. */
    fun format() = Kind.entries.joinToString(BARS) { kind -> held[kind].orEmpty().joinToString(PARTS) { it.name } }

    companion object {
        private const val BARS = "|"
        private const val PARTS = ","

        val DEFAULT = mapOf(
            Kind.NAVBAR to listOf(Part.BUTTONS, Part.TASKBAR),
            // The spacer puts the rest at its end.
            Kind.STATUS to listOf(Part.SPACER, Part.SIGNAL, Part.BATTERY, Part.TEMPERATURE, Part.CLOCK),
        )

        fun parse(saved: String): Map<Kind, List<Part>> = saved.split(BARS).let { bars ->
            Kind.entries.associateWith { kind ->
                bars.getOrNull(kind.ordinal).orEmpty().split(PARTS).mapNotNull { name -> Part.entries.firstOrNull { it.name == name } }
            }
        }
    }
}
