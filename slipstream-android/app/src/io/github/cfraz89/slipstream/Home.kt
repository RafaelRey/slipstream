package io.github.cfraz89.slipstream

import android.bluetooth.BluetoothDevice
import android.content.Context
import io.github.cfraz89.slipstream.ui.R

enum class HomeMode { OFF, LOADING, PAUSED, WAITING, CONNECTING, FAILED }

enum class HomeAction(val label: String, val icon: Int?) {
    RESUME("Resume", R.drawable.ic_sl_play),
    RETRY("Retry", null),
}

/** The phone remote's home outside a session; the service notification mirrors it. */
data class HomeState(val mode: HomeMode, val headline: String, val hint: String?) {
    val action: HomeAction?
        get() = when (mode) {
            HomeMode.PAUSED -> HomeAction.RESUME
            HomeMode.FAILED -> HomeAction.RETRY
            else -> null
        }
}

enum class NoticeAction { DISCONNECT, RESUME, RETRY, STOP }

/** The service notification's content. */
data class Notice(val title: CharSequence, val text: String?, val actions: List<NoticeAction>) {
    companion object {
        /** In a session, [app]'s name over the [status]; otherwise [home]'s headline and hint, or the status while it loads. */
        fun of(session: Boolean, app: CharSequence, status: Status, home: () -> HomeState): Notice {
            if (session) return Notice(app, status.text, listOf(NoticeAction.DISCONNECT))
            val state = home()
            if (state.mode == HomeMode.LOADING) {
                val text = if (status.text == SlipstreamService.WAITING) SlipstreamService.STARTING else status.text
                return Notice(app, text, listOf(NoticeAction.STOP))
            }
            val actions = when (state.action) {
                HomeAction.RESUME -> listOf(NoticeAction.RESUME)
                HomeAction.RETRY -> listOf(NoticeAction.RETRY, NoticeAction.STOP)
                null -> listOf(NoticeAction.STOP)
            }
            return Notice(state.headline, state.hint, actions)
        }
    }
}

/** A disabled device's offer to connect, one per device, tagged by its [address]. */
data class DeviceNotice(val tag: String, val title: String, val text: String, val address: String) {
    companion object {
        fun of(address: String, title: String): DeviceNotice {
            val tag = address.uppercase()
            return DeviceNotice(tag, "$title (Disabled)", "Tap to connect", tag)
        }
    }
}

object Home {
    fun state(
        context: Context,
        status: String,
        retryable: Boolean,
        pausedFor: BluetoothDevice?,
        setup: Loadable<List<String>>,
        listening: Loadable<Unit>,
        devices: List<String>,
        enabled: Boolean = true,
        pairing: String? = null,
        disconnected: String? = null,
    ): HomeState = when {
        setup is Loadable.Loading -> HomeState(HomeMode.LOADING, "", null)
        !enabled -> HomeState(HomeMode.OFF, "Slipstream disabled", null)
        listening is Loadable.Failed -> failure(listening.error)
        pausedFor != null -> HomeState(HomeMode.PAUSED, "Paused",paused(context, pausedFor))
        retryable -> HomeState(HomeMode.FAILED, status, null)
        status != SlipstreamService.WAITING && !status.startsWith("Session ended") ->
            HomeState(HomeMode.CONNECTING, status, null)
        pairing != null -> HomeState(HomeMode.CONNECTING, "Pairing with $pairing", null)
        !setup.getOrNull().isNullOrEmpty() -> HomeState(HomeMode.WAITING, "Setup needed", setup.getOrNull().orEmpty().joinToString("\n"))
        listening is Loadable.Loading -> HomeState(HomeMode.LOADING, SlipstreamService.STARTING, null)
        else -> HomeState(HomeMode.WAITING, status, disconnected?.let { "Disconnected from $it" } ?: waiting(devices))
    }

    private fun failure(error: Throwable) = when (error) {
        is UserError -> HomeState(HomeMode.FAILED, error.title, error.reason)
        else -> HomeState(HomeMode.FAILED, "Slipstream failed", error.message)
    }

    private fun name(device: BluetoothDevice): String = try {
        device.name ?: device.address
    } catch (e: SecurityException) {
        device.address
    }

    private fun paused(context: Context, device: BluetoothDevice): String {
        val title = Devices.title(context, device.address, name(device))
        return if (Bluetooth.pausedOnAndroidAuto) "$title using Android Auto" else "Allowing Android Auto on $title"
    }

    private fun waiting(devices: List<String>): String = when (devices.size) {
        0 -> "No devices enabled"
        1 -> "Waiting for ${devices[0]}"
        else -> "Waiting for one of:\n" + devices.joinToString("\n")
    }

    fun enabledDevices(context: Context): List<String> = Devices.all(context).filter { it.enabled }.map { it.title }
}
