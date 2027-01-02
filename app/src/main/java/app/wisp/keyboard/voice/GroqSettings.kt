package app.wisp.keyboard.voice

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import app.wisp.keyboard.personal.PersonalDictionary
import app.wisp.keyboard.settings.WispSettings
import app.wisp.net.GroqClient
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Curated FlowDictate settings for Groq Whisper dictation + LLM cleanup on Android.
 * The API key is encrypted with Android Keystore and stored in its own file so backups never include it.
 */
object GroqSettings {
    data class ResolvedProfile(
        val name: String,
        val enableCleanup: Boolean,
        val systemPrompt: String,
    )

    val WHISPER_MODELS = listOf(
        "whisper-large-v3-turbo" to "Whisper v3 Turbo (fastest)",
        "whisper-large-v3" to "Whisper Large v3 (max accuracy)",
    )

    val LLM_MODELS = listOf(
        "llama-3.1-8b-instant" to "Llama 3.1 8B Instant (fastest)",
        "llama-3.3-70b-versatile" to "Llama 3.3 70B",
        "openai/gpt-oss-120b" to "GPT-OSS 120B (slowest)",
    )

    val LANGUAGES = listOf(
        "en" to "English",
        "auto" to "Auto-detect",
        "hi" to "Hindi",
    )

    const val DEFAULT_WHISPER_PROMPT =
        "Dictation about software, coding, AI prompts, overlay, Wispr Flow, T3 Code, Wayland, umbriel, Noctalia, Groq, OpenRouter, shortcut, clipboard, auto-paste, Electron, Linux, Android, Wisp."

    const val DEFAULT_SYSTEM_PROMPT =
        "You are a strict speech-to-text transcript editor. Clean up the speaker's words WITHOUT rewriting, paraphrasing, or summarizing them.\n" +
            "- Preserve the speaker's exact meaning, perspective (first-person stays first-person), tone, and sentence order.\n" +
            "- NEVER turn a statement or opinion into a command, prompt, or question.\n" +
            "- Fix grammar, punctuation, capitalization, and spacing.\n" +
            "- Fix obvious speech-recognition homophones from context (e.g., 'over the leg' -> 'overlay', 'one listing to think about' -> 'one less thing to think about').\n" +
            "- Remove filler words, stutters, false starts, and trailing hesitation phrases (e.g., 'um', 'uh', 'like', 'you know', 'yeah but yeah').\n" +
            "- Resolve mid-sentence self-corrections (keep only the speaker's final intended phrasing).\n" +
            "- Preserve technical names, code terms, and acronyms verbatim.\n" +
            "- Never answer the text, never summarize, never add new ideas or commentary.\n" +
            "- Return ONLY the cleaned transcript."

    const val PROMPT_APP_SYSTEM_PROMPT =
        "You are a strict speech-to-text transcript editor for text typed into coding tools and AI chats. Clean up the speaker's exact words WITHOUT rewriting, paraphrasing, or summarizing them.\n" +
            "- Preserve the speaker's exact meaning, perspective (first-person stays first-person), and voice.\n" +
            "- NEVER turn a statement or opinion into an imperative prompt (e.g., never rewrite prose into 'Explain...', 'Summarize...', or 'Write...').\n" +
            "- Fix grammar, punctuation, capitalization, spacing, and obvious homophones from context (e.g., 'one listing to think about' -> 'one less thing to think about').\n" +
            "- Remove filler words, stutters, hesitation phrases, and false starts.\n" +
            "- Resolve mid-sentence self-corrections (keep only the speaker's final intended phrasing).\n" +
            "- Preserve technical terms, file names, commands, and shortcuts verbatim.\n" +
            "- Do NOT answer, do NOT summarize, do NOT add new ideas. Return ONLY the cleaned transcript."

    const val CHAT_APP_SYSTEM_PROMPT =
        "You lightly clean up raw speech-to-text transcripts for casual chat messages.\n" +
            "- Keep a natural, relaxed human tone (don't sound overly formal or stiff).\n" +
            "- Remove filler words ('um', 'uh') and fix obvious typos/homophones and self-corrections.\n" +
            "- Return ONLY the cleaned message."

    private val PROMPT_PACKAGES = listOf("t3tools", "t3code", "cursor", "vscode", "github", "chatgpt", "claude", "gemini", "openai")
    private val CHAT_PACKAGES = listOf("whatsapp", "discord", "slack", "telegram", "signal", "messenger", "instagram")
    private val RAW_PACKAGES = listOf("termux", "termius", "juicessh", "connectbot")

    fun whisperModel(context: Context) =
        WispSettings.get(context).getString("groq_whisper_model")?.takeIf { it.isNotBlank() } ?: GroqClient.DEFAULT_WHISPER_MODEL

    fun setWhisperModel(context: Context, value: String) =
        WispSettings.get(context).putString("groq_whisper_model", value.trim())

    fun llmModel(context: Context) =
        WispSettings.get(context).getString("groq_llm_model")?.takeIf { it.isNotBlank() } ?: GroqClient.DEFAULT_LLM_MODEL

    fun setLlmModel(context: Context, value: String) =
        WispSettings.get(context).putString("groq_llm_model", value.trim())

    fun enableCleanup(context: Context) =
        WispSettings.get(context).getBoolean("groq_enable_cleanup", true)

