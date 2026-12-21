package io.github.cfraz89.slipstream

import java.util.concurrent.atomic.AtomicBoolean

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
 * A value for [K] loaded on its own thread, one load at a time, and again once older than
 * [staleMs]. Reads never block: they give the last result for that key.
 */
class Refreshed<K, T>(private val name: String, private val staleMs: Long, private val load: (K) -> T) {
    private class Entry<K, T>(val key: K, val value: Loadable<T>, val at: Long)

    @Volatile private var entry: Entry<K, T>? = null
    private val loading = AtomicBoolean()

    fun get(key: K): Loadable<T> {
        val last = entry?.takeIf { it.key == key }
        // Asked for while another key loads, it's loaded once that's done.
        if (last == null) entry = Entry(key, Loadable.Loading, 0L)
        val stale = last == null || last.value is Loadable.Loading || System.currentTimeMillis() - last.at > staleMs
        if (stale) start(key)
        return last?.value ?: Loadable.Loading
    }

    private fun start(key: K) {
        if (!loading.compareAndSet(false, true)) return
        Thread({
            try {
                val value = Loadable.of { load(key) }
                if (entry?.key == key) entry = Entry(key, value, System.currentTimeMillis())
            } finally {
                loading.set(false)
            }
            entry?.takeIf { it.key != key && it.value is Loadable.Loading }?.let { start(it.key) }
        }, name).start()
    }

    /** The next [get] loads again, keeping the last result until then. */
    fun expire() {
        entry = entry?.let { Entry(it.key, it.value, 0L) }
    }
}
