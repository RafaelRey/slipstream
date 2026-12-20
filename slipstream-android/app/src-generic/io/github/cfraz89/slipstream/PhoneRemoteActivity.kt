@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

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
import android.view.MotionEvent
import android.view.View
import android.view.ViewTreeObserver
import android.view.WindowManager
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.SnackbarVisuals
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.ui.graphics.StrokeCap
import kotlin.math.PI
import kotlin.math.sin
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.graphics.drawscope.Stroke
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
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.lerp
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.window.Dialog
import io.github.cfraz89.slipstream.aa.AndroidAuto
import io.github.cfraz89.slipstream.ui.R as UiR
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.LoadingIndicator
import kotlinx.coroutines.delay
import androidx.compose.material3.TextButton
import androidx.compose.ui.draw.alpha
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
        /** The last thing that went wrong, as [Variant.onFailure] gives it. */
        var failure by mutableStateOf<Failure?>(null)
        /** An unpaired head unit found nearby. */
        var discovered by mutableStateOf<BluetoothDevice?>(null)
        /** Set until pairing ends; the head unit may start it itself after an SDP lookup. */
        var pairing by mutableStateOf<BluetoothDevice?>(null)
        /** A disabled head unit wanting to connect, as address and name. */
        var waitingDevice by mutableStateOf<Pair<String, String>?>(null)

        class Failure(val message: String, val atUptimeMs: Long)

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
        private const val HOME_POLL_MS = 1_000L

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
    private val dim = RemoteDim(this) { connected && !preview }
    private val background = Executors.newSingleThreadExecutor()

    private var rows by mutableStateOf(emptyList<List<RemoteControl>>())
    private var layout by mutableStateOf(RemoteLayout(emptyList()))
    private var shortcuts by mutableStateOf(emptyList<AppEntry>())
    private var allApps by mutableStateOf(appsCache.orEmpty())
    private var drawerOpen by mutableStateOf(false)
    /** The head unit shows home; polled. */
    private var atHome by mutableStateOf(false)
    private val shortcutsChanged: () -> Unit = {
        if (!background.isShutdown) background.execute { refreshLauncher() }
    }
    private var profile by mutableStateOf<Profile?>(null)
    private var unitName by mutableStateOf<String?>(null)
    private var unit by mutableStateOf<KnownDevice?>(null)
    /** Opened from settings outside a session. */
    private var preview = false

    private val tones by lazy { RemoteTones(this) }
    private val surface get() = tones.surface
    private val onSurface get() = tones.onSurface
    private val onSurfaceVariant get() = tones.onSurfaceVariant
    private val neutral get() = tones.neutral
    private val primaryContainer get() = tones.primaryContainer
    private val onPrimaryContainer get() = tones.onPrimaryContainer
    private val tertiary get() = tones.tertiary
    private val tertiaryContainer get() = tones.tertiaryContainer
    private val onTertiaryContainer get() = tones.onTertiaryContainer
    private val primary get() = tones.primary
    private val sheet get() = tones.sheet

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
        setContent {
            LaunchedEffect(connected) { dim.refresh() }
            PhoneRemote()
        }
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
        if (!preview) Bluetooth.remoteShown(true)
        // Run now so it's queued ahead of onResume's slower background work.
        main.removeCallbacks(pollHeadUnit)
        pollHeadUnit.run()
    }

    /** Settings opened from here may have changed things. */
    override fun onResume() {
        super.onResume()
        SlipstreamMode.listen(this)
        dim.start()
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
        main.post(pollHome)
    }

    private val pollHome = object : Runnable {
        override fun run() {
            if (!preview && !background.isShutdown) {
                background.execute {
                    val home = Variant.topPackage() == Variant.APP_ID
                    main.post { atHome = home }
                }
            }
            main.postDelayed(this, HOME_POLL_MS)
        }
    }

    private fun refreshProfile() {
        unitName = Profiles.activeUnitName(this)
        unit = Profiles.activeUnitAddress()?.let { address ->
            Devices.all(this).firstOrNull { it.address.equals(address, ignoreCase = true) }
        }
        profile = Profiles.current(this)
        rows = RemoteControl.rows(this)
        layout = RemoteLayout.load(this)
    }

    /** Background thread. */
    private fun refreshLauncher() {
        val entries = RemoteScene.shortcuts(this)
        main.post { shortcuts = entries }
    }

    private val showsApps get() = rows.any { RemoteControl.APPS in it } && SlipstreamMode.isOn(this)

    private fun open(entry: AppEntry) {
        if (preview) return
        AppRepository.bringOver?.invoke(entry.component)
    }

    override fun onPause() {
        main.removeCallbacks(pollHome)
        dim.stop()
        super.onPause()
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        dim.touched()
        return super.dispatchTouchEvent(event)
    }

    override fun onStop() {
        main.removeCallbacks(pollHeadUnit)
        if (!preview) {
            Bluetooth.remoteShown(false)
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
        // As the head unit's bar does: home's home key opens the app drawer.
        if (code == KEYCODE_HOME && atHome) {
            if (!down) background.execute { Variant.allApps() }
            return
        }
        background.execute { Variant.remote(this, code, down) }
    }

    private fun press(code: Int) {
        send(code, true)
        send(code, false)
    }

    /** Names of the enabled head units. Null until read. */
    private var listenedFor by mutableStateOf<List<String>?>(null)

    private fun listenedFor(): List<String> = Home.enabledUnits(this)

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
                ask?.let { AskDialog(it) }
                help?.let { SlipstreamTheme { HelpScreen(it) { help = null } } }
                EncoderNotice()
            }
        }
    }

    @Composable
    private fun EncoderNotice() {
        val notices = remember { SnackbarHostState() }
        val fallback = connected && !preview && ScreenStream.softwareFallback
        LaunchedEffect(fallback) {
            if (!fallback) {
                notices.currentSnackbarData?.dismiss()
                return@LaunchedEffect
            }
            val result = notices.showSnackbar(
                "Hardware encoding failed, using software encoding. Performance will be impacted.",
                actionLabel = "Report issue",
                withDismissAction = true,
                duration = SnackbarDuration.Indefinite,
            )
            if (result == SnackbarResult.ActionPerformed) {
                startActivity(
                    Intent(this@PhoneRemoteActivity, SettingsActivity::class.java)
                        .putExtra(SettingsActivity.EXTRA_REPORT, "Hardware encoding failed"),
                )
            }
        }
        Box(Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp), contentAlignment = Alignment.TopCenter) {
            SnackbarHost(notices)
        }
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

    /** Opens on the head unit. */
    @Composable
    private fun AllApps() {
        BackHandler { drawerOpen = false }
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
                    Modifier.size(48.dp).tappable(CircleShape) { drawerOpen = false },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(painterResource(R.drawable.ic_sl_close), "Close", tint = onSurface, modifier = Modifier.size(24.dp))
                }
                Spacer(Modifier.width(8.dp))
                Text("All apps", style = hudText(22.sp, FontWeight.SemiBold, onSurface))
            }
            val bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
            LazyVerticalGrid(
                columns = GridCells.Adaptive(APP_CELL),
                contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 16.dp + bottom),
                modifier = Modifier.weight(1f).fillMaxWidth(),
            ) {
                items(allApps, key = { it.component.flattenToString() }) { entry ->
                    AppCell(tones, entry.icon, entry.label, APP_ICON) {
                        open(entry)
                        drawerOpen = false
                    }
                }
            }
        }
    }

    /** The remote, with the launcher beside or above it when apps are shown. */
    @Composable
    private fun Controls(shared: Shared) {
        val scene = RemoteScene(
            tones, rows, layout, shortcuts, showsApps,
            press = if (preview) null else ::send,
            openApp = ::open,
            atHome = atHome,
            allApps = { drawerOpen = true },
        )
        RemoteControls(scene, Modifier.fillMaxSize().background(surface).safeDrawingPadding()) {
            Header(shared, it)
        }
    }

    @Composable
    private fun Header(shared: Shared, modifier: Modifier) = Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        RemoteHeader(
            tones, unitName ?: "Connected", Modifier.fillMaxWidth(),
            logo = Modifier.shared(shared, LOGO),
            titled = Modifier.shared(shared, STATUS),
            onEditProfile = profile?.id?.takeUnless { preview }?.let { id ->
                { startActivity(Intent(this@PhoneRemoteActivity, SettingsActivity::class.java).putExtra(SettingsActivity.EXTRA_PROFILE, id)) }
            },
            device = unit?.shownIcon ?: DeviceIcon.SCREEN,
            onDevice = unit?.address?.takeUnless { preview }?.let { address ->
                {
                    startActivity(
                        Intent(this@PhoneRemoteActivity, SettingsActivity::class.java)
                            .putExtra(SettingsActivity.EXTRA_DEVICE, address),
                    )
                }
            },
            onDisconnect = {
                if (preview) {
                    finish()
                } else {
                    ask = Ask(
                        "Disconnect?", "Ends the session with ${unitName ?: "the head unit"}.",
                        "Disconnect", ::disconnect, "Cancel", {},
                    )
                }
            },
        )
        val aaProblem = when {
            preview -> null
            AndroidAuto.stuck -> "Android Auto was stuck and has been restarted. Start its head unit server."
            AndroidAuto.missing -> "Android Auto's head unit server isn't running. Start it from its settings."
            else -> null
        }
        if (aaProblem != null) {
            Box(Modifier.padding(horizontal = 16.dp)) {
                Notice(
                    aaProblem, "Open",
                    icon = UiR.drawable.ic_sl_warning,
                ) {
                    startActivity(AndroidAuto.settings().addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            }
            Spacer(Modifier.height(12.dp))
        }
        LaunchedEffect(connected) { refreshProfile() }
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
        val home = Home.state(
            this, status, retryable, Bluetooth.pausedFor, issues.map { it.issue.text }, listenedFor, loaded, listening,
            pairing?.let { Devices.title(this, it.address, deviceName(it)) },
        )
        Column(Modifier.fillMaxSize().background(surface).safeDrawingPadding()) {
            HudAppBar(
                tones,
                Modifier.fillMaxWidth(),
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        // The script sits low in its line, so it's raised to look centred.
                        Box(Modifier.offset(y = (-4).dp)) { Title(shared) }
                        Spacer(Modifier.width(16.dp))
                        EnabledSwitch()
                    }
                },
            ) {
                HeaderButton(tones, UiR.drawable.ic_sl_settings, "Settings", ::openSettings)
            }
            BoxWithConstraints(
                Modifier.weight(1f).fillMaxWidth().padding(start = SCREEN_PADDING, end = SCREEN_PADDING, bottom = SCREEN_PADDING),
                contentAlignment = Alignment.Center,
            ) {
                if (maxWidth > maxHeight) {
                    Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
                        Column(
                            Modifier.weight(1f).fillMaxHeight(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Pulse(home.mode, shared, Modifier.weight(1f).fillMaxWidth())
                        }
                        Spacer(Modifier.width(24.dp))
                        Column(
                            Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                        ) {
                            Waiting(home, shared)
                        }
                    }
                } else {
                    Column(
                        Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Pulse(home.mode, shared, Modifier.fillMaxWidth().height(PULSE))
                        Spacer(Modifier.height(24.dp))
                        Waiting(home, shared)
                    }
                }
            }
            val version = remember { Updates.label(this@PhoneRemoteActivity) }
            Text(
                version,
                Modifier.align(Alignment.CenterHorizontally).padding(bottom = 8.dp),
                style = hudText(12.sp, FontWeight.Normal, onSurfaceVariant),
            )
        }
        LaunchedEffect(failure) {
            val shown = failure?.takeIf { SystemClock.uptimeMillis() - it.atUptimeMs < FAILURE_FRESH_MS } ?: return@LaunchedEffect
            snackbars.currentSnackbarData?.dismiss()
            snackbars.showSnackbar(FailureVisuals(shown.message))
        }
        Box(Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp), contentAlignment = Alignment.BottomCenter) {
            SnackbarHost(snackbars) { data ->
                if (data.visuals is FailureVisuals) {
                    Snackbar(data)
                    return@SnackbarHost
                }
                // The switch's snackbar takes the state's colour, as the pulse does.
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
    private fun Waiting(home: HomeState, shared: Shared) {
        AnimatedContent(
            home.headline,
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
        // Setup issues get their own card below.
        val hint = home.hint.takeIf { issues.isEmpty() }
        AnimatedContent(hint, transitionSpec = { labelFade() }, label = "hint") { text ->
            if (text != null) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Spacer(Modifier.height(14.dp))
                    Text(text, style = hudCaption().copy(color = onSurfaceVariant), textAlign = TextAlign.Center)
                }
            }
        }
        Spacer(Modifier.height(48.dp))
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(24.dp)) {
            Actions(home)
        }
    }

    /** The notices, button and cards below the hint. */
    @Composable
    private fun Actions(home: HomeState) {
        val found = discovered?.takeIf { it.bondState == BluetoothDevice.BOND_NONE }
        val asking = waitingDevice
        when {
            home.mode != HomeMode.WAITING -> {}
            asking != null ->
                Notice("${asking.second} (Disabled)", "Connect", icon = unitIcon(asking.first, asking.second)) {
                    enableDevice(asking.first)
                }
            found != null -> {
                val name = Devices.title(this@PhoneRemoteActivity, found.address, deviceName(found))
                Notice(name, "Pair and connect", icon = unitIcon(found.address, name)) {
                    // Android Auto takes a unit the moment it pairs.
                    Variant.carPlayBusy(this@PhoneRemoteActivity, found.address)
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
        }
        home.action?.let { action ->
            Pill(action.label, icon = action.icon) {
                when (action) {
                    HomeAction.RESUME -> Bluetooth.unpause()
                    HomeAction.RETRY -> startService(
                        Intent(this@PhoneRemoteActivity, SlipstreamService::class.java)
                            .setAction(SlipstreamService.ACTION_RETRY),
                    )
                }
            }
        }
        if (loaded && issues.isNotEmpty()) {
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
                        Pill(step.action, busy = step.busy) {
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
            Row(
                Modifier.widthIn(max = 420.dp).fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(sheet)
                    .padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f).padding(end = 16.dp)) {
                    Text(
                        "Slipstream ${release.version} (build ${release.build}) available",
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
                            LinearWavyProgressIndicator(progress = { it }, modifier = bar, color = primary, trackColor = primaryContainer)
                        } ?: LinearWavyProgressIndicator(modifier = bar, color = primary, trackColor = primaryContainer)
                    }
                }
                Pill("Update", busy = updating) {
                    updating = true
                    Updates.install(this@PhoneRemoteActivity, release)
                }
            }
        }
    }

    private fun unitIcon(address: String, name: String): Int =
        (Devices.all(this).firstOrNull { it.address.equals(address, ignoreCase = true) }?.shownIcon ?: DeviceIcon.guess(name)).res

    private fun deviceName(device: BluetoothDevice): String = try {
        device.name ?: device.address
    } catch (e: SecurityException) {
        device.address
    }

    /** With [action], [onTap] is its button's; else the whole notice's. */
    @Composable
    private fun Notice(
        text: String,
        action: String? = null,
        icon: Int = UiR.drawable.ic_sl_bluetooth,
        onTap: (() -> Unit)? = null,
    ) {
        Row(
            Modifier.widthIn(max = 420.dp).fillMaxWidth()
                .then(if (onTap != null && action == null) Modifier.tappable(RoundedCornerShape(20.dp), onClick = onTap) else Modifier)
                .clip(RoundedCornerShape(20.dp))
                .background(primaryContainer)
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(painterResource(icon), null, tint = onPrimaryContainer, modifier = Modifier.size(22.dp))
            Spacer(Modifier.width(12.dp))
            Text(text, style = hudText(16.sp, FontWeight.Medium, onPrimaryContainer), modifier = Modifier.weight(1f))
            if (action != null && onTap != null) {
                Spacer(Modifier.width(12.dp))
                Box(
                    Modifier.height(44.dp).tappable(CircleShape, onClick = onTap).background(onPrimaryContainer)
                        .padding(horizontal = 18.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(action.uppercase(), style = hudText(14.sp, FontWeight.SemiBold, primaryContainer).copy(shadow = null), maxLines = 1)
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
    private fun Pill(
        label: String,
        modifier: Modifier = Modifier,
        busy: Boolean = false,
        icon: Int? = null,
        onTap: () -> Unit,
    ) {
        Box(
            modifier
                .height(52.dp)
                .widthIn(min = 140.dp)
                .tappable(CircleShape, onClick = onTap)
                .background(primaryContainer)
                .padding(horizontal = 24.dp),
            contentAlignment = Alignment.Center,
        ) {
            if (busy) {
                LoadingIndicator(Modifier.size(40.dp), color = onPrimaryContainer)
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (icon != null) {
                        Icon(painterResource(icon), null, tint = onPrimaryContainer, modifier = Modifier.size(22.dp))
                        Spacer(Modifier.width(8.dp))
                    }
                    Text(label.uppercase(), style = hudText(17.sp, FontWeight.SemiBold, onPrimaryContainer).copy(shadow = null))
                }
            }
        }
    }

    /** Slow while listening, quick while connecting. */
    @Composable
    private fun Pulse(mode: HomeMode, shared: Shared, modifier: Modifier) {
        val speed by animateFloatAsState(
            when (mode) {
                HomeMode.WAITING -> 1f
                HomeMode.CONNECTING -> 3f
                else -> 0f
            },
            tween(PULSE_EASE_MS),
            label = "speed",
        )
        val strength by animateFloatAsState(
            when (mode) {
                HomeMode.WAITING -> LISTENING_STRENGTH
                HomeMode.CONNECTING -> 1f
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
                    if (last != 0L) phase = (phase + (now - last) / 1e9f * speed / WAVE_PERIOD_S) % 1f
                    last = now
                }
            }
        }
        // Behind the logo until the first state is read.
        val loading by animateFloatAsState(if (mode == HomeMode.LOADING) 1f else 0f, tween(PULSE_EASE_MS), label = "loading")
        val burst = remember { Animatable(1f) }
        var enabling by remember { mutableStateOf(true) }
        LaunchedEffect(toggles) {
            if (toggles == 0) return@LaunchedEffect
            enabling = listening
            burst.snapTo(0f)
            burst.animateTo(1f, tween(BURST_MS, easing = LinearOutSlowInEasing))
        }
        Box(modifier, contentAlignment = Alignment.Center) {
            Canvas(Modifier.fillMaxSize()) {
                // Switching off, the waves shrink into the logo in the off colour; switching on, they grow back out.
                val b = burst.value
                val away = if (b >= 1f) 0f else if (enabling) 1f - b else b
                val level = if (b >= 1f) strength else (1f - away) * LISTENING_STRENGTH
                if (level > 0f) {
                    val amplitude = AMPLITUDE.toPx()
                    val color = lerp(Color.White, tertiary, away)
                    val fade = Brush.radialGradient(listOf(color, color.copy(alpha = 0f)), center, size.maxDimension / 2)
                    val wavelength = WAVELENGTH.toPx()
                    val shift = phase * wavelength
                    scale(1f - away, center) {
                        for (wave in WAVES) {
                            val y = center.y + wave.offset.toPx()
                            val path = Path()
                            var x = 0f
                            while (x <= size.width) {
                                val point = y - amplitude * sin(2 * PI.toFloat() * (x - shift) / wavelength)
                                if (x == 0f) path.moveTo(x, point) else path.lineTo(x, point)
                                x += 2f
                            }
                            drawPath(
                                path, fade, alpha = wave.alpha * level,
                                style = Stroke(wave.width.toPx(), cap = StrokeCap.Round),
                            )
                        }
                    }
                }
            }
            // While loading, the indicator stands in for the logo's disc.
            if (loading > 0f) {
                LoadingIndicator(
                    Modifier.size(LOADING_SIZE).alpha(loading), color = colorResource(R.color.sl_icon_background),
                )
                Image(painterResource(R.drawable.ic_sl_app_core), null, Modifier.size(PULSE_LOGO).alpha(loading))
            }
            val active by animateFloatAsState(
                if (mode == HomeMode.OFF || mode == HomeMode.PAUSED) 0f else 1f, tween(PULSE_EASE_MS), label = "active",
            )
            val paused by animateFloatAsState(if (mode == HomeMode.PAUSED) 1f else 0f, tween(PULSE_EASE_MS), label = "paused")
            Image(
                painterResource(R.drawable.ic_sl_app), null,
                Modifier.shared(shared, LOGO).size(PULSE_LOGO)
                    .alpha((1f - loading) * (0.5f + 0.5f * active) * (1f - 0.6f * paused)),
                colorFilter = if (active < 1f) ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(active) }) else null,
            )
            if (paused > 0f) {
                Icon(
                    painterResource(UiR.drawable.ic_sl_pause), null, tint = onSurface,
                    modifier = Modifier.size(PAUSE_GLYPH).alpha(0.55f * paused).scale(0.6f + 0.4f * paused),
                )
            }
        }
    }

    private fun openSettings() {
        startActivity(Intent(this, SettingsActivity::class.java))
    }

    private fun disconnect() {
        if (preview) {
            finish()
            return
        }
        shownRemote = false
        startService(Intent(this, SlipstreamService::class.java).setAction(SlipstreamService.ACTION_DISCONNECT))
    }

}