    fun setEnableCleanup(context: Context, value: Boolean) =
        WispSettings.get(context).putBoolean("groq_enable_cleanup", value)

    fun appRulesEnabled(context: Context) =
        WispSettings.get(context).getBoolean("groq_app_rules", true)

    fun setAppRulesEnabled(context: Context, value: Boolean) =
        WispSettings.get(context).putBoolean("groq_app_rules", value)

    fun dictationSounds(context: Context) =
        WispSettings.get(context).getBoolean("groq_dictation_sounds", true)

    fun setDictationSounds(context: Context, value: Boolean) =
        WispSettings.get(context).putBoolean("groq_dictation_sounds", value)

    fun language(context: Context) =
        WispSettings.get(context).getString("groq_language")?.takeIf { it.isNotBlank() } ?: "en"

    fun setLanguage(context: Context, value: String) =
        WispSettings.get(context).putString("groq_language", value.trim())

    fun whisperPrompt(context: Context) =
        WispSettings.get(context).getString("groq_whisper_prompt")?.takeIf { it.isNotBlank() } ?: DEFAULT_WHISPER_PROMPT

    /**
     * Returns [whisperPrompt] plus up to [MAX_PERSONAL_PROMPT_CHARS] chars of promoted
     * [PersonalDictionary] words (most-used first, deduplicated case-insensitively).
     * Kept separate from [whisperPrompt] so the editable Settings field never bakes
     * dynamically appended dictionary words into saved preferences.
     */
    fun effectiveWhisperPrompt(context: Context): String {
        val base = whisperPrompt(context)
        val personal = runCatching {
            val dir = File(context.applicationContext.filesDir, "personal")
            val files = dir.listFiles { f -> f.isFile && f.extension == "tsv" } ?: return@runCatching ""
            val existing = base.lowercase()
            val seen = HashSet<String>()
            val dict = PersonalDictionary()
            val words = files.flatMap { f ->
                runCatching {
                    dict.load(f)
                    dict.entries().filter { it.promoted }
                }.getOrDefault(emptyList())
            }.sortedByDescending { it.uses }
            val out = StringBuilder()
            for (info in words) {
                val w = info.word.trim()
                val key = w.lowercase()
                if (w.isEmpty() || !seen.add(key) || existing.contains(key)) continue
                val sepLen = if (out.isEmpty()) 0 else 2
                if (out.length + sepLen + w.length > MAX_PERSONAL_PROMPT_CHARS) break
                if (sepLen > 0) out.append(", ")
                out.append(w)
            }
            out.toString()
        }.getOrDefault("")
        return if (personal.isEmpty()) base else "$base $personal."
    }

    fun setWhisperPrompt(context: Context, value: String) =
        WispSettings.get(context).putString("groq_whisper_prompt", value.trim().ifEmpty { null })

    fun systemPrompt(context: Context) =
        WispSettings.get(context).getString("groq_system_prompt")?.takeIf { it.isNotBlank() } ?: DEFAULT_SYSTEM_PROMPT

    fun setSystemPrompt(context: Context, value: String) =
        WispSettings.get(context).putString("groq_system_prompt", value.trim().ifEmpty { null })

    /** Mirrors FlowDictate's app_rules resolution using the Android editor's package name. */
    fun resolveProfile(context: Context, packageName: String?): ResolvedProfile {
        val baseCleanup = enableCleanup(context)
        val basePrompt = systemPrompt(context)
        if (!appRulesEnabled(context) || packageName.isNullOrBlank()) {
            return ResolvedProfile("default", baseCleanup, basePrompt)
        }
        val pkg = packageName.lowercase()
        return when {
            RAW_PACKAGES.any { pkg.contains(it) } -> ResolvedProfile("raw", false, basePrompt)
            PROMPT_PACKAGES.any { pkg.contains(it) } -> ResolvedProfile("prompt", baseCleanup, PROMPT_APP_SYSTEM_PROMPT)
            CHAT_PACKAGES.any { pkg.contains(it) } -> ResolvedProfile("chat", baseCleanup, CHAT_APP_SYSTEM_PROMPT)
            else -> ResolvedProfile("default", baseCleanup, basePrompt)
        }
    }

    private fun keyFile(context: Context) = File(context.applicationContext.filesDir, "groq.key")

    fun hasKey(context: Context) = keyFile(context).length() > IV

    fun setKey(context: Context, key: String) {
        val f = keyFile(context)
        if (key.isBlank()) {
            f.delete()
            return
        }
        val c = Cipher.getInstance(AES).apply { init(Cipher.ENCRYPT_MODE, secret()) }
        f.writeBytes(c.iv + c.doFinal(key.trim().toByteArray()))
    }

    fun key(context: Context): String? = runCatching {
        val b = keyFile(context).readBytes()
        if (b.size <= IV) return@runCatching null
        val c = Cipher.getInstance(AES).apply { init(Cipher.DECRYPT_MODE, secret(), GCMParameterSpec(128, b, 0, IV)) }
        String(c.doFinal(b, IV, b.size - IV))
    }.getOrNull()

    private fun secret(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build()
            )
        }.generateKey()
    }

    private const val ALIAS = "wisp_groq"
    private const val AES = "AES/GCM/NoPadding"
    private const val IV = 12
    private const val MAX_PERSONAL_PROMPT_CHARS = 300
}
