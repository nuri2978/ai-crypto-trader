package com.duru.player

import android.app.Notification
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MainActivityTest {
    private fun views(root: View): List<View> =
        listOf(root) + ((root as? ViewGroup)?.let { g ->
            (0 until g.childCount).flatMap { views(g.getChildAt(it)) }
        } ?: emptyList())

    private fun MainActivity.all() = views(window.decorView)
    private fun MainActivity.tab(name: String) =
        all().filterIsInstance<TextView>().single { it.text.toString() == name }
    private fun MainActivity.webViews() = all().filterIsInstance<WebView>()
    private fun MainActivity.shownUrl() =
        shadowOf(webViews().single { it.translationX == 0f }).lastLoadedUrl

    private fun open(intent: Intent? = null) =
        Robolectric.buildActivity(MainActivity::class.java, intent).setup()

    private fun link(url: String) = Intent(Intent.ACTION_VIEW, Uri.parse(url))

    @Test
    fun switchesBetweenVideoAndMusic() {
        val activity = open().get()
        assertEquals(UrlRules.HOME, activity.shownUrl())
        assertEquals("Music loads only when opened", 1, activity.webViews().size)

        activity.tab("Müzik").performClick()
        assertEquals(UrlRules.MUSIC_HOME, activity.shownUrl())
        assertTrue(activity.tab("Müzik").isSelected)
        assertTrue("The other page stays alive", activity.webViews().all { it.visibility == View.VISIBLE })

        activity.tab("Video").performClick()
        assertEquals(UrlRules.HOME, activity.shownUrl())
        activity.tab("Müzik").performClick()
        assertEquals("Pages are reused", 2, activity.webViews().size)

        activity.onBackPressedDispatcher.onBackPressed()
        assertEquals("Back from Music returns to Video", UrlRules.HOME, activity.shownUrl())
        assertFalse(activity.isFinishing)
    }

    @Test
    fun linksOpenInTheirOwnTab() {
        val song = "https://music.youtube.com/watch?v=abcdefghijk"
        val controller = open(link(song))
        assertEquals(song, controller.get().shownUrl())
        controller.newIntent(link("https://youtu.be/abcdefghijk"))
        assertEquals("https://m.youtube.com/watch?v=abcdefghijk", controller.get().shownUrl())
    }

    @Test
    fun recreationKeepsTheMusicTab() {
        val controller = open()
        controller.get().tab("Müzik").performClick()
        controller.recreate()
        assertTrue(controller.get().tab("Müzik").isSelected)
        controller.pause().stop().destroy()
    }

    private fun report(page: WebView, playing: Boolean) {
        val bridge = shadowOf(page).getJavascriptInterface("DuruApp")
        bridge.javaClass.getMethod(
            "state", Boolean::class.java, String::class.java, String::class.java,
            Double::class.java, Double::class.java,
        ).invoke(bridge, playing, "Parça", "Sanatçı", 1.5, 60.0)
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun soundGoesOnInTheBackgroundUntilStopped() {
        val app = shadowOf(RuntimeEnvironment.getApplication())
        val controller = open()
        val page = controller.get().webViews().single() as PageView

        report(page, playing = false)
        assertNull("Nothing played yet", app.nextStartedService)
        report(page, playing = true)
        assertEquals(PlaybackService::class.java.name, app.nextStartedService.component!!.className)
        assertTrue(page.keepPlaying)

        val service = Robolectric.buildService(PlaybackService::class.java).create()
        service.get().onStartCommand(Intent(), 0, 1)
        val note = shadowOf(service.get()).lastForegroundNotification
        assertEquals("Parça", note.extras.getString(Notification.EXTRA_TITLE))
        assertEquals("Duraklat", note.actions[1].title)

        controller.pause().stop()
        assertFalse("The page must not be paused", shadowOf(page).wasOnPauseCalled())

        service.get().onStartCommand(Intent("next"), 0, 2)
        assertTrue(shadowOf(page).lastEvaluatedJavascript.contains("__duruMedia('next'"))

        report(page, playing = false)
        val paused = shadowOf(service.get()).lastForegroundNotification
        assertEquals("Oynat", paused.actions[1].title)

        service.destroy()
        assertFalse(page.keepPlaying)
        assertTrue("At rest once playback has ended", shadowOf(page).wasOnPauseCalled())
    }

    @Test
    fun withoutSoundThePageRestsInTheBackground() {
        val controller = open()
        controller.pause().stop()
        assertTrue(shadowOf(controller.get().webViews().single()).wasOnPauseCalled())
    }

    @Test
    fun backKeepsPlayingInsteadOfClosing() {
        val activity = open().get()
        report(activity.webViews().single(), playing = true)
        activity.onBackPressedDispatcher.onBackPressed()
        assertFalse(activity.isFinishing)
    }

    @Test
    fun televisionHasNoTabs() {
        shadowOf(RuntimeEnvironment.getApplication().packageManager)
            .setSystemFeature(PackageManager.FEATURE_LEANBACK, true)
        val activity = open().get()
        assertEquals(UrlRules.TV_HOME, activity.shownUrl())
        assertFalse(activity.tab("Müzik").isShown)
    }
}
