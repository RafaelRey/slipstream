package io.github.cfraz89.slipstream

import android.Manifest
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Intent
import io.github.cfraz89.slipstream.launcher.ShortcutStore
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.LaunchedEffect
import kotlinx.coroutines.launch
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.RadioButton
import androidx.compose.ui.semantics.Role
import androidx.compose.material3.Switch
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import io.github.cfraz89.slipstream.aa.AndroidAuto
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import androidx.compose.animation.core.EaseInCubic
import androidx.compose.animation.core.EaseOutCubic
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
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

/** Devices, profiles and help, as tabs; a device's or profile's page opens over them. */
class SettingsActivity : ComponentActivity(), ProfileEditor {

    private enum class SettingsTab(val title: String, val icon: Int) {
        DEVICES("Devices", R.drawable.ic_sl_bluetooth),
        PROFILES("Profiles", R.drawable.ic_sl_profiles),
        HELP("Help", R.drawable.ic_sl_info),
    }

    /** A profile's submenus. */
    private enum class Section(val title: String, val icon: Int) {
        REMOTE("Phone Remote", R.drawable.ic_sl_phone),
        HOME("Home screen", R.drawable.ic_sl_home),
        SYSTEM_BAR("System bar", R.drawable.ic_sl_screen),
        TASKBAR("Taskbar", R.drawable.ic_sl_apps),
    }

    private var nav: NavHostController? = null
    override val editingProfile: String?
        get() = nav?.currentBackStackEntry?.takeIf { it.destination.route == PROFILE }?.arguments?.getString(ARG_ID)
    /** The open profile's submenus. */
    private var sectionNav: NavHostController? = null
    private var tab by mutableStateOf(SettingsTab.DEVICES)

    companion object {
        private const val STATE_TAB = "tab"
        private const val TABS = "tabs"
        private const val ARG_ID = "id"
        private const val DEVICE = "device/{$ARG_ID}"
        private const val PROFILE = "profile/{$ARG_ID}"
        private const val MENU = "menu"
        /** A profile id to open straight into; back then closes settings. */
        const val EXTRA_PROFILE = "io.github.cfraz89.slipstream.settings.PROFILE"
        /** Likewise a head unit's address. */
        const val EXTRA_DEVICE = "io.github.cfraz89.slipstream.settings.DEVICE"
        /** Opens the issue report with this title. */
        const val EXTRA_REPORT = "io.github.cfraz89.slipstream.settings.REPORT"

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
    private var reportTitle = ""
    private val snackbars = SnackbarHostState()
    private var direct: String? = null
    private var directDevice: String? = null

    /** Back, or out of settings from the first page. */
    /** The page shifts away from the edge the back swipe starts at. */
    private fun swipeSign(edge: Int) = if (edge == BackEventCompat.EDGE_RIGHT) -1 else 1

    private fun back() {
        if (nav?.popBackStack() != true) finish()
    }

    private fun openDevice(address: String) = nav?.navigate("device/${Uri.encode(address)}")

    private fun openProfile(id: String) = nav?.navigate("profile/${Uri.encode(id)}")

    private fun openSection(section: Section) = sectionNav?.navigate(section.name)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        direct = intent.getStringExtra(EXTRA_PROFILE)
        directDevice = intent.getStringExtra(EXTRA_DEVICE)
        intent.getStringExtra(EXTRA_REPORT)?.let {
            reportTitle = it
            reporting = true
        }
        tab =savedInstanceState?.getString(STATE_TAB)?.let { name -> SettingsTab.entries.firstOrNull { it.name == name } } ?: SettingsTab.DEVICES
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
        outState.putString(STATE_TAB, tab.name)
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

    /** Deeper pages slide in from the right. */
    @Composable
    private fun SlidingNavHost(
        controller: NavHostController,
        start: String,
        modifier: Modifier = Modifier,
        builder: NavGraphBuilder.() -> Unit,
    ) {
        NavHost(
            controller,
            startDestination = start,
            modifier = modifier,
            enterTransition = { slideInHorizontally { it } + fadeIn() },
            exitTransition = { slideOutHorizontally { -it / 4 } + fadeOut() },
            popEnterTransition = { slideInHorizontally { -it / 4 } + fadeIn() },
            popExitTransition = { slideOutHorizontally { it } + fadeOut() },
            // Seeked by gesture progress: shrinks early, moves mostly after release.
            predictivePopEnterTransition = { edge ->
                scaleIn(tween(easing = EaseInCubic), 0.9f) +
                    slideInHorizontally(tween(easing = EaseInCubic)) { -swipeSign(edge) * it / 4 } +
                    fadeIn(tween(easing = EaseOutCubic))
            },
            predictivePopExitTransition = { edge ->
                scaleOut(tween(easing = EaseOutCubic), 0.9f) +
                    slideOutHorizontally(tween(easing = EaseInCubic)) { swipeSign(edge) * it } +
                    fadeOut(tween(easing = EaseOutCubic))
            },
            builder = builder,
        )
    }

    @Composable
    private fun Screen() {
        val controller = rememberNavController()
        nav = controller
        // Hoisted so each tab keeps its position.
        val scrolls = SettingsTab.entries.associateWith { rememberScrollState() }
        SlidingNavHost(
            controller,
            when {
                direct != null -> PROFILE
                directDevice != null -> DEVICE
                else -> TABS
            },
        ) {
            composable(TABS) { Tabs(scrolls) }
            composable(
                DEVICE,
                listOf(
                    navArgument(ARG_ID) {
                        type = NavType.StringType
                        nullable = true
                        defaultValue = directDevice
                    },
                ),
            ) { entry ->
                DeviceScreen(entry.arguments?.getString(ARG_ID).orEmpty())
            }
            composable(
                PROFILE,
                listOf(
                    navArgument(ARG_ID) {
                        type = NavType.StringType
                        nullable = true
                        defaultValue = direct
                    },
                ),
            ) { entry ->
                val id = entry.arguments?.getString(ARG_ID)
                if (id != null && Profiles.all(this@SettingsActivity).any { it.id == id }) ProfileScreen(id)
                else LaunchedEffect(Unit) { if (nav?.currentBackStackEntry == entry) back() }
            }
        }
        if (reporting) ReportScreen()
        help?.let { HelpScreen(it) { help = null } }
        Box(Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp), contentAlignment = Alignment.BottomCenter) {
            SnackbarHost(snackbars)
        }
    }

