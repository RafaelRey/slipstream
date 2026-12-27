package io.github.cfraz89.slipstream

import android.app.Application
import android.content.ComponentName
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class TaskbarTest {
    private val maps = ComponentName("com.example.maps", "com.example.maps.Main")
    private val music = ComponentName("com.example.music", "com.example.music.Main")
    private val pinned = listOf(maps, music)

    private fun arrange(recent: List<String>, shown: List<String> = emptyList(), capacity: Int = 8) =
        Taskbar.arrange(shown, pinned, recent, capacity)

    @Test
    fun favouritesComeFirstInSlotOrder() {
        assertEquals(listOf(maps.flattenToString(), music.flattenToString()), arrange(emptyList()))
    }

    @Test
    fun openAppsFollowAsPackages() {
        assertEquals(pinned.map { it.flattenToString() } + "com.example.dash", arrange(listOf("com.example.dash")))
    }

    @Test
    fun anOpenFavouriteIsNotListedTwice() {
        assertEquals(pinned.map { it.flattenToString() } + "com.example.dash", arrange(listOf(maps.packageName, "com.example.dash")))
    }

    @Test
    fun openAppsKeepTheirPlacesAndNewOnesJoinTheEnd() {
        val shown = listOf("a", "b")
        // Top first.
        val arranged = arrange(listOf("c", "b", "a"), shown)
        assertEquals(listOf("a", "b", "c"), arranged.drop(pinned.size))
    }

    @Test
    fun newlyOpenedAppsJoinOldestFirst() {
        assertEquals(listOf("a", "b", "c"), arrange(listOf("c", "b", "a")).drop(pinned.size))
    }

    @Test
    fun theLeastRecentGoWhenFull() {
        val arranged = arrange(listOf("c", "b", "a"), listOf("a", "b"), capacity = 4)
        assertEquals(listOf("b", "c"), arranged.drop(pinned.size))
    }

    @Test
    fun closedAppsLeave() {
        assertEquals(listOf("b"), arrange(listOf("b"), listOf("a", "b")).drop(pinned.size))
    }

    @Test
    fun favouritesBeyondCapacityAreCutOff() {
        assertEquals(listOf(maps.flattenToString()), arrange(listOf("a"), capacity = 1))
    }

    @Test
    fun anEntryOpensItsApp() {
        assertEquals("com.example.maps", Taskbar.appOf(maps.flattenToString()))
        assertEquals("com.example.dash", Taskbar.appOf("com.example.dash"))
    }
}
