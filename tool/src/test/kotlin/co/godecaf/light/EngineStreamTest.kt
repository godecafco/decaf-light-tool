package co.godecaf.light

import co.godecaf.light.line.ByteStream
import co.godecaf.light.line.EngineStream
import java.security.KeyStore
import java.security.cert.X509Certificate
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.X509TrustManager
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.test.runTest

/**
 * The SSLEngine driver over a ByteStream, exercised with the JVM's own TLS (it has no PSK
 * suites, so a throwaway certificate stands in; the PSK engine itself is checked on the device).
 * Records split across reads, many records in one read, a big answer, and both ways of ending.
 */
class EngineStreamTest {
    private fun engines(): Pair<SSLEngine, SSLEngine> {
        val ks = KeyStore.getInstance("PKCS12")
        Thread.currentThread().contextClassLoader!!.getResourceAsStream("test-tls.p12")!!.use {
            ks.load(it, "changeit".toCharArray())
        }
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
        kmf.init(ks, "changeit".toCharArray())
        val serverCtx = SSLContext.getInstance("TLSv1.2").apply { init(kmf.keyManagers, null, null) }
        val trustAll = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
            override fun getAcceptedIssuers(): Array<X509Certificate> = arrayOf()
        }
        val clientCtx = SSLContext.getInstance("TLSv1.2").apply { init(null, arrayOf(trustAll), null) }
        val server = serverCtx.createSSLEngine().apply {
            useClientMode = false
            enabledProtocols = arrayOf("TLSv1.2")
        }
        val client = clientCtx.createSSLEngine().apply {
            useClientMode = true
            enabledProtocols = arrayOf("TLSv1.2")
        }
        return client to server
    }

    /** One direction of a pipe whose reads come out in pieces of `slice` bytes, however they went in. */
    private class End(
        private val inbox: Channel<ByteArray>,
        private val outbox: Channel<ByteArray>,
        private val slice: Int,
    ) : ByteStream {
        private var held = ByteArray(0)
        override suspend fun send(bytes: ByteArray) = outbox.send(bytes)
        override suspend fun receive(): ByteArray? {
            while (held.isEmpty()) held = inbox.receiveCatching().getOrNull() ?: return null
            val out = held.copyOf(minOf(slice, held.size))
            held = held.copyOfRange(out.size, held.size)
            return out
        }
        override fun close() {
            outbox.close()
        }
    }

    private suspend fun exchange(slice: Int, answer: ByteArray, closeNotify: Boolean): Pair<ByteArray, Boolean> =
        kotlinx.coroutines.coroutineScope {
            val (clientEngine, serverEngine) = engines()
            val up = Channel<ByteArray>(Channel.UNLIMITED)
            val down = Channel<ByteArray>(Channel.UNLIMITED)
            val server = EngineStream(serverEngine, End(up, down, slice))
            val client = EngineStream(clientEngine, End(down, up, slice))
            val serving = async {
                server.handshake()
                var got = ByteArray(0)
                while (!String(got).endsWith("\r\n\r\n")) got += server.receive()!!
                server.send(answer)
                if (closeNotify) server.finish() else down.close() // the far end just goes
            }
            client.handshake()
            client.send("GET /light/threads HTTP/1.0\r\n\r\n".toByteArray())
            val read = client.readAll()
            serving.await()
            read to client.cleanEnd
        }

    @Test
    fun aBigAnswerInTinyPieces() = runTest {
        val answer = ByteArray(300_000) { (it % 251).toByte() }
        val (read, clean) = exchange(slice = 7, answer = answer, closeNotify = true)
        assertContentEquals(answer, read)
        assertTrue(clean)
    }

    @Test
    fun manyRecordsInOneRead() = runTest {
        val answer = ByteArray(200_000) { (it % 13).toByte() }
        val (read, clean) = exchange(slice = 1_000_000, answer = answer, closeNotify = true)
        assertContentEquals(answer, read)
        assertTrue(clean)
    }

    @Test
    fun aFarEndThatGoesWithoutCloseNotifyAfterItsAnswer() = runTest {
        val answer = "HTTP/1.0 200 OK\r\nContent-Type: application/json\r\n\r\n{\"v\":1}".toByteArray()
        val (read, clean) = exchange(slice = 100, answer = answer, closeNotify = false)
        assertContentEquals(answer, read)
        assertFalse(clean)
    }
}
