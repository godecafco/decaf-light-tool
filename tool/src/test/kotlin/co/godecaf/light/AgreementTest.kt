package co.godecaf.light

import co.godecaf.light.line.ByteStream
import co.godecaf.light.line.Derive
import co.godecaf.light.line.Keeper
import co.godecaf.light.line.LineFailure
import co.godecaf.light.pair.Frames
import co.godecaf.light.pair.PairResult
import co.godecaf.light.pair.QrPayload
import co.godecaf.light.pair.Words
import co.godecaf.light.pair.pair
import co.godecaf.light.store.MemoryBook
import java.net.URLEncoder
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

class AgreementTest {
    private val words = Words.parse(wordsText())!!
    private val code = "ABCDEFGH1JK1MNPQRSTVWXYZ01"
    private val station = "0123456789abcdef"
    private val qr = QrPayload.parse(
        "decaf://light?v=1&c=ABCD-EFGH-1JK1-MNPQ-RSTV-WXYZ-01&s=$station" +
            "&h=${URLEncoder.encode("wss://hallway.example", "UTF-8")}&k=${URLEncoder.encode("https://keeper.example", "UTF-8")}",
    )!!

    /** What the scripted station saw, and the key it agreed on. */
    class Seen {
        var hello: JsonObject? = null
        var pairKey: ByteArray? = null
    }

    /**
     * The station's half of line.swift's `runAgreement`/`codeAsk`/`allow`, scripted:
     * commitment, reveal, the hello's words and code_mac checked, then the answer.
     */
    private fun station(
        seen: Seen,
        answerMac: (ByteArray) -> String = { Derive.codeMac(code, "station", it) },
        answerInstall: String = station,
        refuse: String? = null,
    ): suspend (ByteStream) -> Unit = { s ->
        val frames = Frames(s)
        val mine = Derive.newPrivateKey()
        val pub = Derive.publicKey(mine)
        frames.send(Derive.commitment(pub))
        val theirCommitment = frames.receive()!!
        frames.send(pub)
        val theirs = frames.receive()!!
        check(Derive.same(Derive.commitment(theirs), theirCommitment))
        val agreed = Derive.pair(mine, theirs, words.list)!!
        val hello = Json.parseToJsonElement(String(frames.receive()!!)) as JsonObject
        seen.hello = hello
        check(hello["words"]!!.jsonPrimitive.content == agreed.words) { "the words did not match" }
        check(Derive.sameMac(hello["code_mac"]!!.jsonPrimitive.content, Derive.codeMac(code, "window", agreed.transcript)))
        seen.pairKey = agreed.pairKey
        val answer = if (refuse != null) {
            buildJsonObject { put("state", "refused"); put("why", refuse) }
        } else {
            buildJsonObject {
                put("state", "allowed")
                put("install", answerInstall)
                put("name", "Studio Mac")
                put("line", 0)
                put("hallway", "wss://hallway.example")
                put("room_epoch", 2)
                put("code_mac", answerMac(agreed.transcript))
            }
        }
        frames.send(answer.toString().toByteArray())
    }

    @Test
    fun theHappyPath() = runTest {
        val seen = Seen()
        val room = FakeRoom(backgroundScope, station = station(seen))
        val book = MemoryBook()
        val result = pair(qr, book, words, net = testNet(room, EmptyCoroutineContext))
        val paired = assertIs<PairResult.Paired>(result).pairing
        assertEquals("wss://hallway.example/v1/rooms/${Derive.codeRoom(code)}/streams", room.dials.single().first)
        val hello = assertNotNull(seen.hello)
        assertEquals(setOf("install", "name", "words", "code_mac"), hello.keys)
        assertEquals("Light Phone", hello["name"]!!.jsonPrimitive.content)
        val install = hello["install"]!!.jsonPrimitive.content
        assertTrue(Regex("[0-9a-f]{16}").matches(install))
        assertEquals(paired, book.read())
        assertEquals(install, paired.installId)
        assertEquals(station, paired.stationId)
        assertEquals("Studio Mac", paired.stationName)
        assertEquals(Derive.hex(seen.pairKey!!), Derive.hex(paired.pairKey))
        assertEquals(2, paired.roomEpoch)
        assertEquals("wss://hallway.example", paired.hallwayUrl)
        assertEquals("https://keeper.example", paired.keeperUrl)
    }

    @Test
    fun aStationThatCannotProveTheCodeWritesNothing() = runTest {
        val room = FakeRoom(backgroundScope, station = station(Seen(), answerMac = { "00".repeat(32) }))
        val book = MemoryBook()
        assertEquals(PairResult.Refused("mismatch"), pair(qr, book, words, net = testNet(room, EmptyCoroutineContext)))
        assertNull(book.read())
    }

    @Test
    fun aMacThatAnswersForAnotherStationWritesNothing() = runTest {
        val room = FakeRoom(backgroundScope, station = station(Seen(), answerInstall = "fedcba9876543210"))
        val book = MemoryBook()
        assertEquals(PairResult.Refused("mismatch"), pair(qr, book, words, net = testNet(room, EmptyCoroutineContext)))
        assertNull(book.read())
    }

    @Test
    fun aRefusalCarriesItsWhy() = runTest {
        val room = FakeRoom(backgroundScope, station = station(Seen(), refuse = "link-code-spent"))
        val book = MemoryBook()
        assertEquals(PairResult.Refused("link-code-spent"), pair(qr, book, words, net = testNet(room, EmptyCoroutineContext)))
        assertNull(book.read())
    }

    @Test
    fun nobodyInTheCodesRoomIsTriedFiveTimes() = runTest {
        val room = FakeRoom(backgroundScope, mutableListOf(4004, 4004, 4004, 4004, 4004)) { }
        val result = pair(qr, MemoryBook(), words, net = testNet(room, EmptyCoroutineContext))
        assertIs<LineFailure.StationAway>(assertIs<PairResult.Failed>(result).failure)
        assertEquals(5, room.dials.size)
        assertEquals(16_000, testScheduler.currentTime)
    }

    @Test
    fun theCodesRoomTicketIsPickedUpFromTheKeeper() = runTest {
        val codeTicket = ticket(Derive.codeRoom(code), 1_700_000_900, kind = "code")
        val keeper = Keeper { _, r -> if (r == Derive.codeRoom(code)) codeTicket else null }
        val room = FakeRoom(backgroundScope, mutableListOf(4031, null), station(Seen()))
        val book = MemoryBook()
        val result = pair(qr, book, words, net = testNet(room, EmptyCoroutineContext, keeper = keeper))
        assertIs<PairResult.Paired>(result)
        assertEquals(listOf(null, codeTicket), room.dials.map { it.second })
        assertEquals(emptyList(), book.read()!!.tickets) // a code's ticket is not the pair's
    }
}
