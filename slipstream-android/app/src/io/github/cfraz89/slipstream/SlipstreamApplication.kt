package io.github.cfraz89.slipstream

import android.app.Application
import io.github.cfraz89.slipstream.launcher.AppRepository
import io.github.cfraz89.slipstream.launcher.LauncherPreview
import io.github.cfraz89.slipstream.launcher.Prefs
import io.github.cfraz89.slipstream.launcher.Wallpapers

/** Wires the launcher to what only the app can reach: the shell server and profile settings. */
class SlipstreamApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        Reports.apply(this)
        Server.onConnected = {
            LogFiles.applySystem(this)
            BlockAndroidAutoSwitch.serverConnected(this)
        }
        Wallpapers.phoneFramed = Shell::framedWallpaper
        AppRepository.bringOver = Shell::bringOver
        // The launcher isn't a ProfileEditor, so a preview passes its profile explicitly.
        Prefs.profile = { context -> LauncherPreview.profile?.let { Profiles.prefsOf(context, it) } ?: Profiles.prefs(context) }
        // Else home's home button opens the drawer.
        Prefs.appsButton = { context ->
            val c = LauncherPreview.profile?.let { ProfileContext(context, it) } ?: context
            !(DeviceDisplay.barsInDisplay(c) && Navbar.Part.BUTTONS in Navbar.modules(c).shown())
        }
    }
}
