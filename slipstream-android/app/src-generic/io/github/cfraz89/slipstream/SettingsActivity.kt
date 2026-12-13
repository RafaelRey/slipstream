package io.github.cfraz89.slipstream

import android.Manifest
import android.app.NotificationManager
import android.bluetooth.BluetoothAdapter
import android.content.ComponentName
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToDown
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.RadioButton
import androidx.compose.ui.semantics.Role
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import io.github.cfraz89.slipstream.aa.AndroidAuto
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Profiles and their settings. */
class SettingsActivity : ComponentActivity(), ProfileEditor {

    /** Null for the profile list. */
    private var editing by mutableStateOf<String?>(null)
    override val editingProfile: String? get() = editing

    companion object {
        private const val STATE_EDITING = "editing"
        /** A profile id to open straight into; back then closes settings. */
        const val EXTRA_PROFILE = "io.github.cfraz89.slipstream.settings.PROFILE"
        private const val DISCOVERABLE_SECONDS = 300

        val PERMISSIONS = arrayOf(
            Manifest.permission.BLUETOOTH_CONNECT,
            Manifest.permission.BLUETOOTH_SCAN,
            Manifest.permission.BLUETOOTH_ADVERTISE,
            Manifest.permission.NEARBY_WIFI_DEVICES,
            Manifest.permission.POST_NOTIFICATIONS,
            // The launcher shows the phone's wallpaper.
            Manifest.permission.READ_MEDIA_IMAGES,
        )
    }

    private var help by mutableStateOf<Help?>(null)

    /** Bumped by [refresh] to re-read everything. */
    private var revision by mutableIntStateOf(0)
    private var reporting by mutableStateOf(false)
    private val snackbars = SnackbarHostState()
    private var direct: String? = null

