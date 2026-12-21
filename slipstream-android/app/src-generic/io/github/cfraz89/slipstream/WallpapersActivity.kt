package io.github.cfraz89.slipstream

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import io.github.cfraz89.slipstream.launcher.Wallpapers
import io.github.cfraz89.slipstream.ui.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Picks the profile's wallpaper from the phone's and those imported. */
class WallpapersActivity : ComponentActivity(), ProfileEditor {
    override val editingProfile: String? get() = intent.getStringExtra(Profiles.EXTRA_PROFILE)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setDecorFitsSystemWindows(false)
        setContent { SlipstreamTheme { Screen() } }
    }

    @OptIn(ExperimentalFoundationApi::class)
    @Composable
    private fun Screen() {
        val context = this
        var images by remember { mutableStateOf(Wallpapers.imported(context)) }
        var chosen by remember { mutableStateOf(Wallpapers.choice(context)) }
        var deleting by remember { mutableStateOf<String?>(null) }
        val scope = rememberCoroutineScope()
        fun choose(id: String) {
            Wallpapers.choose(context, id)
            chosen = id
        }
        val add = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val uri = result.data?.data
            if (result.resultCode != Activity.RESULT_OK || uri == null) return@rememberLauncherForActivityResult
            scope.launch {
                val id = withContext(Dispatchers.IO) { Wallpapers.import(context, uri) } ?: return@launch
                images = Wallpapers.imported(context)
                choose(id)
            }
        }
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            Box(Modifier.fillMaxSize().safeDrawingPadding()) {
                Column(Modifier.fillMaxSize()) {
                    TopBar("Wallpaper", onBack = { finish() })
                    LazyVerticalGrid(
                        GridCells.Adaptive(160.dp),
                        Modifier.weight(1f),
                        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 96.dp),
                        horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(12.dp),
                        verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(12.dp),
                    ) {
                        items(listOf(Wallpapers.PHONE) + images, key = { it }) { id ->
                            Column {
                                WallpaperThumb(
                                    context, id,
                                    Modifier.fillMaxWidth().combinedClickable(
                                        onClick = { choose(id) },
                                        onLongClick = { if (id != Wallpapers.PHONE) deleting = id },
                                    ),
                                    selected = id == chosen,
                                )
                                if (id == Wallpapers.PHONE) {
                                    Text(
                                        "Phone wallpaper", Modifier.padding(top = 6.dp, start = 4.dp),
                                        style = MaterialTheme.typography.labelLarge,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }
                ExtendedFloatingActionButton(
                    { Text("Add wallpaper") },
                    { Icon(painterResource(R.drawable.ic_sl_add), null) },
                    {
                        val pick = Intent(Intent.ACTION_GET_CONTENT).setType("image/*").addCategory(Intent.CATEGORY_OPENABLE)
                        add.launch(Intent.createChooser(pick, "Add wallpaper"))
                    },
                    Modifier.align(Alignment.BottomEnd).padding(16.dp),
                    containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                    contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                )
            }
        }
        deleting?.let { id ->
            AlertDialog(
                onDismissRequest = { deleting = null },
                title = { Text("Remove wallpaper?") },
                text = { Text("Profiles using it go back to the phone's wallpaper.") },
                confirmButton = {
                    TextButton({
                        Wallpapers.delete(context, id)
                        images = Wallpapers.imported(context)
                        chosen = Wallpapers.choice(context)
                        deleting = null
                    }) { Text("Remove") }
                },
                dismissButton = { TextButton({ deleting = null }) { Text("Cancel") } },
            )
        }
    }

    companion object {
        fun intent(context: Context) = Profiles.editing(context, Intent(context, WallpapersActivity::class.java))
    }
}

/** Width over height, like most head units. */
const val WALLPAPER_ASPECT = 1.8f
private const val THUMB_WIDTH = 480

/** [id] as [Wallpapers.choice] gives it, cropped to a head unit's shape; outlined when [selected]. */
@Composable
fun WallpaperThumb(context: Context, id: String, modifier: Modifier = Modifier, selected: Boolean = false) {
    val image by produceState<ImageBitmap?>(null, id) {
        value = withContext(Dispatchers.IO) {
            Wallpapers.bitmap(context, id, THUMB_WIDTH, (THUMB_WIDTH / WALLPAPER_ASPECT).toInt())?.asImageBitmap()
        }
    }
    val shape = RoundedCornerShape(12.dp)
    Box(
        modifier
            .aspectRatio(WALLPAPER_ASPECT)
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
            .then(if (selected) Modifier.border(3.dp, MaterialTheme.colorScheme.primary, shape) else Modifier),
    ) {
        image?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
        if (selected) {
            Icon(
                painterResource(R.drawable.ic_sl_check), "Selected",
                Modifier.align(Alignment.TopEnd).padding(8.dp).size(24.dp)
                    .background(MaterialTheme.colorScheme.primary, CircleShape).padding(3.dp),
                tint = MaterialTheme.colorScheme.onPrimary,
            )
        }
    }
}
