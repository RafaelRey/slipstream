package io.github.cfraz89.slipstream

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** Slipstream's own updates, from its GitHub releases. */
object Updates {
    private const val TAG = "slipstream"
    private const val REPO = "cfraz89/slipstream"
    private const val TAG_PREFIX = "slipstream-v"
    /** The rolling pre-release of main's latest build. */
    private const val DEV_TAG = "slipstream-dev"
    /** In release titles, "Slipstream <version> (build <n>)"; the build is the versionCode. */
    private val TITLE = Regex("""^Slipstream (\S+) \(build (\d+)\)$""")
    private const val CHECK_MS = 6 * 60 * 60 * 1000L
    private const val TIMEOUT_MS = 15_000
    private const val CHANNEL = "update_channel"

    enum class Channel(val label: String, val summary: String) {
        STABLE("Stable", "Tested releases"),
        BETA("Beta", "Early releases, may have rough edges"),
        DEV("Dev", "Every change as it lands, may be broken"),
    }

    class Release(val version: String, val build: Long, val apk: String)

    sealed interface Install {
        data object Idle : Install

        /** [progress] from 0 to 1; null when the size is unknown. */
        data class Downloading(val progress: Float?) : Install

        data object Installing : Install
    }

    var install by mutableStateOf<Install>(Install.Idle)
        private set

    val installing get() = install != Install.Idle

    @Volatile private var checkedAt = 0L
    @Volatile private var checkedFor: Channel? = null
    @Volatile private var newest: Release? = null

    fun channel(context: Context): Channel =
        Profiles.global(context).getString(CHANNEL, null)?.let { runCatching { Channel.valueOf(it) }.getOrNull() } ?: Channel.STABLE

    fun setChannel(context: Context, channel: Channel) {
        Profiles.global(context).edit().putString(CHANNEL, channel.name).apply()
        checkedAt = 0
    }

    fun installed(context: Context): String =
        context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()

    fun build(context: Context): Long = context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode

    /** The installed version, build and commit, for showing. */
    fun label(context: Context): String {
        val commit = context.getString(R.string.git_commit)
        return "v${installed(context)} · build ${build(context)}" + if (commit.isNotEmpty()) " · $commit" else ""
    }

    /** A newer Slipstream on the chosen channel, from the last check; checks in the background when that's stale. */
    fun available(context: Context): Release? {
        val now = System.currentTimeMillis()
        val channel = channel(context)
        if (now - checkedAt > CHECK_MS || channel != checkedFor) {
            checkedAt = now
            checkedFor = channel
            newest = null
            Thread({
                latest(channel)?.let { if (checkedFor == channel) newest = it }
            }, "slipstream-update-check").start()
        }
        val installed = build(context)
        return newest?.takeIf { it.build > installed }
    }

    /** Checks again on the next [available]. */
    fun recheck() {
        checkedAt = 0
    }

    @Synchronized
    fun install(context: Context, release: Release) {
        val app = context.applicationContext
        if (installing) return
        install = Install.Downloading(null)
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
                        if (total > 0) install = Install.Downloading(done.toFloat() / total)
                    }
                }
            }
        } finally {
            connection.disconnect()
        }
        install = Install.Installing
        return file
    }

    /** The newest release [channel] takes. */
    private fun latest(channel: Channel): Release? = try {
        val connection = URL("https://api.github.com/repos/$REPO/releases?per_page=30").openConnection() as HttpURLConnection
        connection.connectTimeout = TIMEOUT_MS
        connection.readTimeout = TIMEOUT_MS
        connection.setRequestProperty("Accept", "application/vnd.github+json")
        val json = try {
            JSONArray(connection.inputStream.bufferedReader().readText())
        } finally {
            connection.disconnect()
        }
        (0 until json.length()).map { json.getJSONObject(it) }
            .filter { !it.optBoolean("draft") }
            .mapNotNull { release ->
                val tag = release.getString("tag_name")
                val wanted = when (channel) {
                    Channel.STABLE -> !release.optBoolean("prerelease")
                    Channel.BETA -> tag != DEV_TAG
                    Channel.DEV -> true
                }
                if (!wanted || !(tag == DEV_TAG || tag.startsWith(TAG_PREFIX))) return@mapNotNull null
                // Releases from before build numbers have none to compare.
                val (version, build) = TITLE.find(release.optString("name"))?.destructured ?: return@mapNotNull null
                val assets = release.getJSONArray("assets")
                (0 until assets.length()).map { assets.getJSONObject(it) }
                    .firstOrNull { it.getString("name").endsWith(".apk") && "debug" !in it.getString("name") }
                    ?.let { Release(version, build.toLong(), it.getString("browser_download_url")) }
            }
            .maxByOrNull { it.build }
    } catch (e: IOException) {
        Log.w(TAG, "No release info", e)
        null
    } catch (e: org.json.JSONException) {
        Log.w(TAG, "Unreadable release info", e)
        null
    }

    private fun main(block: () -> Unit) = Handler(Looper.getMainLooper()).post(block)

    private fun failed(context: Context) {
        install = Install.Idle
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
                PackageInstaller.STATUS_SUCCESS -> install = Install.Idle
                else -> {
                    Log.w(TAG, "Install ended: $status ${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)}")
                    install = Install.Idle
                    if (status != PackageInstaller.STATUS_FAILURE_ABORTED) failed(context)
                }
            }
        }
    }
}
