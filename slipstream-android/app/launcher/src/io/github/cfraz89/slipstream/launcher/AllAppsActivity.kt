package io.github.cfraz89.slipstream.launcher

import android.os.Bundle
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.cfraz89.slipstream.Loadable
import java.lang.ref.WeakReference

/** The app drawer over whatever's on the display, opened from Slipstream's taskbar. */
class AllAppsActivity : ComponentActivity() {
    companion object {
        @Volatile private var showing = WeakReference<AllAppsActivity>(null)

        /** Whether [close] would close it. */
        val isShowing get() = showing.get() != null

        /** False where it isn't showing. */
        fun close(): Boolean {
            val activity = showing.get() ?: return false
            activity.runOnUiThread { activity.finish() }
            return true
        }
    }

    private var apps by mutableStateOf<Loadable<List<AppEntry>>>(Loadable.Loading)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, R.anim.drawer_enter, 0)
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, R.anim.drawer_exit)
        }
        window.setDecorFitsSystemWindows(false)
        Thread({
            val all = Loadable.of { AppRepository.launchableApps(this) }
            runOnUiThread { if (!isDestroyed) apps = all }
        }, "slipstream-apps").start()
        setContent {
            LauncherTheme {
                AppDrawer(apps) {
                    if (AppRepository.launch(this@AllAppsActivity, it.component)) finish()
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
