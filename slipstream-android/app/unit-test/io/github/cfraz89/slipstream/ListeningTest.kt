package io.github.cfraz89.slipstream

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Whether devices can reach Slipstream, and what's shown when they can't. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class ListeningTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val up = Loadable.Loaded(Unit)
    private val broken = Loadable.Failed(UserError("Can't", "because"))
    private val alerts get() = shadowOf(context.getSystemService(NotificationManager::class.java)).allNotifications

    private fun grant(photos: String?) = shadowOf(context).run {
        denyPermissions(*SettingsActivity.PERMISSIONS)
        grantPermissions(*(SettingsActivity.PERMISSIONS.filterNot { "READ_MEDIA" in it } + listOfNotNull(photos)).toTypedArray())
    }

    private fun pass(seconds: Long) = ShadowLooper.idleMainLooper(seconds, TimeUnit.SECONDS)

    private fun started() = shadowOf(context).nextStartedService != null

    @After
    fun reset() {
        Listening.reset(context)
        Listening.set(context, Loadable.Loading)
    }

    @Test
    fun itTakesEveryListener() {
        assertEquals(up, Listening.of(listOf(up, up)))
        assertEquals(Loadable.Loading, Listening.of(listOf(up, Loadable.Loading)))
        assertEquals(broken, Listening.of(listOf(Loadable.Loading, broken, up)))
    }

    @Test
    fun aListenerFailsOnlyAfterAWhile() {
        val error = IOException("no channel")
        assertEquals(Loadable.Loading, Listening.down(null, error))
        assertEquals(Loadable.Loading, Listening.down(Listening.PATIENCE_MS - 1, error))
        val failed = Listening.down(Listening.PATIENCE_MS, error) as Loadable.Failed
        assertTrue("no channel" in (failed.error as UserError).reason)
    }

    @Test
    fun aFailureAlertsUntilItListens() {
        Listening.failed(context, "Slipstream couldn't start", "Android refused")
        assertEquals(1, alerts.size)
        assertEquals("Slipstream couldn't start", shadowOf(alerts[0]).contentTitle)
        val first = Listening.current
        Listening.failed(context, "Slipstream couldn't start", "again")
        assertEquals(first, Listening.current)
        Listening.set(context, up)
        assertTrue(alerts.isEmpty())
    }

    @Test
    fun eitherPhotoPermissionStartsIt() {
        for (photos in listOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)) {
            grant(photos)
            SlipstreamMode.listen(context)
            assertTrue("started with only $photos", started())
        }
    }

    /** Shown as a setup issue. */
    @Test
    fun missingPermissionsArentAFailure() {
        grant(null)
        SlipstreamMode.listen(context)
        assertFalse(started())
        pass(30)
        assertEquals(Loadable.Loading, Listening.current)
    }

    @Test
    fun aServiceThatNeverComesUpFails() {
        grant(Manifest.permission.READ_MEDIA_IMAGES)
        SlipstreamMode.listen(context)
        pass(5)
        assertEquals(Loadable.Loading, Listening.current)
        // As home's poll does.
        SlipstreamMode.listen(context)
        pass(6)
        assertTrue(Listening.current is Loadable.Failed)
    }

    @Test
    fun turningItBackOnAllowsTheFullTime() {
        grant(Manifest.permission.READ_MEDIA_IMAGES)
        SlipstreamMode.listen(context)
        pass(8)
        SlipstreamMode.setListening(context, false)
        SlipstreamMode.setListening(context, true)
        SlipstreamMode.listen(context)
        pass(8)
        assertEquals(Loadable.Loading, Listening.current)
        pass(3)
        assertTrue(Listening.current is Loadable.Failed)
    }

    @Test
    fun disabledItNeitherStartsNorFails() {
        grant(Manifest.permission.READ_MEDIA_IMAGES)
        SlipstreamMode.setListening(context, false)
        SlipstreamMode.listen(context)
        assertFalse(started())
        pass(30)
        assertEquals(Loadable.Loading, Listening.current)
    }

    @Test
    fun retryDropsTheFailureAndStartsIt() {
        grant(Manifest.permission.READ_MEDIA_IMAGES)
        Listening.set(context, broken)
        SlipstreamMode.retry(context)
        assertEquals(Loadable.Loading, Listening.current)
        assertEquals(SlipstreamService.ACTION_RETRY, shadowOf(context).nextStartedService.action)
    }
}
