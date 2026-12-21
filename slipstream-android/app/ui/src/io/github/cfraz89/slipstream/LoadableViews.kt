@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package io.github.cfraz89.slipstream

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** [content] once loaded, the loading indicator until then, and [failed] where it couldn't be. */
@Composable
fun <T> Loaded(
    value: Loadable<T>,
    modifier: Modifier = Modifier,
    size: Dp = 48.dp,
    color: Color = MaterialTheme.colorScheme.primary,
    failed: @Composable (Throwable) -> Unit = {},
    content: @Composable (T) -> Unit,
) {
    when (value) {
        Loadable.Loading -> Loader(modifier, size, color)
        is Loadable.Failed -> failed(value.error)
        is Loadable.Loaded -> content(value.value)
    }
}

/** Material's expressive loading indicator, centred in [modifier]. */
@Composable
fun Loader(modifier: Modifier = Modifier, size: Dp = 48.dp, color: Color = MaterialTheme.colorScheme.primary) {
    Box(modifier, contentAlignment = Alignment.Center) {
        LoadingIndicator(Modifier.size(size), color = color)
    }
}
