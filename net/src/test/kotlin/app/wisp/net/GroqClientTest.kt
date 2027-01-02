package app.wisp.net

import com.sun.net.httpserver.HttpServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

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

    @Test
    fun transcribeRetriesOnceOn502ThenSucceeds() {
        val attempts = AtomicInteger(0)
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val url = "http://127.0.0.1:${server.address.port}/v1/audio/transcriptions"
        server.createContext("/v1/audio/transcriptions") { exchange ->
            exchange.requestBody.use { it.readBytes() }
            if (attempts.incrementAndGet() == 1) {
                val err = """{"error":{"message":"bad gateway"}}""".toByteArray()
                exchange.sendResponseHeaders(502, err.size.toLong())
                exchange.responseBody.use { it.write(err) }
            } else {
                val ok = """{"text":"  hello wisp  "}""".toByteArray()
                exchange.sendResponseHeaders(200, ok.size.toLong())
                exchange.responseBody.use { it.write(ok) }
            }
        }
        server.start()
        try {
            val client = GroqClient(transcriptionsUrl = url)
            val result = client.transcribe(byteArrayOf(1, 2, 3), apiKey = "test-key")
            assertEquals("hello wisp", result)
            assertEquals(2, attempts.get())
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun transcribeFailsAfterSingleRetryOnPersistent503() {
        val attempts = AtomicInteger(0)
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val url = "http://127.0.0.1:${server.address.port}/v1/audio/transcriptions"
        server.createContext("/v1/audio/transcriptions") { exchange ->
            exchange.requestBody.use { it.readBytes() }
            attempts.incrementAndGet()
            val err = """{"error":{"message":"service unavailable"}}""".toByteArray()
            exchange.sendResponseHeaders(503, err.size.toLong())
            exchange.responseBody.use { it.write(err) }
        }
        server.start()
        try {
            val client = GroqClient(transcriptionsUrl = url)
            try {
                client.transcribe(byteArrayOf(1, 2, 3), apiKey = "test-key")
                fail("Expected IOException")
            } catch (e: IOException) {
                assertTrue(e.message!!.contains("service unavailable"))
            }
            assertEquals(2, attempts.get())
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun transcribeDoesNotRetryOn401() {
        val attempts = AtomicInteger(0)
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val url = "http://127.0.0.1:${server.address.port}/v1/audio/transcriptions"
        server.createContext("/v1/audio/transcriptions") { exchange ->
            exchange.requestBody.use { it.readBytes() }
            attempts.incrementAndGet()
            val err = """{"error":{"message":"unauthorized"}}""".toByteArray()
            exchange.sendResponseHeaders(401, err.size.toLong())
            exchange.responseBody.use { it.write(err) }
        }
        server.start()
        try {
            val client = GroqClient(transcriptionsUrl = url)
            try {
                client.transcribe(byteArrayOf(1, 2, 3), apiKey = "bad-key")
                fail("Expected IOException")
            } catch (e: IOException) {
                assertEquals("Invalid Groq API key", e.message)
            }
            assertEquals(1, attempts.get())
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun transcribeRetriesOnceOnTransientIoDrop() {
        val attempts = AtomicInteger(0)
        val ss = ServerSocket(0, 10, InetSocketAddress("127.0.0.1", 0).address)
        val url = "http://127.0.0.1:${ss.localPort}/v1/audio/transcriptions"
        val worker = Thread {
            try {
                // Attempt 1: accept and drop without responding.
                ss.accept().use { s ->
                    attempts.incrementAndGet()
                    s.close()
                }
                // Attempt 2: reply 200 OK.
                ss.accept().use { s ->
                    attempts.incrementAndGet()
                    val input = s.getInputStream()
                    val buf = ByteArray(4096)
                    // Drain request headers & body briefly.
                    s.soTimeout = 1000
                    try {
                        while (input.read(buf) > 0) {
                            if (String(buf, Charsets.ISO_8859_1).contains("----WispGroq")) break
                        }
                    } catch (_: IOException) { }
                    val body = """{"text":"recovered"}"""
                    val resp = "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body"
                    s.getOutputStream().write(resp.toByteArray(Charsets.UTF_8))
                    s.getOutputStream().flush()
                }
            } catch (_: IOException) { }
        }
        worker.isDaemon = true
        worker.start()
        try {
            val client = GroqClient(transcriptionsUrl = url)
            val result = client.transcribe(byteArrayOf(1, 2, 3), apiKey = "test-key")
            assertEquals("recovered", result)
            assertEquals(2, attempts.get())
        } finally {
            ss.close()
            worker.join(2000)
        }
    }

    @Test
    fun transcribeSendsKeepAliveAndPrompt() {
        val seenConnection = AtomicReference<String?>(null)
        val seenBody = AtomicReference<String>("")
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val url = "http://127.0.0.1:${server.address.port}/v1/audio/transcriptions"
        server.createContext("/v1/audio/transcriptions") { exchange ->
            seenConnection.set(exchange.requestHeaders.getFirst("Connection"))
            seenBody.set(String(exchange.requestBody.use { it.readBytes() }, Charsets.UTF_8))
            val ok = """{"text":"ok"}""".toByteArray()
            exchange.sendResponseHeaders(200, ok.size.toLong())
            exchange.responseBody.use { it.write(ok) }
        }
        server.start()
        try {
            val client = GroqClient(transcriptionsUrl = url)
            assertEquals("ok", client.transcribe(byteArrayOf(1, 2, 3), apiKey = "k", prompt = "Wisp Noctalia"))
            assertEquals("keep-alive", seenConnection.get()?.lowercase())
            assertTrue(seenBody.get().contains("Wisp Noctalia"))
        } finally {
            server.stop(0)
        }
    }
}
