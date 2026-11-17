package co.godecaf.light.line

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/**
 * Bytes in order, both ways: what TLS and the agreement run over.
 * `receive` returns null once the far end is done and everything it sent has been read.
 */
interface ByteStream {
    suspend fun send(bytes: ByteArray)
    suspend fun receive(): ByteArray?

    /** Ends at once. */
    fun close()

    /** Ends politely: for a hallway stream, the spec §8 closing handshake. */
    suspend fun finish() = close()
}

/** One WebSocket, as the stream needs it. Thread-safe; never blocks. */
interface WireSocket {
    fun sendText(text: String): Boolean
    fun sendBinary(bytes: ByteArray): Boolean
    fun close(code: Int)
    fun cancel()
}

/** What a WireSocket tells its stream. `onClosed` may come more than once; the first counts. */
interface WireEvents {
    fun onText(text: String)
    fun onBinary(bytes: ByteArray)

    /** The far end closed (with its code) or the socket failed (code null, the error). */
    fun onClosed(code: Int?, error: Throwable?)
}

/** Spec §6: a 4-byte big-endian chunk number, then 1 to CHUNK_MAX bytes. */
object Chunk {
    const val MAX = 65536
    const val HEADER = 4
    const val WINDOW = 16L

    fun frame(n: Long, payload: ByteArray, from: Int = 0, to: Int = payload.size): ByteArray {
        val len = to - from
        require(len in 1..MAX) { "a chunk is 1 to $MAX bytes" }
        require(n in 1..0xffffffffL)
        val out = ByteArray(HEADER + len)
        out[0] = (n ushr 24).toByte()
        out[1] = (n ushr 16).toByte()
        out[2] = (n ushr 8).toByte()
        out[3] = n.toByte()
        System.arraycopy(payload, from, out, HEADER, len)
        return out
    }

    /** The number and the payload, or null for anything that is not a chunk. */
    fun read(bytes: ByteArray): Pair<Long, ByteArray>? {
        if (bytes.size <= HEADER || bytes.size > HEADER + MAX) return null
        val n = ((bytes[0].toLong() and 0xff) shl 24) or ((bytes[1].toLong() and 0xff) shl 16) or
            ((bytes[2].toLong() and 0xff) shl 8) or (bytes[3].toLong() and 0xff)
        return n to bytes.copyOfRange(HEADER, bytes.size)
    }
}

/** Close codes, spec §10. */
object Close {
    const val NORMAL = 1000
    const val BAD_REQUEST = 4000
    const val NO_ROOM = 4004
    const val OVER_CREDIT = 4008
    const val PEER_LOST = 4010
    const val BUSY = 4029
    const val SLOW_DOWN = 4030
    const val NO_TICKET = 4031

    private val words = mapOf(
        1000 to "closed", 4000 to "bad-request", 4001 to "superseded", 4003 to "room-held",
        4004 to "no-room", 4005 to "no-stream", 4006 to "taken", 4008 to "over-credit",
        4009 to "too-big", 4010 to "peer-lost", 4029 to "busy", 4030 to "slow-down", 4031 to "no-ticket",
    )

    fun word(code: Int?): String = if (code == null) "no close" else words[code] ?: "code $code"
}

/**
 * One stream through the hallway (spec §5–§8), from the dialling end: wait for `open`,
 * then chunks with cumulative credit both ways, then the closing handshake.
 * A mirror of `HallwayStream` in `shell/line.swift`.
 *
 * Every number here is per direction and counts chunks. Sending: `sent` (the last number sent)
 * and `upto` (the far end's credit). Receiving: `expect` (the next number), `consumed`
 * (chunks handed to the reader) and `advertised` (the credit this end gave).
 */
