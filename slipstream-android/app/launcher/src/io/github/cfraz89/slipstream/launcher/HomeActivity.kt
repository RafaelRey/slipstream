package io.github.cfraz89.slipstream.launcher

import android.app.WallpaperManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Rect
import android.animation.ValueAnimator
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.format.DateFormat
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import android.app.ActivityOptions
import android.graphics.drawable.GradientDrawable
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import android.view.Gravity
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.ComponentDialog
import androidx.activity.compose.setContent
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.ComposeView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Image
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.dimensionResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import io.github.cfraz89.slipstream.DrawableImage
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Status, now playing and shortcut slots, with an app drawer. */
class HomeActivity : ComponentActivity() {

    private companion object {
        /** For Slipstream's preview. */
        const val EXTRA_EXIT_ON_BACK = "io.github.cfraz89.slipstream.EXIT_ON_BACK"
        const val STATE_DRAWER = "drawer"
        const val WEATHER_REFRESH_MS = 15 * 60 * 1000L
        const val PARTS_REFRESH_MS = 2_000L
        const val DRAWER_MS = 280
        const val FLATTEN_MS = 250
        const val DRAWER_START_SCALE = 1.12f
        /** A label line's height over its font size. */
        const val LABEL_LINE = 1.3f
    }

    private var drawerOpen by mutableStateOf(false)
    private var apps by mutableStateOf(emptyList<AppEntry>())

    private val closeDrawer = OnBackInvokedCallback { closeDrawer() }
    private val closePicker = OnBackInvokedCallback { HomeBars.current?.let { pick(it, null) } }

    /** The side whose picker is open. */
    private var picking by mutableStateOf<Int?>(null)

    /** Home is the stack's root. */
    private val swallowBack = OnBackInvokedCallback { }

    private val leavePreview = OnBackInvokedCallback {
        LauncherPreview.onExit?.invoke()
        finish()
    }

    private lateinit var nowPlaying: NowPlaying
    private val handler = Handler(Looper.getMainLooper())
    /** E.g. from the phone remote. */
    private val shortcutsChanged: () -> Unit = { handler.post { if (!isDestroyed) refreshGrid() } }

