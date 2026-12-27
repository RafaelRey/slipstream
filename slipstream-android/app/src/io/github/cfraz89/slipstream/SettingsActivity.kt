package io.github.cfraz89.slipstream

import android.Manifest
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.Build
import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.ui.draw.alpha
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import android.text.format.Formatter
import androidx.compose.material3.IconButton
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.foundation.Image
import androidx.compose.material3.ButtonDefaults
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.core.graphics.drawable.toBitmap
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
import androidx.compose.animation.core.tween
import androidx.compose.ui.unit.IntOffset
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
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
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp

/** Devices, profiles and general settings, as tabs; a device's or profile's page opens over them. */
class SettingsActivity : ComponentActivity(), ProfileEditor {

    private enum class SettingsTab(val title: String, val icon: Int) {
        DEVICES("Devices", R.drawable.ic_sl_bluetooth),
        PROFILES("Profiles", R.drawable.ic_sl_profiles),
        GENERAL("General", R.drawable.ic_sl_settings),
    }

    /** A profile's submenus. */
    private enum class Section(val title: String, val icon: Int) {
        REMOTE("Phone Remote", R.drawable.ic_sl_phone),
        UI("Slipstream UI", R.drawable.ic_sl_home),
    }

    private enum class Editor(val title: String, val icon: Int) {
        LAYOUT("Layout", R.drawable.ic_sl_split_side),
        WALLPAPER("Wallpaper", R.drawable.ic_sl_wallpaper),
        FAVOURITES("Favourites", R.drawable.ic_sl_shortcuts),
        BARS("Bars",R.drawable.ic_sl_bar_edge),
        CONTROLS("Controls", R.drawable.ic_sl_remote),
        DISPLAY("Display", R.drawable.ic_sl_brightness),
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
        private const val LOGGING = "logging"
        private const val UPDATES = "updates"
        /** A profile id to open straight into; back then closes settings. */
        const val EXTRA_PROFILE = "io.github.cfraz89.slipstream.settings.PROFILE"
        /** Likewise a device's address. */
        const val EXTRA_DEVICE = "io.github.cfraz89.slipstream.settings.DEVICE"
        /** Opens the issue report with this title. */
        const val EXTRA_REPORT = "io.github.cfraz89.slipstream.settings.REPORT"