class HallwayStream(
    private val needEveryMs: Long = 5_000,
    private val lingerMs: Long = 10_000,
) : ByteStream, WireEvents {
    private val lock = Any()
    private var ws: WireSocket? = null
    private val pending = ArrayList<String>()

    private var opened = false
    private var ended = false
    private var farClosed = false
    private var farCode: Int? = null
    private var failure: LineFailure? = null

    private var sent = 0L
    private var upto = Chunk.WINDOW
    private var expect = 1L
    private var consumed = 0L
    private var advertised = Chunk.WINDOW
    private val inbox = ArrayDeque<ByteArray>()

    private val openSignal = CompletableDeferred<Outcome>()
    private val inboxSignal = Channel<Unit>(Channel.CONFLATED)
    private val creditSignal = Channel<Unit>(Channel.CONFLATED)

    /** How the dial came out: open, or the far end's close code / the socket's error. */
    class Outcome(val open: Boolean, val code: Int? = null, val error: Throwable? = null)

    /** For the tests and the log. */
    val counters: String
        get() = synchronized(lock) {
            "sent $sent upto $upto expect $expect consumed $consumed advertised $advertised"
        }

    /** The close code the far end gave, once it has gone. */
    val farCloseCode: Int? get() = synchronized(lock) { farCode }

    fun attach(socket: WireSocket) {
        val queued = synchronized(lock) {
            ws = socket
            ArrayList(pending).also { pending.clear() }
        }
        queued.forEach { socket.sendText(it) }
    }

    /** Waits for `open`. Throws the failure the dial came to. */
    suspend fun awaitOpen(timeoutMs: Long) {
        val outcome = withTimeoutOrNull(timeoutMs) { openSignal.await() }
        if (outcome == null) {
            // a station that holds its room but never answers is a station that is not answering
            close()
            throw LineFailure.StationAway()
        }
        if (outcome.open) return
        throw refusal(outcome.code, outcome.error)
    }

    // MARK: the far end's words

    override fun onText(text: String) {
        val m = parse(text) ?: return
        val t = (m["t"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return
        when (t) {
            "open" -> {
                synchronized(lock) {
                    if (opened || ended) return
                    opened = true
                }
                openSignal.complete(Outcome(open = true))
            }
            "credit" -> {
                val u = number(m["upto"]) ?: return
                synchronized(lock) {
                    if (!opened) return
                    if (u > upto) upto = u
                }
                creditSignal.trySend(Unit)
            }
            "need" -> {
                val opened = synchronized(lock) { opened }
                if (opened) grant(always = true)
            }
            else -> Unit // reserved for a later version (spec §4.6)
        }
    }

    override fun onBinary(bytes: ByteArray) {
        val fault: Int? = synchronized(lock) {
            if (ended) return
            val chunk = Chunk.read(bytes)
            when {
                !opened || chunk == null -> Close.BAD_REQUEST
                chunk.first != expect -> Close.BAD_REQUEST
                // spec §6, "What each Mac checks": never past the credit this end gave
                chunk.first > advertised -> Close.OVER_CREDIT
                else -> {
                    expect += 1
                    inbox.addLast(chunk.second)
                    null
                }
            }
        }
        if (fault != null) fail(fault) else inboxSignal.trySend(Unit)
    }

    override fun onClosed(code: Int?, error: Throwable?) {
        val wasOpen = synchronized(lock) {
            if (farClosed) return
            farClosed = true
            farCode = code
            opened
        }
        if (!wasOpen) openSignal.complete(Outcome(open = false, code = code, error = error))
        inboxSignal.trySend(Unit)
        creditSignal.trySend(Unit)
    }

    // MARK: hallway -> reader

    override suspend fun receive(): ByteArray? {
        while (true) {
            var payload: ByteArray? = null
            synchronized(lock) {
                failure?.let { throw it }
                if (inbox.isNotEmpty()) {
                    payload = inbox.removeFirst()
                    consumed += 1
                } else if (farClosed || ended) {
                    return null
                }
            }
            payload?.let {
                grant(always = false)
                return it
            }
            inboxSignal.receive()
        }
    }

    /** Advertise consumed + WINDOW when it has risen by WINDOW / 2, or at once when asked (`need`). */
    private fun grant(always: Boolean) {
        val text = synchronized(lock) {
            if (ended) return
            val want = consumed + Chunk.WINDOW
            if (!always && want - advertised < Chunk.WINDOW / 2) return
            if (want > advertised) advertised = want
            credit(advertised)
        }
        say(text)
    }

    // MARK: writer -> hallway

    override suspend fun send(bytes: ByteArray) {
        var at = 0
        while (at < bytes.size) {
            val end = minOf(bytes.size, at + Chunk.MAX)
            sendChunk(bytes, at, end)
            at = end
        }
    }

    private suspend fun sendChunk(bytes: ByteArray, from: Int, to: Int) {
        while (true) {
            var framed: ByteArray? = null
            var socket: WireSocket? = null
            synchronized(lock) {
                failure?.let { throw it }
                if (ended || farClosed) throw LineFailure.Cut("closed")
                if (sent < upto) {
                    sent += 1
                    framed = Chunk.frame(sent, bytes, from, to)
                    socket = ws
                }
            }
            val out = framed
            if (out != null) {
                if (socket?.sendBinary(out) != true) {
                    fail(null)
                    throw LineFailure.Cut("send")
                }
                return
            }
            // blocked: five seconds, then `need`, and again every five seconds while still blocked
            val freed = withTimeoutOrNull(needEveryMs) {
                while (synchronized(lock) { sent >= upto && failure == null && !ended && !farClosed }) {
                    creditSignal.receive()
                }
            }
            if (freed == null) say(need(synchronized(lock) { sent + 1 }))
        }
    }

    // MARK: the one way out

    /**
     * Spec §8: an end closes only once the far end has consumed everything it sent. `need`
     * once a second, close when a credit says upto >= sent + WINDOW, at most ten seconds.
     */
    override suspend fun finish() {
        var waited = 0L
        while (true) {
            val (done, next) = synchronized(lock) {
                val done = ended || farClosed || failure != null || sent == 0L ||
                    upto >= sent + Chunk.WINDOW || waited >= lingerMs
                done to sent + 1
            }
            if (done) {
                close()
                return
            }
            say(need(next))
            withTimeoutOrNull(1_000) {
                while (synchronized(lock) { upto < sent + Chunk.WINDOW && !farClosed && !ended }) {
                    creditSignal.receive()
                }
            }
            waited += 1_000
        }
    }

    override fun close() {
        val socket = synchronized(lock) {
            if (ended) return
            ended = true
            ws
        }
        if (synchronized(lock) { farClosed }) socket?.cancel() else socket?.close(Close.NORMAL)
        openSignal.complete(Outcome(open = false, code = null, error = null))
        inboxSignal.trySend(Unit)
        creditSignal.trySend(Unit)
    }

    /** A protocol fault: the stream ends with that code (`code` null: the socket itself failed). */
    private fun fail(code: Int?) {
        val socket = synchronized(lock) {
            if (ended) return
            ended = true
            failure = LineFailure.Cut(Close.word(code ?: Close.PEER_LOST))
            inbox.clear()
            ws
        }
        if (code != null) socket?.close(code) else socket?.cancel()
        openSignal.complete(Outcome(open = false, code = code))
        inboxSignal.trySend(Unit)
        creditSignal.trySend(Unit)
    }

    private fun say(text: String) {
        val socket = synchronized(lock) {
            if (ws == null) {
                pending.add(text)
                return
            }
            ws
        }
        socket?.sendText(text)
    }

    companion object {
        fun credit(upto: Long): String = buildJsonObject { put("t", "credit"); put("upto", upto) }.toString()
        fun need(next: Long): String = buildJsonObject { put("t", "need"); put("next", next) }.toString()

        private fun parse(text: String): JsonObject? = try {
            Json.parseToJsonElement(text) as? JsonObject
        } catch (_: Exception) {
            null
        }

        private fun number(e: Any?): Long? {
            val p = e as? JsonPrimitive ?: return null
            if (p.isString) return null
            val n = p.longOrNull ?: p.content.toDoubleOrNull()?.takeIf { it == Math.rint(it) }?.toLong() ?: return null
            return n.takeIf { it in 0..0xffffffffL }
        }

        /** What a close before `open` means for the person (spec §10). */
        fun refusal(code: Int?, error: Throwable?): LineFailure = when (code) {
            null -> if (error != null) LineFailure.NoNetwork(error) else LineFailure.Cut("closed")
            Close.NO_ROOM -> LineFailure.StationAway()
            Close.BUSY -> LineFailure.Busy()
            Close.SLOW_DOWN -> LineFailure.SlowDown()
            Close.NO_TICKET -> LineFailure.NoTicket()
            else -> LineFailure.Cut(Close.word(code))
        }
    }
}
