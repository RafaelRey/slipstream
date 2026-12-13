package io.github.cfraz89.slipstream

import android.content.Context

/** Tiles the phone remote can show. */
enum class RemoteControl(private val legacyPrefs: List<String>, val title: String, val icon: Int, private val byDefault: Boolean) {
    /** Slipstream mode only; always a row of its own. */
    APPS(listOf("remote_apps"), "Apps", R.drawable.ic_sl_apps, true),
    /** D-pads and buttons; see [RemoteLayout]. */
    REMOTE(listOf("remote_dpad", "remote_buttons_shown"), "Remote", R.drawable.ic_sl_remote, false),
    MEDIA(listOf("remote_media"), "Media buttons", R.drawable.ic_sl_music, false),
    NAV(listOf("remote_nav"), "System navigation", R.drawable.ic_sl_home, true),
    /** Ends the session and disables the head unit. */
    DISCONNECT(emptyList(), "Disconnect", R.drawable.ic_sl_power, false);

    fun shown(context: Context) = rows(context).any { this in it }

    companion object {
        private const val ROWS = "remote_rows"
        /** Tiles merged into [REMOTE]. */
        private val MERGED = setOf("DPAD", "BUTTONS")

        /** Top to bottom, each row's tiles sharing its width left to right; tiles in none are hidden. */
        fun rows(context: Context): List<List<RemoteControl>> {
            val prefs = Variant.prefs(context)
            val saved = prefs.getString(ROWS, null)
                ?: return entries.filter { c -> c.legacyPrefs.any { prefs.getBoolean(it, c.byDefault) } }.map { listOf(it) }
            val seen = mutableSetOf<RemoteControl>()
            return saved.split(';').map { row ->
                row.split(',').mapNotNull { name ->
                    (if (name in MERGED) REMOTE else entries.firstOrNull { it.name == name })?.takeIf(seen::add)
                }
            }.filter { it.isNotEmpty() }
        }

        fun setRows(context: Context, rows: List<List<RemoteControl>>) {
            Variant.prefs(context).edit()
                .putString(ROWS, rows.filter { it.isNotEmpty() }.joinToString(";") { row -> row.joinToString(",") { it.name } })
                .apply()
        }
    }
}
