package io.github.cfraz89.slipstream

import android.content.Context
import android.util.Log
import io.sentry.Attachment
import io.sentry.Breadcrumb
import io.sentry.Hint
import io.sentry.Sentry
import io.sentry.SentryLevel
import io.sentry.SentryLogLevel
import io.sentry.SentryOptions
import io.sentry.android.core.SentryAndroid
import io.sentry.protocol.Feedback
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.concurrent.Executors

/** Sentry crash reports and log uploads. Needs a DSN in res/values/sentry.xml. */
object Reports {
    private const val TAG = "slipstream"
    const val PREF = "crash_reports"
    /** Larger bundles go by email. */
    const val MAX_ATTACHMENT = 40L shl 20
    /** Log attached to each error: a few minutes' worth. */
    private const val LOG_TAIL = 256 shl 10
    private const val PANIC_FLUSH_MS = 2000L
    private const val MAX_CACHE_ITEMS = 1000
    /** Addresses and numbers, which differ between reports of one error. */
    private val VARIABLE = Regex("""\[[^\]]*]:\d+|\d+""")

    fun apply(context: Context) {
        val app = context.applicationContext
        if (!configured(app) || !Profiles.global(app).getBoolean(PREF, true)) {
            Sentry.close()
            return
        }
        SentryAndroid.init(app) { options ->
            options.dsn = app.getString(R.string.sentry_dsn)
            options.isSendDefaultPii = false
            options.maxBreadcrumbs = 200
            options.maxAttachmentSize = MAX_ATTACHMENT
            // A ride on the device's offline WiFi queues a log envelope every few seconds.
            options.maxCacheItems = MAX_CACHE_ITEMS
            options.logs.isEnabled = true
            options.beforeSend = SentryOptions.BeforeSendCallback { event, hint ->
                logTail(app)?.let { hint.addAttachment(Attachment(it, LogFiles.APP_LOG, "text/plain")) }
                event
            }
        }
    }

    /** Closing waits on the upload queue; one thread keeps quick toggles in order. */
    private val toggles = Executors.newSingleThreadExecutor()

    fun applyLater(context: Context) = toggles.execute { apply(context) }

    fun configured(context: Context) = context.getString(R.string.sentry_dsn).isNotEmpty()

    fun on() = Sentry.isEnabled()

    /** On every later event, and as `name.key` attributes on every later log line. */
    fun context(name: String, values: Map<String, Any?>) {
        if (!Sentry.isEnabled()) return
        val set = values.filterValues { it != null }
        Sentry.configureScope { scope ->
            scope.setContexts(name, set)
            set.forEach { (key, value) -> scope.setAttribute("$name.$key", value) }
        }
    }

    fun error(error: Throwable) {
        if (Sentry.isEnabled()) Sentry.captureException(error)
    }

    /** To the phone's log too. */
    fun log(message: String) {
        Log.i(TAG, message)
        if (Sentry.isEnabled()) Sentry.logger().log(SentryLogLevel.INFO, "[$TAG] $message")
    }

    /** Errors and panics also become events. */
    val CORE = Native.Reporter { priority, target, message ->
        if (!Sentry.isEnabled()) return@Reporter
        val level = when {
            priority >= 7 -> SentryLevel.FATAL
            priority == 6 -> SentryLevel.ERROR
            priority == 5 -> SentryLevel.WARNING
            else -> SentryLevel.INFO
        }
        Sentry.addBreadcrumb(
            Breadcrumb().apply {
                category = target
                this.message = message
                this.level = level
            },
        )
        val logLevel = when {
            priority >= 7 -> SentryLogLevel.FATAL
            priority == 6 -> SentryLogLevel.ERROR
            priority == 5 -> SentryLogLevel.WARN
            else -> SentryLogLevel.INFO
        }
        Sentry.logger().log(logLevel, "[$target] $message")
        if (priority >= 6) {
            Sentry.captureMessage(message, level) { scope ->
                scope.setTag("target", target)
                // Every core error shares this stack, so it alone would group them all as one issue.
                scope.fingerprint = listOf(target, message.replace(VARIABLE, "#"))
            }
        }
        // The process aborts next.
        if (priority >= 7) Sentry.flush(PANIC_FLUSH_MS)
    }

    /** As user feedback. Sentry titles the issue from the message's start. */
    fun sendLogs(bundle: File, title: String, description: String) {
        val message = listOf(title, description).filter { it.isNotEmpty() }.joinToString("\n\n")
        val feedback = Feedback(message.ifEmpty { "Logs sent" })
        Sentry.captureFeedback(
            feedback,
            Hint.withAttachment(Attachment(bundle.path, bundle.name, "application/zip")),
        )
    }

    private fun logTail(context: Context): ByteArray? {
        val dir = context.getExternalFilesDir(null) ?: return null
        return try {
            RandomAccessFile(File(dir, LogFiles.APP_LOG), "r").use { log ->
                val start = maxOf(0L, log.length() - LOG_TAIL)
                val tail = ByteArray((log.length() - start).toInt())
                log.seek(start)
                log.readFully(tail)
                tail
            }
        } catch (e: IOException) {
            Log.w(TAG, "No log for the report", e)
            null
        }
    }
}