    @Composable
    private fun Tabs(scrolls: Map<SettingsTab, ScrollState>) {
        val pager = rememberPagerState(tab.ordinal) { SettingsTab.entries.size }
        val scope = rememberCoroutineScope()
        LaunchedEffect(pager.settledPage) { tab = SettingsTab.entries[pager.settledPage] }
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                TopBar("Settings", ::finish)
                PrimaryTabRow(selectedTabIndex = pager.currentPage, containerColor = MaterialTheme.colorScheme.surface) {
                    for (t in SettingsTab.entries) {
                        Tab(
                            selected = t.ordinal == pager.currentPage,
                            onClick = { scope.launch { pager.animateScrollToPage(t.ordinal) } },
                            text = { Text(t.title) },
                            icon = { Icon(painterResource(t.icon), null) },
                        )
                    }
                }
                val devices = remember(revision) { listedDevices(this@SettingsActivity) }
                Box(Modifier.weight(1f)) {
                    HorizontalPager(pager, Modifier.fillMaxSize(), verticalAlignment = Alignment.Top) { page ->
                        val shown = SettingsTab.entries[page]
                        key(revision, shown) { Column(
                            Modifier
                                .fillMaxSize()
                                .verticalScroll(scrolls.getValue(shown))
                                .padding(top = 8.dp, bottom = 96.dp),
                        ) {
                            TabContent(shown, devices)
                        } }
                    }
                    androidx.compose.animation.AnimatedVisibility(
                        pager.currentPage == SettingsTab.PROFILES.ordinal,
                        Modifier.align(Alignment.BottomEnd).padding(16.dp),
                        enter = scaleIn() + fadeIn(),
                        exit = scaleOut() + fadeOut(),
                    ) {
                        ExtendedFloatingActionButton(
                            { Text("Add profile") },
                            { Icon(painterResource(R.drawable.ic_sl_add), null) },
                            { openProfile(Profiles.add(this@SettingsActivity, "").id) },
                            containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                            contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                        )
                    }
                }
            }
        }
    }

    @Composable
    private fun ColumnScope.TabContent(shown: SettingsTab, devices: List<KnownDevice>) {
        when (shown) {
            SettingsTab.DEVICES -> if (devices.isEmpty()) NoDevices() else {
                TabNote("Devices that we have paired with. Pair a new device from the home screen.")
                DevicesList(devices) { openDevice(it) }
            }
            SettingsTab.PROFILES -> {
                TabNote("The settings used for assigned head units.")
                ProfilesList(this@SettingsActivity) { openProfile(it) }
            }
            SettingsTab.HELP -> HelpCard()
        }
    }

    @Composable
    private fun TabNote(text: String) {
        Text(
            text,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 16.dp),
        )
    }

    @Composable
    private fun DeviceScreen(address: String) {
        val scroll = rememberScrollState()
        fun read() = listedDevices(this).firstOrNull { it.address.equals(address, ignoreCase = true) }
        // Outside the key, so typing doesn't rebuild under the text field.
        var title by remember(address) { mutableStateOf(read()?.title.orEmpty()) }
        key(revision, address) { read()?.let { shown -> Page({ TopBar(title.trim().ifEmpty { shown.name }, onBack = ::back, subtitle = "Settings") }, scroll) {
            DeviceSettings(
                this@SettingsActivity, shown,
                onRenamed = { title = it },
                onChange = { revision++ },
                onEditProfile = { openProfile(it) },
            )
        } } }
    }

    /** Changes to the session's profile apply mid-session. */
    @Composable
    private fun ProfileScreen(id: String) {
        val inner = rememberNavController()
        sectionNav = inner
        val entry by inner.currentBackStackEntryAsState()
        val section = Section.entries.firstOrNull { it.name == entry?.destination?.route }
        val collapse = remember(id) { PreviewsCollapse() }
        // Outside the key, so typing doesn't rebuild under the text field.
        var title by remember(id) { mutableStateOf(Profiles.all(this).firstOrNull { it.id == id }?.name.orEmpty()) }
        fun up() {
            if (!inner.popBackStack()) back()
        }
        Surface(Modifier.fillMaxSize().nestedScroll(collapse.connection), color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                key(revision, id) { Profiles.all(this@SettingsActivity).firstOrNull { it.id == id }?.let { profile ->
                    val isDefault = Profiles.default(this@SettingsActivity).id == profile.id
                    if (section != null) {
                        TopBar(section.title, ::up, subtitle = profile.name)
                    } else {
                        TopBar(if (isDefault) profile.name else title.ifBlank { profile.name }, ::up) {
                            if (!isDefault) DeleteProfileButton(this@SettingsActivity, profile, ::back)
                        }
                    }
                    Previews(profile.id, Modifier.padding(start = 32.dp, end = 32.dp, bottom = 12.dp), collapse)
                } }
                SlidingNavHost(inner, MENU, Modifier.weight(1f)) {
                    composable(MENU) {
                        MenuPage(id) { profile, isDefault ->
                            if (!isDefault) ProfileIdentity(this@SettingsActivity, profile, onRenamed = { title = it })
                            ProfileMenu()
                        }
                    }
                    for (s in Section.entries) composable(s.name) { MenuPage(id) { _, _ -> SectionContent(s) } }
                }
            }
        }
    }

    /** One page of [ProfileScreen], re-read on each change. */
    @Composable
    private fun MenuPage(id: String, content: @Composable ColumnScope.(Profile, Boolean) -> Unit) {
        val scroll = rememberScrollState()
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.fillMaxSize().verticalScroll(scroll).padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp)) {
                key(revision, id) { Profiles.all(this@SettingsActivity).firstOrNull { it.id == id }?.let { profile ->
                    content(profile, Profiles.default(this@SettingsActivity).id == profile.id)
                } }
            }
        }
    }

    @Composable
    private fun ProfileMenu() {
        val slipstream = SlipstreamMode.isOn(this)
        Heading("Mode")
        ModeCard()
        Heading("Settings")
        SectionCard(MaterialTheme.colorScheme.surfaceContainer) {
            SectionRow(Section.REMOTE, "Controls and display")
            if (slipstream) {
                SectionRow(Section.HOME, "App, launcher and widgets")
                ListItem(
                    onClick = { startActivity(Profiles.editing(this@SettingsActivity, Intent(this@SettingsActivity, ShortcutsActivity::class.java))) },
                    leadingContent = { GlyphBadge(R.drawable.ic_sl_shortcuts) },
                    supportingContent = {
                        val count = ShortcutStore.all(this@SettingsActivity).size
                        Text(if (count == 1) "1 app" else "$count apps")
                    },
                    trailingContent = { Chevron() },
                    colors = ListItemDefaults.onCard(),
                ) { Text("Shortcuts") }
                val bar = SystemBar.isOn(this@SettingsActivity)
                SectionRow(Section.SYSTEM_BAR, "Navigation and status bar") {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Chevron()
                        VerticalDivider(Modifier.height(32.dp).padding(horizontal = 12.dp))
                        RowSwitch(bar) { setSystemBar(it) }
                    }
                }
                val taskbar = Taskbar.isOn(this@SettingsActivity)
                if (Variant.barsInDisplay(this@SettingsActivity)) SectionRow(Section.TASKBAR, "All apps and open apps") {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Chevron()
                        VerticalDivider(Modifier.height(32.dp).padding(horizontal = 12.dp))
                        RowSwitch(taskbar) {
                            Taskbar.setOn(this@SettingsActivity, it)
                            Session.current?.systemBarChanged()
                            revision++
                        }
                    }
                }
                if (AndroidAuto.installed(this@SettingsActivity)) AndroidAutoSuppressRow()
            } else if (AndroidAuto.installed(this@SettingsActivity)) {
                AndroidAutoRow()
            }
        }
    }

    @Composable
    private fun SectionRow(section: Section, supporting: String, trailing: @Composable () -> Unit = { Chevron() }) {
        ListItem(
            onClick = { openSection(section) },
            leadingContent = { GlyphBadge(section.icon) },
            supportingContent = { Text(supporting) },
            trailingContent = trailing,
            colors = ListItemDefaults.onCard(),
        ) { Text(section.title) }
    }

    private fun setSystemBar(on: Boolean) {
        SystemBar.setOn(this, on)
        Session.current?.systemBarChanged()
        revision++
    }

    @Composable
    private fun SectionContent(section: Section) {
        val card = MaterialTheme.colorScheme.surfaceContainer
        when (section) {
            Section.REMOTE -> {
                Heading("Controls")
                HeadingNote("What controls to show on the phone during a session")
                RemoteCard()
                Heading("Display")
                SectionCard(card) { RemoteDim.SettingsRows { revision++ } }
            }
            Section.HOME -> {
                LauncherCard(this) { revision++ }
                Heading("Widgets")
                WidgetsCard(this) { revision++ }
            }
            Section.SYSTEM_BAR -> SystemBarCard()
            Section.TASKBAR -> SectionCard(card) { TaskbarEdgeRow(Taskbar.isOn(this@SettingsActivity)) }
        }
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
    private fun RemoteCard() {
        RemoteEditor { revision++ }
    }

    @Composable
    private fun Previews(id: String, modifier: Modifier = Modifier, collapse: PreviewsCollapse? = null) {
        val context = remember(id) { ProfileContext(this, id) }
        ProfilePreviews(
            context,
            display = SlipstreamMode.isOn(context),
            modifier = modifier,
            onDisplay = { panel -> startActivity(Profiles.editing(context, PreviewActivity.intent(context, panel))) },
            // Opened from the remote, back is the remote.
            onPhone = { if (direct == id) finish() else PhoneRemoteActivity.preview(context) },
            collapse = collapse,
        )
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
            if (on) BarSizeRow { revision++ }
            for (part in SystemBar.Part.entries) {
                val shown = part.shown(context)
                val icon = when (part) {
                    SystemBar.Part.BUTTONS -> R.drawable.ic_sl_home
                    SystemBar.Part.SIGNAL -> R.drawable.ic_sl_signal
                    SystemBar.Part.BATTERY -> R.drawable.ic_sl_battery
                    SystemBar.Part.TEMPERATURE -> R.drawable.ic_sl_thermometer
                }
                ListItem(
                    checked = shown,
                    onCheckedChange = {
                        part.setShown(context, it)
                        changed()
                    },
                    enabled = on,
                    leadingContent = { GlyphBadge(icon, muted = !on) },
                    trailingContent = { RowSwitch(shown, on) },
                    colors = ListItemDefaults.onCard(),
                ) { Text(part.title) }
            }
        }
    }

    @Composable
    private fun androidAutoIcon() = remember {
        try {
            packageManager.getApplicationIcon(AndroidAuto.PACKAGE)
        } catch (e: PackageManager.NameNotFoundException) {
            null
        }
    }

    @Composable
    private fun AndroidAutoSuppressRow() {
        val icon = androidAutoIcon()
        val on = AndroidAutoSwitch.suppressing(this)
        var explaining by remember { mutableStateOf(false) }
        ListItem(
            checked = on,
            onCheckedChange = {
                AndroidAutoSwitch.setSuppressing(this, it)
                revision++
            },
            leadingContent = { PictureBadge(icon) },
            supportingContent = { Text("Disable Android Auto during connection") },
            trailingContent = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { explaining = true }) {
                        Icon(painterResource(R.drawable.ic_sl_info), "Why")
                    }
                    RowSwitch(on)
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
    private fun AndroidAutoRow() {
        val icon = androidAutoIcon()
        ListItem(
            onClick = { startActivity(AndroidAuto.settings()) },
            leadingContent = { PictureBadge(icon) },
            supportingContent = { Text("Manage head unit server") },
            colors = ListItemDefaults.onCard(),
        ) { Text("Android Auto settings") }
    }

    @Composable
    private fun HelpCard() {
        val context = this
        ListItem(
            onClick = {
                reportTitle = ""
                reporting = true
            },
            leadingContent = { GlyphBadge(R.drawable.ic_sl_bug) },
            supportingContent = { Text("Send details and logs of an issue") },
        ) { Text("Report an issue") }
        if (Reports.configured(context)) {
            val reports = Profiles.global(context).getBoolean(Reports.PREF, true)
            ListItem(
                checked = reports,
                onCheckedChange = {
                    Profiles.global(context).edit().putBoolean(Reports.PREF, it).apply()
                    Reports.applyLater(context)
                    revision++
                },
                leadingContent = { GlyphBadge(R.drawable.ic_sl_shield) },
                supportingContent = { Text("Forward crash reports to Sentry") },
                trailingContent = { RowSwitch(reports) },
            ) { Text("Send crash reports") }
        }
    }

    /** Says what the logs contain before sending. */
    @Composable
    private fun ReportScreen() {
        val upload = remember { Reports.on() }
        var title by remember { mutableStateOf(reportTitle) }
        var description by remember { mutableStateOf("") }
        var video by remember { mutableStateOf(false) }
        fun send(email: Boolean) {
            reporting = false
            sendReport(title.trim(), description.trim(), email, video)
        }
        Dialog(onDismissRequest = { reporting = false }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            Page({ TopBar("Report an issue", onBack = { reporting = false }) }) {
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
                    ListItem(
                        checked = video,
                        onCheckedChange = { video = it },
                        supportingContent = {
                            Text("The first seconds of the last few sessions, as sent to the head unit. Shows what was on screen.")
                        },
                        trailingContent = { RowSwitch(video) },
                        colors = ListItemDefaults.onCard(),
                    ) { Text("Include video") }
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

    private fun sendReport(title: String, description: String, email: Boolean, video: Boolean) {
        notify("Gathering logs…")
        Thread({
            try {
                val share = LogBundle.send(this, title, description, email, video)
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
