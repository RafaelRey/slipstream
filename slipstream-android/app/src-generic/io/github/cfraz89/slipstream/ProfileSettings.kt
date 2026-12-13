package io.github.cfraz89.slipstream

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import io.github.cfraz89.slipstream.ui.R as UiR

@Composable
fun ProfilesSection(context: Context, onOpen: (String) -> Unit) {
    Heading("Profiles")
    HeadingNote("Settings for each head unit. Pick one to change it")
    SectionCard(MaterialTheme.colorScheme.surfaceContainer) {
        for (profile in Profiles.all(context)) {
            ListRow(
                Leading.Glyph(profile.icon.res),
                profile.name,
                headUnitsSummary(context, profile.id),
                trailing = { Chevron() },
                supportingIcon = UiR.drawable.ic_sl_bluetooth,
            ) { onOpen(profile.id) }
        }
    }
    Row(Modifier.padding(start = 16.dp, top = 12.dp)) {
        FilledButton("Add profile") { onOpen(Profiles.add(context, "", ProfileIcon.SCREEN).id) }
    }
}

/** Every head unit seen or paired, each switched on to let it connect. */
@Composable
fun DevicesSection(context: Context, onChange: () -> Unit) {
    Heading("Devices")
    HeadingNote("Head units Slipstream may connect to")
    val paired = pairedDevices(context)
    val known = Devices.all(context)
    val devices = known + paired
        .filter { (_, address) -> known.none { it.address.equals(address, ignoreCase = true) } }
        .map { (name, address) -> KnownDevice(address, name, false) }
    SectionCard(MaterialTheme.colorScheme.surfaceContainer) {
        if (devices.isEmpty()) {
            Text(
                "None yet. A head unit shows here once it tries to connect.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(16.dp),
            )
        }
        for (device in devices) {
            ListRow(
                Leading.Glyph(UiR.drawable.ic_sl_bluetooth),
                device.name,
                (Profiles.profileOf(context, device.address) ?: Profiles.default(context)).name,
                trailing = { RowSwitch(device.enabled) },
            ) {
                if (!device.enabled && SlipstreamMode.isListening(context)) {
                    // The service enables it, and connects if it's linked.
                    context.startService(
                        Intent(context, SlipstreamService::class.java)
                            .setAction(SlipstreamService.ACTION_ENABLE)
                            .putExtra(SlipstreamService.EXTRA_ADDRESS, device.address),
                    )
                }
                Devices.setEnabled(context, device.address, device.name, !device.enabled)
                onChange()
            }
        }
    }
}

/** Not for the default. The name saves as it's typed. */
@Composable
fun ProfileIdentity(
    context: Context,
    profile: Profile,
    onRenamed: (String) -> Unit,
    onChange: () -> Unit,
) {
    var name by remember(profile.id) { mutableStateOf(profile.name) }
    val colors = MaterialTheme.colorScheme
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        OutlinedTextField(
            name,
            {
                name = it
                Profiles.update(context, profile.id, it, profile.icon)
                onRenamed(it)
            },
            Modifier.fillMaxWidth(),
            label = { Text("Name") },
            singleLine = true,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            for (choice in ProfileIcon.entries) {
                Column(
                    Modifier
                        .clip(RoundedCornerShape(16.dp))
                        .background(if (choice == profile.icon) colors.secondaryContainer else colors.surfaceContainerHigh)
                        .clickable {
                            Profiles.update(context, profile.id, name, choice)
                            onChange()
                        }
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Icon(painterResource(choice.res), null)
                    Text(choice.title, style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}

/** For the top bar. Not for the default. */
@Composable
fun DeleteProfileButton(context: Context, profile: Profile, onDeleted: () -> Unit) {
    var confirming by remember { mutableStateOf(false) }
    IconButton(onClick = { confirming = true }) {
        Icon(painterResource(UiR.drawable.ic_sl_delete), "Delete profile")
    }
    if (confirming) {
        AlertDialog(
            onDismissRequest = { confirming = false },
            title = { Text("Delete ${profile.name}?") },
            confirmButton = {
                TextButton(onClick = {
                    confirming = false
                    Profiles.remove(context, setOf(profile.id))
                    onDeleted()
                }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { confirming = false }) { Text("Cancel") } },
        )
    }
}
