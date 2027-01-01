package app.wisp.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GroqClientTest {
    @Test
    fun encodeWavWritesValidRiffHeader() {
        val pcm = ShortArray(160) { 1000 }
        val wav = GroqClient.encodeWav(pcm, 16_000)
        assertEquals(44 + pcm.size * 2, wav.size)
        assertEquals("RIFF", String(wav, 0, 4, Charsets.US_ASCII))
        assertEquals("WAVE", String(wav, 8, 4, Charsets.US_ASCII))
        assertEquals("data", String(wav, 36, 4, Charsets.US_ASCII))
    }

    @Test
    fun analyzeEnergyDetectsSilenceAndSpeech() {
        val silent = ShortArray(16_000) { 0 }
        val (d1, rms1) = GroqClient.analyzeEnergy(silent, 16_000)
        assertEquals(1.0, d1, 0.01)
        assertEquals(0.0, rms1, 0.0001)

        val loud = ShortArray(16_000) { 8000 }
        val (_, rms2) = GroqClient.analyzeEnergy(loud, 16_000)
        assertTrue(rms2 > 0.2)
    }

    @Test
    fun hallucinationGuardMatchesFlowDictate() {
        assertTrue(GroqClient.isSilenceHallucination("Thank you for watching.", 3.0, 0.05))
        assertTrue(GroqClient.isSilenceHallucination("thanks", 1.0, 0.005))
        assertFalse(GroqClient.isSilenceHallucination("thanks", 3.0, 0.05))
        assertFalse(GroqClient.isSilenceHallucination("Open the settings panel.", 2.0, 0.05))
    }

    @Test
    fun guardCleanupStripsPrefixAndRejectsRunaway() {
        val raw = "So I wanted to check if we can make the keyboard faster and lighter."
        assertEquals(
            "I wanted to check if we can make the keyboard faster and lighter.",
            GroqClient.guardCleanup(raw, "Here is the cleaned transcript: I wanted to check if we can make the keyboard faster and lighter."),
        )
        // Too short -> falls back to raw
        assertEquals(raw, GroqClient.guardCleanup(raw, "Make it fast."))
        // Too long -> falls back to raw
        val bloated = List(40) { "word$it" }.joinToString(" ")
        assertEquals(raw, GroqClient.guardCleanup(raw, bloated))
    }
}
