package io.github.cfraz89.slipstream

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

/** Where the navbar sits. */
class NavbarEdgeActivity : ComponentActivity(), ProfileEditor {
    override val editingProfile: String? get() = intent.getStringExtra(Profiles.EXTRA_PROFILE)

    private var chosen by mutableStateOf(Navbar.Edge.BOTTOM)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setDecorFitsSystemWindows(false)
        chosen = Navbar.edge(this)
        setContent {
            SlipstreamTheme {
                Page({ TopBar("Navbar edge", onBack = { finish() }) }) {
                    Options(listOf(Navbar.Edge.AUTO))
                    HeadingNote("Bottom on portrait screens.\nLeft on landscape screens")
                    Options(listOf(Navbar.Edge.BOTTOM, Navbar.Edge.TOP))
                    Options(listOf(Navbar.Edge.LEFT, Navbar.Edge.RIGHT))
                }
            }
        }
    }

    @Composable
    private fun Options(options: List<Navbar.Edge>) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            for (option in options) {
                EdgeSketch(option, option == chosen, Modifier.weight(1f)) { choose(option) }
            }
            repeat(COLUMNS - options.size) { Spacer(Modifier.weight(1f)) }
        }
    }

    private fun choose(edge: Navbar.Edge) {
        chosen = edge
        Navbar.setEdge(this, edge)
        Session.current?.navbarChanged()
    }

    private companion object {
        const val COLUMNS = 2
    }
}

/** The navbar in the accent colour. */
@Composable
private fun EdgeSketch(edge: Navbar.Edge, chosen: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Sketch(edge.title, chosen, edge == Navbar.Edge.AUTO, modifier, onClick) { screen, portrait ->
        val thick = (minOf(screen.width(), screen.height()) * 0.14f).roundToInt()
        val gap = (thick * 0.3f).roundToInt()
        val inner = Rect(screen).apply { inset(gap, gap) }
        val bar = when (edge.takeUnless { it == Navbar.Edge.AUTO } ?: if (portrait) Navbar.Edge.BOTTOM else Navbar.Edge.LEFT) {
            Navbar.Edge.TOP -> Rect(inner).apply { bottom = top + thick }
            Navbar.Edge.LEFT -> Rect(inner).apply { right = left + thick }
            Navbar.Edge.RIGHT -> Rect(inner).apply { left = right - thick }
            else -> Rect(inner).apply { top = bottom - thick }
        }
        fill(bar, colors.primary)
    }
}

@Composable
fun NavbarEdgeRow() {
    val context = LocalContext.current
    ListItem(
        onClick = { context.startActivity(Profiles.editing(context, Intent(context, NavbarEdgeActivity::class.java))) },
        leadingContent = { GlyphBadge(R.drawable.ic_sl_bar_edge) },
        supportingContent = { Text(Navbar.edge(context).title) },
        trailingContent = { Chevron() },
        colors = ListItemDefaults.onCard(),
    ) { Text("Edge") }
}
