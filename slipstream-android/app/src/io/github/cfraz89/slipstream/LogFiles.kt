package io.github.cfraz89.slipstream

import android.content.Context
import android.util.Log
import java.io.File
import java.io.IOException

/** The logs [Logging] sets: the app's, in Android/data/.../files, and the shell server's system log. */
object LogFiles {
    private const val TAG = "slipstream"
    const val APP_LOG = "slipstream.log"
    private var logcat: Process? = null

    private fun dir(context: Context) = context.getExternalFilesDir(null)

    /** Restarts the app log with the current settings, if they keep one. */
    @Synchronized
    fun start(context: Context) {
        stop()
        if (!Logging.on(context)) return
        val dir = dir(context) ?: return
        try {
            logcat = ProcessBuilder(
                "logcat", "-v", "time", "-T", "1", "-f", File(dir, APP_LOG).path,
                "-r", Logging.appFileKb(context).toString(), "-n", (Logging.APP_FILES - 1).toString(), "*:I",
            ).start()
        } catch (e: IOException) {
            Log.w(TAG, "No log file", e)
        }
    }

    @Synchronized
    fun stop() {
        logcat?.destroy()
        logcat = null
    }

    /** Both logs, after a settings change. Blocks on the shell server. */
    fun apply(context: Context) {
        start(context)
        applySystem(context)
    }

    /** Blocks on the shell server. */
    fun applySystem(context: Context) {
        Shell.setSystemLog(Logging.on(context), Logging.systemFileKb(context))
    }

    /** Logs, stream samples and report bundles. Blocks on the shell server. */
    @Synchronized
    fun clear(context: Context) {
        stop()
        files(context).forEach { it.delete() }
        LogBundle.dir(context).listFiles()?.forEach { it.delete() }
        Shell.clearSystemLog()
        start(context)
    }

    /** Bytes kept, the system log's included. Blocks on the shell server. */
    fun size(context: Context): Long =
        files(context).sumOf { it.length() } + Shell.systemLogSize()

    private fun files(context: Context): List<File> =
        dir(context)?.listFiles { _, name -> name.startsWith(APP_LOG) || name.startsWith(ScreenStream.SAMPLE_PREFIX) }
            ?.toList().orEmpty()
}
