package io.github.cfraz89.slipstream.launcher

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.scaleIn
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import java.lang.ref.WeakReference

/** The app drawer over whatever's on the display, opened from Slipstream's taskbar. */
class AllAppsActivity : ComponentActivity() {
    companion object {
        private const val SHOW_MS = 220
        private const val START_SCALE = 1.06f

        @Volatile private var showing = WeakReference<AllAppsActivity>(null)

        /** False where it isn't showing. */
        fun close(): Boolean {
            val activity = showing.get() ?: return false
            activity.runOnUiThread { activity.finish() }
            return true
        }
    }

    private var apps by mutableStateOf(emptyList<AppEntry>())
    private var shown by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setDecorFitsSystemWindows(false)
        Thread({
            val all = AppRepository.launchableApps(this)
            runOnUiThread { if (!isDestroyed) apps = all }
        }, "slipstream-apps").start()
        setContent {
            LauncherTheme {
                LaunchedEffect(Unit) { shown = true }
                AnimatedVisibility(
                    shown,
                    enter = fadeIn(tween(SHOW_MS)) +
                        scaleIn(tween(SHOW_MS, easing = FastOutSlowInEasing), initialScale = START_SCALE),
                ) {
                    AppDrawer(stringResource(R.string.all_apps), apps, ::finish) {
                        if (AppRepository.launch(this@AllAppsActivity, it.component)) finish()
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        showing = WeakReference(this)
    }

    /** Gone once anything else comes over it. */
    override fun onStop() {
        if (showing.get() === this) showing = WeakReference(null)
        super.onStop()
        finish()
    }
}
