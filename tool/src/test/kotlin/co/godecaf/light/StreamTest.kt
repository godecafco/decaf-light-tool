package co.godecaf.light

import co.godecaf.light.line.Chunk
import co.godecaf.light.line.HallwayStream
import co.godecaf.light.line.LineFailure
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonPrimitive

@OptIn(ExperimentalCoroutinesApi::class)
class StreamTest {
    private fun opened(): Pair<HallwayStream, ScriptedSocket> {
        val s = HallwayStream()
        val ws = ScriptedSocket()
        s.attach(ws)
        s.onText("""{"t":"open","v":1,"window":16,"chunk":65536}""")
        return s to ws
    }

    private fun HallwayStream.land(n: Long, vararg bytes: Int) =
        onBinary(Chunk.frame(n, ByteArray(bytes.size) { bytes[it].toByte() }))

    private fun ScriptedSocket.credits() = jsonTexts().filter { it["t"]!!.jsonPrimitive.content == "credit" }
        .map { it["upto"]!!.jsonPrimitive.content.toLong() }

    private fun ScriptedSocket.needs() = jsonTexts().filter { it["t"]!!.jsonPrimitive.content == "need" }
        .map { it["next"]!!.jsonPrimitive.content.toLong() }

    @Test
    fun chunkFraming() {
        val c = Chunk.frame(0x01020304L, byteArrayOf(9, 8, 7))
        assertEquals(listOf(1, 2, 3, 4, 9, 8, 7), c.map { it.toInt() })
        val (n, payload) = assertNotNull(Chunk.read(c))
        assertEquals(0x01020304L, n)
        assertEquals(listOf(9, 8, 7), payload.map { it.toInt() })
        assertEquals(0xffffffffL, Chunk.read(Chunk.frame(0xffffffffL, byteArrayOf(1)))!!.first)
        assertNull(Chunk.read(byteArrayOf(0, 0, 0, 1))) // no payload
        assertNull(Chunk.read(ByteArray(4 + Chunk.MAX + 1)))
        assertNotNull(Chunk.read(ByteArray(4 + Chunk.MAX)))
        assertFailsWith<IllegalArgumentException> { Chunk.frame(1, ByteArray(Chunk.MAX + 1)) }
        assertFailsWith<IllegalArgumentException> { Chunk.frame(1, ByteArray(0)) }
    }

    @Test
    fun aBigWriteIsChunksNumberedFromOne() = runTest {
        val (s, ws) = opened()
        s.send(ByteArray(2 * Chunk.MAX + 10) { it.toByte() })
        assertEquals(3, ws.binaries.size)
        assertEquals(listOf(1L, 2L, 3L), ws.binaries.map { Chunk.read(it)!!.first })
        assertEquals(listOf(Chunk.MAX, Chunk.MAX, 10), ws.binaries.map { Chunk.read(it)!!.second.size })
        assertEquals(2 * Chunk.MAX + 10, ws.binaries.sumOf { Chunk.read(it)!!.second.size })
    }

    @Test
    fun creditIsRaisedOnceEightAreConsumed() = runTest {
        val (s, ws) = opened()
        for (n in 1L..16L) s.land(n, n.toInt())
        repeat(7) { assertEquals(it + 1, s.receive()!![0].toInt()) }
        assertEquals(emptyList(), ws.credits())
        s.receive()
        assertEquals(listOf(24L), ws.credits())
        for (n in 17L..24L) s.land(n, n.toInt())
        repeat(7) { s.receive() }
        assertEquals(listOf(24L), ws.credits())
        s.receive()
        assertEquals(listOf(24L, 32L), ws.credits())
    }

    @Test
    fun aNeedIsAnsweredAtOnceEvenUnchanged() = runTest {
        val (s, ws) = opened()
        s.onText("""{"t":"need","next":1}""")
        assertEquals(listOf(16L), ws.credits())
        s.land(1, 1)
        s.receive()
        s.onText("""{"t":"need","next":1}""")
        assertEquals(listOf(16L, 17L), ws.credits())
    }

    @Test
    fun aChunkPastTheCreditWeGaveClosesTheStream() = runTest {
        val (s, ws) = opened()
        for (n in 1L..16L) s.land(n, 0)
        s.land(17, 0)
        assertEquals(4008, ws.closedWith)
        assertFailsWith<LineFailure.Cut> { s.receive() }
    }

    @Test
    fun aChunkOutOfOrderIsABadRequest() = runTest {
        val (s, ws) = opened()
        s.land(2, 0)
        assertEquals(4000, ws.closedWith)
    }

