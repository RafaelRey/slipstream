package io.github.cfraz89.slipstream

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.IBinder
import android.util.Log
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Where [ShellServer] hands over its binder; only shell may. */
class ServerProvider : ContentProvider() {
    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        if (method != ShellServer.METHOD || Binder.getCallingUid() != ShellServer.SHELL_UID) return null
        // A server with no token predates them, and is kept.
        val token = extras?.getString(ShellServer.EXTRA_TOKEN)
        if (token != null && token != Server.token(context!!)) {
            Log.i("slipstream", "Refused a server from an earlier install")
            return Bundle().apply { putBoolean(ShellServer.EXTRA_REFUSED, true) }
        }
        extras?.getBinder(ShellServer.EXTRA_BINDER)?.let(Server::received)
        return Bundle()
    }

    override fun onCreate() = true
    override fun query(uri: Uri, p: Array<String>?, s: String?, a: Array<String>?, o: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, s: String?, a: Array<String>?) = 0
    override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<String>?) = 0
}

/** The app's end of [ShellServer]. */
object Server {
    private const val TAG = "slipstream"
    private const val KNOCK_MS = 500
    private const val WAIT_S = 3L
    private const val ASK_EVERY_MS = 5_000L

    @Volatile private var service: IDisplayService? = null
    @Volatile private var arrived = CountDownLatch(1)
    @Volatile private var askedAt = 0L

    private val tokenLock = Any()

    /**
     * This install's, lost with its data, so a server an earlier one started is refused. Own lock,
     * since the handover calls this while [get] holds Server's.
     */
    fun token(context: Context): String = synchronized(tokenLock) {
        val prefs = context.getSharedPreferences("server", 0)
        prefs.getString("token", null)
            ?: UUID.randomUUID().toString().also { prefs.edit().putString("token", it).commit() }
    }

    /** Off the binder thread, for each server that arrives. */
    var onConnected: (() -> Unit)? = null

    fun received(binder: IBinder) {
        service = IDisplayService.Stub.asInterface(binder)
        Log.i(TAG, "Server connected")
        arrived.countDown()
        onConnected?.let { Thread(it, "slipstream-server-connected").start() }
    }

    /** Without blocking; asks for it in the background where there's none. */
    fun current(): IDisplayService? {
        service?.takeIf { it.asBinder().isBinderAlive }?.let { return it }
        val now = System.currentTimeMillis()
        if (now - askedAt > ASK_EVERY_MS) {
            askedAt = now
            Thread({ knock() }, "slipstream-knock").start()
        }
        return null
    }

    /** Blocks a few seconds at most; null where no server is running. */
    @Synchronized
    fun get(): IDisplayService? {
        service?.takeIf { it.asBinder().isBinderAlive }?.let { return it }
        service = null
        arrived = CountDownLatch(1)
        if (!knock()) return null
        arrived.await(WAIT_S, TimeUnit.SECONDS)
        return service
    }

    /** True where a server answered. */
    private fun knock(): Boolean = try {
        Socket().use { it.connect(InetSocketAddress(ShellServer.LOOPBACK, ShellServer.PORT), KNOCK_MS) }
        true
    } catch (e: IOException) {
        false
    }
}