        val PERMISSIONS = arrayOf(
            Manifest.permission.BLUETOOTH_CONNECT,
            Manifest.permission.BLUETOOTH_SCAN,
            Manifest.permission.BLUETOOTH_ADVERTISE,
            Manifest.permission.NEARBY_WIFI_DEVICES,
            Manifest.permission.POST_NOTIFICATIONS,
        ) + if (Build.VERSION.SDK_INT >= 34) {
            arrayOf(
                Manifest.permission.READ_MEDIA_IMAGES,
                Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
            )
        } else {
            // Android 13 grants full access with READ_MEDIA_IMAGES.
            arrayOf(Manifest.permission.READ_MEDIA_IMAGES)
        }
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
        Thread { BluetoothAddress.read(this) }.start()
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
        val slide = MaterialTheme.motionScheme.defaultSpatialSpec<IntOffset>()
        val fade = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()
        NavHost(
            controller,
            startDestination = start,
            modifier = modifier,
            enterTransition = { slideInHorizontally(slide) { it } + fadeIn(fade) },
            exitTransition = { slideOutHorizontally(slide) { -it / 4 } + fadeOut(fade) },
            popEnterTransition = { slideInHorizontally(slide) { -it / 4 } + fadeIn(fade) },
            popExitTransition = { slideOutHorizontally(slide) { it } + fadeOut(fade) },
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
            composable(LOGGING) { LoggingScreen() }
            composable(UPDATES) { UpdatesScreen() }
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
                                .padding(start = pageMargin, end = pageMargin, top = pageMargin, bottom = 96.dp),
                        ) {
                            TabContent(shown, devices)
                        } }
                    }
                    androidx.compose.animation.AnimatedVisibility(
                        pager.currentPage == SettingsTab.PROFILES.ordinal,
                        Modifier.align(Alignment.BottomEnd).padding(pageMargin),
                        enter = scaleIn(MaterialTheme.motionScheme.fastSpatialSpec()) + fadeIn(MaterialTheme.motionScheme.fastEffectsSpec()),
                        exit = scaleOut(MaterialTheme.motionScheme.fastSpatialSpec()) + fadeOut(MaterialTheme.motionScheme.fastEffectsSpec()),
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
            SettingsTab.DEVICES -> {
                if (devices.isEmpty()) NoDevices() else {
                    TabNote("Devices that we have paired with. Pair a new device from the home screen.")
                    SegmentedList { DevicesList(devices) { openDevice(it) } }
                }
            }
            SettingsTab.PROFILES -> {
                TabNote("The settings used for assigned devices.")
                SegmentedList { ProfilesList(this@SettingsActivity) { openProfile(it) } }
            }
            SettingsTab.GENERAL -> {
                SegmentedList {
                    if (AndroidAuto.installed(this@SettingsActivity)) BlockAndroidAutoRow(this@SettingsActivity)
                    UpdatesRow()
                }
                Spacer(Modifier.height(24.dp))
                SegmentedList { ReportingRows() }
            }
        }
    }

    @Composable
    private fun TabNote(text: String) {
        Text(
            text,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
            modifier = Modifier.padding(bottom = HEADING_GAP),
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
    @OptIn(ExperimentalSharedTransitionApi::class)
    @Composable
    private fun ProfileScreen(id: String) {
        val inner = rememberNavController()
        sectionNav = inner
        val entry by inner.currentBackStackEntryAsState()
        val section = Section.entries.firstOrNull { it.name == entry?.destination?.route }
        // Outside the key, so typing doesn't rebuild under the text field.
        var title by remember(id) { mutableStateOf(Profiles.all(this).firstOrNull { it.id == id }?.name.orEmpty()) }
        fun up() {
            if (!inner.popBackStack()) back()
        }
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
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
                } }
                SharedTransitionLayout(Modifier.weight(1f)) {
                    SlidingNavHost(inner, MENU) {
                        composable(MENU) {
                            MenuPage(id, PaddingValues(start = pageMargin, end = pageMargin, top = 8.dp, bottom = 24.dp)) { profile, isDefault ->
                                ModeCard()
                                Previews(profile.id, null, Modifier.padding(vertical = 8.dp), page = this@composable)
                                if (!isDefault) ProfileIdentity(this@SettingsActivity, profile, onRenamed = { title = it })
                            }
                        }
                        for (s in Section.entries) composable(s.name) {
                            Workspace(id, s, this@composable)
                        }
                    }
                }
            }
        }
    }

    /** One page of [ProfileScreen], re-read on each change. */
    @Composable
    private fun MenuPage(
        id: String,
        padding: PaddingValues = PaddingValues(pageMargin),
        content: @Composable ColumnScope.(Profile, Boolean) -> Unit,
    ) {
        val scroll = rememberScrollState()
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.fillMaxSize().verticalScroll(scroll).padding(padding)) {
                key(revision, id) { Profiles.all(this@SettingsActivity).firstOrNull { it.id == id }?.let { profile ->
                    content(profile, Profiles.default(this@SettingsActivity).id == profile.id)
                } }
            }
        }
    }

    @OptIn(ExperimentalSharedTransitionApi::class)
    @Composable
    private fun SharedTransitionScope.Workspace(id: String, section: Section, page: AnimatedVisibilityScope) {
        val context = this@SettingsActivity
        val tools = when (section) {
            Section.UI -> listOf(Editor.LAYOUT, Editor.WALLPAPER, Editor.FAVOURITES, Editor.BARS)
            Section.REMOTE -> listOf(Editor.CONTROLS, Editor.DISPLAY)
        }
        var tool by rememberSaveable(id, section) { mutableStateOf(tools.first()) }
        val panel = previewScreen ?: remember(id) { previewPanel(context, id) }
        var draft by remember(tool) { mutableStateOf<List<List<RemoteControl>>?>(null) }
        val bars = remember(id) { BarsSettings(ProfileContext(context, id)) }
        val layer = rememberGraphicsLayer()
        val thumbnail = remember(layer) { Thumbnail(layer) }
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val previewHeight = minOf(224.dp, maxHeight * 0.32f)
            Column {
                Box(Modifier.fillMaxWidth().height(previewHeight).padding(bottom = 8.dp), contentAlignment = Alignment.Center) {
                    Previews(
                        id, section, Modifier.padding(horizontal = 24.dp), page,
                        bars = bars, editingBars = tool == Editor.BARS, draft = draft, thumbnail = thumbnail,
                    )
                    Box(Modifier.align(Alignment.BottomEnd).padding(end = pageMargin)) {
                        Tooltipped("Preview") {
                            SmallFloatingActionButton({
                                when (section) {
                                    Section.UI -> previewDisplay(id, thumbnail)
                                    Section.REMOTE -> previewPhone(id, thumbnail)
                                }
                            }) { Icon(painterResource(R.drawable.ic_sl_zoom_in), "Preview") }
                        }
                    }
                }
                PrimaryTabRow(selectedTabIndex = tools.indexOf(tool), containerColor = MaterialTheme.colorScheme.surface) {
                    tools.forEach { item ->
                        Tab(tool == item, { tool = item }) {
                            Icon(painterResource(item.icon), null, Modifier.padding(top = 8.dp).size(22.dp))
                            Text(item.title, Modifier.padding(top = 4.dp, bottom = 8.dp), style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    when (tool) {
                        Editor.BARS -> bars.Editor(panel)
                        Editor.WALLPAPER -> WallpaperEditor(context)
                        Editor.FAVOURITES -> FavouritesEditor(context)
                        Editor.LAYOUT -> MenuPage(id) { _, _ -> LayoutEditor(context, panel) }
                        Editor.CONTROLS -> MenuPage(id) { _, _ ->
                            HeadingNote("Hold and drag controls to arrange them")
                            RemoteEditor({ draft = it }) { revision++ }
                        }
                        Editor.DISPLAY -> MenuPage(id) { _, _ ->
                            SegmentedList { RemoteDim.SettingsRows { revision++ } }
                        }
                    }
                }
            }
        }
    }

    /** Slipstream or Android Auto, with what the chosen one is under it. */
    @Composable
    private fun ModeCard() {
        val slipstream = SlipstreamMode.isOn(this)
        var explaining by remember { mutableStateOf(false) }
        val icons = remember {
            MODES.associate { mode ->
                val pkg = if (mode.slipstream) packageName else AndroidAuto.PACKAGE
                mode.slipstream to try {
                    packageManager.getApplicationIcon(pkg).toBitmap().asImageBitmap()
                } catch (e: PackageManager.NameNotFoundException) {
                    null
                }
            }
        }
        SectionCard(
            MaterialTheme.colorScheme.surfaceContainer,
            Modifier.padding(top = 8.dp, bottom = 8.dp),
            PaddingValues(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 16.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Mode", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Tooltipped("About modes") {
                    IconButton({ explaining = true }) { Icon(painterResource(R.drawable.ic_sl_info), "About modes") }
                }
            }
            ConnectedChoice(
                MODES, MODES.first { it.slipstream == slipstream },
                {
                    SlipstreamMode.setOn(this@SettingsActivity, it.slipstream, "settings")
                    revision++
                },
                Modifier.fillMaxWidth().padding(end = 12.dp),
                fill = true,
            ) { mode ->
                icons[mode.slipstream]?.let { Image(it, null, Modifier.size(ButtonDefaults.IconSize)) }
                Spacer(Modifier.size(ButtonDefaults.IconSpacing))
                Text(mode.title)
            }
            Text(
                MODES.first { it.slipstream == slipstream }.summary,
                Modifier.padding(top = 12.dp, end = 12.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (explaining) {
            AlertDialog(
                onDismissRequest = { explaining = false },
                title = { Text("Modes") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        for (mode in MODES) Column {
                            Text(mode.title, style = MaterialTheme.typography.titleSmall)
                            Text(mode.detail, style = MaterialTheme.typography.bodyMedium)
                        }
                        Text("Both use the phone as a remote.", style = MaterialTheme.typography.bodyMedium)
                    }
                },
                confirmButton = { TextButton({ explaining = false }) { Text("OK") } },
            )
        }
    }

    private class Mode(val slipstream: Boolean, val title: String, val summary: String, val detail: String)

    private val MODES = listOf(
        Mode(
            true, "Slipstream", "Custom tablet UI, run full apps",
            "Slipstream's own tablet-style UI on the device. Runs your full phone apps, side by side.",
        ),
        Mode(
            false, "Android Auto", "Google's simplified UI, limited apps",
            "Google's Android Auto UI. Only apps built for Android Auto.",
        ),
    )

    /** As cards on the menu; bare above a [section]. */
    @OptIn(ExperimentalSharedTransitionApi::class)
    @Composable
    private fun SharedTransitionScope.Previews(
        id: String,
        section: Section?,
        modifier: Modifier = Modifier,
        page: AnimatedVisibilityScope,
        bars: BarsSettings? = null,
        editingBars: Boolean = false,
        draft: List<List<RemoteControl>>? = null,
        /** Of the [section]'s preview. */
        thumbnail: Thumbnail? = null,
    ) {
        val context = remember(id) { ProfileContext(this@SettingsActivity, id) }
        @Composable
        fun shared(key: String) = Modifier.sharedElement(rememberSharedContentState("$id/$key"), page)
        val slipstream = SlipstreamMode.isOn(context)
        val menu = section == null
        ProfilePreviews(
            context,
            slipstream = slipstream,
            modifier = modifier,
            showDisplay = section != Section.REMOTE,
            showPhone = section != Section.UI,
            labels = menu,
            onDisplay = when {
                !menu -> null
                slipstream -> { -> openSection(Section.UI) }
                AndroidAuto.installed(context) -> { -> startActivity(AndroidAuto.settings()) }
                else -> null
            },
            onPhone = if (menu) { -> openSection(Section.REMOTE) } else null,
            onScreen = { previewScreen = it },
            displayModifier = shared("display"),
            phoneModifier = if (section == Section.REMOTE && thumbnail != null) shared("phone").then(thumbnail.modifier) else shared("phone"),
            screenModifier = if (section == Section.UI && thumbnail != null) thumbnail.modifier else Modifier,
            phoneRevision = revision,
            draft = draft,
            bars = bars,
            editingBars = editingBars,
        )
    }

    /** The device screen shared by the preview and editors. */
    private var previewScreen by mutableStateOf<Pair<Int, Int>?>(null)

    private fun previewDisplay(id: String, from: Thumbnail) {
        if (PhoneRemoteActivity.connected) {
            notify("Not while the device's connected")
            return
        }
        DisplayStills.cancel()
        val context = ProfileContext(this, id)
        val intent = Profiles.editing(context, PreviewActivity.intent(context, previewScreen))
        lifecycleScope.launch { from.open(this@SettingsActivity, intent) }
    }

    private fun previewPhone(id: String, from: Thumbnail) {
        val intent = PhoneRemoteActivity.previewIntent(ProfileContext(this, id))
        lifecycleScope.launch { from.open(this@SettingsActivity, intent) }
    }

    @Composable
    private fun UpdatesRow() {
        ListItem(
            onClick = { nav?.navigate(UPDATES) },
            leadingContent = { GlyphBadge(R.drawable.ic_sl_update) },
            supportingContent = { Text("${Updates.channel(this).label} · ${Updates.label(this)}") },
            trailingContent = { Chevron() },
            shapes = ListItemDefaults.segmentShapes(),
            colors = ListItemDefaults.segmentColors(),
        ) { Text("Updates") }
    }

    @Composable
    private fun ReportingRows() {
        val context = this
        ListItem(
            onClick = {
                reportTitle = ""
                reporting = true
            },
            leadingContent = { GlyphBadge(R.drawable.ic_sl_bug) },
            supportingContent = { Text("Send details and logs of an issue") },
            shapes = ListItemDefaults.segmentShapes(),
            colors = ListItemDefaults.segmentColors(),
        ) { Text("Report an issue") }
        ListItem(
            onClick = { nav?.navigate(LOGGING) },
            leadingContent = { GlyphBadge(R.drawable.ic_sl_logs) },
            supportingContent = { Text(if (Logging.on(context)) "On, up to ${Logging.maxMb(context)} MB" else "Off") },
            trailingContent = { Chevron() },
            shapes = ListItemDefaults.segmentShapes(),
            colors = ListItemDefaults.segmentColors(),
        ) { Text("Logging") }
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
                shapes = ListItemDefaults.segmentShapes(),
                colors = ListItemDefaults.segmentColors(),
            ) { Text("Send crash reports") }
        }
    }

    @Composable
    private fun UpdatesScreen() {
        val context = this
        val card = MaterialTheme.colorScheme.surfaceContainer
        var channel by remember { mutableStateOf(Updates.channel(context)) }
        var release by remember { mutableStateOf<Loadable<Updates.Release?>>(Loadable.Loading) }
        val installing = Updates.installing
        LaunchedEffect(channel) {
            Updates.recheck()
            // The check runs in the background; the first call starts it.
            while (true) {
                release = withContext(Dispatchers.IO) { Updates.available(context) }
                delay(1_000)
            }
        }
        Page({ TopBar("Updates", ::back) }, rememberScrollState()) {
            TabNote("Installed: ${Updates.label(context)}")
            SectionCard(card, padding = PaddingValues(16.dp)) {
                ConnectedChoice(
                    Updates.Channel.entries, channel,
                    { picked ->
                        Updates.setChannel(context, picked)
                        channel = picked
                        revision++
                    },
                    Modifier.fillMaxWidth(),
                    fill = true,
                ) { Text(it.label) }
                Text(
                    channel.summary,
                    Modifier.padding(top = 12.dp, start = 4.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(16.dp))
            SegmentedList {
                val checked = release
                val (headline, supporting) = when (checked) {
                    Loadable.Loading -> "Checking" to "On ${channel.label}"
                    is Loadable.Failed -> "Couldn't check" to "On ${channel.label}"
                    is Loadable.Loaded -> checked.value?.let { "v${it.version} · build ${it.build}" to "Available on ${channel.label}" }
                        ?: ("Up to date" to "Newest on ${channel.label}")
                }
                ListItem(
                    leadingContent = { GlyphBadge(R.drawable.ic_sl_update) },
                    supportingContent = { Text(supporting) },
                    trailingContent = {
                        Loaded(checked, size = 32.dp) { found ->
                            when {
                                found == null -> {}
                                installing -> Loader(size = 32.dp)
                                else -> Button({ Updates.install(context, found) }) { Text("Update") }
                            }
                        }
                    },
                    shapes = ListItemDefaults.segmentShapes(), colors = ListItemDefaults.segmentColors(),
                ) { Text(headline) }
            }
        }
    }

    @Composable
    private fun LoggingScreen() {
        val context = this
        val card = MaterialTheme.colorScheme.surfaceContainer
        var used by remember { mutableStateOf<Loadable<Long>>(Loadable.Loading) }
        var measured by remember { mutableIntStateOf(0) }
        var confirming by remember { mutableStateOf(false) }
        LaunchedEffect(measured) { used = withContext(Dispatchers.IO) { Loadable.of { LogFiles.size(context) } } }
        /** Applied off the main thread: the system log is the shell server's. */
        fun inBackground(work: () -> Unit) {
            lifecycleScope.launch {
                withContext(Dispatchers.IO) { work() }
                measured++
            }
        }
        fun change(save: () -> Unit) {
            save()
            revision++
            inBackground { LogFiles.apply(context) }
        }
        key(revision) {
            val on = Logging.on(context)
            Page({ TopBar("Logging", ::back) }, rememberScrollState()) {
                TabNote("Logs stay on this phone, and go with issue reports you send.")
                SegmentedList {
                    ListItem(
                        checked = on,
                        onCheckedChange = { change { Logging.setOn(context, it) } },
                        leadingContent = { GlyphBadge(R.drawable.ic_sl_logs) },
                        trailingContent = { RowSwitch(on) },
                        shapes = ListItemDefaults.segmentShapes(), colors = ListItemDefaults.segmentColors(),
                    ) { Text("Keep logs") }
                    Column(Modifier.segment().padding(16.dp)) {
                        Text(
                            "Max size",
                            Modifier.padding(bottom = 8.dp),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = if (on) 1f else 0.38f),
                        )
                        ConnectedChoice(
                            Logging.SIZES_MB, Logging.maxMb(context), { mb -> change { Logging.setMaxMb(context, mb) } },
                            Modifier.fillMaxWidth(),
                            fill = true,
                            enabled = { on },
                        ) { Text("$it MB") }
                    }
                }
                Spacer(Modifier.height(16.dp))
                SegmentedList {
                    ListItem(
                        onClick = { confirming = true },
                        leadingContent = { GlyphBadge(R.drawable.ic_sl_delete) },
                        supportingContent = {
                            Loaded(used, size = 20.dp, failed = { Text("Size unknown") }) {
                                Text("${Formatter.formatShortFileSize(context, it)} used")
                            }
                        },
                        shapes = ListItemDefaults.segmentShapes(), colors = ListItemDefaults.segmentColors(),
                    ) { Text("Clear logs") }
                }
            }
        }
        if (confirming) {
            AlertDialog(
                onDismissRequest = { confirming = false },
                title = { Text("Clear logs?") },
                text = { Text("Issue reports will only cover what happens from now on.") },
                confirmButton = {
                    TextButton({
                        confirming = false
                        inBackground { LogFiles.clear(context) }
                    }) { Text("Clear") }
                },
                dismissButton = { TextButton({ confirming = false }) { Text("Cancel") } },
            )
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
                    modifier = Modifier.padding(bottom = 16.dp),
                )
                Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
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
                    SegmentedList {
                        ListItem(
                            checked = video,
                            onCheckedChange = { video = it },
                            supportingContent = {
                                Text("The first seconds of the last few sessions, as sent to the device. Shows what was on screen.")
                            },
                            trailingContent = { RowSwitch(video) },
                            shapes = ListItemDefaults.segmentShapes(), colors = ListItemDefaults.segmentColors(),
                        ) { Text("Include video") }
                    }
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
