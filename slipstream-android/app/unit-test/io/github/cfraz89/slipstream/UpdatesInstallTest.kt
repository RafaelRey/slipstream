package io.github.cfraz89.slipstream

import android.app.Application
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Looper
import com.sun.net.httpserver.HttpServer
import io.github.cfraz89.slipstream.Updates.Install
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.net.InetSocketAddress
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** An update's install, from a local server standing in for the release. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class UpdatesInstallTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private lateinit var server: HttpServer
    private val apk = ByteArray(300_000) { it.toByte() }
    private val requests = Collections.synchronizedList(mutableListOf<String>())
    /** Holds the download until released. */
    private val release = CountDownLatch(1)
    private val states = Collections.synchronizedList(mutableListOf<Install>())

    @Before
    fun serve() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            requests += exchange.requestURI.path
            release.await(10, TimeUnit.SECONDS)
            if (exchange.requestURI.path == "/missing.apk") {
                exchange.sendResponseHeaders(404, -1)
            } else {
                exchange.sendResponseHeaders(200, apk.size.toLong())
                // Paced, so progress shows between chunks.
                exchange.responseBody.use { out ->
                    apk.asList().chunked(64 * 1024).forEach {
                        out.write(it.toByteArray())
                        out.flush()
                        Thread.sleep(50)
                    }
                }
            }
            exchange.close()
        }
        server.start()
        assertEquals(Install.Idle, Updates.install)
    }

    @After
    fun stop() {
        release.countDown()
        until { Updates.install == Install.Idle || Updates.install == Install.Installing }
        server.stop(0)
        InstallOutcome.send(PackageInstaller.STATUS_FAILURE_ABORTED)
    }

    private fun url(path: String) = "http://127.0.0.1:${server.address.port}$path"

    private fun until(timeoutMs: Long = 10_000, check: () -> Boolean) {
        val end = System.currentTimeMillis() + timeoutMs
        while (!check()) {
            val now = Updates.install
            if (states.lastOrNull() != now) states += now
            shadowOf(Looper.getMainLooper()).idle()
            if (System.currentTimeMillis() > end) throw AssertionError("Timed out; states $states")
            Thread.sleep(5)
        }
    }

    private object InstallOutcome {
        fun send(status: Int) {
            Updates.InstallReceiver().onReceive(
                RuntimeEnvironment.getApplication(), Intent().putExtra(PackageInstaller.EXTRA_STATUS, status),
            )
        }
    }

    @Test
    fun installStartsDownloading() {
        Updates.install(context, Updates.Release("1.0", 1, url("/update.apk")))
        assertEquals(Install.Downloading(null), Updates.install)
        assertTrue(Updates.installing)
    }

    @Test
    fun installWhileInstallingIsIgnored() {
        Updates.install(context, Updates.Release("1.0", 1, url("/update.apk")))
        Updates.install(context, Updates.Release("2.0", 2, url("/other.apk")))
        release.countDown()
        until { Updates.install == Install.Installing }
        assertEquals(listOf("/update.apk"), requests.toList())
    }

    @Test
    fun downloadProgressesThenInstalls() {
        Updates.install(context, Updates.Release("1.0", 1, url("/update.apk")))
        release.countDown()
        until { Updates.install == Install.Installing }
        val progress = states.filterIsInstance<Install.Downloading>().mapNotNull { it.progress }
        assertTrue("no progress in $states", progress.isNotEmpty())
        assertEquals(progress.sorted(), progress)
        assertTrue("progress $progress", progress.all { it > 0f && it <= 1f })
    }

    @Test
    fun aFailedDownloadReturnsToIdle() {
        Updates.install(context, Updates.Release("1.0", 1, url("/missing.apk")))
        release.countDown()
        until { Updates.install == Install.Idle }
    }

    @Test
    fun theInstallersOutcomeReturnsToIdle() {
        for (status in listOf(
            PackageInstaller.STATUS_SUCCESS, PackageInstaller.STATUS_FAILURE, PackageInstaller.STATUS_FAILURE_ABORTED,
        )) {
            Updates.install(context, Updates.Release("1.0", 1, url("/update.apk")))
            release.countDown()
            until { Updates.install == Install.Installing }
            InstallOutcome.send(status)
            assertEquals("after $status", Install.Idle, Updates.install)
        }
    }
}
