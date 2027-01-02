package app.wisp.keyboard.voice

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import app.wisp.keyboard.voice.audio.MicCapture
import app.wisp.net.CancelledException
import app.wisp.net.GroqClient
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

/**
 * Ultra-light Groq dictation controller: zero local ONNX models, zero extra process, zero idle RAM.
 *
 * Research-backed heuristics applied:
 * - Transient audio focus (AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE) pauses media cleanly and always releases.
 * - Energy-based silence gate skips Groq entirely on silent taps (zero wasted quota / hallucinations).
 * - Compresses 16 kHz mono PCM to Ogg/Opus (24 kbps) on API 29+ (~10x smaller upload than WAV), with WAV fallback.
 * - Programmatic anti-hallucination & length guardrails in [GroqClient.cleanup].
 * - Zero wake locks; full teardown on stop, cancel, focus loss, or keyboard hide.
 */
class VoiceController(
    private val context: Context,
    private val onChange: () -> Unit,
    private val onResult: (String) -> Unit,
    private val activePackage: () -> String? = { null },
) {
    enum class Phase { IDLE, WARMING, LISTENING, FINISHING, FAILED }
    enum class Problem { NO_PERMISSION, NO_MODEL, MIC_BUSY, ENGINE }
    class Failure(val problem: Problem, val message: String)

    var phase = Phase.IDLE
        private set
    var partial = ""
        private set
    var failure: Failure? = null
        private set
    @Volatile var level = 0f
        private set
    var startedAt = 0L
        private set

    private val main = Handler(Looper.getMainLooper())
    private val client = GroqClient()
    private val audioManager = context.getSystemService(AudioManager::class.java)
    private var focusRequest: AudioFocusRequest? = null
    private val audioLock = Any()
    private var pcmChunks = ArrayList<ShortArray>()
    private var totalSamples = 0
    private var mic: MicCapture? = null
    @Volatile private var requestToken = 0

    val isActive get() = phase == Phase.WARMING || phase == Phase.LISTENING || phase == Phase.FINISHING

    fun hasMicPermission() =
        context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    fun start(): Boolean {
        if (isActive) return true
        failure = null
        partial = ""
        if (!hasMicPermission()) {
            return fail(Problem.NO_PERMISSION, "Wisp needs microphone access. Tap the mic to allow it.")
        }
        if (!GroqSettings.hasKey(context)) {
            return fail(Problem.NO_MODEL, "Add your Groq API key in Dictation settings.")
        }
        synchronized(audioLock) {
            pcmChunks.clear()
            totalSamples = 0
        }
        requestAudioFocus()
        val replay = File(context.filesDir, "debug_mic.wav")
        val m = MicCapture(
            onFrame = { f -> appendFrame(f) },
            onLevel = { lv -> level = lv; main.post { if (phase == Phase.LISTENING) onChange() } },
            debugReplay = replay,
        )
        if (!m.start()) {
            abandonAudioFocus()
            return fail(Problem.MIC_BUSY, "The microphone is busy.")
        }
        mic = m
        phase = Phase.LISTENING
        startedAt = SystemClock.elapsedRealtime()
        chime(Chime.START)
        onChange()
        return true
    }

    fun stop() {
        if (phase != Phase.LISTENING && phase != Phase.WARMING) return
        mic?.stop()
        mic = null
        abandonAudioFocus()
        level = 0f
        chime(Chime.STOP)

        val samples = drainSamples()
        if (samples.size < MIN_SAMPLES) {
            phase = Phase.IDLE
            partial = ""
            onChange()
            return
        }

        val (durationS, peakRms) = GroqClient.analyzeEnergy(samples, SAMPLE_RATE)
        if (peakRms < SILENCE_PEAK_RMS) {
            phase = Phase.IDLE
            partial = ""
            onChange()
            return
        }

        val apiKey = GroqSettings.key(context)
        if (apiKey.isNullOrBlank()) {
            fail(Problem.NO_MODEL, "Add your Groq API key in Dictation settings.")
            return
        }

        val profile = GroqSettings.resolveProfile(context, activePackage())
        val whisperModel = GroqSettings.whisperModel(context)
        val llmModel = GroqSettings.llmModel(context)
        val language = GroqSettings.language(context)
        val whisperPrompt = GroqSettings.effectiveWhisperPrompt(context)
        val token = ++requestToken

        phase = Phase.FINISHING
        partial = if (profile.name == "default") "Transcribing…" else "Transcribing (${profile.name})…"
        onChange()

        Thread({
            try {
                val t0 = SystemClock.elapsedRealtime()
                val (payload, fileName, mime) = encodeBestAudio(samples)
                val tEnc = SystemClock.elapsedRealtime()
                val raw = client.transcribe(
                    audioBytes = payload,
                    apiKey = apiKey,
                    model = whisperModel,
                    language = language,
                    prompt = whisperPrompt,
                    fileName = fileName,
                    contentType = mime,
                )
                val tAsr = SystemClock.elapsedRealtime()
                if (token != requestToken) return@Thread
                if (raw.isBlank() || GroqClient.isSilenceHallucination(raw, durationS, peakRms)) {
                    main.post {
                        if (token != requestToken) return@post
                        phase = Phase.IDLE
                        partial = ""
                        onChange()
                    }
                    return@Thread
                }

                val finalText = if (profile.enableCleanup) {
                    main.post {
                        if (token == requestToken) {
                            partial = "Polishing…"
                            onChange()
                        }
                    }
                    runCatching {
                        client.cleanup(raw, apiKey, llmModel, profile.systemPrompt)
                    }.getOrElse { raw }
                } else {
                    raw
                }
                val tEnd = SystemClock.elapsedRealtime()
                android.util.Log.i("WISP_GROQ", "dur=${"%.1f".format(durationS)}s fmt=$fileName bytes=${payload.size} enc=${tEnc-t0}ms asr=${tAsr-tEnc}ms llm=${tEnd-tAsr}ms total=${tEnd-t0}ms")

                DictationStats.record(context, finalText, durationS)

                main.post {
                    if (token != requestToken) return@post
                    phase = Phase.IDLE
                    partial = ""
                    onChange()
                    if (finalText.isNotBlank()) onResult(finalText)
                }
            } catch (_: CancelledException) {
                main.post {
                    if (token != requestToken) return@post
                    phase = Phase.IDLE
                    partial = ""
                    onChange()
                }
            } catch (e: Exception) {
                main.post {
                    if (token != requestToken) return@post
                    chime(Chime.ERROR)
                    fail(Problem.ENGINE, e.message ?: "Transcription failed.")
                }
            }
        }, "wisp-groq").start()
    }

    fun cancel() {
        if (!isActive && phase != Phase.FAILED) return
        requestToken++
        client.cancel()
        mic?.stop()
        mic = null
        abandonAudioFocus()
        synchronized(audioLock) {
            pcmChunks.clear()
            totalSamples = 0
        }
        phase = Phase.IDLE
        partial = ""
        failure = null
        level = 0f
        onChange()
    }

    fun release() = cancel()

    private fun requestAudioFocus() {
        val am = audioManager ?: return
        val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setOnAudioFocusChangeListener({ change ->
                if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                    main.post { if (phase == Phase.LISTENING) stop() }
                }
            }, main)
            .build()
        focusRequest = req
        runCatching { am.requestAudioFocus(req) }
    }

    private fun abandonAudioFocus() {
        val req = focusRequest ?: return
        focusRequest = null
        runCatching { audioManager?.abandonAudioFocusRequest(req) }
    }

    /**
     * For short dictations (<= 15 s, <= 480 KB), skip MediaCodec Opus encoding completely (0 ms overhead).
     * For longer dictations (> 15 s), compress to Ogg/Opus (~24 kbps) on Android 10+ to save mobile upload time.
     */
    private fun encodeBestAudio(samples: ShortArray): Triple<ByteArray, String, String> {
        if (samples.size > SAMPLE_RATE * 15 && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            encodeOggOpus(samples)?.let { return Triple(it, "recording.ogg", "audio/ogg") }
        }
        return Triple(GroqClient.encodeWav(samples, SAMPLE_RATE), "recording.wav", "audio/wav")
    }

    private fun encodeOggOpus(samples: ShortArray): ByteArray? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        val tmp = File(context.cacheDir, "wisp_dictation_${SystemClock.elapsedRealtime()}.ogg")
        var codec: MediaCodec? = null
        var muxer: MediaMuxer? = null
        var muxerStarted = false
        return try {
            val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_OPUS, SAMPLE_RATE, 1).apply {
                setInteger(MediaFormat.KEY_BIT_RATE, 24_000)
            }
            codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_OPUS)
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            muxer = MediaMuxer(tmp.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_OGG)
            var trackIndex = -1
            val info = MediaCodec.BufferInfo()
            var samplePos = 0
            var inputDone = false
            var outputDone = false
            val timeoutUs = 10_000L

            while (!outputDone) {
                if (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(timeoutUs)
                    if (inIdx >= 0) {
                        val buf = codec.getInputBuffer(inIdx) ?: continue
                        buf.clear()
                        val remaining = samples.size - samplePos
                        val maxShorts = buf.remaining() / 2
                        val count = minOf(remaining, maxShorts)
                        val ptsUs = samplePos * 1_000_000L / SAMPLE_RATE
                        if (count <= 0) {
                            codec.queueInputBuffer(inIdx, 0, 0, ptsUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            for (i in 0 until count) {
                                val s = samples[samplePos + i].toInt()
                                buf.put((s and 0xFF).toByte())
                                buf.put(((s ushr 8) and 0xFF).toByte())
                            }
                            codec.queueInputBuffer(inIdx, 0, count * 2, ptsUs, 0)
                            samplePos += count
                        }
                    }
                }

                val outIdx = codec.dequeueOutputBuffer(info, timeoutUs)
                when {
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        if (!muxerStarted) {
                            trackIndex = muxer.addTrack(codec.outputFormat)
                            muxer.start()
                            muxerStarted = true
                        }
                    }
                    outIdx >= 0 -> {
                        val outBuf: ByteBuffer? = codec.getOutputBuffer(outIdx)
                        if (outBuf != null && info.size > 0 && muxerStarted && (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                            outBuf.position(info.offset)
                            outBuf.limit(info.offset + info.size)
                            muxer.writeSampleData(trackIndex, outBuf, info)
                        }
                        codec.releaseOutputBuffer(outIdx, false)
                        if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            outputDone = true
                        }
                    }
                }
            }
            if (muxerStarted) muxer.stop()
            val bytes = tmp.readBytes()
            if (bytes.size > 64) bytes else null
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { if (muxerStarted) muxer?.release() }
            tmp.delete()
        }
    }

    private fun appendFrame(frame: ShortArray) {
        synchronized(audioLock) {
            if (totalSamples >= MAX_SAMPLES) return
            pcmChunks.add(frame)
            totalSamples += frame.size
        }
    }

    private fun drainSamples(): ShortArray = synchronized(audioLock) {
        val out = ShortArray(totalSamples)
        var pos = 0
        for (chunk in pcmChunks) {
            System.arraycopy(chunk, 0, out, pos, chunk.size)
            pos += chunk.size
        }
        pcmChunks.clear()
        totalSamples = 0
        out
    }

    private fun fail(p: Problem, message: String): Boolean {
        mic?.stop()
        mic = null
        abandonAudioFocus()
        synchronized(audioLock) {
            pcmChunks.clear()
            totalSamples = 0
        }
        failure = Failure(p, message)
        phase = Phase.FAILED
        level = 0f
        onChange()
        return false
    }

    private enum class Chime { START, STOP, ERROR }

    /** Ultra-light synthesized dictation feedback chimes (zero bundled audio files). */
    private fun chime(kind: Chime) {
        if (!GroqSettings.dictationSounds(context)) return
        val am = audioManager ?: return
        if (am.ringerMode != AudioManager.RINGER_MODE_NORMAL) return
        Thread({
            val rate = 24_000
            val (f1, f2, ms) = when (kind) {
                Chime.START -> Triple(520.0, 780.0, 65)
                Chime.STOP -> Triple(740.0, 480.0, 65)
                Chime.ERROR -> Triple(310.0, 220.0, 120)
            }
            val n = rate * ms / 1000
            val pcm = ShortArray(n) { i ->
                val t = i.toDouble() / rate
                val progress = i.toDouble() / n
                val freq = f1 + (f2 - f1) * progress
                val env = (1.0 - exp(-t / 0.004)) * exp(-t / (ms / 1000.0 * 0.45))
                (sin(2.0 * PI * freq * t) * env * 6500.0).toInt().toShort()
            }
            runCatching {
                val track = AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(rate)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build()
                    )
                    .setBufferSizeInBytes(pcm.size * 2)
                    .setTransferMode(AudioTrack.MODE_STATIC)
                    .build()
                track.write(pcm, 0, pcm.size)
                track.play()
                Thread.sleep(ms.toLong() + 40L)
                track.release()
            }
        }, "wisp-chime").start()
    }

    companion object {
        const val SAMPLE_RATE = 16_000
        const val FRAME = 512
        private const val MIN_SAMPLES = 2_000          // ~0.125 s
        private const val MAX_SAMPLES = 16_000 * 120   // 2 min safety cap
        private const val SILENCE_PEAK_RMS = 0.0020
    }
}
