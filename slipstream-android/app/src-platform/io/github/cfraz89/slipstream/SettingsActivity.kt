package io.github.cfraz89.slipstream

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue

/** The board's settings, shown on the head unit. No system bar setting: the board has its own. */
class SettingsActivity : ComponentActivity(), ProfileEditor {
    /** No profile picker on the board. */
    override val editingProfile: String get() = Profiles.default(this).id

    /** Bumped to re-read settings. */
    private var revision by mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setDecorFitsSystemWindows(false)
        setContent {
            SlipstreamTheme {
                key(revision) {
                    Page({ TopBar("Motopod", onBack = { finish() }) }) {
                        Heading("Connection")
                        SectionCard(MaterialTheme.colorScheme.surfaceContainer) {
                            OnConnectRow()
                            ScaleRow { revision++ }
                        }
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        revision++
    }
}
