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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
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

/** A choice ahead of the apps. */
class DrawerChoice(val key: String, val label: String, val icon: Int, val onClick: () -> Unit)

/**
 * Every launchable app, after any [choices] and [shortcuts]. Without [sheet] it fills a window
 * already drawn as one; [rows] lists them compactly.
 */
@Composable
fun AppDrawer(
    title: String,
    apps: List<AppEntry>,
    onClose: () -> Unit,
    choices: List<DrawerChoice> = emptyList(),
    shortcuts: List<AppEntry> = emptyList(),
    sheet: Boolean = true,
    rows: Boolean = false,
    titled: Boolean = !rows,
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
        if (titled) Row(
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
        val iconSize = dimensionResource(if (rows) R.dimen.picker_icon_size else R.dimen.app_icon_size)
        val cell: @Composable (String, () -> Unit, @Composable () -> Unit) -> Unit =
            if (rows) { l, c, i -> DrawerRow(l, c, i) } else { l, c, i -> DrawerCell(l, c, i) }
        LazyVerticalGrid(
            columns = GridCells.Adaptive(dimensionResource(if (rows) R.dimen.picker_cell_width else R.dimen.app_cell_width)),
            contentPadding = PaddingValues(pad),
            modifier = Modifier.weight(1f),
        ) {
            val sectioned = choices.isNotEmpty() || shortcuts.isNotEmpty()
            fun header(text: String) = item(key = "header:$text", span = { GridItemSpan(maxLineSpan) }) { SectionHeader(text) }
            if (choices.isNotEmpty()) header("Widgets")
            items(choices, key = { it.key }) { choice ->
                cell(choice.label, choice.onClick) {
                    Icon(
                        painterResource(choice.icon), null,
                        tint = Palette.onTonal,
                        modifier = Modifier
                            .size(iconSize)
                            .background(Palette.tonal, CircleShape)
                            .padding(iconSize / 6),
                    )
                }
            }
            if (shortcuts.isNotEmpty()) header("Shortcuts")
            items(shortcuts, key = { "shortcut:" + it.component.flattenToString() }) { entry ->
                cell(entry.label, { onChoose(entry) }) {
                    DrawableImage(entry.icon, Modifier.size(iconSize))
                }
            }
            if (sectioned) header("Apps")
            val listed = shortcuts.map { it.component }.toSet()
            items(apps.filter { it.component !in listed }, key = { it.component.flattenToString() }) { entry ->
                cell(entry.label, { onChoose(entry) }) {
                    DrawableImage(entry.icon, Modifier.size(iconSize))
                }
            }
        }
    }
}

@Composable
private fun SectionHeader(text: String) {
    Text(
        text,
        color = Palette.text.copy(alpha = 0.7f),
        fontSize = sp(R.dimen.app_label_size) * 0.85f,
        fontWeight = FontWeight.Medium,
        modifier = Modifier.padding(
            start = dimensionResource(R.dimen.app_cell_padding),
            top = dimensionResource(R.dimen.shortcut_padding),
            bottom = dimensionResource(R.dimen.app_cell_padding) / 2,
        ),
    )
}

@Composable
private fun DrawerRow(label: String, onClick: () -> Unit, icon: @Composable () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .tappable(CardShape) { onClick() }
            .padding(dimensionResource(R.dimen.app_cell_padding)),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        icon()
        Spacer(Modifier.width(dimensionResource(R.dimen.status_icon_gap) * 1.5f))
        Text(
            label,
            color = Palette.text,
            fontSize = sp(R.dimen.app_label_size),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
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
