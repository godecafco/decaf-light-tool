package co.godecaf.light

import co.godecaf.light.line.ByteStream
import co.godecaf.light.line.Derive
import co.godecaf.light.line.Http
import co.godecaf.light.line.Keeper
import co.godecaf.light.line.LineClient
import co.godecaf.light.line.LineFailure
import co.godecaf.light.store.MemoryBook
import co.godecaf.light.store.Pairing
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonPrimitive

class LineClientTest {
    private val key = hexBytes("000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f")
    private val now = 1_700_000_000L
    private val pairing = Pairing(
        installId = "aaaaaaaabbbbbbbb",
        stationId = "0123456789abcdef",
        pairKey = key,
        hallwayUrl = "wss://hallway.example",
        keeperUrl = "https://keeper.example",
        roomEpoch = 0,
    )
    private val room0 = "YSMIJpLp3aRbOAGGskVMMDFkDBTSJ5fqEh-a9ZPgCZU"

    /** Reads one HTTP request off the stream: the head and, if it says so, the body. */
    private suspend fun readRequest(s: ByteStream): String {
        var acc = ByteArray(0)
        while (true) {
            val text = String(acc, Charsets.UTF_8)
            val end = text.indexOf("\r\n\r\n")
            if (end >= 0) {
                val length = Regex("Content-Length: (\\d+)").find(text)?.groupValues?.get(1)?.toInt() ?: 0
                if (acc.size >= end + 4 + length) return text
            }
            acc += s.receive() ?: return String(acc, Charsets.UTF_8)
        }
    }

    private fun answer(status: String, body: String, length: Boolean = false) =
        ("HTTP/1.0 $status\r\nServer: BaseHTTP/0.6 Python/3.9\r\nContent-Type: application/json\r\n" +
            (if (length) "Content-Length: ${body.toByteArray().size}\r\n" else "") +
            "Cache-Control: no-store, must-revalidate\r\n\r\n$body").toByteArray()

    @Test
    fun aGetIsOneStreamWithTheContractsRequest() = runTest {
        val seen = ArrayList<String>()
        val room = FakeRoom(backgroundScope) { s ->
            seen += readRequest(s)
            s.send(answer("200 OK", """{"limit":false,"threads":[],"more":false,"v":1,"line":{"room_epoch":0}}"""))
        }
        val client = LineClient(MemoryBook(pairing), testNet(room, EmptyCoroutineContext))
        val a = client.get("/light/threads?view=important")
        assertEquals(200, a.status)
        assertEquals("false", a.json!!["more"]!!.jsonPrimitive.content)
        assertEquals(
            "GET /light/threads?view=important HTTP/1.0\r\nHost: 127.0.0.1:8898\r\nAccept: application/json\r\n" +
                "Connection: close\r\n\r\n",
            seen.single(),
        )
        assertEquals("wss://hallway.example/v1/rooms/$room0/streams", room.dials.single().first)
        assertNull(room.dials.single().second)
        assertNotNull(room.sockets.single().phoneClosed) // the stream was ended, not left open
    }

    @Test
    fun aPostIsUrlencodedWithItsLength() = runTest {
        val seen = ArrayList<String>()
        val room = FakeRoom(backgroundScope) { s ->
            seen += readRequest(s)
            s.send(answer("200 OK", """{"state":"sent","error":"","v":1,"line":{}}"""))
        }
        val client = LineClient(MemoryBook(pairing), testNet(room, EmptyCoroutineContext))
        val a = client.post("/light/send", linkedMapOf("g" to "iMessage;-;+15551234567", "text" to "on my way & fine", "nonce" to "n1"))
        assertEquals("sent", a.json!!["state"]!!.jsonPrimitive.content)
        val body = "g=iMessage%3B-%3B%2B15551234567&text=on+my+way+%26+fine&nonce=n1"
        assertEquals(
            "POST /light/send HTTP/1.0\r\nHost: 127.0.0.1:8898\r\nAccept: application/json\r\n" +
                "Content-Type: application/x-www-form-urlencoded\r\nContent-Length: ${body.length}\r\n" +
                "Connection: close\r\n\r\n$body",
            seen.single(),
        )
    }

