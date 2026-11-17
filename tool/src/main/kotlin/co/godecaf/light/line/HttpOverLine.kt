package co.godecaf.light.line

import co.godecaf.light.store.Book
import co.godecaf.light.store.Pairing
import java.io.ByteArrayOutputStream
import java.net.URLEncoder
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull

/** One answer from the station's light door. `json` is null for an empty or non-JSON body (a 404 has none). */
data class LineAnswer(val status: Int, val json: JsonObject?)

/** What the screens need from the line: one request, one answer. [LineClient] is the real one. */
interface Line {
    suspend fun get(path: String): LineAnswer
    suspend fun post(path: String, form: Map<String, String>): LineAnswer
}

/** A parsed HTTP/1.x response. */
class HttpResponse(val status: Int, val headers: Map<String, String>, val body: ByteArray)

object Http {
    const val HOST = "127.0.0.1:8898"

    fun get(path: String): ByteArray =
        ("GET $path HTTP/1.0\r\nHost: $HOST\r\nAccept: application/json\r\nConnection: close\r\n\r\n")
            .toByteArray(Charsets.UTF_8)

    fun post(path: String, form: Map<String, String>): ByteArray {
        val body = form(form).toByteArray(Charsets.UTF_8)
        val head = "POST $path HTTP/1.0\r\nHost: $HOST\r\nAccept: application/json\r\n" +
            "Content-Type: application/x-www-form-urlencoded\r\nContent-Length: ${body.size}\r\n" +
            "Connection: close\r\n\r\n"
        return head.toByteArray(Charsets.UTF_8) + body
    }

    /** application/x-www-form-urlencoded, in the map's order. */
    fun form(form: Map<String, String>): String =
        form.entries.joinToString("&") { (k, v) -> enc(k) + "=" + enc(v) }

    /** For building query strings: `path?view=` + Http.enc(view). */
    fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")

    /**
     * Status, headers and body. The body runs to Content-Length when there is one (fewer bytes
     * is a cut), else to the end. Null when the head never finished.
     */
    fun parse(raw: ByteArray): HttpResponse? {
        val split = indexOf(raw, CRLFCRLF)
        if (split < 0) return null
        val head = String(raw, 0, split, Charsets.ISO_8859_1).split("\r\n")
        val statusLine = head.first().split(' ', limit = 3)
        if (statusLine.size < 2 || !statusLine[0].startsWith("HTTP/1.")) return null
        val status = statusLine[1].toIntOrNull() ?: return null
        if (status !in 100..599) return null
        val headers = LinkedHashMap<String, String>()
        for (line in head.drop(1)) {
            val colon = line.indexOf(':')
            if (colon <= 0) continue
            headers[line.substring(0, colon).trim().lowercase()] = line.substring(colon + 1).trim()
        }
        var body = raw.copyOfRange(split + 4, raw.size)
        val length = headers["content-length"]
        if (length != null) {
            val n = length.toIntOrNull() ?: return null
            if (n < 0 || body.size < n) return null
            body = body.copyOf(n)
        }
        return HttpResponse(status, headers, body)
    }

    fun json(body: ByteArray): JsonObject? {
        if (body.isEmpty()) return null
        return try {
            Json.parseToJsonElement(String(body, Charsets.UTF_8)) as? JsonObject
        } catch (_: Exception) {
            null
        }
    }

    private val CRLFCRLF = byteArrayOf(13, 10, 13, 10)

    private fun indexOf(hay: ByteArray, needle: ByteArray): Int {
        outer@ for (i in 0..hay.size - needle.size) {
            for (j in needle.indices) if (hay[i + j] != needle[j]) continue@outer
            return i
        }
        return -1
    }
}

/**
 * Plain HTTP to the station's light door, one stream and one TLS session per request
 * (the wire contract in docs/plans/2026-11-16-001-feat-light-phone-tool-plan.md).
 * Every answer's `"line"` object updates the book; a new room epoch takes effect on the
 * next request. Transport problems are thrown as [LineFailure].
 */
class LineClient(
    private val book: Book,
    private val net: LineNet = LineNet(),
) : Line {
    private val hallway = Hallway(net)

    override suspend fun get(path: String): LineAnswer = request(Http.get(path))

    override suspend fun post(path: String, form: Map<String, String>): LineAnswer = request(Http.post(path, form))

    private suspend fun request(bytes: ByteArray): LineAnswer = withContext(net.io) {
        val p = book.read() ?: throw LineFailure.NotPaired()
        val room = Derive.room(p.pairKey, p.roomEpoch)
        val stream = hallway.open(p.hallwayUrl, room, p.tickets, p.keeperUrl) { picked ->
            book.update { it.copy(tickets = Ticket.merge(it.tickets, listOf(picked), net.clock() / 1000)) }
        }
        val raw: ByteArray
        var clean = true
        try {
            val plain = net.tls.open(stream, p.installId, p.pairKey)
            plain.send(bytes)
            val acc = ByteArrayOutputStream()
            while (true) {
                val part = plain.receive() ?: break
                acc.write(part)
                if (acc.size() > MAX_ANSWER) throw LineFailure.Cut("too-big")
            }
            raw = acc.toByteArray()
            if (plain is EngineStream) clean = plain.cleanEnd
            plain.finish()
        } catch (f: LineFailure) {
            stream.close()
            throw f
        } catch (e: Exception) {
            stream.close()
            throw LineFailure.Cut(e.message ?: "error")
        }
        val response = Http.parse(raw) ?: throw LineFailure.Cut("short answer")
        val json = Http.json(response.body)
        // read to the end with no Content-Length: a JSON body that does not parse, from a far
        // end that went without close_notify, is an answer cut part-way
        if (json == null && !clean && response.body.isNotEmpty() &&
            response.headers["content-type"].orEmpty().startsWith("application/json")
        ) {
            throw LineFailure.Cut("short answer")
        }
        json?.get("line")?.let { line -> if (line is JsonObject) learn(line) }
        LineAnswer(response.status, json)
    }

    /** The `"line"` facts into the book: hallway, room epoch, this phone's tickets, keeper. */
    private suspend fun learn(line: JsonObject) {
        val now = net.clock() / 1000
        book.update { learnInto(it, line, now, net.allowLocal) }
    }

    companion object {
        const val MAX_ANSWER = 8 * 1024 * 1024

        fun learnInto(p: Pairing, line: JsonObject, nowSeconds: Long, allowLocal: Boolean = false): Pairing {
            var out = p
            str(line["hallway"])?.let { if (Address.validHallway(it, allowLocal)) out = out.copy(hallwayUrl = it) }
            (line["room_epoch"] as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull?.let {
                if (it in 0..Int.MAX_VALUE) out = out.copy(roomEpoch = it.toInt())
            }
            (line["hallway_tickets"] as? JsonArray)?.let { arr ->
                val fresh = arr.mapNotNull { str(it) }
                out = out.copy(tickets = Ticket.merge(out.tickets, fresh, nowSeconds))
            }
            str(line["keeper"])?.let { if (Address.validKeeper(it, allowLocal)) out = out.copy(keeperUrl = it) }
            return out
        }

        private fun str(e: Any?): String? = (e as? JsonPrimitive)?.takeIf { it.isString }?.content
    }
}
