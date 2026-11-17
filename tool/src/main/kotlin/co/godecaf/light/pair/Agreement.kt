package co.godecaf.light.pair

import co.godecaf.light.line.Address
import co.godecaf.light.line.ByteStream
import co.godecaf.light.line.Derive
import co.godecaf.light.line.Hallway
import co.godecaf.light.line.LineFailure
import co.godecaf.light.line.LineNet
import co.godecaf.light.store.Book
import co.godecaf.light.store.Pairing
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

sealed class PairResult {
    /** Paired; the book holds the station now. */
    data class Paired(val pairing: Pairing) : PairResult()

    /**
     * The station said no, or could not prove it had the code. `reason` is the station's own
     * `why` ("link-closed", ...), "refused", "timeout", or "mismatch" (a key or code proof that
     * did not check out, or a different station from the one in the QR).
     */
    data class Refused(val reason: String) : PairResult()

    data class Failed(val failure: LineFailure) : PairResult()
}

/** Length-prefixed frames (4 bytes big-endian, then the payload), as `Frame` in shell/line.swift. */
class Frames(private val stream: ByteStream) {
    private var buffer = ByteArray(0)

    suspend fun send(payload: ByteArray) {
        require(payload.size <= LIMIT)
        val n = payload.size
        stream.send(byteArrayOf((n ushr 24).toByte(), (n ushr 16).toByte(), (n ushr 8).toByte(), n.toByte()) + payload)
    }

    /** The next frame, or null when the stream ended first or announced one over the limit. */
    suspend fun receive(): ByteArray? {
        val head = take(4) ?: return null
        val n = ((head[0].toInt() and 0xff) shl 24) or ((head[1].toInt() and 0xff) shl 16) or
            ((head[2].toInt() and 0xff) shl 8) or (head[3].toInt() and 0xff)
        if (n < 0 || n > LIMIT) return null
        if (n == 0) return ByteArray(0)
        return take(n)
    }

    private suspend fun take(n: Int): ByteArray? {
        while (buffer.size < n) {
            val more = stream.receive() ?: return null
            buffer += more
        }
        val out = buffer.copyOf(n)
        buffer = buffer.copyOfRange(n, buffer.size)
        return out
    }

    companion object {
        const val LIMIT = 64 * 1024
    }
}

/** What the agreement came to, before anything is written. */
internal sealed class Agreed {
    class Allowed(val pairing: Pairing) : Agreed()
    class No(val reason: String) : Agreed()
}

/**
 * The long-code agreement, exactly as the window runs it over the hallway (line.swift's
 * `windowAgreement` / `windowHello`): commitment, reveal, hello with `code_mac`, answer — and
 * the station's `code_mac` and install id checked before anything is kept. The stream is the
 * code room's; the caller opens and ends it.
 */
internal suspend fun agree(
    stream: ByteStream,
    qr: QrPayload,
    words: Words,
    deviceName: String,
    installId: String = Derive.newInstallId(),
    myPrivate: ByteArray = Derive.newPrivateKey(),
): Agreed {
    val frames = Frames(stream)
    val mine = Derive.publicKey(myPrivate)
    frames.send(Derive.commitment(mine))
    val theirCommitment = frames.receive() ?: throw LineFailure.Cut("no commitment")
    if (theirCommitment.size != 32) return Agreed.No("mismatch")
    frames.send(mine)
    val theirs = frames.receive() ?: throw LineFailure.Cut("no key")
    if (!Derive.same(Derive.commitment(theirs), theirCommitment)) return Agreed.No("mismatch")
    val pair = Derive.pair(myPrivate, theirs, words.list) ?: return Agreed.No("mismatch")
    val hello = buildJsonObject {
        put("install", installId)
        put("name", deviceName)
        put("words", pair.words)
        put("code_mac", Derive.codeMac(qr.code, "window", pair.transcript))
    }
    frames.send(hello.toString().toByteArray(Charsets.UTF_8))
    val blob = frames.receive() ?: throw LineFailure.Cut("no answer")
    val answer = try {
        Json.parseToJsonElement(String(blob, Charsets.UTF_8)) as? JsonObject
    } catch (_: Exception) {
        null
    } ?: throw LineFailure.Cut("unreadable answer")
    val state = str(answer["state"]) ?: throw LineFailure.Cut("unreadable answer")
    if (state != "allowed") {
        val why = str(answer["why"]).orEmpty().take(32)
        return Agreed.No(if (state == "refused" && why.isNotEmpty()) why else state)
    }
    // the station proves it had the code too, or nothing is written for it
    val expected = Derive.codeMac(qr.code, "station", pair.transcript)
    if (!Derive.sameMac(str(answer["code_mac"]).orEmpty(), expected)) return Agreed.No("mismatch")
    val station = str(answer["install"]).orEmpty()
    if (!Derive.validInstall(station) || station != qr.station) return Agreed.No("mismatch")
    val handed = str(answer["hallway"]).orEmpty()
    val epoch = (answer["room_epoch"] as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull
        ?.takeIf { it in 0..Int.MAX_VALUE }?.toInt() ?: 0
    return Agreed.Allowed(
        Pairing(
            installId = installId,
            stationId = station,
            pairKey = pair.pairKey,
            hallwayUrl = if (Address.validHallway(handed)) handed else qr.hallway,
            keeperUrl = qr.keeper,
            roomEpoch = epoch,
            tickets = emptyList(),
            stationName = str(answer["name"]).orEmpty().take(64),
        ),
    )
}

private fun str(e: Any?): String? = (e as? JsonPrimitive)?.takeIf { it.isString }?.content

/**
 * Pairs this phone with the station whose QR was scanned: a stream in the code's own room
 * (spec §2), the agreement inside it, and the station written into the book only once both
 * proofs check. Nobody in the code's room yet (the station opens it within a poll of showing
 * the code) is tried five times, four seconds apart — fifteen after a slow-down.
 */
suspend fun pair(
    qr: QrPayload,
    book: Book,
    words: Words,
    deviceName: String = "Light Phone",
    net: LineNet = LineNet(),
): PairResult = withContext(net.io) {
    val hallway = Hallway(net)
    val room = Derive.codeRoom(qr.code)
    val codeTickets = ArrayList<String>()
    var last: LineFailure = LineFailure.StationAway()
    for (attempt in 1..TRIES) {
        val stream = try {
            hallway.open(qr.hallway, room, codeTickets.toList(), qr.keeper) { codeTickets.add(it) }
        } catch (f: LineFailure) {
            val pause = when (f) {
                is LineFailure.StationAway, is LineFailure.Busy -> 4_000L
                is LineFailure.SlowDown -> 15_000L
                else -> return@withContext PairResult.Failed(f)
            }
            last = f
            if (attempt < TRIES) delay(pause)
            continue
        }
        val outcome = try {
            withTimeoutOrNull(AGREEMENT_MS) { agree(stream, qr, words, deviceName) }
                ?: throw LineFailure.Cut("timeout")
        } catch (f: LineFailure) {
            stream.close()
            return@withContext PairResult.Failed(f)
        } catch (e: Exception) {
            stream.close()
            return@withContext PairResult.Failed(LineFailure.Cut(e.message ?: "error"))
        }
        stream.finish()
        return@withContext when (outcome) {
            is Agreed.Allowed -> {
                book.write(outcome.pairing)
                PairResult.Paired(outcome.pairing)
            }
            is Agreed.No -> PairResult.Refused(outcome.reason)
        }
    }
    PairResult.Failed(last)
}

private const val TRIES = 5

/** The hello is answered once the station's engine has redeemed the code: seconds, not minutes. */
private const val AGREEMENT_MS = 60_000L
