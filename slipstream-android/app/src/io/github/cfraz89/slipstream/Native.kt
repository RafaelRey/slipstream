package io.github.cfraz89.slipstream

import java.nio.ByteBuffer

/** The Rust core. JNI symbols bind to these names and signatures. */
object Native {
    init {
        System.loadLibrary("slipstream_android")
    }

    /** Called from the core's threads; none may block for long. */
    interface Callbacks {
        /** Called before the device authenticates. */
        fun identified(
            name: String, model: String?, manufacturer: String?, vehicle: String?, firmware: String?,
            hardware: String?,
        )

        fun joinWifi(ssid: String, passphrase: String?, bssid: String?)

        /** Capture the phone's media audio in this format, answering through [audioCaptureReady]. */
        fun startAudio(sampleRate: Int, channels: Int)

        fun stopAudio()

        /** [dpi] is 0 when the device doesn't report its size. */
        fun startVideo(
            width: Int, height: Int, fps: Int, viewX: Int, viewY: Int, viewWidth: Int,
            viewHeight: Int, hevc: Boolean, dpi: Float,
        )

        fun requestKeyframe()

        /** [action]: 0 down, 1 up, 2 move. Panel pixels. */
        fun touch(action: Int, pointer: Int, x: Float, y: Float)

        /** Android key code. */
        fun key(code: Int, down: Boolean)

        /** The device couldn't prove itself a CarPlay accessory. Called just before [ended]. */
        fun authenticationFailed()

        /** [error] is null for a clean end. */
        fun ended(error: String?)
    }

    /** Called from any core thread; must not block. */
    fun interface Reporter {
        /** [priority]: logcat levels, 7 for a panic. */
        fun report(priority: Int, target: String, message: String)
    }

    const val CODEC_AUTO = 0
    const val CODEC_H264 = 1
    const val CODEC_HEVC = 2

    @JvmStatic
    external fun init(homekitPath: String, reporter: Reporter?)

    /** Takes ownership of [iapFd]. */
    @JvmStatic
    external fun startSession(
        callbacks: Callbacks, iapFd: Int, name: String?, bluetoothAddress: String?, codec: Int,
    ): Long

    @JvmStatic
    external fun stopSession(handle: Long)

    /** Null [iface] means the join failed, with [detail] the reason; else [detail] is the MAC. */
    @JvmStatic
    external fun wifiJoined(handle: Long, iface: String?, detail: String?)

    @JvmStatic
    external fun audioCaptureReady(handle: Long, started: Boolean, reason: String?)

    @JvmStatic
    external fun pushAudio(handle: Long, samples: ShortArray, length: Int)

    @JvmStatic
    external fun pushFrame(
        handle: Long, buffer: ByteBuffer, offset: Int, size: Int, keyframe: Boolean,
        codecConfig: Boolean,
    )
}
