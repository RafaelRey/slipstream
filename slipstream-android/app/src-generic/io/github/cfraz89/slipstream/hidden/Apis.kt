package io.github.cfraz89.slipstream.hidden

import android.content.AttributionSource
import android.content.ComponentName
import android.content.Context
import android.graphics.Point
import android.graphics.Rect
import android.hardware.display.VirtualDisplay
import android.hardware.display.VirtualDisplayConfig
import android.os.Bundle
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.view.InputEvent
import java.util.concurrent.Executor

// Hidden platform types, as Hidden reaches them. Members are named as in AOSP.

interface ActivityTaskManager {
    fun getService(): IActivityTaskManager

    companion object : ActivityTaskManager by Hidden.statics("android.app.ActivityTaskManager")
}

interface IActivityTaskManager {
    fun getAllRootTaskInfosOnDisplay(displayId: Int): List<RootTaskInfo>
    fun moveRootTaskToDisplay(taskId: Int, displayId: Int)
    fun resizeTask(taskId: Int, bounds: Rect, resizeMode: Int)
    fun getWindowOrganizerController(): IWindowOrganizerController
}

interface IWindowOrganizerController {
    fun applyTransaction(t: Any): Any?
}

interface WindowContainerTransaction {
    fun setFocusable(container: Any, focusable: Boolean): Any
    fun reorder(container: Any, onTop: Boolean): Any
    // addInsetsSource by release; use addInsets. [frame] in display coordinates; [type] a WindowInsets.Type.
    /** Android 16; later builds also take InsetsBoundingRect[], which alone WM then reads. */
    fun addInsetsSource(receiver: Any, owner: IBinder, index: Int, type: Int, frame: Rect, boundingRects: Array<Any>?, flags: Int): Any
    /** Android 15. */
    fun addInsetsSource(receiver: Any, owner: IBinder, index: Int, type: Int, frame: Rect, boundingRects: Array<Rect>?): Any
    /** Android 14. */
    fun addInsetsSource(receiver: Any, owner: IBinder, index: Int, type: Int, frame: Rect): Any
    fun removeInsetsSource(receiver: Any, owner: IBinder, index: Int, type: Int): Any

    companion object {
        /** [receiver]'s [type] source at [frame], [bounding] relative to it where the build takes them. */
        fun WindowContainerTransaction.addInsets(receiver: Any, owner: IBinder, type: Int, frame: Rect, bounding: List<Rect>) {
            val rects = bounding.toTypedArray()
            @Suppress("UNCHECKED_CAST")
            when {
                BOUNDING_RECT in adds -> addInsetsSource(receiver, owner, 0, type, frame, insetsBoundingRects(bounding), 0)
                Array<Rect>::class.java to 7 in adds -> addInsetsSource(receiver, owner, 0, type, frame, rects as Array<Any>, 0)
                Array<Rect>::class.java to 6 in adds -> addInsetsSource(receiver, owner, 0, type, frame, rects)
                else -> addInsetsSource(receiver, owner, 0, type, frame)
            }
        }

        private const val NAME = "android.window.WindowContainerTransaction"
        private const val LEFT_TOP = 1 or 2

        fun new(): WindowContainerTransaction = Hidden.new(NAME)

        private val boundingRectType by lazy { runCatching { Hidden.type("android.view.InsetsBoundingRect") }.getOrNull() }
        private val BOUNDING_RECT: Pair<Class<*>?, Int>? get() =
            boundingRectType?.let { java.lang.reflect.Array.newInstance(it, 0).javaClass to 7 }

        /** Each Rect-framed addInsetsSource as its bounding rects' type and arity. */
        private val adds: Set<Pair<Class<*>?, Int>> by lazy {
            Hidden.type(NAME).methods
                .filter { it.name == "addInsetsSource" && it.parameterTypes.getOrNull(4) == Rect::class.java }
                .map { it.parameterTypes.getOrNull(5) to it.parameterTypes.size }
                .toSet()
        }

        /** Tasks take local insets sources: Android 14 on. */
        val localInsets: Boolean get() = adds.isNotEmpty()

        private fun insetsBoundingRects(rects: List<Rect>): Array<Any> {
            val type = boundingRectType!!
            @Suppress("UNCHECKED_CAST")
            val array = java.lang.reflect.Array.newInstance(type, rects.size) as Array<Any>
            rects.forEachIndexed { i, r -> array[i] = Hidden.new(type, LEFT_TOP, r.left, r.top, r.width(), r.height()) }
            return array
        }
    }
}

interface RootTaskInfo {
    /** A WindowContainerToken. */
    val token: Any
    val taskId: Int
    val topActivityType: Int
    val baseActivity: ComponentName?
    val topActivity: ComponentName?
    val bounds: Rect
    val isVisible: Boolean
    fun getWindowingMode(): Int
}

interface ActivityManager {
    fun getService(): IActivityManager

    companion object : ActivityManager by Hidden.statics("android.app.ActivityManager")
}

interface IActivityManager {
    fun getContentProviderExternal(name: String, userId: Int, token: IBinder?, tag: String?): ContentProviderHolder?
    fun removeContentProviderExternalAsUser(name: String, token: IBinder?, userId: Int)
}

interface ContentProviderHolder {
    val provider: IContentProvider
}

interface IContentProvider {
    fun call(source: AttributionSource, authority: String, method: String, arg: String?, extras: Bundle?): Bundle?
}

interface ActivityThread {
    fun getSystemContext(): Context

    interface Statics {
        fun systemMain(): ActivityThread
        fun initializeMainlineModules()
    }

    companion object : Statics by Hidden.statics("android.app.ActivityThread")
}

interface IWindowManager {
    fun setDisplayImePolicy(displayId: Int, imePolicy: Int)
}

/** InputManagerGlobal from Android 14; InputManager before. */
interface InputManagerGlobal {
    fun injectInputEvent(event: InputEvent, mode: Int): Boolean

    interface Statics {
        fun getInstance(): InputManagerGlobal
    }

    companion object : Statics by (
        try {
            Hidden.statics<Statics>("android.hardware.input.InputManagerGlobal")
        } catch (e: HiddenApiException) {
            Hidden.statics("android.hardware.input.InputManager")
        }
    )
}

interface HiddenInputEvent {
    fun setDisplayId(displayId: Int)
}

interface HiddenBluetoothDevice {
    fun connect(): Int
    fun disconnect(): Int
    fun isConnected(): Boolean
}

interface HiddenWallpaperManager {
    fun getWallpaperFile(which: Int, getCropped: Boolean): ParcelFileDescriptor?
    fun getBitmapCrops(displaySizes: List<Point>, which: Int, originalBitmap: Boolean): List<Rect>?
}

interface VirtualDeviceManager {
    fun createVirtualDevice(associationId: Int, params: Any): VirtualDevice
}

interface VirtualDevice {
    fun createVirtualDisplay(config: VirtualDisplayConfig, executor: Executor?, callback: VirtualDisplay.Callback?): VirtualDisplay?
    fun close()
}

interface VirtualDeviceParamsBuilder {
    fun setLockState(lockState: Int): Any
    fun setDevicePolicy(policyType: Int, devicePolicy: Int): Any
    fun build(): Any
}

interface ICompanionDeviceManager {
    fun getAssociations(callingPackage: String, userId: Int): List<AssociationInfo>
}

interface AssociationInfo {
    fun getId(): Int
    fun getDeviceMacAddress(): Any?
}
