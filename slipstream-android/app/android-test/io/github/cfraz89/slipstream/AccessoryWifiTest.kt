package io.github.cfraz89.slipstream

import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CompletableFuture

@RunWith(AndroidJUnit4::class)
class AccessoryWifiTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val phone = HomeDisplay()

    @Test
    fun joinsWhetherOrNotTheShellMaySwitch() {
        phone.startServer()
        if (Build.VERSION.SDK_INT in 33..34) assertEquals(PrimaryJoin.UNAVAILABLE, Shell.joinPrimary(SSID, null))

        val handler = Handler(Looper.getMainLooper())
        val outcome = CompletableFuture<String>()
        val wifi = AccessoryWifi(phone.context, handler)
        try {
            handler.post {
                wifi.join(SSID, null, null, object : AccessoryWifi.Result {
                    override fun joined(iface: String, mac: String) {
                        outcome.complete("joined")
                    }

                    override fun failed(reason: String) {
                        outcome.complete(reason)
                    }
                })
            }
            phone.waitFor("the join", timeoutMs = 40_000) {
                approve()
                outcome.isDone
            }
            assertEquals("joined", outcome.get())
        } finally {
            instrumentation.runOnMainSync { wifi.leave() }
        }
    }

    private fun approve() {
        instrumentation.uiAutomation.rootInActiveWindow
            ?.findAccessibilityNodeInfosByViewId("android:id/button1")
            ?.firstOrNull { it.isEnabled }
            ?.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    }

    private companion object {
        /** The emulator's. */
        const val SSID = "AndroidWifi"
    }
}
