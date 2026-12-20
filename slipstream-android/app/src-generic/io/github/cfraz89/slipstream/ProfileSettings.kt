package io.github.cfraz89.slipstream

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import io.github.cfraz89.slipstream.aa.AndroidAuto
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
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

/** Every head unit seen or paired. */
fun listedDevices(context: Context): List<KnownDevice> {
    val known = Devices.all(context)
    return known + pairedDevices(context)
        .filter { (_, address) -> known.none { it.address.equals(address, ignoreCase = true) } }
        .map { (name, address) -> KnownDevice(address, name, false) }
}

@Composable
fun DevicesList(devices: List<KnownDevice>, onOpen: (String) -> Unit) {
    for (device in devices) {
        val name = device.name.takeIf { it != device.title }
        ListItem(
            onClick = { onOpen(device.address) },
            leadingContent = { GlyphBadge(device.shownIcon.res) },
            supportingContent = name?.let { { Text(it) } },
            trailingContent = {
                val colors = MaterialTheme.colorScheme
                Icon(
                    painterResource(UiR.drawable.ic_sl_check),
                    if (device.enabled) "Enabled" else "Disabled",
                    tint = if (device.enabled) colors.primary else colors.onSurface.copy(alpha = 0.38f),
                )
            },
            colors = ListItemDefaults.onCard(),
        ) { Text(device.title) }
    }
}

@Composable
fun NoDevices() {
    val colors = MaterialTheme.colorScheme
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.size(144.dp)) {
            Box(
                Modifier.fillMaxSize().clip(CircleShape).background(colors.surfaceContainerHigh),
                contentAlignment = Alignment.Center,
            ) {
                Icon(painterResource(UiR.drawable.ic_sl_bike), null, Modifier.size(72.dp), tint = colors.primary)
            }
            Box(
                Modifier
                    .align(Alignment.BottomEnd)
                    .size(48.dp)
                    .clip(CircleShape)
                    .background(colors.tertiaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                Icon(painterResource(UiR.drawable.ic_sl_bluetooth), null, Modifier.size(24.dp), tint = colors.onTertiaryContainer)
            }
        }
        Spacer(Modifier.height(24.dp))
        Text("No paired devices", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(8.dp))
        Text(
            "Pair a new device from the home screen",
            style = MaterialTheme.typography.bodyMedium,
            color = colors.onSurfaceVariant,
        )
    }
}

@Composable
fun ProfilesList(context: Context, onOpen: (String) -> Unit) {
    val default = Profiles.default(context).id
    for (profile in Profiles.all(context)) {
        val units = if (profile.id == default) null else headUnitsSummary(context, profile.id)
        ListItem(
            onClick = { onOpen(profile.id) },
            leadingContent = { ProfileMiniature(context, profile.id) },
            supportingContent = units?.let {
                {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(painterResource(UiR.drawable.ic_sl_bluetooth), null, Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(it)
                    }
                }
            },
            trailingContent = { Chevron() },
            colors = ListItemDefaults.onCard(),
        ) { Text(profile.name) }
    }
}

/** Enabling while listening goes through the service, which connects it if it's linked. */
fun setDeviceEnabled(context: Context, device: KnownDevice, enabled: Boolean) {
    if (enabled && SlipstreamMode.isListening(context)) {
        context.startService(
            Intent(context, SlipstreamService::class.java)
                .setAction(SlipstreamService.ACTION_ENABLE)
                .putExtra(SlipstreamService.EXTRA_ADDRESS, device.address),
        )
    }
    Devices.setEnabled(context, device.address, device.name, enabled)
}

