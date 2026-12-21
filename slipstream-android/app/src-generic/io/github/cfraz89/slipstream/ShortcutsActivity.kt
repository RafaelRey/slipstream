package io.github.cfraz89.slipstream

import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import io.github.cfraz89.slipstream.launcher.ShortcutStore
import io.github.cfraz89.slipstream.ui.R
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** Home's shortcuts, which its grid shows row by row in this order. */
class ShortcutsActivity : ComponentActivity(), ProfileEditor {
    override val editingProfile: String? get() = intent.getStringExtra(Profiles.EXTRA_PROFILE)

    private val shortcuts = mutableStateListOf<ComponentName>()
    private val snackbars = SnackbarHostState()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setDecorFitsSystemWindows(false)
        shortcuts += ShortcutStore.all(this)
        save()
        setContent {
            SlipstreamTheme {
                val add = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
                    val pkg = result.data?.getStringExtra(AppPickerActivity.EXTRA_PACKAGE) ?: return@rememberLauncherForActivityResult
                    packageManager.getLaunchIntentForPackage(pkg)?.component?.takeIf { it !in shortcuts }?.let {
                        shortcuts += it
                        save()
                    }
                }
                Box(Modifier.fillMaxSize()) {
                    Page({ TopBar("Favourites", onBack = { finish() }) }) {
                        HeadingNote("Shown on home in this order. Drag to reorder, swipe away to remove.")
                        if (shortcuts.isNotEmpty()) SectionCard(MaterialTheme.colorScheme.surfaceContainer) { List() }
                        // Clear of the button.
                        Spacer(Modifier.height(80.dp))
                    }
                    ExtendedFloatingActionButton(
                        { Text("Add favourite") },
                        { Icon(painterResource(R.drawable.ic_sl_add), null) },
                        {
                            add.launch(
                                Profiles.editing(this@ShortcutsActivity, Intent(this@ShortcutsActivity, AppPickerActivity::class.java))
                                    .putExtra(AppPickerActivity.EXTRA_CURRENT, null as String?),
                            )
                        },
                        Modifier.align(Alignment.BottomEnd).navigationBarsPadding().padding(16.dp),
                        containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                        contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                    )
                    SnackbarHost(snackbars, Modifier.align(Alignment.BottomCenter).navigationBarsPadding())
                }
            }
        }
    }

    /** Dragged by the handle, swiped away to remove. */
    @Composable
    private fun List() {
        var dragging by remember { mutableStateOf<ComponentName?>(null) }
        var offset by remember { mutableFloatStateOf(0f) }
        val heights = remember { HashMap<ComponentName, Int>() }
        val scope = rememberCoroutineScope()
        for (component in shortcuts) key(component) {
            val lifted = component == dragging
            val swipe = rememberSwipeToDismissBoxState()
            SwipeToDismissBox(
                swipe,
                backgroundContent = {
                    if (swipe.dismissDirection != SwipeToDismissBoxValue.Settled) {
                        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.errorContainer))
                    }
                },
                modifier = Modifier
                    .onSizeChanged { heights[component] = it.height }
                    .then(if (lifted) Modifier.zIndex(1f).offset { IntOffset(0, offset.roundToInt()) }.shadow(8.dp) else Modifier),
                onDismiss = {
                    val at = shortcuts.indexOf(component)
                    shortcuts.remove(component)
                    save()
                    scope.launch {
                        val undo = snackbars.showSnackbar(
                            "Removed ${label(component) ?: component.packageName}", "Undo", duration = SnackbarDuration.Short,
                        )
                        if (undo == SnackbarResult.ActionPerformed && component !in shortcuts) {
                            shortcuts.add(at.coerceAtMost(shortcuts.size), component)
                            save()
                        }
                    }
                },
            ) {
                ListItem(
                    // Opaque, over the swipe's background.
                    modifier = Modifier.background(MaterialTheme.colorScheme.surfaceContainer),
                    leadingContent = { PictureBadge(runCatching { packageManager.getActivityIcon(component) }.getOrNull()) },
                    trailingContent = {
                        Icon(
                            painterResource(R.drawable.ic_sl_drag), "Reorder",
                            Modifier.padding(12.dp).pointerInput(component) {
                                detectDragGestures(
                                    onDragStart = { dragging = component; offset = 0f },
                                    onDragEnd = { dragging = null; offset = 0f; save() },
                                    onDragCancel = { dragging = null; offset = 0f; save() },
                                ) { change, amount ->
                                    change.consume()
                                    offset += amount.y
                                    val at = shortcuts.indexOf(component)
                                    val next = shortcuts.getOrNull(at + 1)
                                    val previous = shortcuts.getOrNull(at - 1)
                                    // Swaps once past half the neighbour, keeping the row under the finger.
                                    if (next != null && offset > (heights[next] ?: 0) / 2f) {
                                        offset -= heights[next] ?: 0
                                        shortcuts.add(at + 1, shortcuts.removeAt(at))
                                    } else if (previous != null && offset < -(heights[previous] ?: 0) / 2f) {
                                        offset += heights[previous] ?: 0
                                        shortcuts.add(at - 1, shortcuts.removeAt(at))
                                    }
                                }
                            },
                        )
                    },
                    colors = ListItemDefaults.onCard(),
                ) { Text(label(component) ?: component.packageName) }
            }
        }
    }

    private fun save() = ShortcutStore.setAll(this, shortcuts.toList())

    private fun label(component: ComponentName): String? =
        runCatching { packageManager.getActivityInfo(component, 0).loadLabel(packageManager).toString() }.getOrNull()
}
