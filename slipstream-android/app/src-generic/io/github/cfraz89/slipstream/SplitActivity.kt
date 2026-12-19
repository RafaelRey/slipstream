package io.github.cfraz89.slipstream

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.cfraz89.slipstream.launcher.HomeBars
import io.github.cfraz89.slipstream.launcher.Prefs
import io.github.cfraz89.slipstream.launcher.SplitLayout

/** How home's two sides share the screen. */
class SplitActivity : ComponentActivity(), ProfileEditor {
    override val editingProfile: String? get() = intent.getStringExtra(Profiles.EXTRA_PROFILE)

    private var chosen by mutableStateOf(SplitLayout.AUTO)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setDecorFitsSystemWindows(false)
        chosen = Prefs.splitLayout(this)
        setContent {
            SlipstreamTheme {
                Page({ TopBar("Split", onBack = { finish() }) }) {
                    Heading("Auto")
                    HeadingNote("Vertical on portrait screens.\nHorizontal on landscape screens")
                    Options(SplitLayout.entries.filter { it.stacked == null && it.sides > 1 })
                    Heading("Vertical")
                    Options(SplitLayout.entries.filter { it.stacked == true })
                    Heading("Horizontal")
                    Options(SplitLayout.entries.filter { it.stacked == false })
                    Heading("Single")
                    HeadingNote("One widget or app")
                    Options(listOf(SplitLayout.SINGLE))
                }
            }
        }
    }

    @Composable
    private fun Options(options: List<SplitLayout>) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            for (option in options) {
                SplitSketch(option, option == chosen, Modifier.weight(1f)) { choose(option) }
            }
            repeat(COLUMNS - options.size) { Spacer(Modifier.weight(1f)) }
        }
    }

    private fun choose(layout: SplitLayout) {
        chosen = layout
        Prefs.setSplitLayout(this, layout)
        Thread({ HomeBars.current?.relayout?.invoke() }, "slipstream-split").start()
    }

    private companion object {
        const val COLUMNS = 3
    }
}
