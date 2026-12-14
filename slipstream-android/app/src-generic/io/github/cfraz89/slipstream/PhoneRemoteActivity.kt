package io.github.cfraz89.slipstream

import android.app.PendingIntent
import android.app.RemoteAction
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.drawable.Drawable
import android.graphics.drawable.Icon
import android.os.Bundle
import android.os.Handler
import android.bluetooth.BluetoothDevice
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.util.Rational
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.View
import android.view.ViewTreeObserver
import android.view.WindowManager
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import kotlin.math.sin
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.Image
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.window.Dialog
import io.github.cfraz89.slipstream.ui.R as UiR
import io.github.cfraz89.slipstream.launcher.R as LauncherR
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import kotlinx.coroutines.delay
import androidx.compose.material3.TextButton
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.cfraz89.slipstream.launcher.AppEntry
import io.github.cfraz89.slipstream.launcher.AppRepository
import io.github.cfraz89.slipstream.launcher.LauncherTheme
import io.github.cfraz89.slipstream.launcher.Prefs
import io.github.cfraz89.slipstream.launcher.ShortcutStore
import io.github.cfraz89.slipstream.launcher.hudCaption
import io.github.cfraz89.slipstream.launcher.hudText
import io.github.cfraz89.slipstream.launcher.tappable
import java.lang.ref.WeakReference
import java.util.concurrent.Executors

/**
 * The main screen: connection state and setup issues while waiting, a remote for the head unit
 * during a session. Keeps the screen on while showing.
 */
open class PhoneRemoteActivity : ComponentActivity(), ProfileEditor {
    override val editingProfile: String? get() = if (preview) intent.getStringExtra(Profiles.EXTRA_PROFILE) else null

    companion object {
        var connected by mutableStateOf(false)
        var status by mutableStateOf(SlipstreamService.WAITING)
        var retryable by mutableStateOf(false)
        /** An unpaired head unit found nearby. */
        var discovered by mutableStateOf<BluetoothDevice?>(null)
        /** Set until pairing ends; the head unit may start it itself after an SDP lookup. */
        var pairing by mutableStateOf<BluetoothDevice?>(null)
        /** A disabled head unit wanting to connect, as address and name. */
        var waitingDevice by mutableStateOf<Pair<String, String>?>(null)

        /** Shows the connection screen in place of the remote. */
        fun home() {
            current.get()?.let { it.runOnUiThread { it.shownRemote = false } }
        }

        private const val HEAD_UNIT_MS = 2_000L
        private const val LOADING_MS = 300L
        /** Longest the launch screen is held; the loading arc takes over after. */
        private const val SPLASH_MS = 1_000L
        private const val UPDATE_POLL_MS = 100L
        private const val KEYCODE_HOME = 3

        private const val EXTRA_PREVIEW = "io.github.cfraz89.slipstream.remote.PREVIEW"

        private var current = WeakReference<PhoneRemoteActivity>(null)
        /** Loading apps with icons is slow. */
        @Volatile private var appsCache: List<AppEntry>? = null

        /** The remote with inert controls; the live remote during a session. */
        fun preview(context: Context) {
            val screen = if (connected) PhoneRemoteActivity::class.java else PhoneRemotePreviewActivity::class.java
            context.startActivity(Profiles.editing(context, Intent(context, screen).putExtra(EXTRA_PREVIEW, true)))
        }

        val open get() = current.get()?.isFinishing == false

        fun close() {
            current.get()?.let { it.runOnUiThread { if (it.shownRemote) it.finish() } }
        }
    }

    /** Keeps the remote up across a mode change, when the display briefly goes. */
    private var shownRemote by mutableStateOf(false)
    private var listening by mutableStateOf(true)
    /** Counts the switch's flips, each of which pulses from the logo. */
    private var toggles by mutableIntStateOf(0)
    private val snackbars = SnackbarHostState()
    private var issues by mutableStateOf(emptyList<SetupStep>())
    private var update by mutableStateOf<Updates.Release?>(null)
    private var updating by mutableStateOf(false)
    private var help by mutableStateOf<Help?>(null)
    private var ask by mutableStateOf<Ask?>(null)
    private var loaded by mutableStateOf(false)

    private val main = Handler(Looper.getMainLooper())
    private val background = Executors.newSingleThreadExecutor()

    private var rows by mutableStateOf(emptyList<List<RemoteControl>>())
    private var layout by mutableStateOf(RemoteLayout(emptyList()))
    /** The head unit launcher's shortcut slots, null where empty. */
    private var slots by mutableStateOf(emptyList<AppEntry?>())
    private var columns by mutableStateOf(Prefs.DEFAULT_COLUMNS)
    private var allApps by mutableStateOf(appsCache.orEmpty())
    private var drawerOpen by mutableStateOf(false)
    /** Null when the drawer opens apps instead. */
    private var pickingSlot by mutableStateOf<Int?>(null)
    /** Index and label. */
    private var slotMenu by mutableStateOf<Pair<Int, String>?>(null)
    private val shortcutsChanged: () -> Unit = {
        if (!background.isShutdown) background.execute { refreshLauncher() }
    }
    private var profile by mutableStateOf<Profile?>(null)
    private var profiles by mutableStateOf(emptyList<Profile>())
    private var pickingProfile by mutableStateOf(false)
    private var unitName by mutableStateOf<String?>(null)
    /** Opened from settings outside a session. */
    private var preview = false

