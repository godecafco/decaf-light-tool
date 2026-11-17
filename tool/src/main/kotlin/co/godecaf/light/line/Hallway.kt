package co.godecaf.light.line

import java.net.URI
import java.util.concurrent.TimeUnit
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString

/** Why a request over the line did not come back. One plain line each in the UI. */
sealed class LineFailure(message: String, cause: Throwable? = null) : Exception(message, cause) {
    /** The hallway could not be reached at all: no network, or no route to it. */
    class NoNetwork(cause: Throwable? = null) : LineFailure("no-network", cause)

    /** The station is not in its room (4004 no-room, or it never answered the call). */
    class StationAway : LineFailure("station-away")

    /** The room is past its limits (4029 busy), after one retry. */
    class Busy : LineFailure("busy")

    /** This address opened too many room connections this minute (4030 slow-down). */
    class SlowDown : LineFailure("slow-down")

    /** The away road is closed to this phone right now (4031 no-ticket, after the spec §3 retries). */
    class NoTicket : LineFailure("no-ticket")

    /** The stream ended part-way, or the far end broke the protocol. */
    class Cut(val why: String) : LineFailure("cut: $why")

    /** The book holds no station. */
    class NotPaired : LineFailure("not-paired")
}

/** A hallway ticket's payload, read (spec §3). This end never checks the signature; the hallway does. */
class Ticket(val text: String, val room: String, val kind: String, val exp: Long) {
    companion object {
        const val PREFIX = "dht1."
        const val MAX = 512
        const val HEADER = "X-Decaf-Ticket"

        fun read(s: String): Ticket? {
            if (!s.startsWith(PREFIX) || s.length > MAX) return null
            val parts = s.substring(PREFIX.length).split('.')
            if (parts.size != 2) return null
            val sig = Derive.unbase64url(parts[1]) ?: return null
            if (sig.size != 64) return null
            val body = Derive.unbase64url(parts[0]) ?: return null
            val p = try {
                Json.parseToJsonElement(String(body, Charsets.UTF_8)) as? JsonObject
            } catch (_: Exception) {
                null
            } ?: return null
            if (int(p["v"]) != 1L) return null
            val room = str(p["room"]) ?: return null
            if (room.length != 43 || Derive.unbase64url(room)?.size != 32) return null
            val kind = str(p["kind"]) ?: return null
            if (kind != "pair" && kind != "code") return null
            val exp = int(p["exp"]) ?: return null
            if (exp <= 0) return null
            return Ticket(s, room, kind, exp)
        }

        /** The live ticket for `room` with the longest left, not one held back; null for none. */
        fun pick(room: String, tickets: List<String>, nowSeconds: Long, heldBack: Set<String> = emptySet()): String? =
            tickets.asSequence()
                .filter { it !in heldBack }
                .mapNotNull { read(it) }
                .filter { it.room == room && it.exp > nowSeconds }
                .maxByOrNull { it.exp }?.text

        /** The station's tickets merged into the book's: pair tickets only, live, one per room, the newest four. */
        fun merge(had: List<String>, fresh: List<String>, nowSeconds: Long): List<String> {
            val best = LinkedHashMap<String, Ticket>()
            for (text in had + fresh) {
                val t = read(text) ?: continue
                if (t.kind != "pair" || t.exp <= nowSeconds) continue
                val b = best[t.room]
                if (b != null && b.exp >= t.exp) continue
                best[t.room] = t
            }
            return best.values.sortedByDescending { it.exp }.take(4).map { it.text }
        }

        private fun str(e: Any?): String? = (e as? JsonPrimitive)?.takeIf { it.isString }?.content

        private fun int(e: Any?): Long? = (e as? JsonPrimitive)?.takeIf { !it.isString }?.let {
            if (it.content == "true" || it.content == "false") null else it.longOrNull
        }
    }
}

/** Which addresses this end will dial. */
object Address {
    private val localHosts = setOf("127.0.0.1", "localhost", "10.0.2.2")

