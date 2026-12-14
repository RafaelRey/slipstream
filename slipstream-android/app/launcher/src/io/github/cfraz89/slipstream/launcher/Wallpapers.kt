package io.github.cfraz89.slipstream.launcher

import android.app.WallpaperManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.net.Uri
import android.util.Log
import java.io.File
import kotlin.math.max

/** The phone's wallpaper or a photo. */
object Wallpapers {
    private const val TAG = "SlipstreamWallpaper"
    private const val KEY = "wallpaper"
    private const val PHOTO_FILE = "launcher_wallpaper"

    const val PHONE = "phone"
    const val PHOTO = "photo"

    /** Set by the app. Called off the main thread. */
    @JvmStatic
    var phoneFramed: ((Int, Int) -> Bitmap?)? = null

    /** Per profile; the photo is shared. */
    fun choice(context: Context): String = if (Prefs.string(context, KEY, PHONE) == PHOTO) PHOTO else PHONE

    /** Keyed by [stamp] and size. */
    private var cache: Pair<String, Drawable>? = null
    private var watching = false

    fun cached(key: String): Drawable? = cache?.takeIf { it.first == key }?.second

    fun keep(key: String, drawable: Drawable) {
        cache = key to drawable
    }

    /** Once per process; clears the cache when the phone's wallpaper changes. */
    fun watch(context: Context) {
        if (watching) return
        watching = true
        WallpaperManager.getInstance(context.applicationContext).addOnColorsChangedListener(
            { _, _ -> cache = null },
            android.os.Handler(android.os.Looper.getMainLooper()),
        )
    }

    /** Changes whenever [load]'s result would. */
    fun stamp(context: Context): String =
        "${choice(context)} ${File(context.filesDir, PHOTO_FILE).lastModified()}"

    fun choose(context: Context, value: String) {
        Prefs.profile(context).edit().putString(KEY, value).apply()
    }

    /** Copied: the picker's grant dies with the activity. Blocks. */
    fun savePhoto(context: Context, uri: Uri): Boolean = try {
        context.contentResolver.openInputStream(uri).use { input ->
            File(context.filesDir, PHOTO_FILE).outputStream().use { input!!.copyTo(it) }
        }
        choose(context, PHOTO)
        true
    } catch (e: Exception) {
        Log.w(TAG, "Couldn't keep the chosen photo", e)
        false
    }

    /** Blocks. */
    fun load(context: Context, width: Int, height: Int): Drawable {
        val manager = WallpaperManager.getInstance(context)
        val bitmap = when (choice(context)) {
            PHOTO -> decodeFor(File(context.filesDir, PHOTO_FILE), width, height)
            else -> phoneFramed?.invoke(width, height) ?: phoneCropped(manager)
        }
        return bitmap?.let { BitmapDrawable(context.resources, it) } ?: manager.builtInDrawable
    }

    /** Needs READ_MEDIA_IMAGES. */
    private fun phoneCropped(manager: WallpaperManager): Bitmap? = try {
        (manager.drawable as? BitmapDrawable)?.bitmap
    } catch (e: SecurityException) {
        null
    }

    private fun decodeFor(file: File, width: Int, height: Int): Bitmap? {
        if (!file.exists()) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= width && bounds.outHeight / (sample * 2) >= height) {
            sample *= 2
        }
        return BitmapFactory.decodeFile(
            file.path,
            BitmapFactory.Options().apply { inSampleSize = max(1, sample) },
        )
    }
}
