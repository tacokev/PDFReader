package com.example.pdfreader

import android.app.ActivityManager
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Plays an in-memory document, so the library is not touched. Works with the screen off. */
@RunWith(AndroidJUnit4::class)
class PlayerTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private fun main(block: () -> Unit) = inst.runOnMainSync(block)
    private fun waitFor(what: String, ms: Long = 12000, ok: () -> Boolean): Long {
        val t = SystemClock.elapsedRealtime()
        while (!ok()) { assertTrue("timed out: $what", SystemClock.elapsedRealtime() - t < ms); Thread.sleep(20) }
        return SystemClock.elapsedRealtime() - t
    }

    @Suppress("DEPRECATION")
    @Test fun playsPausesSeeksAndFinishes() {
        val ctx = inst.targetContext
        val text = (1..7).joinToString(" ") { "This is sentence number $it of the test." }
        val doc = Doc(Content(listOf(Para(text))), "en")
        main {
            Library.init(ctx); Player.init(ctx)
            Player.fraction.value = 0f
            Player.state.value = Player.state.value.copy(bookId = "test", doc = doc, sentence = 0)
        }
        org.junit.Assume.assumeTrue("voices not downloaded", VoiceModel.state.value.ready)
        val speed = Player.state.value.speed
        try {
            main { Player.setSpeed(1f); Player.play() }
            val first = waitFor("first sound") { Player.fraction.value > 0.01f }
            android.util.Log.i("PlayerTest", "first sound after $first ms including model load")
            val services = ctx.getSystemService(ActivityManager::class.java).getRunningServices(50)
            assertTrue("not in foreground", services.any { it.service.className.endsWith("PlaybackService") && it.foreground })
            waitFor("second sentence") { Player.state.value.sentence >= 1 }

            main { Player.pause() }
            Thread.sleep(300)
            val held = Player.state.value.sentence to Player.fraction.value
            Thread.sleep(700)
            assertEquals(held, Player.state.value.sentence to Player.fraction.value)

            main { Player.play() }
            main { Player.setSpeed(3f); Player.seekTo(4) }
            val seek = waitFor("sound after seek") { Player.state.value.sentence == 4 && Player.fraction.value > 0.01f }
            android.util.Log.i("PlayerTest", "sound after seek in $seek ms")
            waitFor("end of document") { !Player.state.value.playing }
            assertEquals(6, Player.state.value.sentence)
            assertEquals(null, Player.state.value.error)
        } finally { main { Player.setSpeed(speed); Player.close() } }
    }
}
