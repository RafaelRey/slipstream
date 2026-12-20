package io.github.cfraz89.slipstream

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.util.Log
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** Slipstream's own updates, from its GitHub releases. */
object Updates {
    private const val TAG = "slipstream"
    private const val REPO = "cfraz89/slipstream"
    private const val TAG_PREFIX = "slipstream-v"
    private const val CHECK_MS = 6 * 60 * 60 * 1000L
    private const val TIMEOUT_MS = 15_000

    class Release(val version: String, val apk: String)

    @Volatile var installing = false
        private set

    /** Of the download, 0 to 1; null when unknown or installing. */
    @Volatile var progress: Float? = null
        private set

    @Volatile private var checkedAt = 0L
    @Volatile private var newest: Release? = null

    /** A newer Slipstream, from the last check; checks in the background when that's stale. */
    fun available(context: Context): Release? {
        val now = System.currentTimeMillis()
        if (now - checkedAt > CHECK_MS) {
            checkedAt = now
            Thread({
                latest()?.let { newest = it }
            }, "slipstream-update-check").start()
        }
        val installed = context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: return null
        return newest?.takeIf { newer(it.version.removePrefix(TAG_PREFIX), installed) }
    }

    fun install(context: Context, release: Release) {
        val app = context.applicationContext
        if (installing) return
        installing = true
        Thread({ installNow(app, release) }, "slipstream-install").start()
    }

    private fun installNow(context: Context, release: Release) {
        try {
            val apk = download(context, release.apk)
            // Through the shell server it needs no prompt, and reopens once replaced.
            if (Shell.install(apk, context.packageName)) return
            session(context, apk)
        } catch (e: IOException) {
            Log.w(TAG, "Couldn't install ${release.apk}", e)
            failed(context)
        }
    }

    private fun session(context: Context, apk: File) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setSize(apk.length())
        val id = installer.createSession(params)
        installer.openSession(id).use { session ->
            session.openWrite("apk", 0, apk.length()).use { out -> apk.inputStream().use { it.copyTo(out) } }
            val intent = Intent(context, InstallReceiver::class.java)
            val pending = PendingIntent.getBroadcast(context, id, intent, PendingIntent.FLAG_MUTABLE)
            session.commit(pending.intentSender)
        }
        apk.delete()
    }

    private fun download(context: Context, url: String): File {
        val file = File(context.cacheDir, "update.apk")
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = TIMEOUT_MS
        connection.readTimeout = TIMEOUT_MS
        try {
            if (connection.responseCode != 200) throw IOException("HTTP ${connection.responseCode}")
            val total = connection.contentLengthLong
            connection.inputStream.use { input ->
                file.outputStream().use { out ->
                    val buffer = ByteArray(64 * 1024)
                    var done = 0L
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        out.write(buffer, 0, read)
                        done += read
                        if (total > 0) progress = done.toFloat() / total
                    }
                }
            }
        } finally {
            connection.disconnect()
            progress = null
        }
        return file
    }

    private fun latest(): Release? = try {
        val connection = URL("https://api.github.com/repos/$REPO/releases/latest").openConnection() as HttpURLConnection
        connection.connectTimeout = TIMEOUT_MS
        connection.readTimeout = TIMEOUT_MS
        connection.setRequestProperty("Accept", "application/vnd.github+json")
        val json = try {
            JSONObject(connection.inputStream.bufferedReader().readText())
        } finally {
            connection.disconnect()
        }
        val assets = json.getJSONArray("assets")
        val apks = (0 until assets.length()).map { assets.getJSONObject(it) }
            .filter { it.getString("name").endsWith(".apk") && "debug" !in it.getString("name") }
        apks.firstOrNull()?.let { Release(json.getString("tag_name"), it.getString("browser_download_url")) }
    } catch (e: IOException) {
        Log.w(TAG, "No release info", e)
        null
    } catch (e: org.json.JSONException) {
        Log.w(TAG, "Unreadable release info", e)
        null
    }

    /** Dotted versions; a "-suffix" ranks below its release. */
    fun newer(candidate: String, installed: String): Boolean {
        fun parts(v: String) = v.substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 }
        val a = parts(candidate)
        val b = parts(installed)
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }
            val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return '-' in installed && '-' !in candidate
    }

    private fun main(block: () -> Unit) = Handler(Looper.getMainLooper()).post(block)

    private fun failed(context: Context) {
        installing = false
        main { Variant.onFailure(context, "Couldn't install the update") }
    }

    /** The installer's progress: the confirmation to show, then the outcome. */
    class InstallReceiver : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
                PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                    @Suppress("DEPRECATION")
                    val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                    context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
                PackageInstaller.STATUS_SUCCESS -> installing = false
                else -> {
                    Log.w(TAG, "Install ended: $status ${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)}")
                    installing = false
                    if (status != PackageInstaller.STATUS_FAILURE_ABORTED) failed(context)
                }
            }
        }
    }
}