    @Test
    fun aChunkBeforeOpenIsABadRequest() = runTest {
        val s = HallwayStream()
        val ws = ScriptedSocket()
        s.attach(ws)
        s.land(1, 0)
        assertEquals(4000, ws.closedWith)
    }

    @Test
    fun aBlockedSenderAsksWithNeedEveryFiveSeconds() = runTest {
        val (s, ws) = opened()
        repeat(16) { s.send(byteArrayOf(it.toByte())) }
        assertEquals(16, ws.binaries.size)
        val job = launch { s.send(byteArrayOf(99)) }
        runCurrent()
        assertEquals(16, ws.binaries.size)
        advanceTimeBy(4_999)
        runCurrent()
        assertEquals(emptyList(), ws.needs())
        advanceTimeBy(2)
        runCurrent()
        assertEquals(listOf(17L), ws.needs())
        advanceTimeBy(5_000)
        runCurrent()
        assertEquals(listOf(17L, 17L), ws.needs())
        s.onText("""{"t":"credit","upto":32}""")
        runCurrent()
        assertTrue(job.isCompleted)
        assertEquals(17, ws.binaries.size)
        assertEquals(17L, Chunk.read(ws.binaries.last())!!.first)
    }

    @Test
    fun creditNeverGoesDown() = runTest {
        val (s, ws) = opened()
        s.onText("""{"t":"credit","upto":20}""")
        s.onText("""{"t":"credit","upto":18}""")
        repeat(20) { s.send(byteArrayOf(1)) }
        assertEquals(20, ws.binaries.size)
    }

    @Test
    fun closingWaitsForTheFarEndsCredit() = runTest {
        val (s, ws) = opened()
        repeat(3) { s.send(byteArrayOf(1)) }
        val job = launch { s.finish() }
        runCurrent()
        assertEquals(listOf(4L), ws.needs())
        assertNull(ws.closedWith)
        advanceTimeBy(1_001)
        runCurrent()
        assertEquals(listOf(4L, 4L), ws.needs())
        assertNull(ws.closedWith)
        s.onText("""{"t":"credit","upto":18}""") // 18 < 3 + 16: not everything consumed yet
        runCurrent()
        assertNull(ws.closedWith)
        s.onText("""{"t":"credit","upto":19}""")
        runCurrent()
        assertEquals(1000, ws.closedWith)
        assertTrue(job.isCompleted)
    }

    @Test
    fun closingGivesUpAfterTenSeconds() = runTest {
        val (s, ws) = opened()
        s.send(byteArrayOf(1))
        val job = launch { s.finish() }
        advanceTimeBy(9_500)
        runCurrent()
        assertNull(ws.closedWith)
        advanceTimeBy(1_000)
        runCurrent()
        assertEquals(1000, ws.closedWith)
        assertTrue(job.isCompleted)
        assertEquals(10, ws.needs().size)
    }

    @Test
    fun closingWithNothingSentIsAtOnce() = runTest {
        val (s, ws) = opened()
        s.finish()
        assertEquals(1000, ws.closedWith)
        assertEquals(emptyList(), ws.needs())
    }

    @Test
    fun whatArrivedIsReadBeforeTheEnd() = runTest {
        val (s, _) = opened()
        s.land(1, 5)
        s.land(2, 6)
        s.onClosed(1000, null)
        assertEquals(5, s.receive()!![0].toInt())
        assertEquals(6, s.receive()!![0].toInt())
        assertNull(s.receive())
    }

    @Test
    fun refusalsBeforeOpen() = runTest {
        suspend fun refusedWith(code: Int?, error: Throwable? = null): LineFailure {
            val s = HallwayStream()
            s.attach(ScriptedSocket())
            s.onClosed(code, error)
            return assertFailsWith<LineFailure> { s.awaitOpen(12_000) }
        }
        assertTrue(refusedWith(4004) is LineFailure.StationAway)
        assertTrue(refusedWith(4029) is LineFailure.Busy)
        assertTrue(refusedWith(4030) is LineFailure.SlowDown)
        assertTrue(refusedWith(4031) is LineFailure.NoTicket)
        assertTrue(refusedWith(null, java.net.UnknownHostException("x")) is LineFailure.NoNetwork)
        assertEquals("cut: taken", refusedWith(4006).message)
    }

    @Test
    fun aStationThatNeverAnswersIsAway() = runTest {
        val s = HallwayStream()
        val ws = ScriptedSocket()
        s.attach(ws)
        assertFailsWith<LineFailure.StationAway> { s.awaitOpen(12_000) }
        assertEquals(1000, ws.closedWith)
    }
}
