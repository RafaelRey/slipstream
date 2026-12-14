package io.github.cfraz89.slipstream.launcher

import android.app.WallpaperManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.format.DateFormat
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Image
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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

/** Status, now playing and shortcut slots, with an app drawer that doubles as the slot picker. */
class HomeActivity : ComponentActivity() {

    private companion object {
        /** For Slipstream's preview. */
        const val EXTRA_EXIT_ON_BACK = "io.github.cfraz89.slipstream.EXIT_ON_BACK"
        const val STATE_DRAWER = "drawer"
        const val WEATHER_REFRESH_MS = 15 * 60 * 1000L
        const val PARTS_REFRESH_MS = 2_000L
        const val BROWSING = -1
        const val DRAWER_MS = 280
        const val DRAWER_START_SCALE = 1.12f
        /** A label line's height over its font size. */
        const val LABEL_LINE = 1.3f
    }

    /**
     * [BROWSING], or the slot being picked for; null when closed. [drawerShown] keeps the last value
     * during the exit animation.
     */
    private var drawer by mutableStateOf<Int?>(null)
    private var drawerShown by mutableIntStateOf(BROWSING)
    private var apps by mutableStateOf(emptyList<AppEntry>())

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
    private var weather by mutableStateOf<Weather.Now?>(null)
    private var parts by mutableStateOf(HomePart.entries.toSet())
    private var columns by mutableIntStateOf(Prefs.DEFAULT_COLUMNS)
    private var slots by mutableStateOf<List<AppEntry?>>(emptyList())
    /** Index and label. */
    private var slotMenu by mutableStateOf<Pair<Int, String>?>(null)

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
        savedInstanceState?.takeIf { it.containsKey(STATE_DRAWER) }?.let { openDrawer(it.getInt(STATE_DRAWER)) }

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
        drawer?.let { outState.putInt(STATE_DRAWER, it) }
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

