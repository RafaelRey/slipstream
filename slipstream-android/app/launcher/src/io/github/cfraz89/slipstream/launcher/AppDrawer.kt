package io.github.cfraz89.slipstream.launcher

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.dimensionResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import io.github.cfraz89.slipstream.DrawableImage
import io.github.cfraz89.slipstream.Loadable
import io.github.cfraz89.slipstream.Loaded

/** Every launchable app. Without [sheet] it fills a window already drawn as one. */
@Composable
fun AppDrawer(
    apps: Loadable<List<AppEntry>>,
    sheet: Boolean = true,
    onChoose: (AppEntry) -> Unit,
) {
    val corner = dimensionResource(R.dimen.sheet_corner_radius)
    val shape = RoundedCornerShape(corner)
    Column(
        Modifier
            .fillMaxSize()
            .then(
                if (sheet) {
                    Modifier.systemBarsPadding().padding(dimensionResource(R.dimen.sheet_top_gap)).clip(shape).background(Palette.sheet)
                } else {
                    Modifier
                },
            ),
    ) {
        val pad = dimensionResource(R.dimen.shortcut_padding)
        val iconSize = dimensionResource(R.dimen.app_icon_size)
        Loaded(apps, Modifier.weight(1f).fillMaxWidth(), color = Palette.accent) { list ->
            LazyVerticalGrid(
                columns = GridCells.Adaptive(dimensionResource(R.dimen.app_cell_width)),
                contentPadding = PaddingValues(pad),
                modifier = Modifier.weight(1f),
            ) {
                items(list, key = { it.component.flattenToString() }) { entry ->
                    DrawerCell(entry.label, { onChoose(entry) }) {
                        DrawableImage(entry.icon, Modifier.size(iconSize))
                    }
                }
            }
        }
    }
}

@Composable
private fun DrawerCell(label: String, onClick: () -> Unit, icon: @Composable () -> Unit) {
    Column(
        Modifier
            .tappable(CardShape) { onClick() }
            .padding(dimensionResource(R.dimen.app_cell_padding)),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        icon()
        Spacer(Modifier.height(dimensionResource(R.dimen.shortcut_label_top)))
        Text(
            label,
            color = Palette.text,
            fontSize = sp(R.dimen.app_label_size),
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
