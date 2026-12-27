package io.github.cfraz89.slipstream

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class RefreshedTest {
    private val loads = AtomicInteger()
    private val finished = AtomicInteger()

    /** Per load, numbered from 1 in the order they start, a permit to finish. */
    private val gates = ConcurrentHashMap<Int, Semaphore>()
    private val failure = IllegalStateException("no")

    private fun gate(n: Int) = gates.computeIfAbsent(n) { Semaphore(0) }

    private fun release(n: Int) = gate(n).release()

    /** Loads "key#n"; key "bad" throws. */
    private fun refreshed(staleMs: Long = 60_000) = Refreshed<String, String>("test", staleMs) { key ->
        val n = loads.incrementAndGet()
        try {
            assertTrue("load $n released", gate(n).tryAcquire(WAIT_MS, TimeUnit.MILLISECONDS))
            if (key == "bad") throw failure
            "$key#$n"
        } finally {
            finished.incrementAndGet()
        }
    }

    private fun await(what: String, check: () -> Boolean) {
        val end = System.currentTimeMillis() + WAIT_MS
        while (!check()) {
            assertTrue(what, System.currentTimeMillis() < end)
            Thread.sleep(POLL_MS)
        }
    }

    /** [key]'s value, once its load has started as load [n]. */
    private fun Refreshed<String, String>.start(key: String, n: Int): Loadable<String> =
        get(key).also { await("load $n started") { loads.get() == n } }

    private fun Refreshed<String, String>.awaitValue(key: String, value: Loadable<String>) =
        await("$key gives $value") { get(key) == value }

    /** [key]'s value once [finishedLoads] loads are done, checking every get on the way gives [key]'s own. */
    private fun Refreshed<String, String>.settle(key: String, finishedLoads: Int): Loadable<String> {
        await("$finishedLoads loads finished") {
            val value = get(key)
            assertTrue("$key gave $value", value.getOrNull()?.startsWith("$key#") ?: true)
            finished.get() == finishedLoads
        }
        return get(key)
    }

    @Test
    fun loadingUntilTheLoadFinishes() {
        val r = refreshed()
        assertEquals(Loadable.Loading, r.start("a", 1))
        release(1)
        r.awaitValue("a", Loadable.Loaded("a#1"))
    }

    @Test
    fun oneLoadAtATime() {
        val r = refreshed()
        r.start("a", 1)
        assertEquals(Loadable.Loading, r.get("a"))
        assertEquals(Loadable.Loading, r.get("a"))
        release(1)
        r.awaitValue("a", Loadable.Loaded("a#1"))
        assertEquals(1, loads.get())
    }

    @Test
    fun aFreshResultIsKept() {
        val r = refreshed()
        r.start("a", 1)
        release(1)
        r.awaitValue("a", Loadable.Loaded("a#1"))
        Thread.sleep(POLL_MS * 2)
        assertEquals(Loadable.Loaded("a#1"), r.get("a"))
        assertEquals(1, loads.get())
    }

    @Test
    fun aStaleResultReloadsWhileStillGiven() {
        val r = refreshed(staleMs = STALE_MS)
        r.start("a", 1)
        release(1)
        r.awaitValue("a", Loadable.Loaded("a#1"))
        Thread.sleep(STALE_MS * 2)
        assertEquals(Loadable.Loaded("a#1"), r.start("a", 2))
        assertEquals(Loadable.Loaded("a#1"), r.get("a"))
        release(2)
        r.awaitValue("a", Loadable.Loaded("a#2"))
    }

    @Test
    fun expireReloadsOnTheNextGet() {
        val r = refreshed()
        r.start("a", 1)
        release(1)
        r.awaitValue("a", Loadable.Loaded("a#1"))
        r.expire()
        assertEquals(Loadable.Loaded("a#1"), r.start("a", 2))
        release(2)
        r.awaitValue("a", Loadable.Loaded("a#2"))
    }

    @Test
    fun aNewKeyLoadsAtOnceAndALateOldLoadIsDropped() {
        val r = refreshed()
        r.start("a", 1)
        assertEquals(Loadable.Loading, r.start("b", 2))
        release(2)
        r.awaitValue("b", Loadable.Loaded("b#2"))
        release(1)
        assertEquals(Loadable.Loaded("b#2"), r.settle("b", finishedLoads = 2))
    }

    @Test
    fun aNewKeyIsUnaffectedWhicheverLoadFinishesFirst() {
        val r = refreshed()
        r.start("a", 1)
        r.start("b", 2)
        release(1)
        await("a's load finished") { finished.get() == 1 }
        assertEquals(Loadable.Loading, r.get("b"))
        release(2)
        r.settle("b", finishedLoads = 2)
        r.awaitValue("b", Loadable.Loaded("b#2"))
    }

    @Test
    fun goingBackToAKeyEndsWithItsLatestLoad() {
        val r = refreshed()
        r.start("a", 1)
        r.start("b", 2)
        assertEquals(Loadable.Loading, r.start("a", 3))
        release(2)
        release(3)
        r.awaitValue("a", Loadable.Loaded("a#3"))
        release(1)
        assertEquals(Loadable.Loaded("a#3"), r.settle("a", finishedLoads = 3))
    }

    @Test
    fun aThrowingLoadFails() {
        val r = refreshed()
        r.start("bad", 1)
        release(1)
        r.awaitValue("bad", Loadable.Failed(failure))
    }

    private companion object {
        const val WAIT_MS = 5_000L
        const val POLL_MS = 10L
        const val STALE_MS = 100L
    }
}
