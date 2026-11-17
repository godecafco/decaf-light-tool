package co.godecaf.light

import co.godecaf.light.line.ByteStream
import co.godecaf.light.line.Chunk
import co.godecaf.light.line.Keeper
import co.godecaf.light.line.LineNet
import co.godecaf.light.line.LineTls
import co.godecaf.light.line.SocketDialer
import co.godecaf.light.line.WireEvents
import co.godecaf.light.line.WireSocket
import java.io.File
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long

/** A WebSocket the test drives by hand: what the stream sent is recorded; the test plays the far end. */
class ScriptedSocket : WireSocket {
    val texts = ArrayList<String>()
    val binaries = ArrayList<ByteArray>()
    var closedWith: Int? = null
    var cancelled = false

    override fun sendText(text: String): Boolean {
        texts += text
        return true
    }

    override fun sendBinary(bytes: ByteArray): Boolean {
        binaries += bytes
        return true
    }

    override fun close(code: Int) {
        closedWith = code
    }

    override fun cancel() {
        cancelled = true
    }

    fun json(i: Int): JsonObject = Json.parseToJsonElement(texts[i]) as JsonObject
    fun jsonTexts(): List<JsonObject> = texts.map { Json.parseToJsonElement(it) as JsonObject }
}

/**
 * A room with a scripted station at the far end: it says `open`, keeps the credit rules both
 * ways (so a stream that breaks them is caught by the stream's own checks, not hidden here),
 * and hands the station script a ByteStream of the phone's bytes.
 */
class FakeRoom(
    private val scope: CoroutineScope,
    /** Close code to refuse each dial with, in order; null = open it. */
    private val refusals: MutableList<Int?> = mutableListOf(),
    private val station: suspend (ByteStream) -> Unit,
) : SocketDialer {
    val dials = ArrayList<Pair<String, String?>>()
    val sockets = ArrayList<Side>()

    override fun dial(url: String, ticket: String?, events: WireEvents): WireSocket {
        dials += url to ticket
        val refusal = if (refusals.isEmpty()) null else refusals.removeAt(0)
        val side = Side(events)
        sockets += side
        if (refusal != null) {
            scope.launch { events.onClosed(refusal, null) }
            return side
        }
        scope.launch {
            events.onText("""{"t":"open","v":1,"window":16,"chunk":65536}""")
            try {
                station(side.peer)
            } finally {
                side.peerDone()
            }
        }
        return side
    }

    /** One stream: the phone's socket on one side, the station's ByteStream on the other. */
    class Side(private val events: WireEvents) : WireSocket {
        private val fromPhone = Channel<ByteArray>(Channel.UNLIMITED)
        private val creditSignal = Channel<Unit>(Channel.CONFLATED)
        private var phoneUpto = Chunk.WINDOW
        private var stationSent = 0L
        private var expect = 1L
        private var consumed = 0L
        var phoneClosed: Int? = null
        var gone = false
        val phoneTexts = ArrayList<String>()

        override fun sendText(text: String): Boolean {
            if (gone) return false
            phoneTexts += text
            val m = Json.parseToJsonElement(text) as JsonObject
            when (m["t"]?.jsonPrimitive?.content) {
                "credit" -> {
                    val u = m["upto"]!!.jsonPrimitive.long
                    if (u > phoneUpto) phoneUpto = u
                    creditSignal.trySend(Unit)
                }
                "need" -> events.onText("""{"t":"credit","upto":${consumed + Chunk.WINDOW}}""")
            }
            return true
        }

        override fun sendBinary(bytes: ByteArray): Boolean {
            if (gone) return false
            val (n, payload) = Chunk.read(bytes) ?: error("not a chunk")
            check(n == expect) { "chunk $n, expected $expect" }
            check(n <= consumed + Chunk.WINDOW) { "phone sent past its credit" }
            expect += 1
            fromPhone.trySend(payload)
            return true
        }

        override fun close(code: Int) {
            phoneClosed = code
            fromPhone.close()
        }

        override fun cancel() {
            if (phoneClosed == null) phoneClosed = -1
            fromPhone.close()
        }

        fun peerDone() {
            if (gone) return
            gone = true
            events.onClosed(1000, null)
        }

        val peer = object : ByteStream {
            override suspend fun send(bytes: ByteArray) {
                var at = 0
                while (at < bytes.size) {
                    val end = minOf(bytes.size, at + Chunk.MAX)
                    while (stationSent >= phoneUpto) creditSignal.receive()
                    stationSent += 1
                    events.onBinary(Chunk.frame(stationSent, bytes, at, end))
                    at = end
                }
            }

            override suspend fun receive(): ByteArray? {
                val r = fromPhone.receiveCatching().getOrNull() ?: return null
                consumed += 1
                // grant as generously as the rules allow, at once
                events.onText("""{"t":"credit","upto":${consumed + Chunk.WINDOW}}""")
                return r
            }

            override fun close() = peerDone()
        }
    }
}

/** No TLS at all: the request goes over the carrier as it is. */
val PlainTls = LineTls { carrier, _, _ -> carrier }

fun testNet(
    dialer: SocketDialer,
    io: CoroutineContext,
    clock: () -> Long = { 1_700_000_000_000L },
    keeper: Keeper = Keeper { _, _ -> null },
) = LineNet(dialer = dialer, keeper = keeper, tls = PlainTls, clock = clock, io = io, busyPauseMs = 2_000)

fun resource(name: String): String =
    Thread.currentThread().contextClassLoader!!.getResourceAsStream(name)!!.use { String(it.readBytes()) }

fun wordsText(): String = File("src/main/assets/words.txt").readText()

fun hexBytes(s: String): ByteArray = ByteArray(s.length / 2) { s.substring(2 * it, 2 * it + 2).toInt(16).toByte() }

/** A ticket shaped like the keeper's, with a signature nobody checks here. */
fun ticket(room: String, exp: Long, kind: String = "pair", salt: Int = 0): String {
    val payload = """{"v":1,"room":"$room","kind":"$kind","exp":$exp}"""
    return "dht1." + co.godecaf.light.line.Derive.base64url(payload.toByteArray()) + "." +
        co.godecaf.light.line.Derive.base64url(ByteArray(64) { (it + salt).toByte() })
}