    private fun closeProfile() {
        if (editing == direct) finish() else editing = null
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        direct = intent.getStringExtra(EXTRA_PROFILE)
        editing = savedInstanceState?.getString(STATE_EDITING) ?: direct
        window.setDecorFitsSystemWindows(false)
        Profiles.global(this).registerOnSharedPreferenceChangeListener(prefsChanged)
        setContent {
            SlipstreamTheme {
                Screen()
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_EDITING, editing)
    }

    private val prefsChanged = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == "linked" || key == Profiles.KEY_ACTIVE || key == "listening") {
            runOnUiThread { revision++ }
        }
    }

    override fun onDestroy() {
        Profiles.global(this).unregisterOnSharedPreferenceChangeListener(prefsChanged)
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        refresh()
        SlipstreamMode.listen(this)
        Thread { Variant.rememberBluetoothAddress(this) }.start()
    }

    @Deprecated("Deprecated in Java")
    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        refresh()
    }

    private fun refresh() {
        Profiles.migrate(this)
        revision++
        autoSetUp()
    }

    @Composable
    private fun Screen() {
        val open = editing?.takeIf { id -> Profiles.all(this).any { it.id == id } }
        // Hoisted so the list keeps its position.
        val listScroll = rememberScrollState()
        AnimatedContent(
            open,
            transitionSpec = {
                val forward = targetState != null
                (slideInHorizontally { if (forward) it else -it / 4 } + fadeIn()) togetherWith
                    (slideOutHorizontally { if (forward) -it / 4 else it } + fadeOut())
            },
            label = "profile",
        ) { shown ->
            if (shown == null) ProfileList(listScroll) else ProfileScreen(shown)
        }
        if (reporting) ReportScreen()
        help?.let { HelpScreen(it) { help = null } }
        Box(Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp), contentAlignment = Alignment.BottomCenter) {
            SnackbarHost(snackbars)
        }
    }

    @Composable
    private fun ProfileList(scroll: ScrollState) {
        key(revision) { Page(scroll) {
            TopBar("Settings", ::finish)
            val unpaired = permissionsGranted() && bluetoothOn() && pairedDevices(this@SettingsActivity).isEmpty()
            if (unpaired) {
                Spacer(Modifier.height(12.dp))
                PairCard()
            }
            ProfilesSection(this@SettingsActivity) { editing = it }
            Heading("Help")
            HelpCard()
        } }
    }

    /** Changes to the session's profile apply mid-session. */
    @Composable
    private fun ProfileScreen(id: String) {
        BackHandler(onBack = ::closeProfile)
        val scroll = rememberScrollState()
        fun read() = Profiles.all(this).firstOrNull { it.id == id }
        // Outside the key, so typing doesn't rebuild under the text field.
        var title by remember(id) { mutableStateOf(read()?.name.orEmpty()) }
        // Outside the key, so the dim animation survives the rebuild.
        val enabled = revision.let { Profiles.enabled(this, id) }
        val dim by animateFloatAsState(if (enabled) 1f else 0.38f, label = "dim")
        // Re-read each rebuild so a just-saved name or icon isn't overwritten.
        key(revision, id) { read()?.let { profile -> Page(scroll) {
            val isDefault = Profiles.default(this@SettingsActivity).id == profile.id
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { TopBar(if (isDefault) profile.name else title.ifBlank { profile.name }, ::closeProfile) }
                if (!isDefault) DeleteProfileButton(this@SettingsActivity, profile) { editing = null }
            }
            val off = Modifier.alpha(dim).then(if (enabled) Modifier else Modifier.noTaps())
            EnabledSwitch(profile.id, isDefault)
            Column(off) {
                PreviewButtons()
                if (!isDefault) {
                    ProfileIdentity(
                        this@SettingsActivity, profile,
                        onRenamed = { title = it },
                        onChange = { revision++ },
                    )
                }
            }
            Column(off) {
                ModeCard()
                if (!isDefault) {
                    Heading("Connection")
                    HeadingNote("The head units that use this profile")
                    SettingsCard()
                }
                Heading("Phone Remote")
                HeadingNote("What controls to show on the phone during a session")
                RemoteCard()
                Heading("Switchgear")
                HeadingNote("How vehicle switchgear is mapped")
                SwitchgearCard(this@SettingsActivity)
                if (SlipstreamMode.isOn(this@SettingsActivity)) {
                    Heading("Slipstream mode")
                    SlipstreamModeCard()
                    Heading("Home screen")
                    LauncherCard(this@SettingsActivity) { revision++ }
                    Heading("System bar")
                    HeadingNote("A bar along the bottom of the head unit's screen")
                    SystemBarCard()
                } else if (AndroidAuto.installed(this@SettingsActivity)) {
                    Heading("Android Auto")
                    AndroidAutoCard()
                }
                Heading("Video")
                HeadingNote("In case automatic negotiation fails")
                SectionCard(MaterialTheme.colorScheme.surfaceContainer) {
                    VideoInsetsRow { revision++ }
                }
            }
        } } }
    }

    /** Blocks taps but not scrolling. */
    private fun Modifier.noTaps(): Modifier = pointerInput(Unit) {
        awaitPointerEventScope {
            while (true) {
                awaitPointerEvent(PointerEventPass.Initial).changes.forEach { if (it.changedToDown()) it.consume() }
            }
        }
    }

    @Composable
    private fun ModeCard() {
        val slipstream = SlipstreamMode.isOn(this)
        Heading("Mode")
        SectionCard(MaterialTheme.colorScheme.surfaceContainer) {
            listOf(
                Triple(true, "Slipstream", "Dual screen UI. Custom UI on head unit, phone becomes remote. Runs apps the same as phone."),
                Triple(false, "Android Auto", "Simplified car-centric UI, restricted app support"),
            ).forEach { (on, title, description) ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .selectable(slipstream == on, role = Role.RadioButton) {
                            SlipstreamMode.setOn(this@SettingsActivity, on, "settings")
                            revision++
                        }
                        .padding(start = 8.dp, end = 20.dp, top = 12.dp, bottom = 12.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    RadioButton(selected = slipstream == on, onClick = null, modifier = Modifier.padding(12.dp))
                    Column(Modifier.padding(top = 10.dp)) {
                        Text(title, style = MaterialTheme.typography.bodyLarge)
                        Text(description, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }

    @Composable
    private fun PairCard() {
        val colors = MaterialTheme.colorScheme
        SectionCard(
            colors.primaryContainer,
            padding = PaddingValues(start = 20.dp, end = 16.dp, top = 16.dp, bottom = 16.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    painterResource(R.drawable.ic_sl_bluetooth), null,
                    Modifier.size(20.dp), tint = colors.onPrimaryContainer,
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    "Pair your head unit",
                    color = colors.onPrimaryContainer,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Medium,
                )
            }
            listOf(
                "On the head unit, add a phone",
                "Make this phone visible",
                "Pick it on the head unit, and confirm the code",
            ).forEachIndexed { index, step ->
                Row(Modifier.padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "${index + 1}",
                        color = colors.onTertiary,
                        fontSize = 13.sp,
                        modifier = Modifier
                            .size(22.dp)
                            .background(colors.tertiary, CircleShape)
                            .wrapContentSize(Alignment.Center),
                    )
                    Spacer(Modifier.width(12.dp))
                    Text(step, color = colors.onPrimaryContainer, fontSize = 15.sp)
                }
            }
            Row(Modifier.padding(top = 14.dp)) {
                FilledButton("Make visible") {
                    startActivity(
                        Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE)
                            .putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, DISCOVERABLE_SECONDS),
                    )
                }
                PlainButton("Bluetooth settings") {
                    startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
                }
            }
        }
    }

    @Composable
    private fun SettingsCard() {
        SectionCard(MaterialTheme.colorScheme.surfaceContainer) {
            HeadUnitsRow { revision++ }
        }
    }

    @Composable
    private fun EnabledSwitch(id: String, isDefault: Boolean) {
        val context = this
        val enabled = Profiles.enabled(context, id)
        val note = when {
            isDefault && enabled -> "Connect to any device"
            isDefault -> "Don't connect to devices without a profile"
            enabled -> "Connect to devices in this profile"
            else -> "Don't connect to devices in this profile"
        }
        Row(
            Modifier
                .fillMaxWidth()
                .clickable(role = Role.Switch) {
                    Profiles.setEnabled(context, id, !enabled)
                    revision++
                }
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("Enabled", style = MaterialTheme.typography.titleMedium)
                Text(note, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            RowSwitch(enabled)
        }
    }

    @Composable
    private fun RemoteCard() {
        val context = this
        RemoteEditor {
            Variant.syncRemoteButtons(context)
            revision++
        }
    }

    @Composable
    private fun PreviewButtons() {
        val context = this
        Row(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (SlipstreamMode.isOn(context)) {
                FilledButton("Preview Display") { startActivity(Profiles.editing(context, Intent(context, PreviewActivity::class.java))) }
            }
            // Opened from the remote, back is the preview.
            if (direct == null) FilledButton("Preview Phone") { PhoneRemoteActivity.preview(context) }
        }
    }

    /** Slipstream mode only. */
    @Composable
    private fun SlipstreamModeCard() {
        SectionCard(MaterialTheme.colorScheme.surfaceContainer) {
            OnConnectRow()
            ScaleRow { revision++ }
        }
    }

    @Composable
    private fun SystemBarCard() {
        val context = this
        fun changed() {
            Session.current?.systemBarChanged()
            revision++
        }
        val on = SystemBar.isOn(context)
        SectionCard(MaterialTheme.colorScheme.surfaceContainer) {
            ListRow(Leading.Glyph(R.drawable.ic_sl_screen), "Show system bar", trailing = { RowSwitch(on) }) {
                SystemBar.setOn(context, !on)
                changed()
            }
            if (on) BarSizeRow { revision++ }
            for (part in SystemBar.Part.entries) {
                val shown = part.shown(context)
                val icon = when (part) {
                    SystemBar.Part.BUTTONS -> R.drawable.ic_sl_home
                    SystemBar.Part.SIGNAL -> R.drawable.ic_sl_signal
                    SystemBar.Part.BATTERY -> R.drawable.ic_sl_battery
                    SystemBar.Part.TEMPERATURE -> R.drawable.ic_sl_thermometer
                }
                ListRow(Leading.Glyph(icon), part.title, trailing = { RowSwitch(shown) }, enabled = on) {
                    part.setShown(context, !shown)
                    changed()
                }
            }
        }
    }

    @Composable
    private fun AndroidAutoCard() {
        val icon = remember {
            try {
                packageManager.getApplicationIcon(AndroidAuto.PACKAGE)
            } catch (e: PackageManager.NameNotFoundException) {
                null
            }
        }
        SectionCard(MaterialTheme.colorScheme.surfaceContainer) {
            ListRow(Leading.Picture(icon), "Android Auto settings", "Where its head unit server starts") {
                startActivity(AndroidAuto.settings())
            }
        }
    }

    @Composable
    private fun HelpCard() {
        val context = this
        SectionCard(MaterialTheme.colorScheme.surfaceContainer) {
            ListRow(Leading.Glyph(R.drawable.ic_sl_bug), "Report an issue", "Send details and logs of an issue") {
                reporting = true
            }
            if (Reports.configured(context)) {
                val reports = Profiles.global(context).getBoolean(Reports.PREF, true)
                ListRow(
                    Leading.Glyph(R.drawable.ic_sl_shield), "Send crash reports",
                    "Forward crash reports to Sentry", trailing = { RowSwitch(reports) },
                ) {
                    Profiles.global(context).edit().putBoolean(Reports.PREF, !reports).apply()
                    Reports.applyLater(context)
                    revision++
                }
            }
        }
    }

    /** Says what the logs contain before sending. */
    @Composable
    private fun ReportScreen() {
        val upload = remember { Reports.on() }
        var title by remember { mutableStateOf("") }
        var description by remember { mutableStateOf("") }
        fun send(email: Boolean) {
            reporting = false
            sendReport(title.trim(), description.trim(), email)
        }
        Dialog(onDismissRequest = { reporting = false }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            Page {
                TopBar("Report an issue") { reporting = false }
                Text(
                    "Provide as much detail as possible, I'll do my best to address your issue.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                )
                Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedTextField(
                        title, { title = it },
                        label = { Text("Title") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        description, { description = it },
                        label = { Text("What happened, and when?") },
                        minLines = 10,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        if (upload) TextButton(onClick = { send(true) }) { Text("Email") }
                        Spacer(Modifier.width(8.dp))
                        Button(onClick = { send(!upload) }) { Text("Send") }
                    }
                }
            }
        }
    }

    private fun notify(message: String, duration: SnackbarDuration = SnackbarDuration.Short) {
        lifecycleScope.launch {
            snackbars.currentSnackbarData?.dismiss()
            snackbars.showSnackbar(message, duration = duration)
        }
    }

    private fun sendReport(title: String, description: String, email: Boolean) {
        notify("Gathering logs…")
        Thread({
            try {
                val share = LogBundle.send(this, title, description, email)
                runOnUiThread {
                    if (share != null) {
                        snackbars.currentSnackbarData?.dismiss()
                        startActivity(share)
                    } else {
                        notify("Report sent. Thanks!")
                    }
                }
            } catch (e: java.io.IOException) {
                runOnUiThread { notify("Couldn't gather the logs: ${e.message}", SnackbarDuration.Long) }
            }
        }, "slipstream-logs").start()
    }

    private fun autoSetUp() = SetupActions.autoSetUp(this, ::refresh)

    private fun permissionsGranted() = SetupIssue.permissionsGranted(this)

    private fun bluetoothOn(): Boolean = SetupIssue.bluetoothOn(this)
}
