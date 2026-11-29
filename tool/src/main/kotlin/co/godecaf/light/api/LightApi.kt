package co.godecaf.light.api

import co.godecaf.light.line.Http
import co.godecaf.light.line.Line
import co.godecaf.light.line.LineAnswer
import java.security.SecureRandom
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.longOrNull

/**
 * The list's tabs. For the three conversation lists `wire` is the `view=` value of
 * `/light/threads`; [Codes] is not one of them: it is asked of `/light/codes` ([LightApi.codes]).
 */
enum class ListView(val wire: String) { Important("important"), Unread("unread"), All("all"), Codes("codes") }

/** A verification code that came in on the Mac. Not a conversation: it opens nothing. */
data class CodeRow(
    val code: String,
    /** The sender's name, or its number or short code as the Mac shows it. */
    val from: String,
    /** Unix seconds. */
    val at: Long,
    /** The message, at most 160 characters. */
    val text: String,
)

data class ThreadRow(
    val g: String,
    val name: String,
    val group: Boolean,
    /** Unix seconds. */
    val at: Long,
    val me: Boolean,
    val preview: String,
    val unread: Boolean,
    /** The newest message's kind; Text whenever [preview] has words. */
    val kind: Kind = Kind.Text,
)

data class ThreadPage(
    val limit: Boolean,
    val threads: List<ThreadRow>,
    val more: Boolean,
    /** The station's cursor for the next page, when [more]; null from a station that sends none. */
    val next: String? = null,
)

enum class Kind { Text, Photo, Video, Audio, File }

data class Message(
    val id: Long,
    val me: Boolean,
    /** The sender's name or number; "" on the phone owner's own messages. */
    val who: String,
    val at: Long,
    val text: String,
    val kind: Kind,
)

data class Conversation(
    val g: String,
    val name: String,
    val group: Boolean,
    /** Oldest first. */
    val messages: List<Message>,
    /** Earlier messages exist. */
    val more: Boolean,
    /** Later messages exist (a page opened at a message, or paged forward). */
    val moreAfter: Boolean = false,
)

/** A find result. `g` is "" when there is no conversation yet; `handle` is "" for a group. */
data class Person(val g: String, val handle: String, val name: String, val sub: String)

/** Words found inside a message: which conversation, which message, and the words round the match. */
data class MessageHit(
    val g: String,
    val name: String,
    val group: Boolean,
    val id: Long,
    val me: Boolean,
    val who: String,
    val at: Long,
    val snip: String,
)

/** What a search found: people and conversations by name, then messages by their words. */
data class Found(val people: List<Person>, val messages: List<MessageHit>)

enum class SendState { Sent, Failed, Unconfirmed }

data class SendAnswer(val state: SendState, val error: String = "", val g: String = "")

/**
 * The station answered, but not with what was asked for. Transport problems stay
 * [co.godecaf.light.line.LineFailure]s; these are the HTTP ones.
 */
sealed class ApiProblem(message: String) : Exception(message) {
    /** 402: the station's Decaf is not paid for. */
    class Paywall : ApiProblem("paywall")

    /** 403 on `view=all`: the person turned All off on the Mac. */
    class Limited : ApiProblem("limited")

    /** 404: no such thread or person (or a route this station does not have). */
    class NotFound(val why: String) : ApiProblem("not-found: $why")

    /** 5xx: the engine is up but could not do it (`no-db`, `engine`). */
    class StationTrouble(val status: Int) : ApiProblem("station: $status")

    /** Anything else (400s): a request this build should not have made. */
    class Strange(val status: Int, val why: String) : ApiProblem("strange: $status $why")
}

/** A typed layer over the light door's routes (docs/light-tool-wire.md in the Decaf repo). */
class LightApi(private val line: Line) {

    /** [before] is the previous page's [ThreadPage.next], or (from an older station) the last row's `at`. */
    suspend fun threads(view: ListView, before: String? = null): ThreadPage {
        require(view != ListView.Codes) { "codes are not a thread list" }
        val path = "/light/threads?view=" + Http.enc(view.wire) + (before?.let { "&before=" + Http.enc(it) } ?: "")
        val json = check(line.get(path))
        return ThreadPage(
            limit = bool(json["limit"]),
            threads = arr(json["threads"]).mapNotNull { row(it) },
            more = bool(json["more"]),
            next = str(json["next"]).ifEmpty { null },
        )
    }

    /**
     * The codes that came in on the Mac in the last day, newest first. A Mac without the route
     * answers 404, thrown as [ApiProblem.NotFound]. A row with no code is left out.
     */
    suspend fun codes(): List<CodeRow> {
        val json = check(line.get("/light/codes"))
        return arr(json["codes"]).mapNotNull { e ->
            val o = e as? JsonObject ?: return@mapNotNull null
            val code = str(o["code"]).trim().ifEmpty { return@mapNotNull null }
            CodeRow(code, str(o["from"]), long(o["at"]) ?: 0, str(o["text"]))
        }
    }

    /**
     * One page of a thread: the newest, or the one [before] a message id, [around] one (a search
     * hit), or [after] one. Give at most one.
     */
    suspend fun thread(g: String, before: Long? = null, around: Long? = null, after: Long? = null): Conversation {
        val path = "/light/thread?g=" + Http.enc(g) +
            (before?.let { "&before=$it" } ?: "") +
            (around?.let { "&around=$it" } ?: "") +
            (after?.let { "&after=$it" } ?: "")
        val json = check(line.get(path))
        return Conversation(
            g = str(json["g"]).ifEmpty { g },
            name = str(json["name"]),
            group = bool(json["group"]),
            messages = arr(json["messages"]).mapNotNull { message(it) },
            more = bool(json["more"]),
            moreAfter = bool(json["more_after"]),
        )
    }

