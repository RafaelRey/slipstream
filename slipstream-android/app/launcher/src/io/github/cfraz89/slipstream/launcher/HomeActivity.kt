package io.github.cfraz89.slipstream.launcher

import android.app.WallpaperManager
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import android.view.Gravity
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.ComponentDialog
import androidx.activity.compose.setContent
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.platform.ComposeView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.material3.MotionScheme
import androidx.compose.runtime.SideEffect
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Image
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.runtime.key
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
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
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.res.dimensionResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import io.github.cfraz89.slipstream.DrawableImage
import io.github.cfraz89.slipstream.FOCUS_INDICATOR
import io.github.cfraz89.slipstream.FOCUS_OFFSET
import io.github.cfraz89.slipstream.Loadable
import io.github.cfraz89.slipstream.updatedBy
import io.github.cfraz89.slipstream.focusIndicator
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
        /** The overview puts its modules in a row from this wide, while shorter than [OVERVIEW_ROW_MAX_HEIGHT]. */
        val OVERVIEW_ROW_WIDTH = 480.dp
        val OVERVIEW_ROW_MAX_HEIGHT = 200.dp
        /** Narrower, its weather goes under the clock. */
        val OVERVIEW_STACK_WIDTH = 280.dp
        /** It's at full size from this wide and tall, scaling down to [MIN_SCALE] below. */
        val OVERVIEW_FULL_WIDTH = 360.dp
        val OVERVIEW_FULL_HEIGHT = 220.dp
        /** The least widgets scale to. */
        const val MIN_SCALE = 0.55f
        /** A caption line, at full size. */
        val OVERVIEW_LINE = 22.dp
        val OVERVIEW_MEDIA_HEIGHT = 52.dp
        /** The smallest the time or temperature is shown. */
        val OVERVIEW_MIN_TEXT = 24.dp
        /** Of a line's height, its text. */
        const val FIT = 0.85f
        /** Shorter, notifications scroll across. */
        val NOTIFICATIONS_ACROSS_HEIGHT = 180.dp
        /** A notification card at full size. */
        val NOTIFICATIONS_FULL_WIDTH = 320.dp
        const val DRAWER_MS = 280
        const val FLATTEN_MS = 250
        /** Material's focus state layer opacity. */
        const val FOCUS_WASH = 0.12f
        const val FOCUS_SCRIM = 0.5f
        /** The navbar's tint over the wallpaper's darkest gradient stop. */
        const val COVERED_ALPHA = 0xe8
        const val DRAWER_START_SCALE = 1.12f
        /** A label line's height over its font size. */
        const val LABEL_LINE = 1.3f
    }

    private var drawerOpen
        get() = HomeBars.drawerOpen
        set(value) { HomeBars.drawerOpen = value }
    private var apps by mutableStateOf<Loadable<List<AppEntry>>>(Loadable.Loading)

    private val closeDrawer = OnBackInvokedCallback { closeDrawer() }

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
    private var weather by mutableStateOf<Loadable<Weather.Now>>(Loadable.Loading)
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
        // Home opens closed; only a restored instance reopens its drawer.
        drawerOpen = false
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
        Wallpapers.listeners += wallpaperChosen

        // Its states must predate the composition's first snapshot.
        HomeBars.current
        setContent { LauncherTheme { Home() } }
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        closeDrawer()
    }

    override fun onEnterAnimationComplete() {
        super.onEnterAnimationComplete()
        entered = true
    }

    override fun onDestroy() {
        ShortcutStore.listeners -= shortcutsChanged
        WallpaperManager.getInstance(this).removeOnColorsChangedListener(wallpaperChanged)
        Wallpapers.listeners -= wallpaperChosen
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
            readParts()
            handler.postDelayed(this, PARTS_REFRESH_MS)
        }
    }

    private fun readParts() {
        parts = HomePart.entries.filter { it.shown(this) }.toSet()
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
                runOnUiThread { if (!isDestroyed) weather = weather.updatedBy(now) }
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

    private val wallpaperChosen = {
        runOnUiThread { if (!isDestroyed) loadWallpaper() }
    }

    private fun openDrawer() {
        if (drawerOpen) return
        onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_OVERLAY, closeDrawer)
        drawerOpen = true
        loadApps()
    }

    private fun loadApps() {
        Thread({
            val all = Loadable.of { AppRepository.launchableApps(this) }
            runOnUiThread { if (!isDestroyed) apps = apps.updatedBy(all) }
        }, "slipstream-apps").start()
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
        Box(Modifier.fillMaxSize()) {
            Backdrop(Modifier.fillMaxSize(), blur)
            Box(Modifier.fillMaxSize().padding(clear)) { Screen(open, blur, bars) }
        }
        if (bars != null) {
            val radius = with(LocalDensity.current) { dimensionResource(R.dimen.blur_radius).roundToPx() }
            DisposableEffect(bars) {
                val panels = bars.panels.map { floating(it, radius, overlay = true) }
                val toggle = { runOnUiThread { if (drawerOpen) closeDrawer() else openDrawer() } }
                HomeBars.toggleDrawer = toggle
                onDispose {
                    panels.forEach { it.dismiss() }
                    if (HomeBars.toggleDrawer === toggle) HomeBars.toggleDrawer = null
                }
            }
            // An app opened over home, from the taskbar say, closes the drawer over it.
            LaunchedEffect(bars) {
                snapshotFlow { bars.covered.value }.collect { if (it) closeDrawer() }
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
                        overlay = true,
                    )
                    onDispose { drawer.dismiss() }
                }
            }
        }
    }

    /**
     * In a window of its own, so the system blurs home under it; keys stay with the apps. An
     * [overlay] sits over apps too, where it's allowed.
     */
    private fun floating(panel: HomeBars.Panel, blur: Int, animation: Int? = null, overlay: Boolean = false) = ComponentDialog(this, R.style.SlipstreamTheme_Panel).apply {
        // Padded to keep the content on [panel.rect] as the window grows to [panel.flat].
        val content = ComposeView(context)
        val frame = FrameLayout(context).apply { addView(content) }
        setContentView(frame)
        val background = GradientDrawable()
        setUpPanel(overlay, blur, background)
        if (!panel.touchable) window?.addFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
        animation?.let { window?.setWindowAnimations(it) }
        val flat = panel.flat
        val tintAlpha = android.graphics.Color.alpha(panel.tint)
        // How far to [flat], and to opaque.
        var shape = if (panel.flattened.value) 1f else 0f
        var fill = if (panel.opaque.value) 1f else 0f
        var collapse = if (panel.collapsed.value) 1f else 0f
        fun place() {
            val expanded = if (flat == null) panel.rect else interpolate(panel.rect, flat, shape)
            val r = panel.grip?.let { interpolate(expanded, it, collapse) } ?: expanded
            background.cornerRadius = panel.corner * (1 - shape) * (1 - collapse)
            // Flattened over an app, it's as dark as on home's darkened wallpaper.
            val alpha = lerp(lerp(tintAlpha, COVERED_ALPHA, shape), 255, maxOf(fill, collapse))
            background.setColor((panel.tint and 0xffffff) or (alpha shl 24))
            val inset = 1f - collapse
            frame.setPadding(
                ((panel.rect.left - expanded.left) * inset).roundToInt(), ((panel.rect.top - expanded.top) * inset).roundToInt(),
                ((expanded.right - panel.rect.right) * inset).roundToInt(), ((expanded.bottom - panel.rect.bottom) * inset).roundToInt(),
            )
            window?.attributes = window?.attributes?.apply {
                x = r.left
                y = r.top
                width = r.width()
                height = r.height()
            }
        }
        // The display can go before home does.
        fun showIfDisplayed() = try {
            show()
        } catch (e: WindowManager.InvalidDisplayException) {
            android.util.Log.w("slipstream", "Panel's display is gone", e)
        }
        content.setContent {
            if (panel.grip == null) {
                panel.content(false)
            } else {
                val motion = remember { MotionScheme.expressive() }
                val progress by animateFloatAsState(
                    if (panel.collapsed.value) 1f else 0f, motion.fastSpatialSpec(), label = "navbar collapse",
                )
                val fraction = progress.coerceIn(0f, 1f)
                SideEffect {
                    if (fraction != collapse) {
                        collapse = fraction
                        frame.alpha = kotlin.math.abs(2f * fraction - 1f)
                        place()
                    }
                }
                panel.content(fraction >= 0.5f)
            }
        }
        place()
        if (!panel.hidden.value) showIfDisplayed()
        var animator: ValueAnimator? = null
        val job = lifecycleScope.launch {
            launch {
                snapshotFlow { panel.hidden.value }.collect { if (it) hide() else showIfDisplayed() }
            }
            if (flat != null) snapshotFlow { panel.flattened.value to panel.opaque.value }.collect { (flattened, opaque) ->
                animator?.cancel()
                val fromShape = shape
                val fromFill = fill
                val toShape = if (flattened) 1f else 0f
                val toFill = if (opaque) 1f else 0f
                animator = ValueAnimator.ofFloat(0f, 1f).apply {
                    duration = FLATTEN_MS.toLong()
                    interpolator = DecelerateInterpolator()
                    addUpdateListener {
                        val t = it.animatedValue as Float
                        shape = fromShape + (toShape - fromShape) * t
                        fill = fromFill + (toFill - fromFill) * t
                        place()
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

    /** Untouched keys, placed from the top start. */
    private fun ComponentDialog.setUpPanel(overlay: Boolean, blur: Int, background: GradientDrawable) {
        window?.run {
            if (overlay && android.provider.Settings.canDrawOverlays(context)) {
                setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
                // A system one stays while the phone's lock screen hides other apps' overlays.
                attributes = attributes.apply {
                    runCatching {
                        javaClass.getMethod("setSystemApplicationOverlay", Boolean::class.javaPrimitiveType).invoke(this, true)
                    }
                }
            }
            setBackgroundDrawable(background)
            addFlags(
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            )
            setBackgroundBlurRadius(blur)
            setGravity(Gravity.TOP or Gravity.START)
        }
    }

    private fun interpolate(from: Rect, to: Rect, fraction: Float) = Rect(
        lerp(from.left, to.left, fraction), lerp(from.top, to.top, fraction),
        lerp(from.right, to.right, fraction), lerp(from.bottom, to.bottom, fraction),
    )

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

    /** The wallpaper, dimmed; only home's own sizes it. */
    @Composable
    private fun Backdrop(modifier: Modifier, blur: Dp = 0.dp, sizes: Boolean = true) {
        Box(modifier.background(Palette.background)) {
            val image = Modifier.matchParentSize().then(if (blur > 0.dp) Modifier.blur(blur) else Modifier)
            if (sizes) Wallpaper(image) else DrawableImage(shownWallpaper, image, crop = true)
            Box(
                Modifier.matchParentSize().background(
                    Brush.verticalGradient(
                        0f to Color(0x66000000),
                        0.5f to Color(0x73000000),
                        1f to Color(0xBF000000),
                    ),
                ),
            )
        }
    }

    /** Holds the keys' focus within side [index] while it's entered. */
    @Composable
    private fun Modifier.paneFocus(index: Int): Modifier {
        val requester = remember { FocusRequester() }
        val entered = (HomeBars.focus as? HomeBars.Focus.Pane)?.let { it.index == index && it.entered } == true
        // Nothing takes focus in touch mode; the first key leaves it.
        val mode = LocalInputModeManager.current.inputMode
        LaunchedEffect(entered, mode) { if (entered) runCatching { requester.requestFocus() } }
        return focusProperties { onExit = { if (entered) cancelFocusChange() } }.focusRequester(requester).focusGroup()
    }

    /** How the d-pad's focus shows on a pane. */
    private enum class PaneLook { NONE, HIGHLIGHTED, ENTERED, DIMMED }

    /**
     * Over [side]'s app: the focus indicator while the d-pad has it, washed until entered, and a
     * scrim while another pane is entered.
     */
    @Composable
    private fun FocusRing(side: HomeBars.Side, covered: androidx.compose.runtime.State<Boolean>) {
        val density = LocalDensity.current
        val out = with(density) { (FOCUS_INDICATOR + FOCUS_OFFSET).roundToPx() }
        val radius = dimensionResource(R.dimen.corner_radius) / 2
        val look = remember(side.index) {
            derivedStateOf {
                val focus = HomeBars.focus as? HomeBars.Focus.Pane
                when {
                    covered.value || focus == null -> PaneLook.NONE
                    focus.index == side.index -> if (focus.entered) PaneLook.ENTERED else PaneLook.HIGHLIGHTED
                    focus.entered -> PaneLook.DIMMED
                    else -> PaneLook.NONE
                }
            }
        }
        val hidden = remember(look) { derivedStateOf { look.value == PaneLook.NONE } }
        DisposableEffect(side.rect, out) {
            val outer = Rect(side.rect).apply { inset(-out, -out) }
            val window = floating(HomeBars.Panel(outer, 0f, 0, hidden = hidden, touchable = false) {
                val shape = RoundedCornerShape(radius)
                val accent = Palette.accent
                val wash = Palette.text.copy(alpha = FOCUS_WASH)
                val pane = Modifier.fillMaxSize().padding(with(LocalDensity.current) { out.toDp() })
                Box(
                    when (look.value) {
                        PaneLook.HIGHLIGHTED -> pane.focusIndicator(true, accent, shape).background(wash, shape)
                        PaneLook.ENTERED -> pane.focusIndicator(true, accent, shape)
                        PaneLook.DIMMED -> pane.background(Color.Black.copy(alpha = FOCUS_SCRIM), shape)
                        PaneLook.NONE -> pane
                    },
                )
            }, 0, overlay = true)
            onDispose { window.dismiss() }
        }
    }

    /** Rounds [rect]'s corners with home's [Backdrop] in windows of their own, as its app can't be clipped. */
    @Composable
    private fun RoundedCorners(rect: Rect, hidden: androidx.compose.runtime.State<Boolean>) {
        val density = LocalDensity.current
        val radius = with(density) { (dimensionResource(R.dimen.corner_radius) / 2).roundToPx() }
        DisposableEffect(rect, radius) {
            val windows = listOf(false to false, true to false, false to true, true to true).map { (right, bottom) ->
                val x = if (right) rect.right - radius else rect.left
                val y = if (bottom) rect.bottom - radius else rect.top
                val corner = Rect(x, y, x + radius, y + radius)
                // Where the arc's centre is, within the corner.
                val centre = Offset(if (right) 0f else radius.toFloat(), if (bottom) 0f else radius.toFloat())
                floating(HomeBars.Panel(corner, 0f, 0, hidden = hidden) {
                    val size = wallpaperSize
                    Box(
                        Modifier.fillMaxSize()
                            .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
                            .drawWithContent {
                                drawContent()
                                drawCircle(Color.Black, radius.toFloat(), centre, blendMode = BlendMode.Clear)
                            },
                    ) {
                        Backdrop(
                            Modifier.wrapContentSize(Alignment.TopStart, unbounded = true)
                                .offset { IntOffset(-x, -y) }
                                .then(with(density) { Modifier.requiredSize(size.width.toDp(), size.height.toDp()) }),
                            sizes = false,
                        )
                    }
                }, 0, overlay = true)
            }
            onDispose { windows.forEach { it.dismiss() } }
        }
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
        for (side in bars.split) {
            val body = bars.body(side)
            val app = side.app
            if (app != null && !side.full) RoundedCorners(side.rect, bars.covered)
            if (side.value != null && !side.full) FocusRing(side, bars.covered)
            val pane = Modifier.at(body).paneFocus(side.index)
            when (side.value) {
                Prefs.SHORTCUTS -> Shortcuts(pane)
                Prefs.OVERVIEW -> Overview(pane)
                Prefs.NOTIFICATIONS -> NotificationList(pane, bars.displayId)
                Prefs.APPS -> Box(pane) {
                    LaunchedEffect(Unit) { loadApps() }
                    AppDrawer(apps, sheet = false, onChoose = ::choose)
                }
                else -> SideTile(side.value, Modifier.at(body)) {
                    Thread(bars.openSplit, "slipstream-split").start()
                }
            }
        }
    }

    /** Clock, weather and media in a row when wide and short, else media under the rest; shrinking, then shedding parts. */
    @Composable
    private fun Overview(modifier: Modifier) {
        BoxWithConstraints(modifier.clipToBounds()) {
            val scale = minOf(maxWidth / OVERVIEW_FULL_WIDTH, maxHeight / OVERVIEW_FULL_HEIGHT).coerceIn(MIN_SCALE, 1f)
            val pad = dimensionResource(R.dimen.status_padding) * scale
            val gap = dimensionResource(R.dimen.status_icon_gap) * scale
            val w = maxWidth - pad * 2
            val h = maxHeight - pad * 2
            val full = dimensionResource(R.dimen.status_clock_height) * scale
            val line = OVERVIEW_LINE * scale
            val clock = HomePart.CLOCK in parts
            val media = HomePart.MEDIA in parts && nowPlaying.track != null
            var showWeather = HomePart.WEATHER in parts && weather is Loadable.Loaded
            Box(Modifier.fillMaxSize().padding(pad)) {
                if (w >= OVERVIEW_ROW_WIDTH && h < OVERVIEW_ROW_MAX_HEIGHT) {
                    val details = h >= full + line
                    val height = minOf(full, h - if (details) line else 0.dp)
                    // Spare width split evenly between the modules, each at least [pad] apart.
                    Row(
                        Modifier.fillMaxSize(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val apart = Modifier.padding(start = pad)
                        if (clock) Clock(Modifier.width(IntrinsicSize.Max), height, details, scale, fitWidth = false)
                        if (showWeather) Box(if (clock) apart else Modifier) { Weather(Alignment.Start, height, details, scale) }
                        if (media) {
                            NowPlayingRow(
                                nowPlaying,
                                Modifier.weight(1f, fill = false).then(if (clock || showWeather) apart else Modifier),
                                scale,
                                fill = false,
                            )
                        }
                    }
                    return@Box
                }
                val avail = h - if (media) OVERVIEW_MEDIA_HEIGHT * scale + gap else 0.dp
                // Side by side unless too narrow; stacked, they need twice the height.
                var stacked = clock && showWeather && w < OVERVIEW_STACK_WIDTH
                if (stacked && (avail - gap) / 2 < OVERVIEW_MIN_TEXT) {
                    showWeather = false
                    stacked = false
                }
                val rows = if (stacked) 2 else 1
                val details = (avail - gap * (rows - 1)) / rows >= OVERVIEW_MIN_TEXT + line
                val height = minOf(full, (avail - gap * (rows - 1)) / rows - if (details) line else 0.dp)
                val status = (clock || showWeather) && height >= OVERVIEW_MIN_TEXT
                Column(Modifier.fillMaxSize()) {
                    if (status && stacked) {
                        Clock(Modifier.fillMaxWidth(), height, details, scale)
                        Spacer(Modifier.height(gap))
                        Weather(Alignment.Start, height, details, scale)
                    } else if (status) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (clock) Clock(Modifier.weight(1f), height, details, scale) else Spacer(Modifier.weight(1f))
                            if (showWeather) Weather(Alignment.End, height, details, scale)
                        }
                    }
                    Spacer(Modifier.weight(1f))
                    if (media) NowPlayingRow(nowPlaying, Modifier.fillMaxWidth(), scale)
                }
            }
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
        BoxWithConstraints(modifier) {
            // Short, the cards go side by side and scroll across; each scaled to the space.
            val across = maxHeight < NOTIFICATIONS_ACROSS_HEIGHT
            val scale = (if (across) maxHeight / NOTIFICATIONS_ACROSS_HEIGHT else maxWidth / NOTIFICATIONS_FULL_WIDTH)
                .coerceIn(MIN_SCALE, 1f)
            val gap = dimensionResource(R.dimen.status_icon_gap) * scale
            if (across) {
                val width = minOf(maxWidth * 0.85f, NOTIFICATIONS_FULL_WIDTH * scale)
                LazyRow(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(gap)) {
                    items(items, key = { it.key }) { item ->
                        NotificationCard(item, displayId, Modifier.width(width).fillMaxHeight(), scale)
                    }
                }
            } else {
                LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(gap)) {
                    items(items, key = { it.key }) { item ->
                        NotificationCard(item, displayId, Modifier.fillMaxWidth(), scale)
                    }
                }
            }
        }
    }

    @Composable
    private fun NotificationCard(item: Notifications.Item, displayId: Int, modifier: Modifier, scale: Float) {
        val gap = dimensionResource(R.dimen.status_icon_gap) * scale
        Row(
            modifier
                .clip(CardShape)
                .background(Color(0x59000000))
                .tappable(CardShape) { open(item, displayId) }
                .padding(gap),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            item.icon?.let { DrawableImage(it, Modifier.size(dimensionResource(R.dimen.notification_icon_size) * scale)) }
            Spacer(Modifier.width(gap))
            Column(Modifier.weight(1f)) {
                Text(
                    item.title, style = hudText(sp(R.dimen.notification_title_size) * scale, FontWeight.SemiBold),
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                if (item.text.isNotEmpty()) {
                    Text(
                        item.text, style = hudText(sp(R.dimen.notification_text_size) * scale, color = Palette.textSecondary),
                        maxLines = 2, overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Icon(
                painterResource(io.github.cfraz89.slipstream.ui.R.drawable.ic_sl_close),
                contentDescription = stringResource(R.string.dismiss),
                tint = Palette.text,
                modifier = Modifier
                    .size(maxOf(dimensionResource(R.dimen.taskbar_button_size) * scale, 40.dp))
                    .tappable(CircleShape) { Notifications.dismiss(item) }
                    .padding(dimensionResource(R.dimen.icon_button_padding) * scale),
            )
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
    private fun SideTile(pkg: String?, modifier: Modifier, onOpen: () -> Unit) {
        val pm = packageManager
        val app = remember(pkg) { pkg?.let { runCatching { pm.getApplicationInfo(it, 0) }.getOrNull() } }
        Column(
            modifier.clip(CardShape).background(Color(0x59000000))
                .then(if (app != null) Modifier.tappable(CardShape, onClick = onOpen) else Modifier),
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

    /** The time fitted to [height] and the width, with the [date] under it. */
    @Composable
    private fun Clock(
        modifier: Modifier,
        height: Dp = dimensionResource(R.dimen.status_clock_height),
        date: Boolean = true,
        scale: Float = 1f,
        /** Shrinks to fit the width; else as wide as the text, which auto-sizing never is. */
        fitWidth: Boolean = true,
    ) {
        val now = rememberMinute()
        val context = LocalContext.current
        val locale = Locale.getDefault()
        val time = SimpleDateFormat(
            DateFormat.getBestDateTimePattern(
                locale, if (DateFormat.is24HourFormat(context)) "Hm" else "hm",
            ),
            locale,
        ).format(Date(now))
        val day = SimpleDateFormat(DateFormat.getBestDateTimePattern(locale, "EEEEdMMMM"), locale)
            .format(Date(now))
        // The full size where there's room, down to fit [height].
        val max = minOf(sp(R.dimen.status_clock_max).value, with(LocalDensity.current) { (height * FIT).toSp().value })
        val min = minOf(sp(R.dimen.status_clock_min).value, max)
        Column(modifier) {
            BasicText(
                time,
                style = hudText(max.sp, FontWeight.SemiBold),
                maxLines = 1,
                autoSize = if (fitWidth) TextAutoSize.StepBased(min.sp, max.sp) else null,
                modifier = Modifier
                    .height(height)
                    .wrapContentHeight(Alignment.CenterVertically),
            )
            if (date) {
                Text(
                    day.uppercase(locale),
                    style = hudCaption(scale),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }

    /** The temperature fitted to [height], with the [sky] under it. */
    @Composable
    private fun Weather(
        alignment: Alignment.Horizontal,
        height: Dp = dimensionResource(R.dimen.status_clock_height),
        sky: Boolean = true,
        captionScale: Float = 1f,
    ) {
        val locale = Locale.getDefault()
        val scale = (height / dimensionResource(R.dimen.status_clock_height)).coerceAtMost(1f)
        Column(horizontalAlignment = alignment) {
            weather.getOrNull()?.let { now ->
                Row(
                    Modifier.height(height),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        painterResource(now.icon),
                        contentDescription = null,
                        tint = Palette.accent,
                        modifier = Modifier.size(dimensionResource(R.dimen.status_icon_size) * scale),
                    )
                    Spacer(Modifier.width(dimensionResource(R.dimen.status_icon_gap) * scale))
                    Text(
                        stringResource(R.string.status_temperature, now.temperature),
                        style = hudText(sp(R.dimen.status_temperature_size) * scale, FontWeight.SemiBold),
                        maxLines = 1,
                    )
                }
            }
            val shown = weather.getOrNull()?.sky.orEmpty()
            if (sky && shown.isNotEmpty()) Text(shown.uppercase(locale), style = hudCaption(captionScale), maxLines = 1)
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
