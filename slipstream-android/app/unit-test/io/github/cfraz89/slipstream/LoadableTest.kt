package io.github.cfraz89.slipstream

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LoadableTest {
    private val failure = IllegalStateException("no")
    private val failed: Loadable<Int> = Loadable.Failed(failure)

    @Test
    fun mapChangesOnlyALoadedValue() {
        assertEquals(Loadable.Loaded(2), Loadable.Loaded(1).map { it + 1 })
        assertEquals(Loadable.Loading, (Loadable.Loading as Loadable<Int>).map { it + 1 })
        assertEquals(failed, failed.map { it + 1 })
    }

    @Test
    fun flatMapCanItselfBeLoadingOrFail() {
        assertEquals(Loadable.Loading, Loadable.Loaded(1).flatMap { Loadable.Loading })
        assertEquals(failed, Loadable.Loaded(1).flatMap { failed })
        assertEquals(Loadable.Loaded("1"), Loadable.Loaded(1).flatMap { Loadable.Loaded("$it") })
        assertEquals(failed, failed.flatMap { Loadable.Loaded("$it") })
    }

    @Test
    fun getOrNullIsTheValueOnlyWhenLoaded() {
        assertEquals(1, Loadable.Loaded(1).getOrNull())
        assertNull(Loadable.Loaded<Int?>(null).getOrNull())
        assertNull(Loadable.Loading.getOrNull())
        assertNull(failed.getOrNull())
    }

    @Test
    fun ofCatchesTheLoadsException() {
        assertEquals(Loadable.Loaded(1), Loadable.of { 1 })
        assertEquals(Loadable.Failed(failure), Loadable.of { throw failure })
    }

    @Test
    fun updatedByKeepsTheOldValueWhileTheNextLoads() {
        assertEquals(Loadable.Loaded(1), Loadable.Loaded(1).updatedBy(Loadable.Loading))
        assertEquals(Loadable.Loaded(2), Loadable.Loaded(1).updatedBy(Loadable.Loaded(2)))
        assertEquals(failed, Loadable.Loaded(1).updatedBy(failed))
        assertEquals(Loadable.Loading, (Loadable.Loading as Loadable<Int>).updatedBy(Loadable.Loading))
    }
}