/** Separate so a preview opens fresh over settings. */
class PhoneRemotePreviewActivity : PhoneRemoteActivity()

private val APP_CELL = 80.dp
private val APP_ICON = 48.dp

private val PULSE = 280.dp
private val PULSE_LOGO = 96.dp
private val PAUSE_GLYPH = 56.dp
/** So the narrowest of its shapes still clears the logo's ring. */
private val LOADING_SIZE = 150.dp
/** At the listening pace. */
private const val WAVE_PERIOD_S = 3.6f

/** Weighted as ic_sl_app's streaks are. */
private class Wave(val offset: Dp, val width: Dp, val alpha: Float)

private val WAVELENGTH = 180.dp
private val AMPLITUDE = 16.dp
private val WAVES = listOf(Wave((-56).dp, 2.5.dp, 0.6f), Wave(0.dp, 3.dp, 0.8f), Wave(56.dp, 2.5.dp, 1f))
private const val PULSE_EASE_MS = 800
private const val SCREEN_MS = 500
private const val BURST_MS = 900
private const val LISTENING_STRENGTH = 0.5f
private const val LABEL_FADE_MS = 250
/** Older failures aren't shown on opening home. */
private const val FAILURE_FRESH_MS = 60_000L

private class FailureVisuals(override val message: String) : SnackbarVisuals {
    override val actionLabel: String? = null
    override val withDismissAction = true
    override val duration = SnackbarDuration.Long
}

/** The old label out, then the new one in. */
private fun labelFade() = fadeIn(tween(LABEL_FADE_MS, delayMillis = LABEL_FADE_MS)) togetherWith fadeOut(tween(LABEL_FADE_MS))

/** Shared element keys. */
private const val LOGO = "logo"
private const val TITLE = "title"
private const val STATUS = "status"


@OptIn(ExperimentalSharedTransitionApi::class)
private class Shared(val scope: SharedTransitionScope, val visibility: AnimatedVisibilityScope)

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
private fun Modifier.shared(shared: Shared, key: String): Modifier = with(shared.scope) {
    this@shared.sharedBounds(rememberSharedContentState(key), shared.visibility)
}
