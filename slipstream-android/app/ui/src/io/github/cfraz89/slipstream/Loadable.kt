package io.github.cfraz89.slipstream

/** A value that's still being found, has been, or couldn't be. */
sealed interface Loadable<out T> {
    data object Loading : Loadable<Nothing>

    data class Loaded<out T>(val value: T) : Loadable<T>

    data class Failed(val error: Throwable) : Loadable<Nothing>

    fun getOrNull(): T? = (this as? Loaded)?.value

    fun <R> map(f: (T) -> R): Loadable<R> = flatMap { Loaded(f(it)) }

    fun <R> flatMap(f: (T) -> Loadable<R>): Loadable<R> = when (this) {
        Loading -> Loading
        is Loaded -> f(value)
        is Failed -> this
    }

    companion object {
        /** [load]'s result, or its exception as [Failed]. */
        @Suppress("TooGenericExceptionCaught")
        inline fun <T> of(load: () -> T): Loadable<T> = try {
            Loaded(load())
        } catch (e: Exception) {
            Failed(e)
        }
    }
}

/** [next], or this while [next] is still loading. */
fun <T> Loadable<T>.updatedBy(next: Loadable<T>): Loadable<T> = if (next is Loadable.Loading) this else next

/**
 * The last asked-for [K]'s value, loaded on its own thread, one load at a time, and again once
 * older than [staleMs]. Reads never block. Only the latest load's result is kept.
 */
class Refreshed<K, T>(private val name: String, private val staleMs: Long, private val load: (K) -> T) {
    /** [running]: the id of the load whose result this entry takes, if one is under way. */
    private data class Entry<K, T>(val key: K, val value: Loadable<T>, val at: Long, val running: Long?)

    private var entry: Entry<K, T>? = null
    private var loads = 0L

    fun get(key: K): Loadable<T> {
        val (last, started) = synchronized(this) {
            val last = entry?.takeIf { it.key == key } ?: Entry<K, T>(key, Loadable.Loading, 0L, null)
            val stale = last.value is Loadable.Loading || System.currentTimeMillis() - last.at > staleMs
            val started = if (stale && last.running == null) ++loads else null
            entry = if (started != null) last.copy(running = started) else last
            last to started
        }
        if (started != null) {
            Thread({
                val value = Loadable.of { load(key) }
                synchronized(this) {
                    if (entry?.running == started) entry = Entry(key, value, System.currentTimeMillis(), null)
                }
            }, name).start()
        }
        return last.value
    }

    /** The next [get] loads again, keeping the last result until then. */
    fun expire() = synchronized(this) {
        entry = entry?.copy(at = 0L)
    }
}