    /** Clears slots whose app was uninstalled. */
    private fun refreshGrid() {
        columns = Prefs.columns(this)
        slots = (0 until Prefs.slotCount(this)).map { index ->
            val stored = ShortcutStore.get(this, index)
            val entry = stored?.let { AppRepository.entryFor(this, it) }
            if (stored != null && entry == null) ShortcutStore.clear(this, index)
            entry
        }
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

    private fun pickFor(index: Int) = openDrawer(index)

    /** [slot] is [BROWSING] to launch apps. */
    private fun openDrawer(slot: Int) {
        if (drawer == null) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_OVERLAY, closeDrawer)
        }
        drawer = slot
        drawerShown = slot
        Thread({
            val all = AppRepository.launchableApps(this)
            runOnUiThread { if (!isDestroyed) apps = all }
        }, "slipstream-apps").start()
    }

    private fun closeDrawer() {
        if (drawer == null) return
        drawer = null
        onBackInvokedDispatcher.unregisterOnBackInvokedCallback(closeDrawer)
    }

    private fun choose(entry: AppEntry) {
        val slot = drawer ?: return
        if (slot >= 0) {
            ShortcutStore.set(this, slot, entry.component)
            refreshGrid()
            closeDrawer()
        } else if (AppRepository.launch(this, entry.component)) {
            closeDrawer()
        }
    }

    @Composable
    private fun Home() {
        val open = drawer != null
        val blur by animateDpAsState(if (open) 24.dp else 0.dp, tween(DRAWER_MS), label = "blur")
        Box(Modifier.fillMaxSize().background(Palette.background)) {
            Box(Modifier.fillMaxSize().then(if (blur > 0.dp) Modifier.blur(blur) else Modifier)) {
                HomeContent()
            }
            AnimatedVisibility(
                open,
                enter = fadeIn(tween(DRAWER_MS)) +
                    scaleIn(tween(DRAWER_MS, easing = FastOutSlowInEasing), initialScale = DRAWER_START_SCALE),
                exit = fadeOut(tween(DRAWER_MS)) +
                    scaleOut(tween(DRAWER_MS, easing = FastOutSlowInEasing), targetScale = DRAWER_START_SCALE),
            ) {
                Drawer()
            }
            slotMenu?.let { (index, label) -> SlotMenu(index, label) }
        }
    }

    @Composable
    private fun HomeContent() {
        LaunchedEffect(shownWallpaper, entered) {
            if (shownWallpaper == null || !entered) return@LaunchedEffect
            // The frame after next has the wallpaper on screen.
            withFrameNanos {}
            withFrameNanos {}
            LauncherPreview.profile?.let { id -> LauncherPreview.drawn.forEach { it(id) } }
        }
        Box(Modifier.fillMaxSize()) {
            DrawableImage(
                shownWallpaper,
                Modifier
                    .fillMaxSize()
                    .onGloballyPositioned {
                        if (it.size != wallpaperSize) {
                            wallpaperSize = it.size
                            wallpaperAt = it.positionInWindow()
                            shownWallpaper?.let(::showWallpaper)
                            loadWallpaper()
                        }
                    },
                crop = true,
            )
            Box(
                Modifier.fillMaxSize().background(
                    Brush.verticalGradient(
                        0f to Color(0x66000000),
                        0.5f to Color(0x73000000),
                        1f to Color(0xBF000000),
                    ),
                ),
            )
            Column(Modifier.fillMaxSize().systemBarsPadding()) {
                if (HomePart.CLOCK in parts || HomePart.WEATHER in parts) Status()
                if (HomePart.MEDIA in parts) NowPlayingPanel(nowPlaying)
                val fullBar = dimensionResource(R.dimen.taskbar_height) + dimensionResource(R.dimen.taskbar_margin)
                val gridChrome = dimensionResource(R.dimen.grid_padding) * 2
                val cellChrome = (dimensionResource(R.dimen.shortcut_margin) + dimensionResource(R.dimen.shortcut_padding)) * 2
                val stack = stackHeight()
                val rows = (slots.size + columns - 1) / columns.coerceAtLeast(1)
                BoxWithConstraints(Modifier.weight(1f)) {
                    // Squeezed even beside the full bar: a slim one.
                    val slim = rows > 0 && (maxHeight - fullBar - gridChrome) / rows - cellChrome < stack
                    Column {
                        Grid(Modifier.weight(1f))
                        AppsBar(slim)
                    }
                }
            }
        }
    }

    @Composable
    private fun Drawer() {
        val corner = dimensionResource(R.dimen.sheet_corner_radius)
        val shape = RoundedCornerShape(corner)
        Column(
            Modifier
                .fillMaxSize()
                .systemBarsPadding()
                .padding(dimensionResource(R.dimen.sheet_top_gap))
                .clip(shape)
                .background(Palette.sheet),
        ) {
            Row(
                Modifier.fillMaxWidth().padding(
                    start = dimensionResource(R.dimen.status_padding),
                    end = dimensionResource(R.dimen.shortcut_padding),
                    top = dimensionResource(R.dimen.shortcut_padding),
                ),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    stringResource(if (drawerShown >= 0) R.string.pick_an_app else R.string.all_apps),
                    style = TextStyle(
                        fontFamily = FontFamily.SansSerif,
                        fontWeight = FontWeight.Medium,
                        fontSize = sp(R.dimen.screen_title_size),
                        color = Palette.text,
                    ),
                    modifier = Modifier.weight(1f),
                )
                Icon(
                    painterResource(io.github.cfraz89.slipstream.ui.R.drawable.ic_sl_close),
                    contentDescription = stringResource(R.string.close),
                    tint = Palette.text,
                    modifier = Modifier
                        .size(dimensionResource(R.dimen.taskbar_button_size))
                        .tappable(CircleShape) { closeDrawer() }
                        .padding(dimensionResource(R.dimen.icon_button_padding)),
                )
            }
            val pad = dimensionResource(R.dimen.shortcut_padding)
            LazyVerticalGrid(
                columns = GridCells.Adaptive(dimensionResource(R.dimen.app_cell_width)),
                contentPadding = PaddingValues(pad),
                modifier = Modifier.weight(1f),
            ) {
                items(apps, key = { it.component.flattenToString() }) { entry -> DrawerApp(entry) }
            }
        }
    }

    @Composable
    private fun DrawerApp(entry: AppEntry) {
        Column(
            Modifier
                .tappable(CardShape) { choose(entry) }
                .padding(dimensionResource(R.dimen.app_cell_padding)),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            DrawableImage(entry.icon, Modifier.size(dimensionResource(R.dimen.app_icon_size)))
            Spacer(Modifier.height(dimensionResource(R.dimen.shortcut_label_top)))
            Text(
                entry.label,
                color = Palette.text,
                fontSize = sp(R.dimen.app_label_size),
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }

    @Composable
    private fun AppsBar(slim: Boolean) {
        val margin = dimensionResource(R.dimen.taskbar_margin)
        Box(
            Modifier
                .fillMaxWidth()
                .padding(start = margin, end = margin, bottom = if (slim) 0.dp else margin)
                .height(dimensionResource(if (slim) R.dimen.taskbar_button_size else R.dimen.taskbar_height)),
            contentAlignment = Alignment.Center,
        ) { AppsButton() }
    }

    @Composable
    private fun AppsButton() {
        Row(
            Modifier
                .height(dimensionResource(R.dimen.taskbar_button_size))
                .tappable(CardShape) { openDrawer(BROWSING) }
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

    @Composable
    private fun Status() {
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
        Row(
            Modifier
                .fillMaxWidth()
                .padding(
                    start = dimensionResource(R.dimen.status_padding),
                    end = dimensionResource(R.dimen.status_padding),
                    top = dimensionResource(R.dimen.status_padding_vertical),
                ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (HomePart.CLOCK !in parts) Spacer(Modifier.weight(1f))
            if (HomePart.CLOCK in parts) Column(Modifier.weight(1f)) {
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
            if (HomePart.WEATHER in parts) Column(horizontalAlignment = Alignment.End) {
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
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val sky = weather?.sky.orEmpty()
                    if (sky.isNotEmpty()) {
                        Text(sky.uppercase(locale), style = hudCaption(), maxLines = 1)
                    }
                }
            }
        }
    }


    @Composable
    private fun Grid(modifier: Modifier) {
        val margin = dimensionResource(R.dimen.shortcut_margin)
        Column(modifier.fillMaxWidth().padding(dimensionResource(R.dimen.grid_padding))) {
            slots.chunked(columns.coerceAtLeast(1)).forEachIndexed { row, line ->
                Row(Modifier.weight(1f).fillMaxWidth()) {
                    line.forEachIndexed { column, entry ->
                        Slot(
                            row * columns + column,
                            entry,
                            Modifier.weight(1f).fillMaxHeight().padding(margin),
                        )
                    }
                }
            }
        }
    }

    /** The least a slot's content needs for its label under its icon. */
    @Composable
    private fun stackHeight(): Dp {
        val labelHeight = with(LocalDensity.current) { (sp(R.dimen.shortcut_label_size) * LABEL_LINE).toDp() }
        return dimensionResource(R.dimen.shortcut_icon_min) + dimensionResource(R.dimen.shortcut_label_top) + labelHeight
    }

    @Composable
    private fun Slot(index: Int, entry: AppEntry?, modifier: Modifier) {
        val labelStyle = hudText(sp(R.dimen.shortcut_label_size)).copy(letterSpacing = 0.04.em)
        val labelTop = dimensionResource(R.dimen.shortcut_label_top)
        val iconMax = dimensionResource(R.dimen.shortcut_icon_size)
        val stack = stackHeight()
        val pad = dimensionResource(R.dimen.shortcut_padding)
        if (entry == null) {
            BoxWithConstraints(
                modifier.tappable(CardShape) { pickFor(index) }.padding(pad).alpha(0.75f),
                contentAlignment = Alignment.Center,
            ) {
                val stacks = maxHeight >= stack
                // Where a short cell's app icon sits.
                Box(
                    if (stacks) Modifier else Modifier.align(Alignment.CenterStart).fillMaxHeight().aspectRatio(1f),
                    contentAlignment = Alignment.Center,
                ) {
                    Image(
                        painterResource(R.drawable.ic_add_slot),
                        contentDescription = stringResource(R.string.empty_slot),
                        modifier = Modifier.size(dimensionResource(R.dimen.add_slot_size)),
                    )
                }
            }
            return
        }
        BoxWithConstraints(
            modifier
                .tappable(CardShape, onLongClick = { slotMenu = index to entry.label }) {
                    AppRepository.launch(this, entry.component)
                }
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

    @Composable
    private fun SlotMenu(index: Int, label: String) {
        AlertDialog(
            onDismissRequest = { slotMenu = null },
            title = { Text(label) },
            confirmButton = {
                TextButton(onClick = {
                    slotMenu = null
                    pickFor(index)
                }) { Text(stringResource(R.string.change_app)) }
            },
            dismissButton = {
                TextButton(onClick = {
                    slotMenu = null
                    ShortcutStore.clear(this, index)
                    refreshGrid()
                }) { Text(stringResource(R.string.remove_shortcut)) }
            },
        )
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
