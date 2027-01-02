package app.wisp.net

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import kotlin.math.sqrt

/**
 * Lightweight Groq API client for Whisper transcription + optional LLM transcript cleanup.
 * Mirrors FlowDictate's exact HTTP contract with zero external dependencies.
 */
class GroqClient @JvmOverloads constructor(
    private val userAgent: String = "Wisp/2.0",
    private val transcriptionsUrl: String = TRANSCRIPTIONS_URL,
    private val chatUrl: String = CHAT_URL,
) {
    private class HttpStatusException(val code: Int, message: String) : IOException(message)

    @Volatile private var activeConn: HttpURLConnection? = null
    @Volatile private var cancelled = false

    fun cancel() {
        cancelled = true
        activeConn?.disconnect()
    }

    /** Transcribes 16 kHz mono speech audio bytes (Ogg/Opus preferred, WAV fallback) via Groq Whisper. */
    fun transcribe(
        audioBytes: ByteArray,
        apiKey: String,
        model: String = DEFAULT_WHISPER_MODEL,
        language: String = "en",
        prompt: String = "",
        fileName: String = "recording.wav",
        contentType: String = "audio/wav",
    ): String {
        cancelled = false
        val boundary = "----WispGroq${UUID.randomUUID().toString().replace("-", "")}"
        val body = ByteArrayOutputStream(audioBytes.size + 1024).apply {
            fun field(name: String, value: String) {
                write("--$boundary\r\n".toByteArray())
                write("Content-Disposition: form-data; name=\"$name\"\r\n\r\n".toByteArray())
                write("$value\r\n".toByteArray())
            }
            field("model", model.ifBlank { DEFAULT_WHISPER_MODEL })
            field("response_format", "json")
            field("temperature", "0.0")
            if (language.isNotBlank() && language != "auto") field("language", language.trim())
            if (prompt.isNotBlank()) field("prompt", prompt.trim())
            write("--$boundary\r\n".toByteArray())
            write("Content-Disposition: form-data; name=\"file\"; filename=\"$fileName\"\r\n".toByteArray())
            write("Content-Type: $contentType\r\n\r\n".toByteArray())
            write(audioBytes)
            write("\r\n--$boundary--\r\n".toByteArray())
        }.toByteArray()

        var lastError: IOException? = null
        for (attempt in 1..MAX_TRANSCRIBE_ATTEMPTS) {
            if (cancelled) throw CancelledException()
            val conn = (URL(transcriptionsUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = 12_000
                readTimeout = 25_000
                requestMethod = "POST"
                useCaches = false
                doOutput = true
                setFixedLengthStreamingMode(body.size)
                setRequestProperty("Authorization", "Bearer ${apiKey.trim()}")
                setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
                setRequestProperty("Connection", "keep-alive")
                setRequestProperty("User-Agent", userAgent)
            }
            activeConn = conn
            var keepAliveSafe = false
            try {
                conn.outputStream.use { it.write(body) }
                val code = conn.responseCode
                if (code != 200) {
                    val errBody = conn.errorStream?.bufferedReader()?.use { it.readText() }
                    keepAliveSafe = errBody != null
                    throw HttpStatusException(code, describeError(code, errBody))
                }
                val text = conn.inputStream.bufferedReader().use { it.readText() }
                keepAliveSafe = true
                val json = JSONObject(text)
                return json.optString("text", "").trim()
            } catch (e: HttpStatusException) {
                if (cancelled) throw CancelledException()
                if (e.code !in TRANSIENT_HTTP_CODES || attempt == MAX_TRANSCRIBE_ATTEMPTS) throw e
                lastError = e
            } catch (e: IOException) {
                if (cancelled) throw CancelledException()
                if (attempt == MAX_TRANSCRIBE_ATTEMPTS) throw e
                lastError = e
            } finally {
                activeConn = null
                // Avoid disconnect() on clean reads so HttpURLConnection can return the socket to its keep-alive pool.
                if (!keepAliveSafe || cancelled) conn.disconnect()
            }
        }
        throw lastError ?: IOException("Groq transcription failed")
    }

    /** Cleans up a raw transcript using Groq chat completions (temperature 0.0). */
    fun cleanup(
        rawText: String,
        apiKey: String,
        model: String = DEFAULT_LLM_MODEL,
        systemPrompt: String,
    ): String {
        cancelled = false
        val payload = JSONObject()
            .put("model", model.ifBlank { DEFAULT_LLM_MODEL })
            .put("temperature", 0.0)
            .put("max_tokens", 512)
            .put(
                "messages",
                JSONArray()
                    .put(JSONObject().put("role", "system").put("content", systemPrompt))
                    .put(JSONObject().put("role", "user").put("content", "<transcript>\n$rawText\n</transcript>"))
            )
            .toString()
            .toByteArray(Charsets.UTF_8)

        val conn = (URL(chatUrl).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000
            readTimeout = 15_000
            requestMethod = "POST"
            useCaches = false
            doOutput = true
            setFixedLengthStreamingMode(payload.size)
            setRequestProperty("Authorization", "Bearer ${apiKey.trim()}")
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("Connection", "keep-alive")
            setRequestProperty("User-Agent", userAgent)
        }
        activeConn = conn
        var keepAliveSafe = false
        try {
            conn.outputStream.use { it.write(payload) }
            val code = conn.responseCode
            if (code != 200) {
                val errBody = conn.errorStream?.bufferedReader()?.use { it.readText() }
                keepAliveSafe = errBody != null
                throw IOException(describeError(code, errBody))
            }
            val text = conn.inputStream.bufferedReader().use { it.readText() }
            keepAliveSafe = true
            val json = JSONObject(text)
            var cleaned = json.optJSONArray("choices")
                ?.optJSONObject(0)
                ?.optJSONObject("message")
                ?.optString("content", "")
                ?.trim()
                .orEmpty()
            if (cleaned.startsWith("<transcript>") && cleaned.endsWith("</transcript>")) {
                cleaned = cleaned.removePrefix("<transcript>").removeSuffix("</transcript>").trim()
            }
            return guardCleanup(rawText, cleaned)
        } catch (e: IOException) {
            throw if (cancelled) CancelledException() else e
        } finally {
            activeConn = null
            if (!keepAliveSafe || cancelled) conn.disconnect()
        }
    }

    private fun describeError(code: Int, body: String?): String {
        val msg = runCatching { JSONObject(body ?: "").getJSONObject("error").getString("message") }.getOrNull()
        return when (code) {
            401, 403 -> "Invalid Groq API key"
            402 -> "Groq account out of credit"
            429 -> "Groq rate limit reached. Try again in a moment."
            else -> msg ?: "Groq error ($code)"
        }
    }

    companion object {
        const val TRANSCRIPTIONS_URL = "https://api.groq.com/openai/v1/audio/transcriptions"
        const val CHAT_URL = "https://api.groq.com/openai/v1/chat/completions"
        const val DEFAULT_WHISPER_MODEL = "whisper-large-v3-turbo"
        const val DEFAULT_LLM_MODEL = "llama-3.1-8b-instant"
        private const val MAX_TRANSCRIBE_ATTEMPTS = 2
        private val TRANSIENT_HTTP_CODES = setOf(502, 503, 504)

        private val HALLUCINATION_PHRASES = setOf(
            "thank you for watching",
            "thanks for watching",
            "thank you for watching this video",
            "thanks for watching this video",
            "please subscribe",
            "like and subscribe",
            "subtitles by the amara.org community",
            "subtitles by amara.org",
            "amara.org",
            "transcribed by",
            "you",
            "bye",
            "bye bye",
        )

        private val QUIET_HALLUCINATIONS = setOf(
            "thank you",
            "thanks",
            "thank you very much",
            "thanks a lot",
        )

        /** Encodes 16 kHz mono 16-bit PCM samples as a standard WAV byte array. */
        fun encodeWav(samples: ShortArray, sampleRate: Int = 16_000): ByteArray {
            val dataLen = samples.size * 2
            val totalLen = 36 + dataLen
            val out = ByteArray(44 + dataLen)
            fun writeAscii(pos: Int, s: String) {
                for (i in s.indices) out[pos + i] = s[i].code.toByte()
            }
            fun writeIntLE(pos: Int, v: Int) {
                out[pos] = (v and 0xFF).toByte()
                out[pos + 1] = ((v ushr 8) and 0xFF).toByte()
                out[pos + 2] = ((v ushr 16) and 0xFF).toByte()
                out[pos + 3] = ((v ushr 24) and 0xFF).toByte()
            }
            fun writeShortLE(pos: Int, v: Int) {
                out[pos] = (v and 0xFF).toByte()
                out[pos + 1] = ((v ushr 8) and 0xFF).toByte()
            }
            writeAscii(0, "RIFF")
            writeIntLE(4, totalLen)
            writeAscii(8, "WAVE")
            writeAscii(12, "fmt ")
            writeIntLE(16, 16)          // PCM chunk size
            writeShortLE(20, 1)         // PCM format
            writeShortLE(22, 1)         // Mono
            writeIntLE(24, sampleRate)
            writeIntLE(28, sampleRate * 2) // byte rate
            writeShortLE(32, 2)         // block align
            writeShortLE(34, 16)        // bits per sample
            writeAscii(36, "data")
            writeIntLE(40, dataLen)
            var p = 44
            for (s in samples) {
                out[p++] = (s.toInt() and 0xFF).toByte()
                out[p++] = ((s.toInt() ushr 8) and 0xFF).toByte()
            }
            return out
        }

        /** Returns (durationSeconds, peakFrameRms) in 50 ms windows. */
        fun analyzeEnergy(samples: ShortArray, sampleRate: Int = 16_000): Pair<Double, Double> {
            if (samples.isEmpty()) return 0.0 to 0.0
            val frameLen = maxOf(1, (sampleRate * 0.05).toInt())
            var peak = 0.0
            var i = 0
            while (i < samples.size) {
                val end = minOf(samples.size, i + frameLen)
                var sum = 0.0
                for (k in i until end) {
                    val v = samples[k].toDouble()
                    sum += v * v
                }
                val rms = sqrt(sum / (end - i)) / 32768.0
                if (rms > peak) peak = rms
                i = end
            }
            return (samples.size.toDouble() / sampleRate) to peak
        }

        private val BAD_PREFIXES = listOf(
            "here is the cleaned transcript:",
            "here's the cleaned transcript:",
            "cleaned transcript:",
            "sure, here is",
            "sure! here is",
        )

        /**
         * Programmatic anti-hallucination guardrail around LLM cleanup:
         * strips accidental meta-talk prefixes and falls back to [raw] if the model
         * drops or fabricates an unreasonable amount of content.
         */
        fun guardCleanup(raw: String, candidate: String): String {
            var out = candidate.trim()
            if (out.isEmpty()) return raw
            val lower = out.lowercase()
            for (p in BAD_PREFIXES) {
                if (lower.startsWith(p)) {
                    out = out.substring(p.length).trim()
                    break
                }
            }
            if (out.isEmpty()) return raw
            val rawWords = raw.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
            val outWords = out.split(Regex("\\s+")).filter { it.isNotBlank() }
            if (rawWords.size >= 6) {
                val ratio = outWords.size.toDouble() / rawWords.size.toDouble()
                if (ratio < 0.35 || ratio > 1.80) return raw
            }
            return out
        }

        /** Mirrors FlowDictate's silence-hallucination guard. */
        fun isSilenceHallucination(text: String, durationS: Double, peakRms: Double): Boolean {
            val cleaned = text.trim().lowercase().trim('.', ',', '!', '?', '…', '"', '\'', ' ')
            if (cleaned.isEmpty()) return true
            if (cleaned in HALLUCINATION_PHRASES) return true
            if (cleaned in QUIET_HALLUCINATIONS && (peakRms < 0.012 || durationS < 1.8)) return true
            return false
        }
    }
}
