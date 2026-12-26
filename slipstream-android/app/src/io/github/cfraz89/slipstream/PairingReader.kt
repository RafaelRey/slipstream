package io.github.cfraz89.slipstream

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/**
 * While [Pairing] waits for a code, taps through Developer options to Settings' "Pair device with
 * pairing code" dialog and reads the code from it.
 */
class PairingReader : AccessibilityService() {
    companion object {
        private const val TAG = "slipstream"
        private const val SETTINGS = "com.android.settings"
        private const val CODE_ID = "$SETTINGS:id/pairing_code"
        private val CODE = Regex("""(?<!\d)(\d{3})[ -]?(\d{3})(?!\d)""")
        private const val READS = 20
        private const val READ_MS = 250L
        private const val SETTLE_MS = 200L
        private const val TIMEOUT_MS = 2 * 60_000L
        private const val MAX_SCROLLS = 120

        @Volatile private var running: PairingReader? = null

        private fun component(context: Context) = ComponentName(context, PairingReader::class.java)

        private fun enabled(context: Context): List<ComponentName> =
            Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
                .orEmpty().split(':').mapNotNull(ComponentName::unflattenFromString)

        fun on(context: Context) = component(context) in enabled(context)

        fun canEnable(context: Context) = ServerStarter.canWriteSettings(context)

        fun enable(context: Context) {
            if (on(context) || !canEnable(context)) return
            val services = (enabled(context) + component(context)).joinToString(":") { it.flattenToString() }
            try {
                Settings.Secure.putString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, services)
                Settings.Secure.putInt(context.contentResolver, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
            } catch (ignored: SecurityException) {
            }
        }

        fun open(context: Context) {
            context.startActivity(
                Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                    .putExtra(":settings:fragment_args_key", component(context).flattenToString()),
            )
        }

        /** An accessibility service left on has Android warning about it, and some apps refuse to run. */
        fun disable() {
            running?.disableSelf()
        }
    }

    /** Settings' own strings, so the rows match in any language. */
    private class Labels(val developer: String, val wireless: String, val pairRow: String, val dialog: String)

    private val handler = Handler(Looper.getMainLooper())
    private val labels by lazy {
        Labels(
            settingsString("development_settings_title", "Developer options"),
            settingsString("enable_adb_wireless", "Wireless debugging"),
            settingsString("adb_pair_method_code_title", "Pair device with pairing code"),
            settingsString("adb_pairing_device_dialog_title", "Pair with device"),
        )
    }
    private var readsLeft = 0
    private var lastEventAt = 0L
    /** The [Pairing.attempt] each row was last tapped for. */
    private var wirelessTapped = -1
    private var pairTapped = -1
    private var scrolledFor = -1
    private var scrolls = 0
    /** Turned round at each end of the list. */
    private var scroll = AccessibilityNodeInfo.ACTION_SCROLL_FORWARD

    override fun onServiceConnected() {
        Log.i(TAG, "Pairing reader on, ${if (Pairing.beginWhenReading) "pairing" else "idle"}")
        running = this
        handler.postDelayed({ if (!Pairing.busy) disableSelf() }, TIMEOUT_MS)
        if (Pairing.beginWhenReading) Pairing.begin(this)
        // Settings may have drawn already.
        look()
    }

    override fun onUnbind(intent: Intent?): Boolean {
        running = null
        handler.removeCallbacksAndMessages(null)
        return super.onUnbind(intent)
    }

