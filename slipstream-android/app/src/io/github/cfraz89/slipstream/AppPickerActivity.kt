package io.github.cfraz89.slipstream

import android.content.Intent
import android.graphics.drawable.Drawable
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import io.github.cfraz89.slipstream.ui.R

/** Picks an app: by default, the one to open on connect. */
class AppPickerActivity : ComponentActivity(), ProfileEditor {
    override val editingProfile: String? get() = intent.getStringExtra(Profiles.EXTRA_PROFILE)

    companion object {
        const val EXTRA_PACKAGE = "package"
        /** The package shown as chosen, when not the on-connect app. */
        const val EXTRA_CURRENT = "current"
        const val EXTRA_TITLE = "title"
        /** Choices listed ahead of the apps, returned as [EXTRA_PACKAGE]; with [EXTRA_WIDGET_LABELS] and [EXTRA_WIDGET_ICONS]. */
        const val EXTRA_WIDGETS = "widgets"
        const val EXTRA_WIDGET_LABELS = "widget_labels"
        const val EXTRA_WIDGET_ICONS = "widget_icons"
        /** Packages listed again ahead of the apps. */
        const val EXTRA_FAVOURITES = "favourites"
    }

    private class App(val pkg: String, val label: String, val icon: Drawable)

    private var apps by mutableStateOf<Loadable<List<App>>>(Loadable.Loading)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setDecorFitsSystemWindows(false)
        Thread({
            val found = Loadable.of(::load)
            runOnUiThread { if (!isDestroyed) apps = found }
        }, "slipstream-apps").start()
        val current = if (intent.hasExtra(EXTRA_CURRENT)) intent.getStringExtra(EXTRA_CURRENT) else Choices.current(this).split("/")[0]
        val widgets = intent.getStringArrayExtra(EXTRA_WIDGETS).orEmpty()
        val widgetLabels = intent.getStringArrayExtra(EXTRA_WIDGET_LABELS).orEmpty()
        val widgetIcons = intent.getIntArrayExtra(EXTRA_WIDGET_ICONS) ?: IntArray(0)
        val title = intent.getStringExtra(EXTRA_TITLE) ?: "Choose an app"
        val favourites = intent.getStringArrayExtra(EXTRA_FAVOURITES).orEmpty()
        setContent {
            SlipstreamTheme {
                Page({ TopBar(title, onBack = { finish() }) }) {
                    if (widgets.isNotEmpty()) {
                        Heading("Widgets")
                        SectionCard(MaterialTheme.colorScheme.surfaceContainer) {
                            widgets.forEachIndexed { i, value ->
                                Choice(value, widgetLabels[i], value == current) { GlyphBadge(widgetIcons[i]) }
                            }
                        }
                    }
                    val list = apps.getOrNull()
                    val favoured = list?.let { all -> favourites.mapNotNull { pkg -> all.firstOrNull { it.pkg == pkg } } }.orEmpty()
                    if (favoured.isNotEmpty()) {
                        Heading("Favourites")
                        SectionCard(MaterialTheme.colorScheme.surfaceContainer) {
                            favoured.forEach { app ->
                                Choice(app.pkg, app.label, app.pkg == current) { PictureBadge(app.icon) }
                            }
                        }
                    }
                    if (widgets.isNotEmpty() || favoured.isNotEmpty()) Heading("Apps") else Spacer(Modifier.height(12.dp))
                    Loaded(apps, Modifier.fillMaxWidth().padding(vertical = 32.dp)) { all ->
                        SectionCard(MaterialTheme.colorScheme.surfaceContainer) {
                            all.forEach { app ->
                                Choice(app.pkg, app.label, app.pkg == current) { PictureBadge(app.icon) }
                            }
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun Choice(value: String, label: String, chosen: Boolean, badge: @Composable () -> Unit) {
        ListItem(
            selected = chosen,
            onClick = {
                setResult(RESULT_OK, Intent().putExtra(EXTRA_PACKAGE, value))
                finish()
            },
            leadingContent = badge,
            trailingContent = if (chosen) {
                {
                    Icon(
                        painterResource(R.drawable.ic_sl_check), "Chosen",
                        tint = MaterialTheme.colorScheme.primary,
                    )
                }
            } else {
                null
            },
            colors = ListItemDefaults.onCard(),
        ) { Text(label) }
    }

    private fun load(): List<App> {
        val pm = packageManager
        val seen = mutableSetOf<String>()
        return pm.queryIntentActivities(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0,
        ).mapNotNull { info ->
            val app = info.activityInfo.applicationInfo
            if (app.packageName == packageName || !seen.add(app.packageName)) {
                null
            } else {
                App(app.packageName, app.loadLabel(pm).toString(), app.loadIcon(pm))
            }
        }.sortedBy { it.label.lowercase() }
    }
}
