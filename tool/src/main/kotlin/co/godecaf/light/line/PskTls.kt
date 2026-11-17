package co.godecaf.light.line

import androidx.annotation.Keep
import java.io.ByteArrayOutputStream
import java.net.Socket
import java.nio.ByteBuffer
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec
import javax.net.ssl.KeyManager
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLEngineResult
import javax.net.ssl.SSLException

/** Turns a carrier into a plaintext stream: TLS-PSK on the device; the tests pass the carrier straight through. */
fun interface LineTls {
    suspend fun open(carrier: ByteStream, install: String, pairKey: ByteArray): ByteStream
}

/**
 * Conscrypt finds these six methods by name (its DuckTypedPSKKeyManager), so nothing in our
 * code calls them, and R8 would strip them from a release build without @Keep — after which
 * the handshake fails with NO_CIPHERS_AVAILABLE.
 */
@Keep
class LinePsk(private val install: String, pairKey: ByteArray) : KeyManager {
    private val key: SecretKey = SecretKeySpec(pairKey, "RAW")

    @Keep fun chooseServerKeyIdentityHint(socket: Socket?): String? = null
    @Keep fun chooseServerKeyIdentityHint(engine: SSLEngine?): String? = null
    @Keep fun chooseClientKeyIdentity(hint: String?, socket: Socket?): String = install
    @Keep fun chooseClientKeyIdentity(hint: String?, engine: SSLEngine?): String = install
    @Keep fun getKey(hint: String?, identity: String?, socket: Socket?): SecretKey = key
    @Keep fun getKey(hint: String?, identity: String?, engine: SSLEngine?): SecretKey = key
}

object PskTls {
    const val SUITE = "TLS_ECDHE_PSK_WITH_CHACHA20_POLY1305_SHA256"

    /** TLS 1.2, 0xCCAC only, identity = install id, PSK = pair key. A new context each time: nothing to resume. */
    fun engine(install: String, pairKey: ByteArray): SSLEngine {
        val context = SSLContext.getInstance("TLSv1.2")
        context.init(arrayOf<KeyManager>(LinePsk(install, pairKey)), emptyArray(), null)
        return context.createSSLEngine().apply {
            useClientMode = true
            enabledProtocols = arrayOf("TLSv1.2")
            enabledCipherSuites = arrayOf(SUITE)
        }
    }

    val Opener = LineTls { carrier, install, pairKey ->
        EngineStream(engine(install, pairKey), carrier).also { it.handshake() }
    }
}

/**
 * An SSLEngine driven by hand over a ByteStream. Reads cope with records split across
 * chunks and several records in one chunk (BUFFER_UNDERFLOW: read more), a record bigger than
 * the buffer (BUFFER_OVERFLOW: grow), close_notify (CLOSED), and a peer that simply ends
 * (the carrier says null) — `cleanEnd` tells which of the last two it was.
 */
class EngineStream(private val engine: SSLEngine, private val carrier: ByteStream) : ByteStream {
    private var netIn: ByteBuffer = ByteBuffer.allocate(engine.session.packetBufferSize).also { it.flip() }
    private var netOut: ByteBuffer = ByteBuffer.allocate(engine.session.packetBufferSize)
    private var appIn: ByteBuffer = ByteBuffer.allocate(engine.session.applicationBufferSize)
    private var inboundDone = false

    /** True once close_notify arrived; false when the carrier ended without one. */
    var cleanEnd = false
        private set

    suspend fun handshake() {
        try {
            engine.beginHandshake()
            while (true) {
                when (engine.handshakeStatus) {
                    SSLEngineResult.HandshakeStatus.NEED_WRAP -> wrapAndSend(EMPTY)
                    SSLEngineResult.HandshakeStatus.NEED_UNWRAP -> {
                        if (!unwrapOnce()) throw LineFailure.Cut("closed in handshake")
                    }
                    SSLEngineResult.HandshakeStatus.NEED_TASK -> runTasks()
                    else -> return // FINISHED / NOT_HANDSHAKING
                }
            }
        } catch (e: SSLException) {
            throw LineFailure.Cut("tls: ${e.message}")
        }
    }

    override suspend fun send(bytes: ByteArray) {
        val src = ByteBuffer.wrap(bytes)
        try {
            while (src.hasRemaining()) wrapAndSend(src)
        } catch (e: SSLException) {
            throw LineFailure.Cut("tls: ${e.message}")
        }
    }

