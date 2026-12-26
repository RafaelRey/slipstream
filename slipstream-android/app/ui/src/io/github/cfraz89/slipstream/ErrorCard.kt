package io.github.cfraz89.slipstream

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.cfraz89.slipstream.ui.R

/** The standard error: what failed and why. For failures only; something the user has yet to set up is a setup issue. */
@Composable
fun ErrorCard(
    title: String,
    reason: String?,
    onReport: () -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
    font: FontFamily? = null,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier.widthIn(max = 420.dp).fillMaxWidth().semantics { liveRegion = LiveRegionMode.Assertive },
        shape = RoundedCornerShape(20.dp),
        color = colors.errorContainer,
        contentColor = colors.onErrorContainer,
    ) {
        Column(Modifier.padding(start = 20.dp, end = 20.dp, top = 20.dp, bottom = 16.dp)) {
            Row {
                Icon(painterResource(R.drawable.ic_sl_warning), "Error", Modifier.size(26.dp))
                Spacer(Modifier.width(16.dp))
                Column {
                    Text(title, fontSize = 21.sp, fontWeight = FontWeight.SemiBold, fontFamily = font)
                    if (reason != null) {
                        Spacer(Modifier.height(4.dp))
                        Text(reason, fontSize = 16.sp, fontWeight = FontWeight.Medium, fontFamily = font)
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(
                    onReport, Modifier.heightIn(min = 52.dp),
                    colors = ButtonDefaults.textButtonColors(contentColor = colors.onErrorContainer),
                ) { Text("Report issue", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, fontFamily = font) }
                Button(
                    onRetry, Modifier.heightIn(min = 52.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = colors.onErrorContainer, contentColor = colors.errorContainer),
                ) { Text("Retry", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, fontFamily = font) }
            }
        }
    }
}
