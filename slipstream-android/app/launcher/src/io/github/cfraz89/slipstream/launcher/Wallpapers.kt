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

/** The phone's wallpaper or one of the images imported into the app. */
object Wallpapers {
    private const val TAG = "SlipstreamWallpaper"
    private const val KEY = "wallpaper"
    private const val DIR = "wallpapers"
    /** 0.9's single photo, which becomes the [LEGACY] image. */
    private const val LEGACY_FILE = "launcher_wallpaper"
    private const val LEGACY = "photo"

    const val PHONE = "phone"

    /** Set by the app. Called off the main thread. */
    @JvmStatic
    var phoneFramed: ((Int, Int) -> Bitmap?)? = null

    private fun dir(context: Context): File {
        val dir = File(context.filesDir, DIR)
        if (!dir.exists()) {
            dir.mkdirs()
            File(context.filesDir, LEGACY_FILE).takeIf { it.exists() }?.renameTo(File(dir, LEGACY))
        }
        return dir
    }

    private fun file(context: Context, id: String) = File(dir(context), id)

    /** Imported images, newest first; shared by every profile. */
    fun imported(context: Context): List<String> =
        dir(context).listFiles().orEmpty().sortedByDescending { it.lastModified() }.map { it.name }

    /** Per profile: [PHONE] or an imported image. */
    fun choice(context: Context): String =
        Prefs.string(context, KEY, PHONE).takeIf { it == PHONE || file(context, it).exists() } ?: PHONE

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
    fun stamp(context: Context): String = choice(context).let { "$it ${file(context, it).lastModified()}" }

    /** Told on a change of choice or a deletion, on the caller's thread. */
    val listeners: MutableSet<() -> Unit> = java.util.concurrent.CopyOnWriteArraySet()

    fun choose(context: Context, value: String) {
        Prefs.profile(context).edit().putString(KEY, value).apply()
        listeners.forEach { it() }
    }

    /** Copied, as the picker's grant dies with the activity; null on failure. Blocks. */
    fun import(context: Context, uri: Uri): String? = try {
        val id = System.currentTimeMillis().toString()
        context.contentResolver.openInputStream(uri).use { input ->
            file(context, id).outputStream().use { input!!.copyTo(it) }
        }
        id
    } catch (e: Exception) {
        Log.w(TAG, "Couldn't import $uri", e)
        null
    }

    /** Profiles using it fall back to [PHONE]. */
    fun delete(context: Context, id: String) {
        file(context, id).delete()
        listeners.forEach { it() }
    }

    /** [id] as [choice] gives it, at least [width] by [height] where it's big enough. Blocks. */
    fun bitmap(context: Context, id: String, width: Int, height: Int): Bitmap? =
        if (id == PHONE) {
            phoneFramed?.invoke(width, height) ?: phoneCropped(WallpaperManager.getInstance(context))
        } else {
            decodeFor(file(context, id), width, height)
        }

    /** Blocks. */
    fun load(context: Context, width: Int, height: Int): Drawable =
        bitmap(context, choice(context), width, height)?.let { BitmapDrawable(context.resources, it) }
            ?: WallpaperManager.getInstance(context).builtInDrawable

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