    private var shownWallpaper by mutableStateOf<Drawable?>(null)
    /** Whether the window's opening animation has finished. */
    private var entered by mutableStateOf(false)
    private var wallpaperSize = IntSize.Zero
    private var wallpaperAt = Offset.Zero
    private var loadedWallpaper: String? = null
    private var wallpaperGeneration = 0
    private var weather by mutableStateOf<Weather.Now?>(null)
    private var parts by mutableStateOf(HomePart.entries.toSet())
    private var appsButton by mutableStateOf(true)
    private var shortcuts by mutableStateOf<List<AppEntry>>(emptyList())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        splashScreen.setOnExitAnimationListener { it.remove() }
        // Previews show the settled screen.
        if (LauncherPreview.profile != null && Build.VERSION.SDK_INT >= 34) {
            overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0)
        }
        window.setDecorFitsSystemWindows(false)
        ShortcutStore.listeners += shortcutsChanged
        nowPlaying = NowPlaying(this)
        if (savedInstanceState?.getBoolean(STATE_DRAWER) == true) openDrawer()
        // On the phone, back behaves normally.
        if (!SystemBars.onPhone(this)) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(
                OnBackInvokedDispatcher.PRIORITY_DEFAULT,
                if (intent.getBooleanExtra(EXTRA_EXIT_ON_BACK, false)) leavePreview else swallowBack,
            )
        }
        WallpaperManager.getInstance(this)
            .addOnColorsChangedListener(wallpaperChanged, Handler(mainLooper))
        Wallpapers.watch(this)

        setContent { LauncherTheme { Home() } }
    }

    override fun onEnterAnimationComplete() {
        super.onEnterAnimationComplete()
        entered = true
    }

    override fun onDestroy() {
        ShortcutStore.listeners -= shortcutsChanged
        WallpaperManager.getInstance(this).removeOnColorsChangedListener(wallpaperChanged)
        onBackInvokedDispatcher.unregisterOnBackInvokedCallback(swallowBack)
        onBackInvokedDispatcher.unregisterOnBackInvokedCallback(leavePreview)
        onBackInvokedDispatcher.unregisterOnBackInvokedCallback(closeDrawer)
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        SystemBars.hide(this)
        loadWallpaper()
        refreshGrid()
        refreshWeather.run()
        refreshParts.run()
        nowPlaying.start()
    }

    override fun onPause() {
        nowPlaying.stop()
        handler.removeCallbacks(refreshWeather)
        handler.removeCallbacks(refreshParts)
        super.onPause()
    }

    /** Polled: the profile can change mid-session. */
    private val refreshParts = object : Runnable {
        override fun run() {
            parts = HomePart.entries.filter { it.shown(this@HomeActivity) }.toSet()
            handler.postDelayed(this, PARTS_REFRESH_MS)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_DRAWER, drawerOpen)
    }

    /** Handled in place, per the manifest. */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        refreshGrid()
    }

    private val refreshWeather = object : Runnable {
        override fun run() {
            Thread({
                val now = Weather.now(this@HomeActivity)
                runOnUiThread { if (!isDestroyed) weather = now }
            }, "slipstream-weather").start()
            handler.postDelayed(this, WEATHER_REFRESH_MS)
        }
    }

    /** The shortcuts in order, past any uninstalled. */
    private fun refreshGrid() {
        appsButton = Prefs.appsButton(this)
        shortcuts = ShortcutStore.all(this).mapNotNull { AppRepository.entryFor(this, it) }
    }

    /** Needs the laid-out size. Reloads only when the choice, wallpaper or size changes. */
    private fun loadWallpaper() {
        val (width, height) = wallpaperSize
        if (width == 0 || height == 0) return
        val key = "${Wallpapers.stamp(this)} ${width}x$height $wallpaperGeneration"
        if (key == loadedWallpaper) return
        loadedWallpaper = key
        // Fetching through the shell server can take a second.
        Wallpapers.cached(key)?.let {
            showWallpaper(it)
            return
        }
        Thread({
            val drawable = Wallpapers.load(this, width, height)
            Wallpapers.keep(key, drawable)
            runOnUiThread {
                if (!isDestroyed && key == loadedWallpaper) showWallpaper(drawable)
            }
        }, "slipstream-wallpaper").start()
    }

    private fun showWallpaper(drawable: Drawable) {
        shownWallpaper = drawable
    }

    private val wallpaperChanged = WallpaperManager.OnColorsChangedListener { _, _ ->
        runOnUiThread {
            wallpaperGeneration++
            if (!isDestroyed) loadWallpaper()
        }
    }

    private fun openDrawer() {
        if (drawerOpen) return
        onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_OVERLAY, closeDrawer)
        drawerOpen = true
        loadApps()
    }

    private fun loadApps() {
        Thread({
            val all = AppRepository.launchableApps(this)
            runOnUiThread { if (!isDestroyed) apps = all }
        }, "slipstream-apps").start()
    }

    /** Opens [side]'s picker, clearing its app out of the way; null closes it and docks the app again. */
    private fun pick(bars: HomeBars.Bars, side: Int?) {
        if (side == picking) return
        if (picking == null) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_OVERLAY, closePicker)
        } else if (side == null) {
            onBackInvokedDispatcher.unregisterOnBackInvokedCallback(closePicker)
        }
        picking = side
        if (side != null) loadApps()
        Thread({ bars.picking(side) }, "slipstream-pick").start()
    }

    private fun setSide(bars: HomeBars.Bars, side: Int, value: String) {
        Prefs.setSide(this, side, value)
        forgetPicker()
        Thread(bars.relayout, "slipstream-split").start()
    }

    /** For bars shown afresh, which dock every side's app. */
    private fun forgetPicker() {
        if (picking == null) return
        picking = null
        onBackInvokedDispatcher.unregisterOnBackInvokedCallback(closePicker)
    }

    private fun closeDrawer() {
        if (!drawerOpen) return
        drawerOpen = false
        onBackInvokedDispatcher.unregisterOnBackInvokedCallback(closeDrawer)
    }

    private fun choose(entry: AppEntry) {
        if (AppRepository.launch(this, entry.component)) closeDrawer()
    }

    @Composable
    private fun Home() {
        val bars = HomeBars.current?.takeIf { it.displayId == display.displayId }
        // With bars, the drawer has a window of its own.
        val open = drawerOpen && bars == null
        val blur by animateDpAsState(if (open) 24.dp else 0.dp, tween(DRAWER_MS), label = "blur")
        val clear = bars?.insets?.let { i ->
            with(LocalDensity.current) { PaddingValues(i.left.toDp(), i.top.toDp(), i.right.toDp(), i.bottom.toDp()) }
        } ?: PaddingValues()
        Box(Modifier.fillMaxSize().background(Palette.background)) {
            Wallpaper(Modifier.fillMaxSize().then(if (blur > 0.dp) Modifier.blur(blur) else Modifier))
            Box(
                Modifier.fillMaxSize().background(
                    Brush.verticalGradient(
                        0f to Color(0x66000000),
                        0.5f to Color(0x73000000),
                        1f to Color(0xBF000000),
                    ),
                ),
            )
            Box(Modifier.fillMaxSize().padding(clear)) { Screen(open, blur, bars) }
        }
        if (bars != null) {
            val radius = with(LocalDensity.current) { dimensionResource(R.dimen.blur_radius).roundToPx() }
            DisposableEffect(bars) {
                val panels = bars.panels.map { floating(it, radius) }
                val toggle = { runOnUiThread { if (drawerOpen) closeDrawer() else openDrawer() } }
                HomeBars.toggleDrawer = toggle
                onDispose {
                    panels.forEach { it.dismiss() }
                    forgetPicker()
                    if (HomeBars.toggleDrawer === toggle) HomeBars.toggleDrawer = null
                }
            }
            if (drawerOpen) {
                DisposableEffect(bars) {
                    val gap = resources.getDimensionPixelSize(R.dimen.sheet_top_gap)
                    val area = Rect(0, 0, window.decorView.width, window.decorView.height).apply {
                        left += bars.insets.left + gap
                        top += bars.insets.top + gap
                        right -= bars.insets.right + gap
                        bottom -= bars.insets.bottom + gap
                    }
                    val drawer = floating(
                        HomeBars.Panel(area, resources.getDimension(R.dimen.sheet_corner_radius), getColor(R.color.picker)) {
                            LauncherTheme { Drawer(sheet = false) }
                        },
                        radius,
                        R.style.SlipstreamAnimation_Drawer,
                    )
                    onDispose { drawer.dismiss() }
                }
            }
            val side = bars.split.firstOrNull { it.index == picking }
            if (side != null) {
                DisposableEffect(bars, side.index) {
                    val picker = floating(
                        HomeBars.Panel(
                            Rect(side.rect).apply { top += side.header },
                            resources.getDimension(R.dimen.sheet_corner_radius), getColor(R.color.picker),
                        ) { LauncherTheme { SidePicker(bars, side.index) } },
                        radius,
                        R.style.SlipstreamAnimation_Picker,
                    )
                    onDispose { picker.dismiss() }
                }
            }
        }
    }

    /** What [side] shows: a widget, a shortcut or any app. */
    @Composable
    private fun SidePicker(bars: HomeBars.Bars, side: Int) {
        val choices = listOf(
            DrawerChoice(Prefs.SHORTCUTS, stringResource(R.string.shortcuts), io.github.cfraz89.slipstream.ui.R.drawable.ic_sl_shortcuts) {
                setSide(bars, side, Prefs.SHORTCUTS)
            },
            DrawerChoice(Prefs.NOTIFICATIONS, stringResource(R.string.notifications), io.github.cfraz89.slipstream.ui.R.drawable.ic_sl_bell) {
                setSide(bars, side, Prefs.NOTIFICATIONS)
            },
            DrawerChoice(Prefs.INFO_PANEL, stringResource(R.string.info_panel), io.github.cfraz89.slipstream.ui.R.drawable.ic_sl_clock) {
                setSide(bars, side, Prefs.INFO_PANEL)
            },
            DrawerChoice(Prefs.APPS, stringResource(R.string.apps), io.github.cfraz89.slipstream.ui.R.drawable.ic_sl_apps) {
                setSide(bars, side, Prefs.APPS)
            },
        )
        AppDrawer(apps, choices, shortcuts, sheet = false, rows = true) {
            setSide(bars, side, it.component.packageName)
        }
    }

    /** In a window of its own, so the system blurs home under it; keys stay with the apps. */
    private fun floating(panel: HomeBars.Panel, blur: Int, animation: Int? = null) = ComponentDialog(this, R.style.SlipstreamTheme_Panel).apply {
        // Padded to keep the content on [panel.rect] as the window grows to [panel.flat].
        val frame = FrameLayout(context).apply { addView(ComposeView(context).apply { setContent { panel.content() } }) }
        setContentView(frame)
        val background = GradientDrawable()
        window?.run {
            animation?.let(::setWindowAnimations)
            setBackgroundDrawable(background)
            addFlags(
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            )
            setBackgroundBlurRadius(blur)
            setGravity(Gravity.TOP or Gravity.START)
        }
        val flat = panel.flat
        fun place(f: Float) {
            val r = if (flat == null) panel.rect else Rect(
                lerp(panel.rect.left, flat.left, f), lerp(panel.rect.top, flat.top, f),
                lerp(panel.rect.right, flat.right, f), lerp(panel.rect.bottom, flat.bottom, f),
            )
            background.cornerRadius = panel.corner * (1 - f)
            val alpha = lerp(android.graphics.Color.alpha(panel.tint), 255, f)
            background.setColor((panel.tint and 0xffffff) or (alpha shl 24))
            frame.setPadding(panel.rect.left - r.left, panel.rect.top - r.top, r.right - panel.rect.right, r.bottom - panel.rect.bottom)
            window?.attributes = window?.attributes?.apply {
                x = r.left
                y = r.top
                width = r.width()
                height = r.height()
            }
        }
        place(if (panel.flattened.value) 1f else 0f)
        show()
        if (flat != null) {
            var shape = if (panel.flattened.value) 1f else 0f
            var animator: ValueAnimator? = null
            val job = lifecycleScope.launch {
                snapshotFlow { panel.flattened.value }.collect { on ->
                    animator?.cancel()
                    animator = ValueAnimator.ofFloat(shape, if (on) 1f else 0f).apply {
                        duration = FLATTEN_MS.toLong()
                        interpolator = DecelerateInterpolator()
                        addUpdateListener {
                            shape = it.animatedValue as Float
                            place(shape)
                        }
                        start()
                    }
                }
            }
            setOnDismissListener {
                job.cancel()
                animator?.cancel()
            }
        }
    }

    private fun lerp(from: Int, to: Int, f: Float) = from + ((to - from) * f).roundToInt()

    @Composable
    private fun Wallpaper(modifier: Modifier) {
        DrawableImage(
            shownWallpaper,
            modifier.onGloballyPositioned {
                if (it.size != wallpaperSize) {
                    wallpaperSize = it.size
                    wallpaperAt = it.positionInWindow()
                    shownWallpaper?.let(::showWallpaper)
                    loadWallpaper()
                }
            },
            crop = true,
        )
    }

    @Composable
    private fun Screen(open: Boolean, blur: Dp, bars: HomeBars.Bars?) {
        Box(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxSize().then(if (blur > 0.dp) Modifier.blur(blur) else Modifier)) {
                HomeContent(bars)
            }
            AnimatedVisibility(
                open,
                enter = fadeIn(tween(DRAWER_MS)) +
                    scaleIn(tween(DRAWER_MS, easing = FastOutSlowInEasing), initialScale = DRAWER_START_SCALE),
                exit = fadeOut(tween(DRAWER_MS)) +
                    scaleOut(tween(DRAWER_MS, easing = FastOutSlowInEasing), targetScale = DRAWER_START_SCALE),
            ) {
                // Over the shortcuts it was opened from: an app may have the rest.
                val shortcuts = bars?.split?.firstOrNull { it.value == Prefs.SHORTCUTS }
                if (shortcuts != null) {
                    Box(Modifier.at(bars.body(shortcuts))) { Drawer() }
                } else {
                    Drawer()
                }
            }
        }
    }

    @Composable
    private fun HomeContent(bars: HomeBars.Bars?) {
        LaunchedEffect(shownWallpaper, entered) {
            if (shownWallpaper == null || !entered) return@LaunchedEffect
            // The frame after next has the wallpaper on screen.
            withFrameNanos {}
            withFrameNanos {}
            LauncherPreview.profile?.let { id -> LauncherPreview.drawn.forEach { it(id) } }
        }
        Box(Modifier.fillMaxSize()) {
            if (bars != null && bars.split.isNotEmpty()) {
                Dashboard(bars)
            } else {
                Shortcuts(Modifier.fillMaxSize().systemBarsPadding(), withInfo = true)
            }
        }
    }

    /** The shortcut grid, under the clock, weather and media [withInfo]. */
    @Composable
    private fun Shortcuts(modifier: Modifier, withInfo: Boolean = false) {
        Column(modifier) {
            if (withInfo && (HomePart.CLOCK in parts || HomePart.WEATHER in parts)) Status()
            if (withInfo && HomePart.MEDIA in parts) NowPlayingPanel(nowPlaying)
            Grid(Modifier.weight(1f))
            if (appsButton) AppsBar()
        }
    }

    /** Where a side's content goes, under its header; relative to home's content. */
    private fun HomeBars.Bars.body(side: HomeBars.Side) =
        Rect(side.rect).apply { top += side.header; offset(-insets.left, -insets.top) }

    @Composable
    private fun Modifier.at(r: Rect) = with(LocalDensity.current) {
        offset(r.left.toDp(), r.top.toDp()).size(r.width().toDp(), r.height().toDp())
    }

    /** Apps open over their sides, under each side's header; a side's tile shows while its app is closed. */
    @Composable
    private fun Dashboard(bars: HomeBars.Bars) {
        val inset = bars.insets
        for (side in bars.split) {
            val pick = { pick(bars, if (picking == side.index) null else side.index) }
            val head = Rect(side.rect).apply { bottom = top + side.header; offset(-inset.left, -inset.top) }
            val body = bars.body(side)
            Row(
                Modifier.at(head),
                horizontalArrangement = Arrangement.spacedBy(dimensionResource(R.dimen.status_icon_gap), Alignment.CenterHorizontally),
            ) {
                SideButton(side.value, pick)
            }
            when (side.value) {
                Prefs.SHORTCUTS -> Shortcuts(Modifier.at(body))
                Prefs.INFO_PANEL -> Column(Modifier.at(body)) {
                    if (HomePart.CLOCK in parts || HomePart.WEATHER in parts) Status(stacked = body.width() < body.height() * 1.5f)
                    if (HomePart.MEDIA in parts) NowPlayingPanel(nowPlaying)
                }
                Prefs.NOTIFICATIONS -> NotificationList(Modifier.at(body), bars.displayId)
                Prefs.APPS -> Box(Modifier.at(body)) {
                    LaunchedEffect(Unit) { loadApps() }
                    AppDrawer(apps, sheet = false, onChoose = ::choose)
                }
                else -> SideTile(side.value, Modifier.at(body), onPick = pick) {
                    Thread(bars.openSplit, "slipstream-split").start()
                }
            }
        }
    }

    /** What a side shows, as a dropdown that picks another. */
    @Composable
    private fun SideButton(value: String?, onClick: () -> Unit) {
        val pm = packageManager
        val app = remember(value) {
            value?.takeUnless { Prefs.isPanel(it) }?.let { runCatching { pm.getApplicationInfo(it, 0) }.getOrNull() }
        }
        val label = when {
            value == Prefs.SHORTCUTS -> stringResource(R.string.shortcuts)
            value == Prefs.NOTIFICATIONS -> stringResource(R.string.notifications)
            value == Prefs.INFO_PANEL -> stringResource(R.string.info_panel)
            value == Prefs.APPS -> stringResource(R.string.apps)
            app != null -> remember(app) { app.loadLabel(pm).toString() }
            else -> stringResource(R.string.choose_app)
        }
        val gap = dimensionResource(R.dimen.status_icon_gap)
        val icon = Modifier.size(dimensionResource(R.dimen.side_button_icon_size))
        Row(
            Modifier
                .height(dimensionResource(R.dimen.side_button_height))
                .background(Color(0x8C000000), CircleShape)
                .tappable(CircleShape, onClick = onClick)
                .padding(start = gap * 1.5f, end = gap),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val panelIcon = when (value) {
                Prefs.SHORTCUTS -> io.github.cfraz89.slipstream.ui.R.drawable.ic_sl_shortcuts
                Prefs.NOTIFICATIONS -> io.github.cfraz89.slipstream.ui.R.drawable.ic_sl_bell
                Prefs.INFO_PANEL -> io.github.cfraz89.slipstream.ui.R.drawable.ic_sl_clock
                Prefs.APPS -> io.github.cfraz89.slipstream.ui.R.drawable.ic_sl_apps
                else -> null
            }
            when {
                app != null -> DrawableImage(remember(app) { app.loadIcon(pm) }, icon)
                panelIcon != null -> Icon(painterResource(panelIcon), null, icon, tint = Palette.text)
            }
            Spacer(Modifier.width(gap))
            Text(label, style = hudText(sp(R.dimen.side_button_text_size)), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Icon(
                painterResource(io.github.cfraz89.slipstream.ui.R.drawable.ic_sl_expand), null,
                Modifier.size(dimensionResource(R.dimen.side_button_icon_size)), tint = Palette.text,
            )
        }
    }

    @Composable
    private fun NotificationList(modifier: Modifier, displayId: Int) {
        val items = Notifications.items
        if (items.isEmpty()) {
            Box(modifier, contentAlignment = Alignment.Center) {
                Text(stringResource(R.string.no_notifications), style = hudCaption())
            }
            return
        }
        val gap = dimensionResource(R.dimen.status_icon_gap)
        LazyColumn(modifier, verticalArrangement = Arrangement.spacedBy(gap)) {
            items(items, key = { it.key }) { item ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(CardShape)
                        .background(Color(0x59000000))
                        .tappable(CardShape) { open(item, displayId) }
                        .padding(gap),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    item.icon?.let { DrawableImage(it, Modifier.size(dimensionResource(R.dimen.notification_icon_size))) }
                    Spacer(Modifier.width(gap))
                    Column(Modifier.weight(1f)) {
                        Text(
                            item.title, style = hudText(sp(R.dimen.notification_title_size), FontWeight.SemiBold),
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                        if (item.text.isNotEmpty()) {
                            Text(
                                item.text, style = hudText(sp(R.dimen.notification_text_size), color = Palette.textSecondary),
                                maxLines = 2, overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    Icon(
                        painterResource(io.github.cfraz89.slipstream.ui.R.drawable.ic_sl_close),
                        contentDescription = stringResource(R.string.dismiss),
                        tint = Palette.text,
                        modifier = Modifier
                            .size(dimensionResource(R.dimen.taskbar_button_size))
                            .tappable(CircleShape) { Notifications.dismiss(item) }
                            .padding(dimensionResource(R.dimen.icon_button_padding)),
                    )
                }
            }
        }
    }

    /** On the head unit, where it's tapped. */
    private fun open(item: Notifications.Item, displayId: Int) {
        val intent = item.open ?: return
        val options = ActivityOptions.makeBasic().setLaunchDisplayId(displayId)
        if (Build.VERSION.SDK_INT >= 34) {
            options.setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
        }
        runCatching { intent.send(this, 0, null, null, null, null, options.toBundle()) }
    }

    /** [pkg]'s icon, or a prompt to pick one. */
    @Composable
    private fun SideTile(pkg: String?, modifier: Modifier, onPick: () -> Unit, onOpen: () -> Unit) {
        val pm = packageManager
        val app = remember(pkg) { pkg?.let { runCatching { pm.getApplicationInfo(it, 0) }.getOrNull() } }
        Column(
            modifier.clip(CardShape).background(Color(0x59000000))
                .tappable(CardShape, onClick = if (app != null) onOpen else onPick),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (app != null) {
                DrawableImage(remember(app) { app.loadIcon(pm) }, Modifier.size(dimensionResource(R.dimen.status_clock_height) * 1.5f))
                Spacer(Modifier.height(dimensionResource(R.dimen.status_icon_gap)))
                Text(remember(app) { app.loadLabel(pm).toString() }, style = hudCaption())
            } else {
                Image(
                    painterResource(io.github.cfraz89.slipstream.ui.R.drawable.ic_sl_add), null,
                    colorFilter = ColorFilter.tint(Palette.text),
                    modifier = Modifier.size(dimensionResource(R.dimen.status_clock_height)),
                )
                Spacer(Modifier.height(dimensionResource(R.dimen.status_icon_gap)))
                Text(stringResource(R.string.choose_app), style = hudCaption())
            }
        }
    }

    @Composable
    private fun Drawer(sheet: Boolean = true) {
        AppDrawer(apps, sheet = sheet, onChoose = ::choose)
    }

    @Composable
    private fun AppsBar() {
        val margin = dimensionResource(R.dimen.taskbar_margin)
        Box(
            Modifier
                .fillMaxWidth()
                .padding(start = margin, end = margin, bottom = margin)
                .height(dimensionResource(R.dimen.taskbar_height)),
            contentAlignment = Alignment.Center,
        ) { AppsButton() }
    }

    @Composable
    private fun AppsButton() {
        Row(
            Modifier
                .height(dimensionResource(R.dimen.taskbar_button_size))
                .tappable(CardShape) { openDrawer() }
                .padding(horizontal = dimensionResource(R.dimen.taskbar_button_padding)),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Image(
                painterResource(R.drawable.ic_apps),
                contentDescription = null,
                modifier = Modifier.size(dimensionResource(R.dimen.taskbar_apps_icon_size)),
            )
            Spacer(Modifier.width(dimensionResource(R.dimen.taskbar_button_label_gap)))
            Text(
                stringResource(R.string.apps).uppercase(),
                style = hudText(sp(R.dimen.taskbar_button_label_size), FontWeight.SemiBold)
                    .copy(letterSpacing = 0.12.em),
            )
        }
    }

    /** The weather goes under the clock when [stacked]. */
    @Composable
    private fun Status(stacked: Boolean = false) {
        val padding = Modifier
            .fillMaxWidth()
            .padding(
                start = dimensionResource(R.dimen.status_padding),
                end = dimensionResource(R.dimen.status_padding),
                top = dimensionResource(R.dimen.status_padding_vertical),
            )
        if (stacked) {
            Column(padding) {
                if (HomePart.CLOCK in parts) Clock(Modifier.fillMaxWidth())
                if (HomePart.WEATHER in parts) {
                    Spacer(Modifier.height(dimensionResource(R.dimen.status_padding_vertical)))
                    Weather(Alignment.Start)
                }
            }
            return
        }
        Row(padding, verticalAlignment = Alignment.CenterVertically) {
            if (HomePart.CLOCK !in parts) Spacer(Modifier.weight(1f))
            if (HomePart.CLOCK in parts) Clock(Modifier.weight(1f))
            if (HomePart.WEATHER in parts) Weather(Alignment.End)
        }
    }

    @Composable
    private fun Clock(modifier: Modifier) {
        val now = rememberMinute()
        val context = LocalContext.current
        val locale = Locale.getDefault()
        val time = SimpleDateFormat(
            DateFormat.getBestDateTimePattern(
                locale, if (DateFormat.is24HourFormat(context)) "Hm" else "hm",
            ),
            locale,
        ).format(Date(now))
        val date = SimpleDateFormat(DateFormat.getBestDateTimePattern(locale, "EEEEdMMMM"), locale)
            .format(Date(now))
        Column(modifier) {
            BasicText(
                time,
                style = hudText(sp(R.dimen.status_clock_max), FontWeight.SemiBold),
                maxLines = 1,
                autoSize = TextAutoSize.StepBased(
                    sp(R.dimen.status_clock_min),
                    sp(R.dimen.status_clock_max),
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(dimensionResource(R.dimen.status_clock_height))
                    .wrapContentHeight(Alignment.CenterVertically),
            )
            Text(
                date.uppercase(locale),
                style = hudCaption(),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }

    @Composable
    private fun Weather(alignment: Alignment.Horizontal) {
        val locale = Locale.getDefault()
        Column(horizontalAlignment = alignment) {
            weather?.let { now ->
                Row(
                    Modifier.height(dimensionResource(R.dimen.status_clock_height)),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        painterResource(now.icon),
                        contentDescription = null,
                        tint = Palette.accent,
                        modifier = Modifier.size(dimensionResource(R.dimen.status_icon_size)),
                    )
                    Spacer(Modifier.width(dimensionResource(R.dimen.status_icon_gap)))
                    Text(
                        stringResource(R.string.status_temperature, now.temperature),
                        style = hudText(sp(R.dimen.status_temperature_size), FontWeight.SemiBold),
                    )
                }
            }
            val sky = weather?.sky.orEmpty()
            if (sky.isNotEmpty()) Text(sky.uppercase(locale), style = hudCaption(), maxLines = 1)
        }
    }


    @Composable
    private fun Grid(modifier: Modifier) {
        val margin = dimensionResource(R.dimen.shortcut_margin)
        val chrome = (margin + dimensionResource(R.dimen.shortcut_padding)) * 2
        val labelHeight = with(LocalDensity.current) { (sp(R.dimen.shortcut_label_size) * LABEL_LINE).toDp() }
        ShortcutGrid.Fitted(
            shortcuts,
            minWidth = dimensionResource(R.dimen.shortcut_cell_min_width),
            // A comfortable icon over its label.
            minHeight = dimensionResource(R.dimen.shortcut_icon_fit) + dimensionResource(R.dimen.shortcut_label_top) + labelHeight + chrome,
            dot = Palette.text,
            modifier = modifier.fillMaxWidth().padding(dimensionResource(R.dimen.grid_padding)),
        ) { entry, cell -> Slot(entry, cell.padding(margin)) }
    }

    /** The least a slot's content needs for its label under its icon. */
    @Composable
    private fun stackHeight(): Dp {
        val labelHeight = with(LocalDensity.current) { (sp(R.dimen.shortcut_label_size) * LABEL_LINE).toDp() }
        return dimensionResource(R.dimen.shortcut_icon_min) + dimensionResource(R.dimen.shortcut_label_top) + labelHeight
    }

    @Composable
    private fun Slot(entry: AppEntry?, modifier: Modifier) {
        val labelStyle = hudText(sp(R.dimen.shortcut_label_size)).copy(letterSpacing = 0.04.em)
        val labelTop = dimensionResource(R.dimen.shortcut_label_top)
        val iconMax = dimensionResource(R.dimen.shortcut_icon_size)
        val stack = stackHeight()
        val pad = dimensionResource(R.dimen.shortcut_padding)
        if (entry == null) {
            Box(modifier)
            return
        }
        BoxWithConstraints(
            modifier
                .tappable(CardShape) { AppRepository.launch(this, entry.component) }
                .padding(pad),
            contentAlignment = Alignment.Center,
        ) {
            if (maxHeight >= stack) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    DrawableImage(entry.icon, Modifier.weight(1f, fill = false).heightIn(max = iconMax).aspectRatio(1f))
                    Spacer(Modifier.height(labelTop))
                    Text(
                        entry.label,
                        style = labelStyle,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            } else {
                // Too short to stack: the label beside the icon, icons lined up down the column.
                Row(Modifier.align(Alignment.CenterStart), verticalAlignment = Alignment.CenterVertically) {
                    DrawableImage(entry.icon, Modifier.fillMaxHeight().aspectRatio(1f))
                    Spacer(Modifier.width(labelTop))
                    Text(
                        entry.label,
                        style = labelStyle,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                }
            }
        }
    }

}

@Composable
private fun rememberMinute(): Long {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(60_000 - System.currentTimeMillis() % 60_000)
            now = System.currentTimeMillis()
        }
    }
    return now
}