    /** Always dark (res/values-night). */
    private val night by lazy {
        createConfigurationContext(
            Configuration(resources.configuration).apply {
                uiMode = Configuration.UI_MODE_NIGHT_YES or (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv())
            },
        )
    }
    private fun tone(id: Int) = Color(night.getColor(id))
    private val surface by lazy { tone(R.color.sl_surface) }
    private val onSurface by lazy { tone(R.color.sl_on_surface) }
    private val onSurfaceVariant by lazy { tone(R.color.sl_on_surface_variant) }
    private val neutral by lazy { tone(R.color.sl_surface_container_highest) }
    private val primaryContainer by lazy { tone(R.color.sl_primary_container) }
    private val onPrimaryContainer by lazy { tone(R.color.sl_on_primary_container) }
    private val tertiary by lazy { tone(R.color.sl_tertiary) }
    private val tertiaryContainer by lazy { tone(R.color.sl_tertiary_container) }
    private val onTertiaryContainer by lazy { tone(R.color.sl_on_tertiary_container) }
    private val primary by lazy { tone(R.color.sl_primary) }
    private val sheet by lazy { tone(R.color.sl_surface_container_high) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        preview = intent.getBooleanExtra(EXTRA_PREVIEW, false) && !connected
        if (!preview) current = WeakReference(this)
        window.setDecorFitsSystemWindows(false)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // Cheap enough to read up front; setup issues wait for the poll.
        listening = SlipstreamMode.isListening(this)
        listenedFor = listenedFor()
        ShortcutStore.listeners += shortcutsChanged
        setContent { PhoneRemote() }
        if (!preview && !connected) holdSplash()
    }

