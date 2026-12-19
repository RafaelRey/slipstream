package io.github.cfraz89.slipstream.launcher

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.dimensionResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import io.github.cfraz89.slipstream.DrawableImage

/** The sheet of every launchable app, on the home screen and over other apps. */
@Composable
fun AppDrawer(title: String, apps: List<AppEntry>, onClose: () -> Unit, onChoose: (AppEntry) -> Unit) {
    val corner = dimensionResource(R.dimen.sheet_corner_radius)
    val shape = RoundedCornerShape(corner)
    Column(
        Modifier
            .fillMaxSize()
            .systemBarsPadding()
            .padding(dimensionResource(R.dimen.sheet_top_gap))
            .clip(shape)
            .background(Palette.sheet),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(
                start = dimensionResource(R.dimen.status_padding),
                end = dimensionResource(R.dimen.shortcut_padding),
                top = dimensionResource(R.dimen.shortcut_padding),
            ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                title,
                style = TextStyle(
                    fontFamily = FontFamily.SansSerif,
                    fontWeight = FontWeight.Medium,
                    fontSize = sp(R.dimen.screen_title_size),
                    color = Palette.text,
                ),
                modifier = Modifier.weight(1f),
            )
            Icon(
                painterResource(io.github.cfraz89.slipstream.ui.R.drawable.ic_sl_close),
                contentDescription = stringResource(R.string.close),
                tint = Palette.text,
                modifier = Modifier
                    .size(dimensionResource(R.dimen.taskbar_button_size))
                    .tappable(CircleShape) { onClose() }
                    .padding(dimensionResource(R.dimen.icon_button_padding)),
            )
        }
        val pad = dimensionResource(R.dimen.shortcut_padding)
        LazyVerticalGrid(
            columns = GridCells.Adaptive(dimensionResource(R.dimen.app_cell_width)),
            contentPadding = PaddingValues(pad),
            modifier = Modifier.weight(1f),
        ) {
            items(apps, key = { it.component.flattenToString() }) { entry -> DrawerApp(entry) { onChoose(entry) } }
        }
    }
}

@Composable
private fun DrawerApp(entry: AppEntry, onClick: () -> Unit) {
    Column(
        Modifier
            .tappable(CardShape) { onClick() }
            .padding(dimensionResource(R.dimen.app_cell_padding)),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        DrawableImage(entry.icon, Modifier.size(dimensionResource(R.dimen.app_icon_size)))
        Spacer(Modifier.height(dimensionResource(R.dimen.shortcut_label_top)))
        Text(
            entry.label,
            color = Palette.text,
            fontSize = sp(R.dimen.app_label_size),
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