    /** `wss://` and a host, an optional port, nothing after it; `ws://` to a loopback host only when allowed (tests). */
    fun validHallway(s: String, allowLocal: Boolean = false): Boolean {
        val u = uri(s) ?: return false
        if (s.length > 255 || u.host.isNullOrEmpty() || u.rawUserInfo != null || u.rawQuery != null ||
            u.rawFragment != null || !(u.rawPath.isNullOrEmpty() || u.rawPath == "/")
        ) {
            return false
        }
        return when (u.scheme) {
            "wss" -> true
            "ws" -> allowLocal && u.host in localHosts && u.port > 0
            else -> false
        }
    }

    /** `https://` and a host, no trailing slash, no path; `http://` to a loopback host only when allowed (tests). */
    fun validKeeper(s: String, allowLocal: Boolean = false): Boolean {
        val u = uri(s) ?: return false
        if (s.length > 255 || u.host.isNullOrEmpty() || u.rawUserInfo != null || u.rawQuery != null ||
            u.rawFragment != null || !u.rawPath.isNullOrEmpty() || s.endsWith("/")
        ) {
            return false
        }
        return when (u.scheme) {
            "https" -> true
            "http" -> allowLocal && u.host in localHosts && u.port > 0
            else -> false
        }
    }

    private fun uri(s: String): URI? = try {
        URI(s)
    } catch (_: Exception) {
        null
    }
}

/** Opens one WebSocket. The OkHttp one is the real road; the tests script their own. */
fun interface SocketDialer {
    fun dial(url: String, ticket: String?, events: WireEvents): WireSocket
}

/** The keeper's pickup (spec §3): the ticket for `room`, by the room's name, or null. */
fun interface Keeper {
    suspend fun pickup(keeperUrl: String, room: String): String?
}

/**
 * Everything the line needs from the world, in one place so the tests can replace it.
 * `allowLocal` lets a test point at a hallway and keeper on loopback; a shipped tool never sets it.
 */
class LineNet(
    val dialer: SocketDialer = OkHttpLine.dialer,
    val keeper: Keeper = OkHttpLine.keeper,
    val tls: LineTls = PskTls.Opener,
    val clock: () -> Long = { System.currentTimeMillis() },
    val io: CoroutineContext = Dispatchers.IO,
    val allowLocal: Boolean = false,
    val openTimeoutMs: Long = 12_000,
    val busyPauseMs: Long = 2_000,
)

/**
 * Dials streams into rooms and keeps the spec §3 ticket rules: a ticket that was refused is
 * held back for ten minutes and the dial tried once at once without it; with none sent, one
 * pickup from the keeper (at most once a room in ten minutes) and one more try with what it
 * brings; otherwise the away road is left alone for five minutes. `busy` is retried once after
 * a short pause. Never a storm.
 */
class Hallway(private val net: LineNet) {
    private val lock = Any()
    private val heldBack = HashMap<String, Long>()
    private val pickedAt = HashMap<String, Long>()
    private var shutUntil = 0L
    private var shutTickets: Set<String> = emptySet()

    /**
     * An open stream into `room`. `tickets` are the ones this end holds; `keep` is told of a
     * ticket the keeper handed over, so the caller can put it in its book.
     */
    suspend fun open(
        base: String,
        room: String,
        tickets: List<String>,
        keeperUrl: String,
        keep: suspend (String) -> Unit = {},
    ): HallwayStream {
        if (!Address.validHallway(base, net.allowLocal)) throw LineFailure.NoNetwork()
        val url = base.trimEnd('/') + "/v1/rooms/$room/streams"
        var held = tickets
        synchronized(lock) {
            if (net.clock() < shutUntil && (held.toSet() - shutTickets).isEmpty()) throw LineFailure.NoTicket()
        }
        var ticket = pickTicket(room, held)
        var busyTried = false
        var withoutTried = false
        var pickupTried = false
        while (true) {
            try {
                return dialOnce(url, ticket)
            } catch (f: LineFailure.Busy) {
                if (busyTried) throw f
                busyTried = true
                delay(net.busyPauseMs)
            } catch (f: LineFailure.NoTicket) {
                val sent = ticket
                if (sent != null) {
                    synchronized(lock) { heldBack[sent] = net.clock() }
                    if (withoutTried) throw f
                    withoutTried = true
                    ticket = null
                    continue
                }
                if (!pickupTried) {
                    pickupTried = true
                    val got = pickUp(keeperUrl, room)
                    if (got != null) {
                        keep(got)
                        held = held + got
                        val usable = pickTicket(room, listOf(got))
                        if (usable != null) {
                            ticket = usable
                            continue
                        }
                    }
                }
                synchronized(lock) {
                    shutUntil = net.clock() + SHUT_MS
                    shutTickets = held.toSet()
                }
                throw f
            }
        }
    }