    @Test
    fun parsingAnswers() {
        val withLength = assertNotNull(Http.parse(answer("200 OK", """{"a":1}""", length = true) + "junk".toByteArray()))
        assertEquals(200, withLength.status)
        assertEquals("""{"a":1}""", String(withLength.body))
        val toEnd = assertNotNull(Http.parse(answer("402 Payment Required", """{"paywall":true,"v":1}""")))
        assertEquals(402, toEnd.status)
        assertEquals("true", Http.json(toEnd.body)!!["paywall"]!!.jsonPrimitive.content)
        val notFound = assertNotNull(Http.parse("HTTP/1.0 404 Not Found\r\nContent-Type: text/html\r\n\r\n".toByteArray()))
        assertEquals(404, notFound.status)
        assertNull(Http.json(notFound.body))
        assertNull(Http.parse("HTTP/1.0 200 OK\r\nContent-Type: appl".toByteArray())) // head cut
        assertNull(Http.parse(answer("200 OK", """{"a":1}""", length = true).dropLast(2).toByteArray())) // body short
        assertNull(Http.parse("SSH-2.0\r\n\r\n".toByteArray()))
    }

    @Test
    fun answersAcrossManyChunksAndAnEmpty404() = runTest {
        val big = "x".repeat(200_000)
        val room = FakeRoom(backgroundScope) { s ->
            val req = readRequest(s)
            if (req.startsWith("GET /nothing")) {
                s.send("HTTP/1.0 404 Not Found\r\nContent-Type: text/html; charset=utf-8\r\n\r\n".toByteArray())
            } else {
                // a dribble: the head in two pieces, then a body larger than the window of chunks
                val bytes = answer("200 OK", """{"big":"$big","v":1,"line":{}}""")
                s.send(bytes.copyOfRange(0, 10))
                s.send(bytes.copyOfRange(10, 30))
                var at = 30
                while (at < bytes.size) {
                    val end = minOf(bytes.size, at + 1000)
                    s.send(bytes.copyOfRange(at, end))
                    at = end
                }
            }
        }
        val client = LineClient(MemoryBook(pairing), testNet(room, EmptyCoroutineContext))
        val a = client.get("/light/thread?g=x")
        assertEquals(big, a.json!!["big"]!!.jsonPrimitive.content)
        val n = client.get("/nothing")
        assertEquals(404, n.status)
        assertNull(n.json)
    }

    @Test
    fun theLineObjectUpdatesTheBookAndANewEpochIsTheNextRoom() = runTest {
        val room3 = Derive.room(key, 3)
        val good3 = ticket(room3, now + 86_400)
        val old = ticket(room3, now - 1, salt = 1)
        val code = ticket(room3, now + 900, kind = "code", salt = 2)
        var calls = 0
        val room = FakeRoom(backgroundScope) { s ->
            readRequest(s)
            calls += 1
            val line = if (calls == 1) {
                """{"hallway":"wss://moved.example","room_epoch":3,"hallway_tickets":["$good3","$old","$code"],"keeper":"https://k2.example"}"""
            } else {
                """{"room_epoch":3}"""
            }
            s.send(answer("200 OK", """{"threads":[],"v":1,"line":$line}"""))
        }
        val book = MemoryBook(pairing)
        val client = LineClient(book, testNet(room, EmptyCoroutineContext, clock = { now * 1000 }))
        client.get("/light/threads?view=unread")
        val p = assertNotNull(book.read())
        assertEquals(3, p.roomEpoch)
        assertEquals("wss://moved.example", p.hallwayUrl)
        assertEquals("https://k2.example", p.keeperUrl)
        assertEquals(listOf(good3), p.tickets)
        // this request went to the old room; the next goes to the new one, with its ticket
        assertEquals("wss://hallway.example/v1/rooms/$room0/streams", room.dials[0].first)
        client.get("/light/threads?view=unread")
        assertEquals("wss://moved.example/v1/rooms/$room3/streams", room.dials[1].first)
        assertEquals(good3, room.dials[1].second)
    }

    @Test
    fun aLineObjectWithJunkChangesNothing() = runTest {
        val room = FakeRoom(backgroundScope) { s ->
            readRequest(s)
            s.send(answer("200 OK", """{"v":1,"line":{"hallway":"http://evil.example","room_epoch":"9","keeper":"ftp://x"}}"""))
        }
        val book = MemoryBook(pairing)
        LineClient(book, testNet(room, EmptyCoroutineContext)).get("/light/find?q=al")
        assertEquals(pairing, book.read())
    }

    @Test
    fun aStationAwayIsStationAway() = runTest {
        val room = FakeRoom(backgroundScope, mutableListOf(4004)) { }
        assertFailsWith<LineFailure.StationAway> {
            LineClient(MemoryBook(pairing), testNet(room, EmptyCoroutineContext)).get("/light/threads?view=all")
        }
    }

