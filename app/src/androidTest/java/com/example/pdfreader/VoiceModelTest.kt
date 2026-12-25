package com.example.pdfreader

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Interrupts the voice download, resumes it and lets it finish. Quick when the voices are already there. */
@RunWith(AndroidJUnit4::class)
class VoiceModelTest {
    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext

    private fun waitFor(what: String, seconds: Int, ok: () -> Boolean) {
        repeat(seconds * 20) { if (ok()) return; Thread.sleep(50) }
        throw AssertionError("timed out: $what ${VoiceModel.state.value}")
    }

    @Test fun downloadsInTwoParts() {
        VoiceModel.init(ctx)
        if (!VoiceModel.state.value.ready) {
            if (VoiceModel.state.value.progress < 0.3f) {
                VoiceModel.download(ctx)
                waitFor("30%", 90) { VoiceModel.state.value.progress > 0.3f || VoiceModel.state.value.error != null }
                VoiceModel.cancel()
                waitFor("stop", 25) { !VoiceModel.state.value.downloading }
            }
            val kept = VoiceModel.state.value.progress
            Log.i("VoiceModelTest", "stopped at $kept")
            Thread.sleep(300)
            VoiceModel.download(ctx)
            assertTrue(VoiceModel.state.value.progress >= kept)
            waitFor("finish", 180) { VoiceModel.state.value.ready || VoiceModel.state.value.error != null }
        }
        assertEquals(null, VoiceModel.state.value.error)
        assertTrue(VoiceModel.state.value.ready)
    }
}