    private suspend fun dialOnce(url: String, ticket: String?): HallwayStream {
        val stream = HallwayStream()
        val socket = try {
            net.dialer.dial(url, ticket, stream)
        } catch (e: Exception) {
            throw LineFailure.NoNetwork(e)
        }
        stream.attach(socket)
        stream.awaitOpen(net.openTimeoutMs)
        return stream
    }

    private fun pickTicket(room: String, tickets: List<String>): String? = synchronized(lock) {
        val now = net.clock()
        heldBack.entries.removeAll { now - it.value >= HOLD_BACK_MS }
        Ticket.pick(room, tickets, now / 1000, heldBack.keys)
    }

    private suspend fun pickUp(keeperUrl: String, room: String): String? {
        if (!Address.validKeeper(keeperUrl, net.allowLocal)) return null
        val allowed = synchronized(lock) {
            val now = net.clock()
            val last = pickedAt[room]
            if (last != null && now - last < HOLD_BACK_MS) {
                false
            } else {
                pickedAt[room] = now
                true
            }
        }
        if (!allowed) return null
        val text = try {
            net.keeper.pickup(keeperUrl, room)
        } catch (_: Exception) {
            null
        } ?: return null
        val t = Ticket.read(text) ?: return null
        return text.takeIf { t.room == room && t.exp > net.clock() / 1000 }
    }

    companion object {
        const val HOLD_BACK_MS = 10 * 60 * 1000L
        const val SHUT_MS = 5 * 60 * 1000L
    }
}

/** The real road: OkHttp, with no `Origin` and no `permessage-deflate` (spec §3). */
object OkHttpLine {
    /** Must be an application interceptor: OkHttp leaves network interceptors out of WebSocket calls. */
    private object NoDeflate : Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response =
            chain.proceed(chain.request().newBuilder().removeHeader("Sec-WebSocket-Extensions").build())
    }

    val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .addInterceptor(NoDeflate)
            .connectTimeout(10, TimeUnit.SECONDS)
            .pingInterval(25, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false)
            .build()
    }

    private val keeperClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .callTimeout(8, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false)
            .build()
    }

    val dialer = SocketDialer { url, ticket, events ->
        val request = Request.Builder().url(url).apply {
            if (ticket != null) header(Ticket.HEADER, ticket)
        }.build()
        val socket = client.newWebSocket(
            request,
            object : WebSocketListener() {
                override fun onMessage(webSocket: WebSocket, text: String) = events.onText(text)
                override fun onMessage(webSocket: WebSocket, bytes: ByteString) = events.onBinary(bytes.toByteArray())
                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    events.onClosed(code, null)
                    webSocket.close(Close.NORMAL, null)
                }
                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = events.onClosed(code, null)
                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) =
                    events.onClosed(null, t)
            },
        )
        object : WireSocket {
            override fun sendText(text: String) = socket.send(text)
            override fun sendBinary(bytes: ByteArray) = socket.send(bytes.toByteString())
            override fun close(code: Int) {
                socket.close(code, null)
            }
            override fun cancel() = socket.cancel()
        }
    }

    val keeper = Keeper { keeperUrl, room ->
        withContext(Dispatchers.IO) {
            val body = buildJsonObject { put("room", room) }.toString()
                .toRequestBody("application/json".toMediaType())
            val request = Request.Builder()
                .url("$keeperUrl/v1/hallway/pickup")
                .header("Accept", "application/json")
                .post(body)
                .build()
            keeperClient.newCall(request).execute().use { response ->
                if (response.code != 200) return@withContext null
                val bytes = response.body.source().let { src ->
                    src.request(4097)
                    if (src.buffer.size > 4096) return@withContext null
                    src.buffer.readByteArray()
                }
                val obj = try {
                    Json.parseToJsonElement(String(bytes, Charsets.UTF_8)) as? JsonObject
                } catch (_: Exception) {
                    null
                }
                (obj?.get("ticket") as? JsonPrimitive)?.takeIf { it.isString }?.content
            }
        }
    }
}
