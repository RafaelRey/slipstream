package io.github.cfraz89.slipstream

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.ParcelFileDescriptor
import android.util.Log
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Zips the app log, the system log, device info and settings for a report. */
object LogBundle {
    private const val TAG = "slipstream"
    const val REPORT_EMAIL = "cfraz89@gmail.com"
    /** Indexed by [Shell.systemLog] part. */
    private val SYSTEM_LOG_PARTS = listOf("", ".1", ".2", ".3")

    fun dir(context: Context) = File(context.cacheDir, "logs")

    /** Sends through [Reports] and returns null, else returns a share intent. Blocks. */
    fun send(context: Context, title: String, description: String, email: Boolean, video: Boolean): Intent? {
        val out = build(context, video)
        if (!email && Reports.on() && out.length() <= Reports.MAX_ATTACHMENT) {
            Reports.sendLogs(out, title, description)
            return null
        }
        val send = Intent(Intent.ACTION_SEND)
            .setType("application/zip")
            .putExtra(Intent.EXTRA_STREAM, LogsProvider.uriFor(out))
            .putExtra(Intent.EXTRA_EMAIL, arrayOf(REPORT_EMAIL))
            .putExtra(Intent.EXTRA_SUBJECT, if (title.isEmpty()) "Slipstream issue report" else "Slipstream issue: $title")
            .putExtra(Intent.EXTRA_TEXT, "What happened, and roughly when:\n\n$description")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        return Intent.createChooser(send, "Send report")
    }

    private fun build(context: Context, video: Boolean): File {
        val dir = dir(context)
        dir.mkdirs()
        // Bundles are tens of MB; keep one.
        dir.listFiles()?.forEach { it.delete() }
        val external = context.getExternalFilesDir(null)
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(Date())
        val out = File(dir, "slipstream-logs-$stamp.zip")
        ZipOutputStream(FileOutputStream(out)).use { zip ->
            add(zip, "info.txt", info(context).toByteArray())
            external?.listFiles { _, name -> name.startsWith(LogFiles.APP_LOG) }?.forEach { file ->
                file.inputStream().use { addLog(zip, file.name, it) }
            }
            if (video) {
                external?.listFiles { _, name -> name.startsWith(ScreenStream.SAMPLE_PREFIX) }?.forEach { file ->
                    add(zip, "streams/${file.name}", file.readBytes())
                }
            }
            // Streamed from the shell server: a shell copy makes MediaProvider abort.
            SYSTEM_LOG_PARTS.forEachIndexed { part, suffix ->
                Shell.systemLog(part)?.let { log ->
                    ParcelFileDescriptor.AutoCloseInputStream(log).use {
                        addLog(zip, "slipstream-system.log$suffix", it)
                    }
                }
            }
        }
        Log.i(TAG, "Log bundle of ${out.length()} bytes")
        return out
    }

    private fun addLog(zip: ZipOutputStream, name: String, log: InputStream) {
        zip.putNextEntry(ZipEntry(name))
        // Closing it would close the zip.
        val out = zip.writer()
        log.bufferedReader().lineSequence().filterNot(::secret).forEach {
            out.write(it)
            out.write('\n'.code)
        }
        out.flush()
        zip.closeEntry()
    }

    /** May contain the WiFi password. */
    private fun secret(line: String) = "passphrase=" in line || "connect-network" in line

    private fun add(zip: ZipOutputStream, name: String, bytes: ByteArray) {
        zip.putNextEntry(ZipEntry(name))
        zip.write(bytes)
        zip.closeEntry()
    }

    private fun info(context: Context) = buildString {
        try {
            append("Slipstream ").append(Updates.label(context)).append('\n')
        } catch (ignored: Exception) {
        }
        append(Build.MANUFACTURER).append(' ').append(Build.MODEL)
            .append(", Android ").append(Build.VERSION.RELEASE)
            .append(" (").append(Build.DISPLAY).append(")\n")
            .append("Shell server: ").append(if (Shell.available()) "yes" else "no")
            .append(", paired: ").append(ServerStarter.paired(context)).append('\n')
            .append("Android Auto: ").append(BlockAndroidAutoSwitch.describe(context)).append("\n\n")
            .append("Settings:\n")
        for ((key, value) in Profiles.global(context).all) {
            append("  ").append(key).append(" = ").append(value).append('\n')
        }
        append("Profile ").append(Profiles.current(context).name).append(":\n")
        for ((key, value) in Profiles.prefs(context).all) {
            append("  ").append(key).append(" = ").append(value).append('\n')
        }
    }
}