    suspend fun find(q: String): Found {
        val json = check(line.get("/light/find?q=" + Http.enc(q)))
        val people = arr(json["results"]).mapNotNull { e ->
            val o = e as? JsonObject ?: return@mapNotNull null
            val p = Person(str(o["g"]), str(o["handle"]), str(o["name"]), str(o["sub"]))
            p.takeIf { it.g.isNotEmpty() || it.handle.isNotEmpty() }
        }
        val messages = arr(json["messages"]).mapNotNull { e ->
            val o = e as? JsonObject ?: return@mapNotNull null
            val g = str(o["g"]).ifEmpty { return@mapNotNull null }
            val id = long(o["id"]) ?: return@mapNotNull null
            MessageHit(g, str(o["name"]), bool(o["group"]), id, bool(o["me"]), str(o["who"]), long(o["at"]) ?: 0, str(o["snip"]))
        }
        return Found(people, messages)
    }

    /** Done on the Mac for this thread, as the desk's Done. Throws as any route does; 404 is no such thread. */
    suspend fun done(g: String) {
        check(line.post("/light/done", linkedMapOf("g" to g)))
    }

    /** Sends into a thread. A `failed` answer comes back as a value, not thrown. */
    suspend fun send(g: String, text: String, nonce: String): SendAnswer =
        sendAnswer(line.post("/light/send", linkedMapOf("g" to g, "text" to text, "nonce" to nonce)))

    /** A first message to a handle with no conversation yet. */
    suspend fun newMessage(handle: String, text: String, nonce: String): SendAnswer =
        sendAnswer(line.post("/light/new", linkedMapOf("handle" to handle, "text" to text, "nonce" to nonce)))

    /** What a send that answered `unconfirmed` came to. An unknown nonce reads as still unconfirmed. */
    suspend fun sent(nonce: String): SendAnswer {
        val answer = line.get("/light/sent?nonce=" + Http.enc(nonce))
        if (answer.status == 404) return SendAnswer(SendState.Unconfirmed, str(answer.json?.get("error")))
        return sendAnswer(answer)
    }

    private fun sendAnswer(answer: LineAnswer): SendAnswer {
        val json = answer.json
        // a 400/404/429 on a send is a send that did not go (429 "slow": retry the same nonce later;
        // 400 "too-long": shorten it); the words are kept either way
        if (answer.status in 400..499 && answer.status != 402 && answer.status != 403 && json != null &&
            json["state"] != null
        ) {
            if (answer.status == 404) throw ApiProblem.NotFound(str(json["error"]))
            return SendAnswer(SendState.Failed, str(json["error"]))
        }
        val ok = check(answer)
        val state = when (str(ok["state"])) {
            "sent" -> SendState.Sent
            "failed" -> SendState.Failed
            else -> SendState.Unconfirmed
        }
        return SendAnswer(state, str(ok["error"]), str(ok["g"]))
    }

    private fun check(answer: LineAnswer): JsonObject {
        val json = answer.json
        when {
            answer.status == 402 -> throw ApiProblem.Paywall()
            json != null && bool(json["paywall"]) -> throw ApiProblem.Paywall()
            answer.status == 403 && json != null && str(json["error"]) == "limited" -> throw ApiProblem.Limited()
            answer.status == 404 -> throw ApiProblem.NotFound(str(json?.get("error")))
            answer.status >= 500 -> throw ApiProblem.StationTrouble(answer.status)
            answer.status != 200 -> throw ApiProblem.Strange(answer.status, str(json?.get("error")))
        }
        return json ?: throw ApiProblem.StationTrouble(answer.status)
    }

    private fun row(e: JsonElement): ThreadRow? {
        val o = e as? JsonObject ?: return null
        val g = str(o["g"]).ifEmpty { return null }
        return ThreadRow(
            g = g,
            name = str(o["name"]),
            group = bool(o["group"]),
            at = long(o["at"]) ?: 0,
            me = bool(o["me"]),
            preview = str(o["preview"]),
            unread = bool(o["unread"]),
            kind = kind(o["kind"]),
        )
    }

    private fun message(e: JsonElement): Message? {
        val o = e as? JsonObject ?: return null
        val id = long(o["id"]) ?: return null
        return Message(id, bool(o["me"]), str(o["who"]), long(o["at"]) ?: 0, str(o["text"]), kind(o["kind"]))
    }

    /** The wire's kind; anything missing or unknown is Text. */
    private fun kind(e: JsonElement?): Kind = when (str(e)) {
        "photo" -> Kind.Photo
        "video" -> Kind.Video
        "audio" -> Kind.Audio
        "file" -> Kind.File
        else -> Kind.Text
    }

    private fun arr(e: JsonElement?): List<JsonElement> = (e as? JsonArray).orEmpty()
    private fun str(e: JsonElement?): String = (e as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
    private fun bool(e: JsonElement?): Boolean = (e as? JsonPrimitive)?.booleanOrNull ?: false
    private fun long(e: JsonElement?): Long? = (e as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull

    companion object {
        private val random = SecureRandom()
        private const val ALPHABET = "abcdefghijklmnopqrstuvwxyz0123456789"

        /** One per press: 24 of [a-z0-9] (the engine takes 6 to 40 letters and digits). */
        fun nonce(): String = buildString { repeat(24) { append(ALPHABET[random.nextInt(ALPHABET.length)]) } }
    }
}
