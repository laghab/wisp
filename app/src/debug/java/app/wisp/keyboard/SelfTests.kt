package app.wisp.keyboard

import android.content.Context

/** Device-side checks for code that needs the device. Each returns "PASS ..." or "FAIL ...". */
object SelfTests {

    fun all(ctx: Context): List<Pair<String, () -> String>> = listOf("voice.groq_config" to { groqConfigCheck(ctx) })

    /** Checks that Groq settings resolve cleanly without crashing. */
    private fun groqConfigCheck(ctx: Context): String {
        val hasKey = app.wisp.keyboard.voice.GroqSettings.hasKey(ctx)
        val profile = app.wisp.keyboard.voice.GroqSettings.resolveProfile(ctx, "com.whatsapp")
        val ok = profile.name == "chat"
        return (if (ok) "PASS" else "FAIL") + " groq_key_saved=$hasKey whatsapp_profile=${profile.name}"
    }
}