/** The name saves as it's typed; blank goes back to the head unit's own. */
@Composable
fun DeviceSettings(
    context: Context,
    device: KnownDevice,
    onRenamed: (String) -> Unit,
    onChange: () -> Unit,
    onEditProfile: (String) -> Unit,
) {
    var label by remember(device.address) { mutableStateOf(device.label.orEmpty()) }
    val current = Profiles.profileOf(context, device.address) ?: Profiles.default(context)
    Column(Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(SECTION_GAP)) {
        SectionCard(MaterialTheme.colorScheme.surfaceContainer) {
            ListItem(
                checked = device.enabled,
                onCheckedChange = {
                    setDeviceEnabled(context, device, it)
                    onChange()
                },
                trailingContent = { RowSwitch(device.enabled) },
                colors = ListItemDefaults.onCard(),
            ) { Text("Enabled") }
        }
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(Modifier.padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    painterResource(UiR.drawable.ic_sl_bluetooth),
                    "Bluetooth name",
                    Modifier.size(16.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.width(6.dp))
                Text(device.name, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            TextField(
                label,
                {
                    label = it
                    Devices.edit(context, device.address, device.name) { d -> d.copy(label = it.trim().ifEmpty { null }) }
                    onRenamed(it)
                },
                Modifier.fillMaxWidth(),
                label = { Text("Name") },
                placeholder = { Text(device.name) },
                singleLine = true,
            )
        }
        Section("Icon") {
            IconChooser(device.shownIcon) { icon ->
                Devices.edit(context, device.address, device.name) { it.copy(icon = icon) }
                onChange()
            }
        }
        Section("Profile") {
            fun assign(id: String) {
                Profiles.assign(context, device.address, device.name, id)
                onChange()
            }
            val config = LocalConfiguration.current
            BoxWithConstraints {
                val cardWidth = (maxWidth - CARD_GAP) / 2
                val miniature = cardWidth - CARD_PADDING * 2
                val profiles = Profiles.all(context)
                // This head unit's screen, else each profile's own.
                val panels = profiles.associate { it.id to (device.screen ?: previewPanel(context, it.id)) }
                val tallest = panels.values.maxOf { miniatureHeight(config, miniature, it) }
                val cardHeight = CARD_PADDING * 2 + tallest + CARD_NAME
                val cards = profiles.map { it as Profile? } + null
                Column(verticalArrangement = Arrangement.spacedBy(CARD_GAP)) {
                    for (pair in cards.chunked(2)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(CARD_GAP)) {
                            for (profile in pair) {
                                val modifier = Modifier.width(cardWidth).height(cardHeight)
                                if (profile == null) {
                                    NewProfileCard(modifier) {
                                        val id = Profiles.add(context, "").id
                                        assign(id)
                                        onEditProfile(id)
                                    }
                                } else {
                                    ProfileCard(
                                        context, profile, profile.id == current.id, miniature, panels.getValue(profile.id), modifier,
                                        onPick = { assign(profile.id) },
                                        onEdit = { onEditProfile(profile.id) },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
        Section("Display") {
            SectionCard(MaterialTheme.colorScheme.surfaceContainer) { DeviceDisplay(context, device) }
        }
        SectionCard(MaterialTheme.colorScheme.surfaceContainer) {
            AndroidAutoRows(context, device, onChange)
        }
        SectionCard(MaterialTheme.colorScheme.surfaceContainer) {
            SwitchgearRow(context, device)
        }
    }
}

@Composable
private fun AndroidAutoRows(context: Context, device: KnownDevice, onChange: () -> Unit) {
    val icon = remember {
        try {
            context.packageManager.getApplicationIcon(AndroidAuto.PACKAGE)
        } catch (e: PackageManager.NameNotFoundException) {
            null
        }
    }
    val supports = device.androidAuto == true
    val suppressing = supports && device.suppressAndroidAuto
    var explaining by remember { mutableStateOf(false) }
    ListItem(
        checked = supports,
        onCheckedChange = {
            Devices.edit(context, device.address, device.name) { d -> d.copy(androidAuto = it) }
            AndroidAutoSwitch.refresh(context)
            onChange()
        },
        leadingContent = { PictureBadge(icon) },
        trailingContent = { RowSwitch(supports) },
        colors = ListItemDefaults.onCard(),
    ) { Text("Supports Android Auto") }
    ListItem(
        checked = suppressing,
        onCheckedChange = {
            Devices.edit(context, device.address, device.name) { d -> d.copy(suppressAndroidAuto = it) }
            AndroidAutoSwitch.refresh(context)
            onChange()
        },
        enabled = supports,
        leadingContent = {
            Box(Modifier.size(40.dp)) {
                PictureBadge(icon)
                Box(
                    Modifier
                        .align(Alignment.BottomEnd)
                        .offset(4.dp, 4.dp)
                        .size(22.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.surfaceContainer)
                        .padding(2.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.tertiaryContainer),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        painterResource(UiR.drawable.ic_sl_pause),
                        null,
                        Modifier.size(12.dp),
                        tint = MaterialTheme.colorScheme.onTertiaryContainer,
                    )
                }
            }
        },
        supportingContent = { Text("Disable Android Auto during connection") },
        trailingContent = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { explaining = true }) {
                    Icon(painterResource(UiR.drawable.ic_sl_info), "Why")
                }
                RowSwitch(suppressing, enabled = supports)
            }
        },
        colors = ListItemDefaults.onCard(),
    ) { Text("Suppress Android Auto") }
    if (explaining) {
        AlertDialog(
            onDismissRequest = { explaining = false },
            title = { Text("Suppress Android Auto") },
            text = {
                Text(
                    "Head units that support both CarPlay and Android Auto can latch onto Android Auto " +
                        "and stop offering CarPlay. Turning Android Auto off while Slipstream connects keeps " +
                        "CarPlay connecting reliably. It's turned back on once the connection ends.",
                )
            },
            confirmButton = { TextButton(onClick = { explaining = false }) { Text("Close") } },
        )
    }
}

@Composable
private fun ProfileCard(
    context: Context,
    profile: Profile,
    selected: Boolean,
    miniature: Dp,
    panel: Pair<Int, Int>,
    modifier: Modifier,
    onPick: () -> Unit,
    onEdit: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(16.dp)
    Column(
        modifier
            .clip(shape)
            .background(if (selected) colors.secondaryContainer else colors.surfaceContainer)
            .then(if (selected) Modifier.border(2.dp, colors.primary, shape) else Modifier)
            .clickable(onClick = onPick)
            .padding(start = CARD_PADDING, end = CARD_PADDING, top = CARD_PADDING),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        ProfileMiniature(context, profile.id, miniature, panel)
        Row(Modifier.fillMaxWidth().height(CARD_NAME), verticalAlignment = Alignment.CenterVertically) {
            Text(
                profile.name,
                Modifier.weight(1f).padding(start = 4.dp),
                style = MaterialTheme.typography.titleSmall,
                color = if (selected) colors.onSecondaryContainer else colors.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Tooltipped("Edit profile") {
                IconButton(onEdit, Modifier.size(40.dp)) {
                    Icon(painterResource(UiR.drawable.ic_sl_edit), "Edit ${profile.name}", Modifier.size(20.dp))
                }
            }
        }
    }
}

@Composable
private fun NewProfileCard(modifier: Modifier, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(16.dp)
    Column(
        modifier
            .clip(shape)
            .border(1.dp, colors.outlineVariant, shape)
            .clickable(onClick = onClick),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(painterResource(UiR.drawable.ic_sl_add), null, tint = colors.tertiary)
        Text("New profile", Modifier.padding(top = 8.dp), style = MaterialTheme.typography.titleSmall)
    }
}

private val CARD_GAP = 12.dp
private val CARD_PADDING = 12.dp
private val CARD_NAME = 48.dp

@Composable
private fun Section(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            title,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 4.dp),
        )
        content()
    }
}

private val SECTION_GAP = 28.dp

@Composable
fun IconChooser(selected: DeviceIcon, onPick: (DeviceIcon) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        for (choice in DeviceIcon.entries) {
            Column(
                Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(16.dp))
                    .background(if (choice == selected) colors.secondaryContainer else colors.surfaceContainerHigh)
                    .clickable { onPick(choice) }
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Icon(painterResource(choice.res), null)
                Text(choice.title, style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

/** Not for the default. The name saves as it's typed. */
@Composable
fun ProfileIdentity(context: Context, profile: Profile, onRenamed: (String) -> Unit) {
    var name by remember(profile.id) { mutableStateOf(profile.name) }
    OutlinedTextField(
        name,
        {
            name = it
            Profiles.rename(context, profile.id, it)
            onRenamed(it)
        },
        Modifier.fillMaxWidth().padding(16.dp),
        label = { Text("Name") },
        singleLine = true,
    )
}

/** For the top bar. Not for the default. */
@Composable
fun DeleteProfileButton(context: Context, profile: Profile, onDeleted: () -> Unit) {
    var confirming by remember { mutableStateOf(false) }
    Tooltipped("Delete profile") {
        IconButton(onClick = { confirming = true }) {
            Icon(painterResource(UiR.drawable.ic_sl_delete), "Delete profile")
        }
    }
    if (confirming) {
        AlertDialog(
            onDismissRequest = { confirming = false },
            title = { Text("Delete ${profile.name}?") },
            confirmButton = {
                TextButton(onClick = {
                    confirming = false
                    Profiles.remove(context, setOf(profile.id))
                    DisplayStills.forget(context, profile.id)
                    onDeleted()
                }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { confirming = false }) { Text("Cancel") } },
        )
    }
}
