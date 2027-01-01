package app.wisp.keyboard.voice

import android.content.Context
import app.wisp.keyboard.settings.WispSettings
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Wispr Flow-style local dictation insights (100% on-device, zero network).
 * Tracks total words dictated, speaking duration, average WPM, streak, and estimated minutes saved vs 40 WPM typing.
 */
object DictationStats {
    data class Summary(
        val totalWords: Int,
        val totalMinutes: Double,
        val avgWpm: Int,
        val streakDays: Int,
        val minutesSaved: Int,
    )

    private const val K_WORDS = "dict_total_words"
    private const val K_SECONDS = "dict_total_seconds"
    private const val K_STREAK = "dict_streak_days"
    private const val K_LAST_DAY = "dict_last_day"
    private const val BASELINE_TYPING_WPM = 40.0

    fun record(context: Context, text: String, durationSeconds: Double) {
        val words = text.trim().split(Regex("\\s+")).count { it.isNotBlank() }
        if (words <= 0 || durationSeconds <= 0.1) return
        val s = WispSettings.get(context)
        val newWords = s.getInt(K_WORDS, 0) + words
        val newSeconds = s.getInt(K_SECONDS, 0) + durationSeconds.toInt().coerceAtLeast(1)
        s.putInt(K_WORDS, newWords)
        s.putInt(K_SECONDS, newSeconds)

        val today = dayKey(System.currentTimeMillis())
        val last = s.getString(K_LAST_DAY, "") ?: ""
        if (last != today) {
            val yesterday = dayKey(System.currentTimeMillis() - 86_400_000L)
            val streak = if (last == yesterday) s.getInt(K_STREAK, 0) + 1 else 1
            s.putInt(K_STREAK, streak)
            s.putString(K_LAST_DAY, today)
        }
    }

    fun summary(context: Context): Summary {
        val s = WispSettings.get(context)
        val words = s.getInt(K_WORDS, 0)
        val secs = s.getInt(K_SECONDS, 0)
        val mins = secs / 60.0
        val wpm = if (mins > 0.05) (words / mins).toInt().coerceIn(0, 400) else 0
        val typingMins = words / BASELINE_TYPING_WPM
        val saved = (typingMins - mins).coerceAtLeast(0.0).toInt()
        return Summary(
            totalWords = words,
            totalMinutes = mins,
            avgWpm = wpm,
            streakDays = s.getInt(K_STREAK, 0),
            minutesSaved = saved,
        )
    }

    private fun dayKey(ms: Long): String = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(ms))
}