    /** The next plaintext, or null at close_notify or at the carrier's end. */
    override suspend fun receive(): ByteArray? {
        try {
            while (true) {
                if (appIn.position() > 0) {
                    appIn.flip()
                    val out = ByteArray(appIn.remaining())
                    appIn.get(out)
                    appIn.clear()
                    return out
                }
                if (inboundDone) return null
                if (!unwrapOnce()) return null
            }
        } catch (e: SSLException) {
            throw LineFailure.Cut("tls: ${e.message}")
        }
    }

    /** Everything to the end. */
    suspend fun readAll(limit: Int = 16 * 1024 * 1024): ByteArray {
        val acc = ByteArrayOutputStream()
        while (true) {
            val part = receive() ?: break
            acc.write(part)
            if (acc.size() > limit) throw LineFailure.Cut("too-big")
        }
        return acc.toByteArray()
    }

    /**
     * One unwrap step, reading from the carrier when a record is incomplete.
     * False when there is nothing more to read (close_notify, or the carrier ended).
     */
    private suspend fun unwrapOnce(): Boolean {
        while (true) {
            val r = engine.unwrap(netIn, appIn)
            when (r.status) {
                SSLEngineResult.Status.OK -> {
                    if (r.handshakeStatus == SSLEngineResult.HandshakeStatus.NEED_TASK) runTasks()
                    return true
                }
                SSLEngineResult.Status.CLOSED -> {
                    inboundDone = true
                    cleanEnd = true
                    // answer the close_notify if the engine wants to; the far end may already be gone
                    try {
                        if (engine.handshakeStatus == SSLEngineResult.HandshakeStatus.NEED_WRAP) wrapAndSend(EMPTY)
                    } catch (_: Exception) {
                    }
                    return appIn.position() > 0
                }
                SSLEngineResult.Status.BUFFER_OVERFLOW -> {
                    if (appIn.position() > 0) return true // hand out what is there first
                    appIn = grow(appIn, engine.session.applicationBufferSize)
                }
                SSLEngineResult.Status.BUFFER_UNDERFLOW -> {
                    val more = carrier.receive()
                    if (more == null) {
                        inboundDone = true
                        return appIn.position() > 0
                    }
                    feed(more)
                }
                else -> return false
            }
        }
    }

    private fun feed(more: ByteArray) {
        netIn.compact()
        if (netIn.remaining() < more.size) {
            val bigger = ByteBuffer.allocate(maxOf(netIn.capacity() * 2, netIn.position() + more.size))
            netIn.flip()
            bigger.put(netIn)
            netIn = bigger
        }
        netIn.put(more)
        netIn.flip()
    }

    private suspend fun wrapAndSend(src: ByteBuffer) {
        while (true) {
            netOut.clear()
            val r = engine.wrap(src, netOut)
            when (r.status) {
                SSLEngineResult.Status.BUFFER_OVERFLOW -> netOut = ByteBuffer.allocate(netOut.capacity() * 2)
                else -> {
                    if (r.handshakeStatus == SSLEngineResult.HandshakeStatus.NEED_TASK) runTasks()
                    netOut.flip()
                    if (netOut.hasRemaining()) {
                        val out = ByteArray(netOut.remaining())
                        netOut.get(out)
                        carrier.send(out)
                    }
                    return
                }
            }
        }
    }

    private fun runTasks() {
        while (true) {
            val task = engine.delegatedTask ?: return
            task.run()
        }
    }

    private fun grow(b: ByteBuffer, atLeast: Int): ByteBuffer {
        val bigger = ByteBuffer.allocate(maxOf(b.capacity() * 2, atLeast))
        b.flip()
        bigger.put(b)
        return bigger
    }

    /** Sends close_notify when it still can. Never throws. */
    override fun close() {
        try {
            engine.closeOutbound()
        } catch (_: Exception) {
        }
    }

    /** close_notify, then the carrier's own polite end. */
    override suspend fun finish() {
        close()
        try {
            if (!engine.isOutboundDone) wrapAndSend(EMPTY)
        } catch (_: Exception) {
        }
        carrier.finish()
    }

    private companion object {
        val EMPTY: ByteBuffer = ByteBuffer.allocate(0)
    }
}