    /** The launch screen's icon sits where the logo does, so it stands in for loading until the first poll. */
    private fun holdSplash() {
        val until = SystemClock.uptimeMillis() + SPLASH_MS
        val content = findViewById<View>(android.R.id.content)
        content.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                val ready = loaded || !listening || SystemClock.uptimeMillis() > until
                if (ready) content.viewTreeObserver.removeOnPreDrawListener(this)
                return ready
            }
        })
    }

    override fun onStart() {
        super.onStart()
        if (!preview) Bluetooth.scanWanted = true
        // Run now so it's queued ahead of onResume's slower background work.
        main.removeCallbacks(pollHeadUnit)
        pollHeadUnit.run()
    }

    /** Settings opened from here may have changed things. */
    override fun onResume() {
        super.onResume()
        SlipstreamMode.listen(this)
        if (!preview) SetupActions.autoSetUp(this, ::repoll)
        // Back from Accessibility with the reader on, where it didn't carry pairing on itself.
        if (Pairing.beginWhenReading && PairingReader.on(this)) Pairing.begin(this)
        refreshProfile()
        background.execute { refreshLauncher() }
        background.execute {
            val apps = AppRepository.launchableApps(this)
            appsCache = apps
            main.post { allApps = apps }
        }
    }

    private fun refreshProfile() {
        unitName = Profiles.activeUnitName()
        profile = Profiles.current(this)
        profiles = Profiles.all(this)
        rows = RemoteControl.rows(this)
        layout = RemoteLayout.load(this)
    }

    /** Background thread. */
    private fun refreshLauncher() {
        val width = Prefs.columns(this)
        val entries = (0 until Prefs.slotCount(this)).map { index ->
            ShortcutStore.get(this, index)?.let { AppRepository.entryFor(this, it) }
        }
        main.post {
            columns = width
            slots = entries
        }
    }

    private val showsApps get() = rows.any { RemoteControl.APPS in it } && SlipstreamMode.isOn(this)

    private fun open(entry: AppEntry) {
        if (preview) return
        AppRepository.bringOver?.invoke(entry.component)
    }

    override fun onStop() {
        main.removeCallbacks(pollHeadUnit)
        if (!preview) {
            Bluetooth.scanWanted = false
            discovered = null
        }
        super.onStop()
    }

    override fun onDestroy() {
        if (current.get() === this) current = WeakReference(null)
        ShortcutStore.listeners -= shortcutsChanged
        main.removeCallbacks(pollHeadUnit)
        background.shutdown()
        super.onDestroy()
    }

    private fun send(code: Int, down: Boolean) {
        if (preview) return
        background.execute { Variant.remote(this, code, down) }
    }

    private fun press(code: Int) {
        send(code, true)
        send(code, false)
    }

    /** Names of the enabled head units. Null until read. */
    private var listenedFor by mutableStateOf<List<String>?>(null)

    private fun listenedFor(): List<String> = Devices.all(this).filter { it.enabled }.map { it.name }

    private fun enableDevice(address: String) {
        startService(
            Intent(this, SlipstreamService::class.java)
                .setAction(SlipstreamService.ACTION_ENABLE)
                .putExtra(SlipstreamService.EXTRA_ADDRESS, address),
        )
        waitingDevice = null
        repoll()
    }

    /** After a grant. */
    private fun recheck() {
        if (preview) return
        SetupActions.autoSetUp(this, ::repoll)
        repoll()
    }

    private fun repoll() {
        main.removeCallbacks(pollHeadUnit)
        main.post(pollHeadUnit)
    }

    @Deprecated("Deprecated in Java")
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        recheck()
    }

    private val pollHeadUnit = object : Runnable {
        override fun run() {
            // A poll's reply can post the next after onDestroy.
            if (background.isShutdown) return
            background.execute {
                val on = SlipstreamMode.isListening(this@PhoneRemoteActivity)
                val found = SetupActions.steps(this@PhoneRemoteActivity)
                // The list isn't settled until an automatic start has had its say.
                val settled = !ServerStarter.starting
                val units = listenedFor()
                val newer = if (preview) null else Updates.available(this@PhoneRemoteActivity)
                val installing = Updates.installing
                main.post {
                    listening = on
                    issues = found
                    update = newer
                    updating = installing
                    listenedFor = units
                    if (pairing?.bondState != BluetoothDevice.BOND_BONDING) pairing = null
                    if (settled) {
                        loaded = true
                    } else {
                        // Soon after this poll, not on a timer, so slow polls don't queue up.
                        main.removeCallbacks(this)
                        main.postDelayed(this, LOADING_MS)
                    }
                }
            }
            main.postDelayed(this, HEAD_UNIT_MS)
        }
    }

    @OptIn(ExperimentalSharedTransitionApi::class)
    @Composable
    private fun PhoneRemote() = LauncherTheme {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            run {
                LaunchedEffect(connected) {
                    if (connected) shownRemote = true
                }
                // Taps must not take focus from the head unit; the drawer needs it for back.
                val unfocusable = connected && !preview && !drawerOpen
                LaunchedEffect(unfocusable) {
                    if (unfocusable) {
                        window.addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
                    } else {
                        window.clearFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
                    }
                }
                SharedTransitionLayout {
                    AnimatedContent(
                        connected || preview || shownRemote,
                        transitionSpec = { fadeIn(tween(SCREEN_MS)) togetherWith fadeOut(tween(SCREEN_MS)) },
                        label = "screen",
                    ) { remote ->
                        val shared = Shared(this@SharedTransitionLayout, this)
                        if (remote) Controls(shared) else Connect(shared)
                    }
                }
                AnimatedVisibility(
                    drawerOpen,
                    enter = slideInVertically { it },
                    exit = slideOutVertically { it },
                ) {
                    AllApps()
                }
                slotMenu?.let { (index, label) -> SlotMenu(index, label) }
                ask?.let { AskDialog(it) }
                help?.let { SlipstreamTheme { HelpScreen(it) { help = null } } }
            }
        }
    }

    /** Mirrors the head unit launcher's grid and taskbar. */
    @Composable
    private fun Launcher(modifier: Modifier) {
        BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
            val width = columns.coerceAtLeast(1)
            val rows = slots.chunked(width)
            val rowCount = rows.size.coerceAtLeast(1)
            val gridHeight = maxHeight - TASKBAR - TASKBAR_GAP - ROW_GAP * (rowCount - 1)
            val cellHeight = gridHeight / rowCount
            val icon = minOf(maxWidth / width * 0.6f, cellHeight - 40.dp, 72.dp).coerceAtLeast(28.dp)
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(ROW_GAP)) {
                    rows.forEachIndexed { r, row ->
                        Row(Modifier.fillMaxWidth()) {
                            row.forEachIndexed { c, entry ->
                                val index = r * width + c
                                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                                    if (entry == null) {
                                        EmptySlot(icon) { pick(index) }
                                    } else {
                                        AppCell(
                                            entry.icon, entry.label, icon, Modifier.fillMaxWidth(),
                                            onLongClick = { slotMenu = index to entry.label },
                                        ) { open(entry) }
                                    }
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(TASKBAR_GAP))
                Taskbar()
            }
        }
    }

    @Composable
    private fun Taskbar() {
        val view = LocalView.current
        Row(
            Modifier.height(TASKBAR).clip(CircleShape).background(neutral).padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                Modifier.fillMaxHeight().padding(vertical = 8.dp).tappable(CircleShape) {
                    view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    drawerOpen = true
                }.padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(painterResource(R.drawable.ic_sl_apps), null, tint = onSurface, modifier = Modifier.size(24.dp))
                Spacer(Modifier.width(10.dp))
                Text("All apps", style = hudText(16.sp, FontWeight.SemiBold, onSurface))
            }
        }
    }

    private fun pick(index: Int) {
        pickingSlot = index
        drawerOpen = true
    }

    @Composable
    private fun EmptySlot(size: Dp, onTap: () -> Unit) {
        Box(
            Modifier.size(size).tappable(CircleShape, onClick = onTap).alpha(0.75f),
            contentAlignment = Alignment.Center,
        ) {
            Image(painterResource(LauncherR.drawable.ic_add_slot), "Empty slot", Modifier.fillMaxSize(0.8f))
        }
    }

    /** Matches the launcher's long-press menu. */
    @Composable
    private fun SlotMenu(index: Int, label: String) {
        AlertDialog(
            onDismissRequest = { slotMenu = null },
            title = { Text(label) },
            confirmButton = {
                TextButton(onClick = {
                    slotMenu = null
                    pick(index)
                }) { Text(stringResource(LauncherR.string.change_app)) }
            },
            dismissButton = {
                TextButton(onClick = {
                    slotMenu = null
                    ShortcutStore.clear(this, index)
                }) { Text(stringResource(LauncherR.string.remove_shortcut)) }
            },
        )
    }

    @Composable
    private fun AskDialog(question: Ask) {
        AlertDialog(
            onDismissRequest = { ask = null },
            title = { Text(question.title) },
            text = { Text(question.text) },
            confirmButton = {
                Button(onClick = {
                    ask = null
                    question.onYes()
                }) { Text(question.yes) }
            },
            dismissButton = {
                TextButton(onClick = {
                    ask = null
                    question.onNo()
                }) { Text(question.no) }
            },
        )
    }

    @Composable
    private fun AppCell(
        icon: Drawable,
        label: String,
        size: Dp,
        modifier: Modifier = Modifier,
        onLongClick: (() -> Unit)? = null,
        onTap: () -> Unit,
    ) {
        val view = LocalView.current
        Column(
            modifier
                .tappable(
                    RoundedCornerShape(16.dp),
                    onLongClick = onLongClick?.let { long ->
                        {
                            view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                            long()
                        }
                    },
                ) {
                    view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    onTap()
                }
                .padding(vertical = 8.dp, horizontal = 4.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            DrawableImage(icon, Modifier.size(size))
            Spacer(Modifier.height(6.dp))
            Text(
                label,
                style = hudCaption().copy(color = onSurfaceVariant),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
            )
        }
    }

    private fun closeDrawer() {
        drawerOpen = false
        pickingSlot = null
    }

    private fun choose(entry: AppEntry) {
        val slot = pickingSlot
        if (slot != null) ShortcutStore.set(this, slot, entry.component) else open(entry)
        closeDrawer()
    }

    @Composable
    private fun AllApps() {
        BackHandler { closeDrawer() }
        Column(
            Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .padding(top = 8.dp)
                .clip(RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp))
                .background(sheet),
        ) {
            Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(48.dp).tappable(CircleShape) { closeDrawer() },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(painterResource(R.drawable.ic_sl_close), "Close", tint = onSurface, modifier = Modifier.size(24.dp))
                }
                Spacer(Modifier.width(8.dp))
                Text(
                    if (pickingSlot != null) stringResource(LauncherR.string.pick_an_app) else "All apps",
                    style = hudText(22.sp, FontWeight.SemiBold, onSurface),
                )
            }
            val bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
            LazyVerticalGrid(
                columns = GridCells.Adaptive(APP_CELL),
                contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 16.dp + bottom),
                modifier = Modifier.weight(1f).fillMaxWidth(),
            ) {
                items(allApps, key = { it.component.flattenToString() }) { entry ->
                    AppCell(entry.icon, entry.label, APP_ICON) { choose(entry) }
                }
            }
        }
    }

    /** The remote, with the launcher beside or above it when apps are shown. */
    @Composable
    private fun Controls(shared: Shared) {
        val launcher = showsApps
        BoxWithConstraints(
            Modifier.fillMaxSize().background(surface).safeDrawingPadding().padding(24.dp),
        ) {
            if (maxWidth > maxHeight) {
                Column(Modifier.fillMaxSize()) {
                    Header(shared, Modifier.fillMaxWidth().padding(bottom = MODULE_GAP))
                    // The launcher beside the other rows, which are too many to stack under it.
                    Row(Modifier.weight(1f).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        if (launcher) {
                            Launcher(Modifier.weight(2f).fillMaxHeight())
                            Spacer(Modifier.width(MODULE_GAP))
                        }
                        Remote(Modifier.weight(1f).fillMaxHeight(), withApps = false)
                    }
                }
            } else {
                Column(Modifier.fillMaxSize()) {
                    Header(shared, Modifier.fillMaxWidth().padding(bottom = MODULE_GAP))
                    Remote(Modifier.weight(1f).fillMaxWidth(), withApps = launcher)
                }
            }
        }
    }

    @Composable
    private fun Header(shared: Shared, modifier: Modifier) {
        Column(modifier) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Image(painterResource(R.drawable.ic_sl_app), null, Modifier.shared(shared, LOGO).size(44.dp))
                Spacer(Modifier.width(14.dp))
                Text(
                    unitName ?: "Connected",
                    style = hudText(20.sp, FontWeight.SemiBold, onSurface),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).shared(shared, STATUS),
                )
                if (!preview) SettingsButton()
            }
            Row(
                Modifier.fillMaxWidth().padding(top = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ProfileSelector(Modifier.weight(1f, fill = false))
                if (!preview) EditProfileButton()
            }
        }
        LaunchedEffect(connected) { refreshProfile() }
        if (pickingProfile) ProfilePicker()
    }

    @Composable
    private fun ProfileSelector(modifier: Modifier) {
        val shown = profile ?: return
        val shape = RoundedCornerShape(12.dp)
        Row(
            modifier
                .heightIn(min = 44.dp)
                .then(if (preview) Modifier else Modifier.tappable(shape) { pickingProfile = true })
                .border(1.dp, onSurfaceVariant, shape)
                .padding(start = 12.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(painterResource(shown.icon.res), null, tint = onSurface, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(10.dp))
            Text(
                shown.name,
                style = hudText(16.sp, FontWeight.Medium, onSurface),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            Spacer(Modifier.width(6.dp))
            Icon(painterResource(UiR.drawable.ic_sl_expand), "Change profile", tint = onSurface, modifier = Modifier.size(22.dp))
        }
    }

    @Composable
    private fun EditProfileButton() {
        val id = profile?.id ?: return
        Box(
            Modifier.size(44.dp).tappable(CircleShape) {
                startActivity(Intent(this, SettingsActivity::class.java).putExtra(SettingsActivity.EXTRA_PROFILE, id))
            },
            contentAlignment = Alignment.Center,
        ) {
            Icon(painterResource(UiR.drawable.ic_sl_profiles), "Edit profile", tint = onSurface, modifier = Modifier.size(22.dp))
        }
    }

    @Composable
    private fun ProfilePicker() {
        Dialog(onDismissRequest = { pickingProfile = false }) {
            Column(
                Modifier
                    .clip(RoundedCornerShape(28.dp))
                    .background(sheet)
                    .padding(vertical = 16.dp),
            ) {
                Text(
                    Profiles.activeUnitName()?.let { "Profile for $it" } ?: "Profile",
                    style = hudText(20.sp, FontWeight.SemiBold, onSurface),
                    modifier = Modifier.padding(start = 24.dp, end = 24.dp, bottom = 8.dp),
                )
                for (p in profiles) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .tappable(RoundedCornerShape(0.dp)) {
                                Profiles.activate(this@PhoneRemoteActivity, p.id)
                                pickingProfile = false
                                refreshProfile()
                            }
                            .padding(horizontal = 24.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(painterResource(p.icon.res), null, tint = onSurface, modifier = Modifier.size(22.dp))
                        Spacer(Modifier.width(16.dp))
                        Text(p.name, style = hudText(18.sp, FontWeight.Medium, onSurface), modifier = Modifier.weight(1f))
                        if (p.id == profile?.id) {
                            Icon(painterResource(UiR.drawable.ic_sl_check), "In use", tint = primary, modifier = Modifier.size(22.dp))
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun Title(shared: Shared) {
        // Yellowtail, Apache 2.0.
        Text(
            "Slipstream",
            style = TextStyle(
                fontFamily = FontFamily(Font(R.font.yellowtail)),
                fontSize = 32.sp,
                brush = Brush.horizontalGradient(listOf(tertiary, primary)),
            ),
            maxLines = 1,
            modifier = Modifier.shared(shared, TITLE),
        )
    }

    @Composable
    private fun Connect(shared: Shared) {
        val wait = when {
            !listening -> Wait.OFF
            !loaded -> Wait.LOADING
            retryable -> Wait.FAILED
            status == SlipstreamService.WAITING || status.startsWith("Session ended") -> Wait.WAITING
            else -> Wait.CONNECTING
        }
        Column(Modifier.fillMaxSize().background(surface).safeDrawingPadding().padding(24.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                // The script sits low in its line, so it's raised to look centred.
                Box(Modifier.offset(y = (-4).dp)) { Title(shared) }
                Spacer(Modifier.width(16.dp))
                EnabledSwitch()
                Spacer(Modifier.weight(1f))
                SettingsButton()
            }
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                if (maxWidth > maxHeight) {
                    Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
                        Column(
                            Modifier.weight(1f).fillMaxHeight(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Pulse(wait, shared, Modifier.weight(1f).fillMaxWidth())
                        }
                        Spacer(Modifier.width(24.dp))
                        Column(
                            Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                        ) {
                            Waiting(wait, shared)
                        }
                    }
                } else {
                    Column(
                        Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Pulse(wait, shared, Modifier.fillMaxWidth().height(PULSE))
                        Spacer(Modifier.height(24.dp))
                        Waiting(wait, shared)
                    }
                }
            }
        }
        Box(Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp), contentAlignment = Alignment.BottomCenter) {
            // Only the switch shows one, so it takes the state's colour, as the pulse does.
            SnackbarHost(snackbars) { data ->
                val content = if (listening) onPrimaryContainer else onTertiaryContainer
                Snackbar(
                    containerColor = if (listening) primaryContainer else tertiaryContainer,
                    contentColor = content,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        // On, it's inverted in a disc, as the switch's thumb is.
                        Box(
                            Modifier.size(28.dp).clip(CircleShape).background(if (listening) content else Color.Transparent),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                painterResource(UiR.drawable.ic_sl_power), null,
                                tint = if (listening) primaryContainer else content.copy(alpha = 0.4f),
                                modifier = Modifier.size(18.dp),
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                        Text(data.visuals.message)
                    }
                }
            }
        }
    }

    @Composable
    private fun Waiting(wait: Wait, shared: Shared) {
        val headline = when {
            !loaded -> ""
            wait == Wait.OFF -> "Slipstream disabled"
            status != SlipstreamService.WAITING -> status
            issues.isNotEmpty() -> "Setup needed"
            else -> "Ready to connect"
        }
        AnimatedContent(
            headline,
            Modifier.shared(shared, STATUS),
            transitionSpec = { labelFade() },
            label = "headline",
        ) { text ->
            Text(
                text,
                style = hudText(if (text.length > 40) 18.sp else 24.sp, FontWeight.SemiBold, onSurface),
                textAlign = TextAlign.Center,
            )
        }
        val hint = when {
            wait == Wait.WAITING && issues.isEmpty() -> listenedFor?.let { units ->
                when (units.size) {
                    0 -> "No devices enabled"
                    1 -> "Waiting for ${units[0]}"
                    else -> "Waiting for one of:\n" + units.joinToString("\n")
                }
            }
            else -> null
        }
        AnimatedContent(hint, transitionSpec = { labelFade() }, label = "hint") { text ->
            if (text != null) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Spacer(Modifier.height(8.dp))
                    Text(text, style = hudCaption().copy(color = onSurfaceVariant), textAlign = TextAlign.Center)
                }
            }
        }
        val found = discovered?.takeIf { it.bondState == BluetoothDevice.BOND_NONE }
        val bonding = pairing
        val asking = waitingDevice
        when {
            wait != Wait.WAITING -> {}
            bonding != null -> Notice("Pairing with ${deviceName(bonding)}. Check the code matches on both screens, then confirm.")
            asking != null -> Notice("${asking.second} wants to connect", "Enable and connect") { enableDevice(asking.first) }
            found != null -> Notice("CarPlay device discovered: ${deviceName(found)}. Tap to pair.") {
                try {
                    if (found.createBond()) {
                        pairing = found
                        // Pairing from here is consent to connect.
                        Devices.setEnabled(this@PhoneRemoteActivity, found.address, deviceName(found), true)
                    }
                } catch (e: SecurityException) {
                    Log.w("slipstream", "Can't pair with ${found.address}: ${e.message}")
                }
                discovered = null
            }
        }
        if (wait == Wait.FAILED) {
            Spacer(Modifier.height(16.dp))
            Pill("Retry") {
                startService(
                    Intent(this@PhoneRemoteActivity, SlipstreamService::class.java)
                        .setAction(SlipstreamService.ACTION_RETRY),
                )
            }
        }
        if (loaded && issues.isNotEmpty()) {
            Spacer(Modifier.height(24.dp))
            Column(
                Modifier.widthIn(max = 420.dp).fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(sheet)
                    .padding(16.dp),
            ) {
                for (step in issues) {
                    Row(Modifier.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                step.issue.text,
                                style = hudText(15.sp, FontWeight.Normal, onSurface),
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            Box(
                                Modifier.size(44.dp).tappable(CircleShape) { help = step.help },
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(painterResource(R.drawable.ic_sl_info), "How to", tint = tertiary, modifier = Modifier.size(22.dp))
                            }
                        }
                        Pill(step.action) {
                            step.ask?.let { ask = it } ?: run {
                                step.onClick()
                                repoll()
                            }
                        }
                    }
                }
            }
        }
        update?.takeIf { loaded }?.let { release ->
            Spacer(Modifier.height(24.dp))
            Row(
                Modifier.widthIn(max = 420.dp).fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(sheet)
                    .padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f).padding(end = 16.dp)) {
                    Text(
                        "Slipstream ${release.version.removePrefix("slipstream-v")} available",
                        style = hudText(15.sp, FontWeight.Normal, onSurface),
                    )
                    if (updating) {
                        var progress by remember { mutableStateOf<Float?>(null) }
                        LaunchedEffect(Unit) {
                            while (true) {
                                progress = Updates.progress
                                delay(UPDATE_POLL_MS)
                            }
                        }
                        Spacer(Modifier.height(10.dp))
                        val bar = Modifier.fillMaxWidth().clip(CircleShape)
                        progress?.let {
                            LinearProgressIndicator(progress = { it }, modifier = bar, color = primary, trackColor = primaryContainer)
                        } ?: LinearProgressIndicator(modifier = bar, color = primary, trackColor = primaryContainer)
                    }
                }
                Pill(if (updating) "Updating…" else "Update") {
                    updating = true
                    Updates.install(this@PhoneRemoteActivity, release)
                }
            }
        }
    }

    private fun deviceName(device: BluetoothDevice): String = try {
        device.name ?: device.address
    } catch (e: SecurityException) {
        device.address
    }

    /** With [action], [onTap] is its button's; else the whole notice's. */
    @Composable
    private fun Notice(text: String, action: String? = null, onTap: (() -> Unit)? = null) {
        Spacer(Modifier.height(24.dp))
        Row(
            Modifier.widthIn(max = 420.dp).fillMaxWidth()
                .then(if (onTap != null && action == null) Modifier.tappable(RoundedCornerShape(20.dp), onClick = onTap) else Modifier)
                .clip(RoundedCornerShape(20.dp))
                .background(primaryContainer)
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(painterResource(UiR.drawable.ic_sl_bluetooth), null, tint = onPrimaryContainer, modifier = Modifier.size(22.dp))
            Spacer(Modifier.width(12.dp))
            Text(text, style = hudText(16.sp, FontWeight.Medium, onPrimaryContainer), modifier = Modifier.weight(1f))
            if (action != null && onTap != null) {
                Spacer(Modifier.width(12.dp))
                Box(
                    Modifier.height(44.dp).tappable(CircleShape, onClick = onTap).background(onPrimaryContainer)
                        .padding(horizontal = 18.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(action.uppercase(), style = hudText(14.sp, FontWeight.SemiBold, primaryContainer), maxLines = 1)
                }
            }
        }
    }

    @Composable
    private fun EnabledSwitch() {
        Switch(
            checked = listening,
            onCheckedChange = ::enable,
            modifier = Modifier.semantics { contentDescription = "Enabled" },
            thumbContent = if (listening) {
                { Icon(painterResource(UiR.drawable.ic_sl_check), null, modifier = Modifier.size(SwitchDefaults.IconSize)) }
            } else {
                null
            },
            colors = SwitchDefaults.colors(
                checkedThumbColor = onPrimaryContainer,
                checkedTrackColor = primaryContainer,
                checkedIconColor = primaryContainer,
                uncheckedThumbColor = onSurfaceVariant,
                uncheckedTrackColor = neutral,
                uncheckedBorderColor = onSurfaceVariant,
            ),
        )
    }

    private fun enable(on: Boolean) {
        SlipstreamMode.setListening(this, on)
        if (on) {
            SlipstreamMode.listen(this)
        } else {
            shownRemote = false
            stopService(Intent(this, SlipstreamService::class.java))
        }
        listening = on
        toggles++
        lifecycleScope.launch {
            snackbars.currentSnackbarData?.dismiss()
            snackbars.showSnackbar(if (on) "Slipstream enabled" else "Slipstream disabled")
        }
    }

    @Composable
    private fun Pill(label: String, modifier: Modifier = Modifier, onTap: () -> Unit) {
        Box(
            modifier
                .height(52.dp)
                .widthIn(min = 140.dp)
                .tappable(CircleShape, onClick = onTap)
                .background(primaryContainer)
                .padding(horizontal = 24.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(label.uppercase(), style = hudText(17.sp, FontWeight.SemiBold, onPrimaryContainer))
        }
    }

    /** Slow while listening, quick while connecting. */
    @Composable
    private fun Pulse(wait: Wait, shared: Shared, modifier: Modifier) {
        val speed by animateFloatAsState(
            when (wait) {
                Wait.WAITING -> 1f
                Wait.CONNECTING -> 3f
                else -> 0f
            },
            tween(PULSE_EASE_MS),
            label = "speed",
        )
        val strength by animateFloatAsState(
            when (wait) {
                Wait.WAITING -> 0.5f
                Wait.CONNECTING -> 1f
                else -> 0f
            },
            tween(PULSE_EASE_MS),
            label = "strength",
        )
        var phase by remember { mutableFloatStateOf(0f) }
        LaunchedEffect(Unit) {
            var last = 0L
            while (true) {
                withFrameNanos { now ->
                    if (last != 0L) phase = (phase + (now - last) / 1e9f * speed / RING_PERIOD_S) % 1f
                    last = now
                }
            }
        }
        // An arc circling the logo until the first state is read.
        val loading by animateFloatAsState(if (wait == Wait.LOADING) 1f else 0f, tween(PULSE_EASE_MS), label = "loading")
        val spin = rememberInfiniteTransition(label = "spin").animateFloat(
            0f, 360f, infiniteRepeatable(tween(SPIN_MS, easing = LinearEasing)), label = "spin",
        )
        val burst = remember { Animatable(1f) }
        var burstColor by remember { mutableStateOf(primary) }
        LaunchedEffect(toggles) {
            if (toggles == 0) return@LaunchedEffect
            burstColor = if (listening) primary else tertiary
            burst.snapTo(0f)
            burst.animateTo(1f, tween(BURST_MS, easing = LinearOutSlowInEasing))
        }
        Box(modifier, contentAlignment = Alignment.Center) {
            Canvas(Modifier.fillMaxSize()) {
                val inner = PULSE_LOGO.toPx() / 2
                val outer = size.minDimension / 2
                for (i in 0 until RINGS) {
                    val t = (phase + i.toFloat() / RINGS) % 1f
                    drawCircle(
                        primary,
                        radius = inner + (outer - inner) * t,
                        alpha = (1f - t) * strength * 0.6f,
                        style = Stroke(2.dp.toPx()),
                    )
                }
                if (loading > 0f) {
                    val radius = inner + 14.dp.toPx()
                    val sweep = 90f + 60f * sin(Math.toRadians(spin.value * 2.0)).toFloat()
                    drawArc(
                        primary,
                        startAngle = spin.value,
                        sweepAngle = sweep,
                        useCenter = false,
                        topLeft = Offset(center.x - radius, center.y - radius),
                        size = Size(radius * 2, radius * 2),
                        alpha = loading,
                        style = Stroke(4.dp.toPx(), cap = StrokeCap.Round),
                    )
                }
                // Unclipped, so it reaches past the box to the screen's edges.
                val b = burst.value
                if (b < 1f) {
                    val radius = inner + (size.maxDimension * 1.6f - inner) * b
                    drawCircle(burstColor, radius = radius, alpha = (1f - b) * 0.25f)
                    drawCircle(burstColor, radius = radius, alpha = 1f - b, style = Stroke(4.dp.toPx()))
                }
            }
            Image(
                painterResource(R.drawable.ic_sl_app), null,
                Modifier.shared(shared, LOGO).size(PULSE_LOGO).alpha(if (wait == Wait.OFF || wait == Wait.LOADING) 0.5f else 1f),
            )
        }
    }

    private fun openSettings() {
        startActivity(Intent(this, SettingsActivity::class.java))
    }

    /** The rows set in settings, spare height split evenly between them; a row's tiles share its width. */
    @Composable
    private fun Remote(modifier: Modifier, withApps: Boolean) {
        val shown = rows.map { row -> row.filter { it != RemoteControl.APPS || withApps } }.filter { it.isNotEmpty() }
        // Shrinks to the height that's left: the launcher, or without it the d-pad.
        val flexes = if (shown.any { RemoteControl.APPS in it }) RemoteControl.APPS else RemoteControl.REMOTE
        Column(modifier, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = EvenGaps(MODULE_GAP)) {
            for (row in shown) {
                val flexible = flexes in row
                Row(
                    (if (flexible) Modifier.weight(1f, fill = false) else Modifier).fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(MODULE_GAP),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    for (control in row) {
                        BoxWithConstraints(Modifier.weight(1f), contentAlignment = Alignment.Center) { Tile(control, maxWidth) }
                    }
                }
            }
        }
    }

    /** Scaled down to [width] where its full size doesn't fit. */
    @Composable
    private fun Tile(control: RemoteControl, width: Dp) {
        when (control) {
            RemoteControl.APPS -> Launcher(Modifier.fillMaxWidth())
            RemoteControl.NAV -> {
                val size = minOf(NAV_MAX, (width - 20.dp) / 2)
                NavButtons(size, size * 0.18f)
            }
            RemoteControl.MEDIA -> {
                val scale = minOf(1f, width / MEDIA_WIDTH)
                MediaKeys(64.dp * scale, 80.dp * scale, 20.dp * scale)
            }
            RemoteControl.REMOTE -> RemoteTile(width)
            RemoteControl.DISCONNECT -> DisconnectButton()
        }
    }

    @Composable
    private fun DisconnectButton() {
        Box(
            Modifier
                .height(52.dp)
                .widthIn(min = 160.dp)
                .tappable(CircleShape, onClick = ::disconnect)
                .border(2.dp, tertiary.copy(alpha = 0.6f), CircleShape)
                .padding(horizontal = 24.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text("DISCONNECT", style = hudText(16.sp, FontWeight.SemiBold, tertiary), maxLines = 1)
        }
    }

    private fun disconnect() {
        if (preview) {
            finish()
            return
        }
        shownRemote = false
        startService(Intent(this, SlipstreamService::class.java).setAction(SlipstreamService.ACTION_DISCONNECT))
    }

    /** Cells as large as fit [width] and the height there is, up to [REMOTE_CELL_MAX]. */
    @Composable
    private fun RemoteTile(width: Dp) {
        val grid = layout
        if (grid.rows == 0) return
        BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            val tall = if (constraints.hasBoundedHeight) maxHeight / grid.rows else REMOTE_CELL_MAX
            val cell = minOf(width / RemoteLayout.COLUMNS, tall, REMOTE_CELL_MAX)
            RemoteGrid(grid, cell, RemoteColours(neutral, onSurface, primaryContainer, onPrimaryContainer), ::pressRemote)
        }
    }

    @Composable
    private fun MediaKeys(size: Dp, playSize: Dp, gap: Dp) {
        Row(horizontalArrangement = Arrangement.spacedBy(gap), verticalAlignment = Alignment.CenterVertically) {
            KeyButton(KeyEvent.KEYCODE_MEDIA_PREVIOUS, R.drawable.ic_sl_skip_previous, "Previous track", size)
            KeyButton(
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, R.drawable.ic_sl_play_pause, "Play or pause", playSize,
                primaryContainer, onPrimaryContainer,
            )
            KeyButton(KeyEvent.KEYCODE_MEDIA_NEXT, R.drawable.ic_sl_skip_next, "Next track", size)
        }
    }

    @Composable
    private fun NavButtons(size: Dp, gap: Dp) {
        Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
            KeyButton(KeyEvent.KEYCODE_BACK, R.drawable.ic_sl_nav_back, "Back", size, tertiaryContainer, onTertiaryContainer)
            KeyButton(KEYCODE_HOME, R.drawable.ic_sl_nav_home, "Home", size, tertiaryContainer, onTertiaryContainer)
        }
    }

    /** Held while the finger is down, so long presses work. */
    @Composable
    private fun KeyButton(
        code: Int,
        icon: Int,
        description: String,
        size: Dp,
        fill: Color = neutral,
        tint: Color = onSurface,
        rotation: Float = 0f,
        modifier: Modifier = Modifier,
    ) {
        Box(
            modifier.size(size).clip(CircleShape).background(fill).keyPress(code, description),
            contentAlignment = Alignment.Center,
        ) {
            Icon(painterResource(icon), null, tint = tint, modifier = Modifier.size(size * 0.44f).rotate(rotation))
        }
    }

    @Composable
    private fun Modifier.keyPress(code: Int, description: String): Modifier {
        val view = LocalView.current
        var pressed by remember { mutableStateOf(false) }
        return this
            .background(if (pressed) onSurface.copy(alpha = 0.16f) else Color.Transparent)
            .semantics {
                role = Role.Button
                contentDescription = description
                onClick { press(code); true }
            }
            .pointerInput(code) {
                awaitEachGesture {
                    awaitFirstDown().consume()
                    pressed = true
                    view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    send(code, true)
                    waitForUpOrCancellation()
                    pressed = false
                    send(code, false)
                }
            }
    }

    @Composable
    private fun SettingsButton() {
        Box(
            Modifier.size(48.dp).tappable(CircleShape, onClick = ::openSettings),
            contentAlignment = Alignment.Center,
        ) {
            Icon(painterResource(UiR.drawable.ic_sl_settings), "Settings", tint = onSurface, modifier = Modifier.size(24.dp))
        }
    }
}

