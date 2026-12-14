package io.github.cfraz89.slipstream

import android.content.AttributionSource
import android.content.Context
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.IBinder
import android.os.Looper
import android.os.Process
import android.util.Log
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.Executors

/**
 * Slipstream's privileged half: run by app_process as shell, started over the phone's own adbd
 * ([ServerStarter]), until the phone restarts. Hands [DisplayService] to the app's [ServerProvider]
 * when it starts and whenever the app knocks on [PORT]; a knock after an update restarts it from
 * the new APK.
 */
object ShellServer {
    private const val TAG = "slipstream"
    const val PORT = 47231
    const val AUTHORITY = "io.github.cfraz89.slipstream.server"
    const val METHOD = "binder"
    const val EXTRA_BINDER = "binder"
    const val EXTRA_TOKEN = "token"
    const val EXTRA_REFUSED = "refused"
    const val SHELL_UID = 2000

    /** Explicit, so the shell's check and the app agree on it. */
    val LOOPBACK: InetAddress = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))

    /**
     * For adb's shell: detached, so it outlives the adb connection. adbd kills the shell's process
     * group as soon as it exits, so the shell stays until the server listens, up to 5 s. [token] is
     * the starting install's, which a later install refuses.
     */
    fun command(apk: String, token: String?) =
        "CLASSPATH='$apk' setsid /system/bin/app_process /system/bin --nice-name=slipstream-server " +
            "${ShellServer::class.java.name} '$apk' ${token?.let { "'$it'" } ?: ""} </dev/null >/dev/null 2>&1 & " +
            "i=0; while [ \$i -lt 50 ] && ! nc -z 127.0.0.1 $PORT 2>/dev/null; do sleep 0.1; i=\$((i+1)); done"

    @JvmStatic
    fun main(args: Array<String>) {
        val apk = args[0]
        val token = args.getOrNull(1)
        // Also keeps to one server: a second can't bind.
        val socket = try {
            ServerSocket(PORT, 4, LOOPBACK)
        } catch (e: IOException) {
            Log.i(TAG, "A server is running already")
            return
        }
        Looper.prepareMainLooper()
        val context = context()
        val service = DisplayService(context)
        val deliveries = Executors.newSingleThreadExecutor()
        val deliver = Runnable { deliver(context, apk, token, service, socket) }
        deliveries.execute(deliver)
        Thread({
            while (true) {
                try {
                    socket.accept().close()
                    deliveries.execute(deliver)
                } catch (e: IOException) {
                    break
                }
            }
        }, "slipstream-server").start()
        Log.i(TAG, "Server up from $apk")
        Looper.loop()
    }

    private fun context(): Context {
        val activityThread = Class.forName("android.app.ActivityThread")
        val thread = activityThread.getMethod("systemMain").invoke(null)
        val system = activityThread.getMethod("getSystemContext").invoke(thread) as Context
        return system.createPackageContext(
            Variant.APP_ID, Context.CONTEXT_INCLUDE_CODE or Context.CONTEXT_IGNORE_SECURITY,
        )
    }

    private fun deliver(context: Context, apk: String, token: String?, service: DisplayService, socket: ServerSocket) {
        val current = try {
            context.packageManager.getApplicationInfo(Variant.APP_ID, 0).sourceDir
        } catch (e: PackageManager.NameNotFoundException) {
            Log.i(TAG, "Slipstream is gone; server exiting")
            service.destroy()
            return
        }
        if (current != apk) {
            Log.i(TAG, "Slipstream updated; server restarting from $current")
            socket.close()
            Runtime.getRuntime().exec(arrayOf("sh", "-c", command(current, token)))
            service.destroy()
            return
        }
        try {
            if (send(service.asBinder(), token)?.getBoolean(EXTRA_REFUSED) == true) {
                Log.i(TAG, "Slipstream was reinstalled since this server started; exiting")
                socket.close()
                service.destroy()
            }
        } catch (e: ReflectiveOperationException) {
            Log.w(TAG, "Couldn't hand Slipstream the server", e)
        } catch (e: RuntimeException) {
            Log.w(TAG, "Couldn't hand Slipstream the server", e)
        }
    }

    /** Through the provider, which also starts Slipstream's process where it isn't running. */
    private fun send(binder: IBinder, token: String?): Bundle? {
        val am = Class.forName("android.app.ActivityManager").getMethod("getService").invoke(null)!!
        val amClass = Class.forName("android.app.IActivityManager")
        val holder = amClass.getMethod(
            "getContentProviderExternal",
            String::class.java, Int::class.javaPrimitiveType, IBinder::class.java, String::class.java,
        ).invoke(am, AUTHORITY, 0, null, AUTHORITY) ?: throw IllegalStateException("No provider")
        return try {
            val provider = holder.javaClass.getField("provider").get(holder)
            val attribution = AttributionSource.Builder(Process.myUid()).setPackageName("com.android.shell").build()
            val extras = Bundle().apply {
                putBinder(EXTRA_BINDER, binder)
                putString(EXTRA_TOKEN, token)
            }
            Class.forName("android.content.IContentProvider").getMethod(
                "call",
                AttributionSource::class.java, String::class.java, String::class.java, String::class.java,
                Bundle::class.java,
            ).invoke(provider, attribution, AUTHORITY, METHOD, null, extras) as Bundle?
        } finally {
            amClass.getMethod(
                "removeContentProviderExternalAsUser",
                String::class.java, IBinder::class.java, Int::class.javaPrimitiveType,
            ).invoke(am, AUTHORITY, null, 0)
        }
    }
}
