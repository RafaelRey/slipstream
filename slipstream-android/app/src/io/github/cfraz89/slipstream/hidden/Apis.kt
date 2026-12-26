package io.github.cfraz89.slipstream.hidden

import android.content.AttributionSource
import android.content.ComponentName
import android.content.Context
import android.graphics.Point
import android.graphics.Rect
import android.hardware.display.VirtualDisplay
import android.hardware.display.VirtualDisplayConfig
import android.net.wifi.WifiInfo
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

interface IWifiManager {
    fun getConnectionInfo(callingPackage: String, callingFeatureId: String?): WifiInfo?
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
    fun setWindowingMode(container: Any, mode: Int): Any
    fun setBounds(container: Any, bounds: Rect): Any

    companion object {
        fun new(): WindowContainerTransaction = Hidden.new("android.window.WindowContainerTransaction")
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
    /** Uncached, unlike Context's. */
    fun checkPermission(permission: String, pid: Int, uid: Int): Int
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
