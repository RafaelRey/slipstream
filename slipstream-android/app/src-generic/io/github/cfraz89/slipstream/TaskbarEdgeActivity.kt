package io.github.cfraz89.slipstream

import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

/** Where the taskbar sits. */
class TaskbarEdgeActivity : ComponentActivity(), ProfileEditor {
    override val editingProfile: String? get() = intent.getStringExtra(Profiles.EXTRA_PROFILE)

    private var chosen by mutableStateOf(Taskbar.Edge.SYSTEM_BAR)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setDecorFitsSystemWindows(false)
        chosen = Taskbar.edge(this)
        setContent {
            SlipstreamTheme {
                Page({ TopBar("Taskbar edge", onBack = { finish() }) }) {
                    Options(listOf(Taskbar.Edge.AUTO))
                    HeadingNote("System bar on portrait screens.\nLeft on landscape screens")
                    Options(listOf(Taskbar.Edge.SYSTEM_BAR, Taskbar.Edge.TOP))
                    Options(listOf(Taskbar.Edge.LEFT, Taskbar.Edge.RIGHT))
                }
            }
        }
    }

    @Composable
    private fun Options(options: List<Taskbar.Edge>) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            for (option in options) {
                EdgeSketch(option, option == chosen, Modifier.weight(1f)) { choose(option) }
            }
            repeat(COLUMNS - options.size) { Spacer(Modifier.weight(1f)) }
        }
    }

    private fun choose(edge: Taskbar.Edge) {
        chosen = edge
        Taskbar.setEdge(this, edge)
        Session.current?.systemBarChanged()
    }

    private companion object {
        const val COLUMNS = 2
    }
}

/** The taskbar in the accent colour, by the system bar along the bottom. */
@Composable
private fun EdgeSketch(edge: Taskbar.Edge, chosen: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Sketch(edge.title, chosen, edge == Taskbar.Edge.AUTO, modifier, onClick) { screen, portrait ->
        val thick = (minOf(screen.width(), screen.height()) * 0.14f).roundToInt()
        val gap = (thick * 0.3f).roundToInt()
        val system = Rect(screen.left + gap, screen.bottom - gap - thick, screen.right - gap, screen.bottom - gap)
        fill(system, colors.secondary.copy(alpha = 0.5f))
        val apps = Rect(screen.left + gap, screen.top + gap, screen.right - gap, system.top - gap)
        val bar = when (edge.takeUnless { it == Taskbar.Edge.AUTO } ?: if (portrait) Taskbar.Edge.SYSTEM_BAR else Taskbar.Edge.LEFT) {
            Taskbar.Edge.TOP -> Rect(apps).apply { bottom = top + thick }
            Taskbar.Edge.LEFT -> Rect(apps).apply { right = left + thick }
            Taskbar.Edge.RIGHT -> Rect(apps).apply { left = right - thick }
            else -> Rect(system).apply { inset((system.width() * 0.3f).roundToInt(), 0) }
        }
        fill(bar, colors.primary)
    }
}

@Composable
fun TaskbarEdgeRow(enabled: Boolean) {
    val context = LocalContext.current
    ListItem(
        onClick = { context.startActivity(Profiles.editing(context, Intent(context, TaskbarEdgeActivity::class.java))) },
        enabled = enabled,
        leadingContent = { GlyphBadge(R.drawable.ic_sl_bar_edge, muted = !enabled) },
        supportingContent = { Text(Taskbar.edge(context).title) },
        trailingContent = { Chevron() },
        colors = ListItemDefaults.onCard(),
    ) { Text("Edge") }
}