    @Test
    fun anAnswerCutPartWayIsCut() = runTest {
        val room = FakeRoom(backgroundScope) { s ->
            readRequest(s)
            s.send("HTTP/1.0 200 OK\r\nContent-Type: appl".toByteArray())
        }
        assertFailsWith<LineFailure.Cut> {
            LineClient(MemoryBook(pairing), testNet(room, EmptyCoroutineContext)).get("/light/threads?view=all")
        }
    }

    @Test
    fun notPaired() = runTest {
        val room = FakeRoom(backgroundScope) { }
        assertFailsWith<LineFailure.NotPaired> {
            LineClient(MemoryBook(), testNet(room, EmptyCoroutineContext)).get("/light/threads?view=all")
        }
        assertTrue(room.dials.isEmpty())
    }

    // MARK: tickets and refusals (spec §3, §10)

    @Test
    fun aRefusedTicketIsTriedOnceWithout() = runTest {
        val held = ticket(room0, now + 86_400)
        val room = FakeRoom(backgroundScope, mutableListOf(4031, null)) { s ->
            readRequest(s)
            s.send(answer("200 OK", """{"v":1,"line":{}}"""))
        }
        val client = LineClient(MemoryBook(pairing.copy(tickets = listOf(held))), testNet(room, EmptyCoroutineContext, clock = { now * 1000 }))
        assertEquals(200, client.get("/light/threads?view=all").status)
        assertEquals(listOf(held, null), room.dials.map { it.second })
    }

    @Test
    fun withNoTicketTheKeeperIsAskedOnce() = runTest {
        val picked = ticket(room0, now + 86_400)
        val asked = ArrayList<Pair<String, String>>()
        val keeper = Keeper { url, r -> asked += url to r; picked }
        val room = FakeRoom(backgroundScope, mutableListOf(4031, null)) { s ->
            readRequest(s)
            s.send(answer("200 OK", """{"v":1,"line":{}}"""))
        }
        val book = MemoryBook(pairing)
        val client = LineClient(book, testNet(room, EmptyCoroutineContext, clock = { now * 1000 }, keeper = keeper))
        assertEquals(200, client.get("/light/threads?view=all").status)
        assertEquals(listOf("https://keeper.example" to room0), asked)
        assertEquals(listOf(null, picked), room.dials.map { it.second })
        assertEquals(listOf(picked), book.read()!!.tickets)
    }

    @Test
    fun withNoTicketAndNoneToPickUpTheAwayRoadRestsFiveMinutes() = runTest {
        var t = now * 1000
        val asked = ArrayList<String>()
        val keeper = Keeper { _, r -> asked += r; null }
        val room = FakeRoom(backgroundScope, mutableListOf(4031, 4031, 4031)) { }
        val client = LineClient(MemoryBook(pairing), testNet(room, EmptyCoroutineContext, clock = { t }, keeper = keeper))
        assertFailsWith<LineFailure.NoTicket> { client.get("/light/threads?view=all") }
        assertEquals(1, room.dials.size)
        assertEquals(1, asked.size)
        t += 60_000
        assertFailsWith<LineFailure.NoTicket> { client.get("/light/threads?view=all") }
        assertEquals(1, room.dials.size) // not even dialled
        t += 5 * 60_000
        assertFailsWith<LineFailure.NoTicket> { client.get("/light/threads?view=all") }
        assertEquals(2, room.dials.size)
        assertEquals(1, asked.size) // the pickup waits out its ten minutes
    }

    @Test
    fun busyIsRetriedOnceAfterAPause() = runTest {
        val room = FakeRoom(backgroundScope, mutableListOf(4029, null)) { s ->
            readRequest(s)
            s.send(answer("200 OK", """{"v":1,"line":{}}"""))
        }
        val client = LineClient(MemoryBook(pairing), testNet(room, EmptyCoroutineContext))
        val started = testScheduler.currentTime
        assertEquals(200, client.get("/light/threads?view=all").status)
        assertEquals(2, room.dials.size)
        assertTrue(testScheduler.currentTime - started >= 2_000)

        val twice = FakeRoom(backgroundScope, mutableListOf(4029, 4029)) { }
        assertFailsWith<LineFailure.Busy> {
            LineClient(MemoryBook(pairing), testNet(twice, EmptyCoroutineContext)).get("/light/threads?view=all")
        }
        assertEquals(2, twice.dials.size)
    }

    @Test
    fun slowDownIsSlowDown() = runTest {
        val room = FakeRoom(backgroundScope, mutableListOf(4030)) { }
        assertFailsWith<LineFailure.SlowDown> {
            LineClient(MemoryBook(pairing), testNet(room, EmptyCoroutineContext)).get("/light/threads?view=all")
        }
    }
}