/** Separate so a preview opens fresh over settings. */
class PhoneRemotePreviewActivity : PhoneRemoteActivity()

private val APP_CELL = 80.dp
private val APP_ICON = 48.dp
private val TASKBAR = 64.dp
private val ROW_GAP = 12.dp
private val TASKBAR_GAP = 24.dp

private val MODULE_GAP = 32.dp

private val PULSE = 280.dp
private val PULSE_LOGO = 96.dp
private const val RINGS = 3
/** At the listening pace. */
private const val RING_PERIOD_S = 3.6f
private const val PULSE_EASE_MS = 800
private const val SCREEN_MS = 500
private const val BURST_MS = 900
private const val LABEL_FADE_MS = 250

/** The old label out, then the new one in. */
private fun labelFade() = fadeIn(tween(LABEL_FADE_MS, delayMillis = LABEL_FADE_MS)) togetherWith fadeOut(tween(LABEL_FADE_MS))

/** Shared element keys. */
private const val LOGO = "logo"
private const val TITLE = "title"
private const val STATUS = "status"

private enum class Wait { OFF, LOADING, WAITING, CONNECTING, FAILED }

/** One turn of the loading arc. */
private const val SPIN_MS = 1100

/** The media keys at full size: two 64 dp, one 80 dp, two 20 dp gaps. */
private val MEDIA_WIDTH = 248.dp
/** As big as the media keys' play button. */
private val NAV_MAX = 80.dp
private val REMOTE_CELL_MAX = 96.dp

/** Spare height split evenly around and between the items, the gaps between at least [min]. */
private class EvenGaps(private val min: Dp) : Arrangement.Vertical {
    override val spacing = min

    override fun Density.arrange(totalSize: Int, sizes: IntArray, outPositions: IntArray) {
        if (sizes.isEmpty()) return
        val spare = totalSize - sizes.sum()
        val between = sizes.size - 1
        val gap = maxOf(min.roundToPx(), spare / (between + 2))
        var y = maxOf(0, (spare - gap * between) / 2)
        sizes.forEachIndexed { i, size ->
            outPositions[i] = y
            y += size + gap
        }
    }
}

@OptIn(ExperimentalSharedTransitionApi::class)
private class Shared(val scope: SharedTransitionScope, val visibility: AnimatedVisibilityScope)

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
private fun Modifier.shared(shared: Shared, key: String): Modifier = with(shared.scope) {
    this@shared.sharedBounds(rememberSharedContentState(key), shared.visibility)
}
