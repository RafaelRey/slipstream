package io.github.cfraz89.slipstream.launcher

import android.content.ComponentName
import android.content.Context
import java.util.concurrent.CopyOnWriteArraySet

/** Home's shortcuts in order, stored a slot each from the first. */
object ShortcutStore {

    private fun key(index: Int) = "shortcut_$index"

    /** Keeps the head unit and phone remote in sync. */
    val listeners: MutableSet<() -> Unit> = CopyOnWriteArraySet()

    private fun get(context: Context, index: Int): ComponentName? =
        Prefs.get(context).getString(key(index), null)
            ?.let { ComponentName.unflattenFromString(it) }

    /** Skips unset slots, and repeats of an app. */
    fun all(context: Context): List<ComponentName> =
        (0 until ShortcutGrid.MAX_SHORTCUTS).mapNotNull { get(context, it) }.distinct()

    fun setAll(context: Context, shortcuts: List<ComponentName>) {
        val edit = Prefs.get(context).edit()
        for (index in 0 until ShortcutGrid.MAX_SHORTCUTS) {
            val component = shortcuts.getOrNull(index)
            if (component != null) edit.putString(key(index), component.flattenToString()) else edit.remove(key(index))
        }
        edit.apply()
        listeners.forEach { it() }
    }
}
