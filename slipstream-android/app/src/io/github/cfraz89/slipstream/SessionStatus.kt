package io.github.cfraz89.slipstream

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** The service's headline; [retryable] offers a retry. */
data class Status(val text: String, val retryable: Boolean = false)

/** The one copy of [Status], which the notification, phone screen and tile follow. */
object SessionStatus {
    var current by shared { mutableStateOf(Status(SlipstreamService.WAITING)) }
}