    // Android 17's dialog draws the code after its last event, so each event starts a burst of reads.
    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        if (event.packageName?.toString() != SETTINGS) return
        lastEventAt = SystemClock.uptimeMillis()
        look()
    }

    private fun look() {
        if (!Pairing.waiting) return
        readsLeft = READS
        handler.removeCallbacks(tick)
        handler.post(tick)
    }

    private val tick = object : Runnable {
        override fun run() {
            if (!Pairing.waiting) return
            val roots = settingsRoots()
            val code = read(roots)
            if (code != null) {
                Pairing.received(applicationContext, code)
                return
            }
            roots.forEach(::drive)
            if (readsLeft-- > 0) {
                handler.postDelayed(this, READ_MS)
            } else {
                Log.i(TAG, "Pairing reader: nothing to tap after $scrolls scrolls in ${roots.size} Settings window(s): ${roots.map(::titles)}")
            }
        }
    }

    private fun settingsRoots(): List<AccessibilityNodeInfo> =
        (windows.mapNotNull { it.root } + listOfNotNull(rootInActiveWindow))
            .filter { it.packageName?.toString() == SETTINGS }
            .distinctBy { it.windowId }

    private fun titles(root: AccessibilityNodeInfo): List<String> {
        val texts = mutableListOf<CharSequence>()
        collect(root, texts)
        return texts.take(15).map { it.toString().take(40) }
    }

    private fun read(roots: List<AccessibilityNodeInfo>): String? {
        for (root in roots) {
            root.findAccessibilityNodeInfosByViewId(CODE_ID)
                .firstNotNullOfOrNull { node -> node.text?.let(::code) }
                ?.let { return it }
        }
        // A dialog without the AOSP id: any code in a window titled as the dialog.
        for (root in roots) {
            val texts = mutableListOf<CharSequence>()
            collect(root, texts)
            if (texts.none { it.toString() == labels.dialog }) continue
            texts.firstNotNullOfOrNull(::code)?.let { return it }
        }
        return null
    }

    private fun code(text: CharSequence): String? =
        CODE.find(text)?.let { it.groupValues[1] + it.groupValues[2] }

    private fun collect(node: AccessibilityNodeInfo, out: MutableList<CharSequence>) {
        node.text?.let(out::add)
        node.contentDescription?.let(out::add)
        for (i in 0 until node.childCount) node.getChild(i)?.let { collect(it, out) }
    }

    /**
     * Wireless debugging's row in Developer options, then the pairing row. Wireless debugging's own
     * page carries the same title, so that row is tapped once per attempt.
     */
    private fun drive(root: AccessibilityNodeInfo) {
        val attempt = Pairing.attempt
        if (pairTapped == attempt) return
        val pair = find(root, labels.pairRow)
        if (pair != null) {
            if (click(pair)) {
                Log.i(TAG, "Opened the pairing dialog")
                pairTapped = attempt
            }
            return
        }
        if (wirelessTapped == attempt) return
        val wireless = find(root, labels.wireless)
        if (wireless == null) {
            // Developer options doesn't always scroll to the highlighted row, and the list only holds what's on screen.
            if (find(root, labels.developer) == null) return
            // Rows read mid-scroll are out of date.
            if (SystemClock.uptimeMillis() - lastEventAt < SETTLE_MS) return
            if (scrolledFor != attempt) {
                scrolledFor = attempt
                scrolls = 0
                scroll = AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
            }
            if (scrolls++ < MAX_SCROLLS && scrollable(root)?.performAction(scroll) == false) {
                scroll = if (scroll == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) {
                    AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
                } else {
                    AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                }
            }
            return
        }
        if (click(wireless)) {
            Log.i(TAG, "Opened wireless debugging")
            wirelessTapped = attempt
        }
    }

    private fun find(node: AccessibilityNodeInfo, text: String): AccessibilityNodeInfo? {
        if (node.text?.toString() == text || node.contentDescription?.toString() == text) return node
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            find(child, text)?.let { return it }
        }
        return null
    }

    private fun scrollable(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        // The preferences list can sit inside a scrollable header container.
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            scrollable(child)?.let { return it }
        }
        return node.takeIf { it.isScrollable }
    }

    /** The title's clickable parent is the row; the switch beside it is a sibling. */
    private fun click(node: AccessibilityNodeInfo): Boolean {
        var target: AccessibilityNodeInfo? = node
        while (target != null && !target.isClickable) target = target.parent
        return target?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
    }

    private fun settingsString(name: String, fallback: String): String = try {
        val resources = packageManager.getResourcesForApplication(SETTINGS)
        val id = resources.getIdentifier(name, "string", SETTINGS)
        if (id != 0) resources.getString(id) else fallback
    } catch (e: PackageManager.NameNotFoundException) {
        fallback
    }

    override fun onInterrupt() = Unit
}
