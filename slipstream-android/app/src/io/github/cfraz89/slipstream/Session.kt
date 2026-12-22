package io.github.cfraz89.slipstream

import android.app.Activity
import android.bluetooth.BluetoothSocket
import android.graphics.Rect
import android.content.Context
import android.os.Handler
import android.os.ParcelFileDescriptor
import android.util.Log
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import kotlin.math.roundToInt

/** One CarPlay session: implements the core's callbacks. */
class Session(
    private val context: Context,
    private val handler: Handler,
    private val socket: BluetoothSocket,
    private val wifi: AccessoryWifi,
    private val status: (String) -> Unit,
    private val streaming: (Boolean) -> Unit,
    private val listener: (Session) -> Unit,
) : Native.Callbacks {
    companion object {
        private const val TAG = "slipstream"
        /** Past the launcher's opening. */
        private const val FIRST_STILL_MS = 3_000L
        private const val STILL_INTERVAL_MS = 15_000L
        /** As offline stills are kept. */
        private const val STILL_SCALE = 0.5f

        /** Set while video is up, for settings changes. */
        @Volatile var current: Session? = null
            private set
    }

    /** [startVideo]'s arguments, for rebuilding the stream. */
    private data class Video(
        val width: Int, val height: Int, val fps: Int, val viewX: Int, val viewY: Int,
        val viewWidth: Int, val viewHeight: Int, val hevc: Boolean, val dpi: Float,
    )

    @Volatile private var handle = 0L
    private var video: Video? = null
    /** [video] as the stream was opened, after [VideoInsets]. */
    private var opened: Video? = null
    private var layout: Navbar.Layout? = null
    private var stream: ScreenStream? = null
    private var audioCapture: AudioPlaybackCapture? = null
    @Volatile private var audioCaptureRequested = false
    @Volatile private var touch: Touch? = null
    @Volatile private var headUnit: HeadUnit? = null
    /** Video started at some point. */
    @Volatile var streamed = false
        private set
    /** The core's reason it ended; null if it finished cleanly. */
    @Volatile var error: String? = null
        private set
    /** What went wrong, in the user's terms, where known. */
    @Volatile var failure: String? = null
        private set

    /** RFCOMM is relayed through a socket pair: the core needs a plain fd. */
    fun start(name: String?, address: String?, codec: Int) {
        val pair = ParcelFileDescriptor.createSocketPair()
        val ours = pair[0]
        pump("slipstream-iap-rx", socket.inputStream, FileOutputStream(ours.fileDescriptor), ours)
        pump("slipstream-iap-tx", FileInputStream(ours.fileDescriptor), socket.outputStream, ours)
        handle = Native.startSession(this, pair[1].detachFd(), name, address, codec)
    }

    private fun pump(name: String, input: InputStream, out: OutputStream, ours: ParcelFileDescriptor) {
        val thread = Thread({
            val buf = ByteArray(4096)
            try {
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    out.write(buf, 0, n)
                }
            } catch (ignored: IOException) {
            }
            Bluetooth.closeQuietly(socket)
            try {
                ours.close()
            } catch (ignored: IOException) {
            }
        }, name)
        thread.isDaemon = true
        thread.start()
    }

    fun stop() {
        Native.stopSession(handle)
    }

    override fun identified(name: String?, model: String?, manufacturer: String?, vehicle: String?) {
        val bluetoothName = try {
            socket.remoteDevice.name
        } catch (e: SecurityException) {
            null
        }
        val unit = HeadUnit(bluetoothName, name, model, manufacturer, vehicle, socket.remoteDevice.address)
        headUnit = unit
        Mappings.identified(context, unit)
        val address = socket.remoteDevice.address
        Devices.identified(
            context, address, bluetoothName ?: address, listOfNotNull(name, model, manufacturer, vehicle).joinToString(" "),
        )
        Variant.reportContext(
            "head_unit", mapOf("name" to name, "model" to model, "manufacturer" to manufacturer, "vehicle" to vehicle),
        )
    }

    /** After a mid-session profile switch. */
    fun profileChanged() {
        headUnit?.let { Mappings.identified(context, it) }
        layoutChanged()
    }

    override fun joinWifi(ssid: String, passphrase: String?, bssid: String?) {
        status("Joining $ssid")
        handler.post {
            wifi.join(ssid, passphrase, bssid, object : AccessoryWifi.Result {
                override fun joined(iface: String, mac: String) {
                    status("Starting the stream")
                    Native.wifiJoined(handle, iface, mac)
                    Variant.accessoryWifiJoined(context)
                }

                override fun failed(reason: String) {
                    status("Couldn't join $ssid")
                    failure = "Couldn't join $ssid"
                    Native.wifiJoined(handle, null, reason)
                }
            })
        }
    }

    override fun startAudio(sampleRate: Int, channels: Int) {
        audioCaptureRequested = true
        handler.post { status("Allow media audio capture") }
        PhoneRemoteActivity.requestAudioCapture { resultCode, resultData ->
            if (handle == 0L || !audioCaptureRequested) return@requestAudioCapture
            if (resultCode != Activity.RESULT_OK || resultData == null) {
                Native.audioCaptureReady(handle, false, "Media audio capture was not approved")
                return@requestAudioCapture
            }
            if (!handler.post {
                    if (handle == 0L) return@post
                    val service = context as? SlipstreamService
                    service?.promoteAudioCapture(true)
                    val capture = AudioPlaybackCapture(context, handle, sampleRate, channels) {
                        audioCaptureRequested = false
                        handler.post { service?.promoteAudioCapture(false) }
                    }
                    val error = capture.start(resultCode, resultData)
                    if (error == null) {
                        audioCapture = capture
                        Native.audioCaptureReady(handle, true, null)
                    } else {
                        capture.stop()
                        service?.promoteAudioCapture(false)
                        Native.audioCaptureReady(handle, false, error)
                    }
                }
            ) {
                Native.audioCaptureReady(handle, false, "Session handler is no longer available")
            }
        }
    }

    override fun stopAudio() {
        audioCaptureRequested = false
        PhoneRemoteActivity.cancelAudioCapture()
        if (!handler.post(::stopAudioCapture)) stopAudioCapture()
    }

    private fun stopAudioCapture() {
        audioCaptureRequested = false
        audioCapture?.stop()
        audioCapture = null
        (context as? SlipstreamService)?.promoteAudioCapture(false)
    }

    override fun startVideo(
        width: Int, height: Int, fps: Int, viewX: Int, viewY: Int, viewWidth: Int,
        viewHeight: Int, hevc: Boolean, dpi: Float,
    ) {
        streamed = true
        Log.i(TAG, "Streaming at ${width}x$height, ${dpi.roundToInt()} dpi")
        Variant.reportContext(
            "display",
            mapOf(
                "width" to width, "height" to height, "fps" to fps, "view_x" to viewX, "view_y" to viewY,
                "view_width" to viewWidth, "view_height" to viewHeight, "hevc" to hevc, "dpi" to dpi,
            ),
        )
        val unit = try {
            socket.remoteDevice.name
        } catch (e: SecurityException) {
            null
        } ?: socket.remoteDevice.address
        status("Connected to $unit")
        streaming(true)
        val v = Video(width, height, fps, viewX, viewY, viewWidth, viewHeight, hevc, dpi)
        handler.post {
            video = v
            current = this
            open(v)
        }
    }

    /** [v] with the view the user's [VideoInsets] leave, if any. */
    private fun overridden(v: Video): Video {
        val i = VideoInsets.current(context) ?: return v
        val width = v.width - i.left - i.right
        val height = v.height - i.top - i.bottom
        if (width <= 0 || height <= 0) {
            Log.w(TAG, "Video insets $i leave nothing of ${v.width}x${v.height}; ignoring them")
            return v
        }
        return v.copy(viewX = i.left, viewY = i.top, viewWidth = width, viewHeight = height)
    }

    private fun open(raw: Video) {
        val v = overridden(raw)
        if (v != raw) {
            Log.i(TAG, "Video insets override the view: (${v.viewX},${v.viewY}) ${v.viewWidth}x${v.viewHeight}")
        }
        opened = v
        // For previews at its size.
        val address = socket.remoteDevice.address
        Devices.streamed(context, address, address, v.viewWidth, v.viewHeight)
        handler.removeCallbacks(still)
        handler.postDelayed(still, FIRST_STILL_MS)
        val l = barLayout(v)
        layout = l
        touch = touchFor(l)
        val s = ScreenStream(context, handle) { stop() }
        stream = s
        try {
            s.start(v.width, v.height, v.fps, l, v.hevc)
        } catch (e: IOException) {
            Log.e(TAG, "Could not start the screen stream", e)
            stop()
        } catch (e: RuntimeException) {
            Log.e(TAG, "Could not start the screen stream", e)
            stop()
        }
    }

    private fun barLayout(v: Video) =
        Navbar.layout(context, Rect(v.viewX, v.viewY, v.viewX + v.viewWidth, v.viewY + v.viewHeight))

    private fun touchFor(layout: Navbar.Layout): Touch {
        val d = layout.display
        val display = Variant.touch(context, d.left, d.top, d.width(), d.height())
        val bar = layout.bar.takeUnless { Variant.barsInDisplay(context) } ?: return display
        val strip = Navbar.strip(context, bar)
        // A pointer stays with whichever it went down on.
        val onBar = BooleanArray(16)
        return Touch { action, pointer, x, y ->
            val slot = Math.floorMod(pointer, onBar.size)
            if (action == Touch.DOWN) onBar[slot] = strip.contains(x.toInt(), y.toInt())
            if (onBar[slot]) stream?.touchBar(action, pointer, x, y) else display.touch(action, pointer, x, y)
        }
    }

    /** Rebuilds the stream if the view or the bar's layout changes, since they resize the display. */
    fun layoutChanged() {
        handler.post {
            val raw = video ?: return@post
            val v = overridden(raw)
            val l = barLayout(v)
            if (v == opened && l == layout) {
                touch = touchFor(l)
                stream?.redrawBar()
                stream?.reopen()
                return@post
            }
            stream?.stop()
            stream = null
            open(raw)
        }
    }

    /** The dashboard's sides changed, which leaves the display as it is. */
    fun splitChanged() {
        handler.post { stream?.reshowBars() }
    }

    fun navbarChanged() {
        handler.post {
            val raw = video ?: return@post
            val v = overridden(raw)
            val l = barLayout(v)
            if (v == opened && l == layout) {
                touch = touchFor(l)
                stream?.redrawBar()
                return@post
            }
            stream?.stop()
            stream = null
            open(raw)
        }
    }

    /** Keeps the profile's preview still current from the head unit's screen. */
    private val still = object : Runnable {
        override fun run() {
            val v = opened ?: return
            val id = Profiles.currentId(context)
            val panel = v.viewWidth to v.viewHeight
            stream?.captureScreen(STILL_SCALE) { Variant.sessionStill(context, id, panel, it) }
            handler.postDelayed(this, STILL_INTERVAL_MS)
        }
    }

    override fun requestKeyframe() {
        stream?.requestKeyframe()
    }

    override fun touch(action: Int, pointer: Int, x: Float, y: Float) {
        touch?.touch(action, pointer, x, y)
    }

    override fun key(code: Int, down: Boolean) {
        Variant.switchgear(context, code, down)
    }

    override fun ended(error: String?) {
        Log.i(TAG, "Session ended" + if (error == null) "" else ": $error")
        this.error = error
        streaming(false)
        status("Session ended")
        val cleanup = Runnable {
            stopAudioCapture()
            if (current === this) current = null
            handler.removeCallbacks(still)
            video = null
            opened = null
            stream?.stop()
            stream = null
            touch = null
            wifi.leave()
            Bluetooth.closeQuietly(socket)
            listener(this)
        }
        // The service's thread may already have quit.
        if (!handler.post(cleanup)) cleanup.run()
    }
}
