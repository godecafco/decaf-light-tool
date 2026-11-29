package co.godecaf.light.ui

import co.godecaf.light.api.ApiProblem
import co.godecaf.light.api.LightApi
import co.godecaf.light.api.ListView
import co.godecaf.light.api.Person
import co.godecaf.light.api.SendAnswer
import co.godecaf.light.api.SendState
import co.godecaf.light.line.LineFailure
import co.godecaf.light.pair.PairResult
import co.godecaf.light.store.Pairing
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain

@OptIn(ExperimentalCoroutinesApi::class)
class ViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val line = FakeLine()
    private val api = LightApi(line)

    @BeforeTest fun setUp() = Dispatchers.setMain(dispatcher)

    @AfterTest fun tearDown() = Dispatchers.resetMain()

    private fun test(body: suspend TestScope.() -> Unit) = runTest(dispatcher) { body() }

    // ---- the list

    @Test fun listLoadsEachView() = test {
        line.on("/light/threads?view=important", json = FakeLine.threads(names = arrayOf("Maya")))
        line.on("/light/threads?view=unread", json = FakeLine.threads(names = arrayOf("Dad", "Jules")))
        line.on("/light/threads?view=all", json = FakeLine.threads(more = true, names = arrayOf("A", "B", "C")))
        val vm = ListViewModel(api)
        vm.reload(); advanceUntilIdle()
        assertEquals(ListView.Important, vm.state.value.view)
        assertEquals(listOf("Maya"), vm.state.value.rows.map { it.name })
        vm.show(ListView.Unread); advanceUntilIdle()
        assertEquals(listOf("Dad", "Jules"), vm.state.value.rows.map { it.name })
        vm.show(ListView.All); advanceUntilIdle()
        assertEquals(3, vm.state.value.rows.size)
        assertTrue(vm.state.value.more)
        assertNull(vm.state.value.status)
    }

    @Test fun unpairForgetsTheStationThenLeaves() = test {
        var forgotten = false
        val vm = ListViewModel(api, forget = { forgotten = true })
        vm.unpair(); advanceUntilIdle()
        assertTrue(forgotten)
        assertTrue(vm.state.value.unpaired)
    }

    @Test fun olderAsksBeforeTheLastRow() = test {
        line.on("/light/threads?view=important&before=", json = FakeLine.threads(names = arrayOf("Older")))
        line.on("/light/threads?view=important", json = FakeLine.threads(more = true, names = arrayOf("New")))
        val vm = ListViewModel(api)
        vm.reload(); advanceUntilIdle()
        vm.older(); advanceUntilIdle()
        assertEquals("/light/threads?view=important&before=1763300000", line.calls.last().path)
        assertEquals(2, vm.state.value.rows.size)
    }

    @Test fun olderUsesTheStationsCursorWhenItSendsOne() = test {
        // two conversations in the same second, the page edge between them
        line.on("/light/threads?view=all&before=",
            json = """{"v":1,"limit":false,"more":false,"threads":[
                {"g":"iMessage;-;C","name":"C","group":false,"at":1763200000,"me":false,"preview":"c","unread":false}]}""")
        line.on("/light/threads?view=all",
            json = """{"v":1,"limit":false,"more":true,"next":"1763200000:27","threads":[
                {"g":"iMessage;-;A","name":"A","group":false,"at":1763300000,"me":false,"preview":"a","unread":false},
                {"g":"iMessage;-;B","name":"B","group":false,"at":1763200000,"me":false,"preview":"b","unread":false}]}""")
        val vm = ListViewModel(api)
        vm.show(ListView.All); advanceUntilIdle()
        vm.older(); advanceUntilIdle()
        assertEquals("/light/threads?view=all&before=1763200000%3A27", line.calls.last().path)
        assertEquals(listOf("A", "B", "C"), vm.state.value.rows.map { it.name })
        assertFalse(vm.state.value.more)
    }

    @Test fun limitHidesAll() = test {
        line.on("/light/threads", json = FakeLine.threads(limit = true, names = arrayOf("Maya")))
        val vm = ListViewModel(api)
        vm.reload(); advanceUntilIdle()
        assertTrue(vm.state.value.limit)
        vm.show(ListView.All); advanceUntilIdle()
        assertEquals(ListView.Important, vm.state.value.view)
        assertEquals(0, line.count("/light/threads?view=all"))
    }

    @Test fun forbiddenAllFallsBackToImportantWithTheLimitLine() = test {
        line.on("/light/threads?view=all", status = 403, json = """{"v":1,"error":"limited"}""")
        line.on("/light/threads?view=important", json = FakeLine.threads(limit = true, names = arrayOf("Maya")))
        val vm = ListViewModel(api)
        vm.show(ListView.All); advanceUntilIdle()
        val s = vm.state.value
        assertEquals(ListView.Important, s.view)
        assertTrue(s.limit)
        assertEquals(Status.Limited, s.status)
        assertEquals(listOf("Maya"), s.rows.map { it.name })
    }

    @Test fun eachFailureHasItsLineAndTryAgainReloads() = test {
        val cases = listOf(
            LineFailure.StationAway() to Status.StationAway,
            LineFailure.Cut("x") to Status.StationAway,
            LineFailure.NoNetwork() to Status.NoNetwork,
            LineFailure.Busy() to Status.Busy,
            LineFailure.SlowDown() to Status.Busy,
            LineFailure.NoTicket() to Status.NoTicket,
        )
        for ((failure, status) in cases) {
            val l = FakeLine()
            l.fail("/light/threads", once = true) { failure }
            l.on("/light/threads", json = FakeLine.threads(names = arrayOf("Maya")))
            val vm = ListViewModel(LightApi(l))
            vm.reload(); advanceUntilIdle()
            assertEquals(status, vm.state.value.status, failure.toString())
            assertTrue(status.line.isNotBlank())
            vm.tryAgain(); advanceUntilIdle()
            assertNull(vm.state.value.status)
            assertEquals(listOf("Maya"), vm.state.value.rows.map { it.name })
            assertEquals(2, l.count("/light/threads"))
        }
    }

    @Test fun engineFaultReadsAsTheMacNotAnswering() = test {
        line.on("/light/threads", status = 503, json = """{"error":"no-db"}""")
        val vm = ListViewModel(api)
        vm.reload(); advanceUntilIdle()
        assertEquals(Status.StationAway, vm.state.value.status)
    }

    @Test fun paywallOnTheList() = test {
        line.on("/light/threads", status = 402, json = """{"paywall":true,"v":1}""")
        val vm = ListViewModel(api)
        vm.reload(); advanceUntilIdle()
        assertEquals(Status.Paywall, vm.state.value.status)
    }

    @Test fun notPairedSendsTheListBackToPairing() = test {
        line.fail("/light/threads") { LineFailure.NotPaired() }
        val vm = ListViewModel(api)
        vm.reload(); advanceUntilIdle()
        assertTrue(vm.state.value.unpaired)
    }

    // ---- the list remembers

    @Test fun loadingShowsOnTheFirstLoadOnly() = test {
        line.on("/light/threads?view=important", json = FakeLine.threads(names = arrayOf("Maya")))
        val vm = ListViewModel(api)
        assertFalse(vm.state.value.settled)
        vm.reload()
        assertTrue(vm.state.value.firstLoad)
        assertFalse(vm.state.value.settled)
        advanceUntilIdle()
        assertFalse(vm.state.value.firstLoad)
        assertTrue(vm.state.value.settled)
        vm.reload()
        assertTrue(vm.state.value.loading)
        assertFalse(vm.state.value.firstLoad)
        assertEquals(listOf("Maya"), vm.state.value.rows.map { it.name })
        advanceUntilIdle()
    }

    @Test fun aFirstLoadThatFailsStillLetsSettingsShow() = test {
        line.fail("/light/threads") { LineFailure.StationAway() }
        val vm = ListViewModel(api)
        vm.reload(); advanceUntilIdle()
        assertFalse(vm.state.value.firstLoad)
        assertTrue(vm.state.value.settled)
    }

    @Test fun switchingBackShowsTheRememberedRowsAtOnceAndAnUnchangedHeadChangesNothing() = test {
        line.on("/light/threads?view=important&before=", json = FakeLine.threads(names = arrayOf("Older")))
        line.on("/light/threads?view=important", json = FakeLine.threads(more = true, names = arrayOf("Maya", "Sam")))
        line.on("/light/threads?view=unread", json = FakeLine.threads(names = arrayOf("Dad")))
        val vm = ListViewModel(api)
        vm.reload(); advanceUntilIdle()
        vm.older(); advanceUntilIdle()
        vm.keepScroll(ListView.Important, 2, 30)
        vm.show(ListView.Unread)
        // never seen: nothing to show yet, and Loading
        assertTrue(vm.state.value.firstLoad)
        assertTrue(vm.state.value.rows.isEmpty())
        advanceUntilIdle()
        val replaced = vm.state.value.replaced
        vm.show(ListView.Important)
        // shown at once, the Older page too, before the Mac answers
        assertEquals(listOf("Maya", "Sam", "Older"), vm.state.value.rows.map { it.name })
        assertFalse(vm.state.value.firstLoad)
        assertTrue(vm.state.value.loading)
        advanceUntilIdle()
        assertEquals(listOf("Maya", "Sam", "Older"), vm.state.value.rows.map { it.name })
        assertEquals(replaced, vm.state.value.replaced)
        assertEquals(Scroll(2, 30), vm.scrollOf(ListView.Important))
        assertEquals(2, line.count("/light/threads?view=important") - line.count("/light/threads?view=important&before="))
    }

    @Test fun aChangedHeadReplacesTheListFromTheTop() = test {
        line.on("/light/threads?view=important", json = FakeLine.threads(names = arrayOf("Maya")))
        line.on("/light/threads?view=unread", json = FakeLine.threads(names = arrayOf("Dad")), once = true)
        line.on("/light/threads?view=unread", json = FakeLine.threads(names = arrayOf("Jules", "Dad")))
        val vm = ListViewModel(api)
        vm.show(ListView.Unread); advanceUntilIdle()
        vm.keepScroll(ListView.Unread, 4, 10)
        vm.show(ListView.Important); advanceUntilIdle()
        val replaced = vm.state.value.replaced
        vm.show(ListView.Unread)
        assertEquals(listOf("Dad"), vm.state.value.rows.map { it.name })
        advanceUntilIdle()
        assertEquals(listOf("Jules", "Dad"), vm.state.value.rows.map { it.name })
        assertEquals(replaced + 1, vm.state.value.replaced)
        assertEquals(Scroll(), vm.scrollOf(ListView.Unread))
    }

    @Test fun backFromAConversationKeepsTheRowsAndTheScrollWhenNothingChanged() = test {
        line.on("/light/threads?view=important", json = FakeLine.threads(names = arrayOf("Maya", "Sam", "Dad")))
        val vm = ListViewModel(api)
        vm.reload(); advanceUntilIdle()
        vm.keepScroll(ListView.Important, 1, 12)
        val before = vm.state.value
        // what the screen being shown again does
        vm.reload()
        assertEquals(before.rows, vm.state.value.rows)
        advanceUntilIdle()
        assertEquals(before.rows, vm.state.value.rows)
        assertEquals(before.replaced, vm.state.value.replaced)
        assertEquals(Scroll(1, 12), vm.scrollOf(ListView.Important))
    }

    @Test fun aQuietRefreshSeesANewMessageByItsTimeAlone() = test {
        fun page(at: Long, preview: String) =
            """{"v":1,"line":{"room_epoch":0},"limit":false,"more":false,"threads":[""" +
                """{"g":"iMessage;-;Maya","name":"Maya","group":false,"at":$at,"me":false,"preview":"$preview","unread":false}]}"""
        line.on("/light/threads", json = page(1_763_300_000, "hi"), once = true)
        line.on("/light/threads", json = page(1_763_300_000, "changed words only"), once = true)
        line.on("/light/threads", json = page(1_763_300_500, "hi"))
        val vm = ListViewModel(api)
        vm.reload(); advanceUntilIdle()
        val first = vm.state.value.replaced
        // the row shows only the name: the same name and time is the same list
        vm.reload(); advanceUntilIdle()
        assertEquals(first, vm.state.value.replaced)
        // a newer message moves the time, so the list is fresh
        vm.reload(); advanceUntilIdle()
        assertEquals(first + 1, vm.state.value.replaced)
        assertEquals(1_763_300_500, vm.state.value.rows.single().at)
    }

    @Test fun aQuietRefreshThatFailsKeepsTheRowsAndShowsTheLine() = test {
        line.on("/light/threads", json = FakeLine.threads(names = arrayOf("Maya")), once = true)
        line.fail("/light/threads", once = true) { LineFailure.StationAway() }
        line.on("/light/threads", json = FakeLine.threads(names = arrayOf("Maya")))
        val vm = ListViewModel(api)
        vm.reload(); advanceUntilIdle()
        vm.reload(); advanceUntilIdle()
        assertEquals(Status.StationAway, vm.state.value.status)
        assertEquals(listOf("Maya"), vm.state.value.rows.map { it.name })
        assertTrue(vm.state.value.loaded)
        vm.tryAgain(); advanceUntilIdle()
        assertNull(vm.state.value.status)
        assertEquals(listOf("Maya"), vm.state.value.rows.map { it.name })
    }

    @Test fun unpairForgetsTheRememberedLists() = test {
        line.on("/light/threads", json = FakeLine.threads(names = arrayOf("Maya")))
        val vm = ListViewModel(api)
        vm.reload(); advanceUntilIdle()
        vm.show(ListView.Unread); advanceUntilIdle()
        assertEquals(setOf(ListView.Important, ListView.Unread), vm.remembered)
        vm.unpair(); advanceUntilIdle()
        assertTrue(vm.remembered.isEmpty())
        assertTrue(vm.state.value.rows.isEmpty())
        assertTrue(vm.state.value.unpaired)
    }

    // ---- codes

    private fun codes(vararg codes: String): String {
        val rows = codes.mapIndexed { i, c ->
            """{"code":"$c","from":"72975","at":${1_763_300_000 - i * 60},"text":"Your code is $c"}"""
        }
        return """{"v":1,"line":{"room_epoch":0},"codes":[${rows.joinToString(",")}]}"""
    }

    @Test fun codesLoadNewestFirstAsTheMacSendsThem() = test {
        line.on("/light/threads", json = FakeLine.threads(names = arrayOf("Maya")))
        line.on("/light/codes", json = codes("481516", "234234"))
        val vm = ListViewModel(api)
        vm.reload(); advanceUntilIdle()
        vm.show(ListView.Codes)
        assertTrue(vm.state.value.firstLoad)
        advanceUntilIdle()
        val s = vm.state.value
        assertEquals(ListView.Codes, s.view)
        assertEquals(listOf("481516", "234234"), s.codes.map { it.code })
        assertEquals("72975", s.codes.first().from)
        assertEquals(1_763_300_000, s.codes.first().at)
        assertTrue(s.loaded)
        assertFalse(s.more)
        assertNull(s.status)
        assertEquals("/light/codes", line.calls.last().path)
        assertEquals(0, line.count("/light/threads?view=codes"))
    }

    @Test fun codesAreThereWhenAllIsOff() = test {
        line.on("/light/threads", json = FakeLine.threads(limit = true, names = arrayOf("Maya")))
        line.on("/light/codes", json = codes("481516"))
        val vm = ListViewModel(api)
        vm.reload(); advanceUntilIdle()
        assertTrue(vm.state.value.limit)
        vm.show(ListView.Codes); advanceUntilIdle()
        assertEquals(ListView.Codes, vm.state.value.view)
        assertEquals(listOf("481516"), vm.state.value.codes.map { it.code })
    }

    @Test fun noCodesIsLoadedAndEmpty() = test {
        line.on("/light/codes", json = """{"v":1,"line":{"room_epoch":0},"codes":[]}""")
        val vm = ListViewModel(api)
        vm.show(ListView.Codes); advanceUntilIdle()
        assertTrue(vm.state.value.loaded)
        assertTrue(vm.state.value.codes.isEmpty())
        assertNull(vm.state.value.status)
        assertTrue(vm.state.value.settled)
    }

    @Test fun anOlderMacWithoutCodesSaysItCouldNotDoThat() = test {
        line.on("/light/codes", status = 404, json = "{}")
        val vm = ListViewModel(api)
        vm.show(ListView.Codes); advanceUntilIdle()
        assertEquals(Status.Trouble, vm.state.value.status)
        assertEquals(Strings.TROUBLE, vm.state.value.status?.line)
        assertTrue(vm.state.value.codes.isEmpty())
        assertTrue(vm.state.value.settled)
    }

    @Test fun aQuietCodesRefreshKeepsTheRowsAndANewCodeGoesOnTop() = test {
        line.on("/light/threads", json = FakeLine.threads(names = arrayOf("Maya")))
        line.on("/light/codes", json = codes("481516"), once = true)
        line.on("/light/codes", json = codes("481516"), once = true)
        line.fail("/light/codes", once = true) { LineFailure.StationAway() }
        line.on("/light/codes", json = codes("777000", "481516"))
        val vm = ListViewModel(api)
        vm.show(ListView.Codes); advanceUntilIdle()
        vm.keepScroll(ListView.Codes, 1, 5)
        vm.show(ListView.Important); advanceUntilIdle()
        val replaced = vm.state.value.replaced
        // remembered: shown at once, asked again quietly, unchanged
        vm.show(ListView.Codes)
        assertEquals(listOf("481516"), vm.state.value.codes.map { it.code })
        assertFalse(vm.state.value.firstLoad)
        advanceUntilIdle()
        assertEquals(listOf("481516"), vm.state.value.codes.map { it.code })
        assertEquals(replaced, vm.state.value.replaced)
        assertEquals(Scroll(1, 5), vm.scrollOf(ListView.Codes))
        // a refresh that fails keeps them and shows the line
        vm.reload(); advanceUntilIdle()
        assertEquals(Status.StationAway, vm.state.value.status)
        assertEquals(listOf("481516"), vm.state.value.codes.map { it.code })
        // a new code: fresh rows from the top
        vm.tryAgain(); advanceUntilIdle()
        assertNull(vm.state.value.status)
        assertEquals(listOf("777000", "481516"), vm.state.value.codes.map { it.code })
        assertEquals(replaced + 1, vm.state.value.replaced)
        assertEquals(Scroll(), vm.scrollOf(ListView.Codes))
    }

    @Test fun codesAreForgottenOnUnpair() = test {
        line.on("/light/codes", json = codes("481516"))
        val vm = ListViewModel(api)
        vm.show(ListView.Codes); advanceUntilIdle()
        assertEquals(setOf(ListView.Codes), vm.remembered)
        vm.unpair(); advanceUntilIdle()
        assertTrue(vm.remembered.isEmpty())
        assertTrue(vm.state.value.codes.isEmpty())
    }

    @Test fun codesParseTolerantly() = test {
        line.on("/light/codes", json = """{"v":1,"codes":[
            {"code":"123456","from":"Chase","at":1763300000,"text":"Chase: 123456","extra":true},
            {"code":"","from":"x","at":1},
            {"from":"no code"},
            "junk",
            {"code":"G-552211"}]}""")
        val got = api.codes()
        assertEquals(listOf("123456", "G-552211"), got.map { it.code })
        assertEquals("", got[1].from)
        assertEquals(0, got[1].at)
    }

    @Test fun codesWithNoListAreNone() = test {
        line.on("/light/codes", json = """{"v":1,"line":{"room_epoch":0}}""")
        assertTrue(api.codes().isEmpty())
    }

    // ---- settings

    @Test fun settingsNamesTheMacAndSaysWhatThePhoneKeeps() = test {
        val vm = SettingsViewModel(read = { pairing().copy(stationName = "Ali's MacBook") }, limit = false)
        vm.load(); advanceUntilIdle()
        val s = vm.state.value
        assertEquals("Paired with Ali's MacBook", s.pairedWith)
        assertNull(s.limited)
        assertEquals(Strings.KEEPS_NOTHING, s.keepsNothing)
    }

    @Test fun settingsLeavesOutABlankNameAndSaysWhenAllIsOff() = test {
        val vm = SettingsViewModel(read = { pairing().copy(stationName = " ") }, limit = true)
        vm.load(); advanceUntilIdle()
        assertNull(vm.state.value.pairedWith)
        assertEquals(Strings.LIMITED, vm.state.value.limited)
        val none = SettingsViewModel(read = { null }, limit = false)
        none.load(); advanceUntilIdle()
        assertNull(none.state.value.pairedWith)
    }

    // ---- the thread

    private val g = "iMessage;-;+15550001111"
    private val threadJson = """{"v":1,"g":"$g","name":"Maya","group":false,"more":true,
        "messages":[{"id":101,"me":false,"who":"Maya","at":1763299100,"text":"coming at 7?","kind":"text"},
                    {"id":102,"me":true,"who":"","at":1763299200,"text":"","kind":"photo"}]}"""

    private fun threadVm(nonces: MutableList<String> = mutableListOf("nonceaaaaaaa", "noncebbbbbbb")) =
        ThreadViewModel(api, g, "Maya", now = { 1_763_300_000 }, nonce = { nonces.removeAt(0) })

    @Test fun threadLoadsAndEncodesTheGuid() = test {
        line.on("/light/thread?", json = threadJson)
        val vm = threadVm()
        vm.reload(); advanceUntilIdle()
        assertEquals("/light/thread?g=iMessage%3B-%3B%2B15550001111", line.calls.single().path)
        assertEquals(2, vm.state.value.messages.size)
        assertTrue(vm.state.value.more)
        assertEquals(Aim.End(1), vm.state.value.aim)
    }

    @Test fun earlierAsksBeforeTheFirstMessage() = test {
        line.on("/light/thread?g=iMessage%3B-%3B%2B15550001111&before=101",
            json = """{"g":"$g","name":"Maya","more":false,"messages":[{"id":90,"me":false,"who":"Maya","at":1763200000,"text":"hey","kind":"text"}]}""")
        line.on("/light/thread?", json = threadJson)
        val vm = threadVm()
        vm.reload(); advanceUntilIdle()
        vm.earlier(); advanceUntilIdle()
        assertEquals(listOf(90L, 101L, 102L), vm.state.value.messages.map { it.id })
        assertFalse(vm.state.value.more)
        // the message that was first stays where it was; no jump to the end or the top
        assertEquals(Aim.Hold(101L, 2), vm.state.value.aim)
    }

    @Test fun sendHappyPathShowsSendingThenReloadsOnce() = test {
        line.on("/light/thread?", json = threadJson)
        line.on("/light/send", json = """{"v":1,"state":"sent","error":""}""")
        val vm = threadVm()
        vm.reload(); advanceUntilIdle()
        vm.reply("  yes, 7  ")
        assertEquals(Mark.Sending, vm.state.value.outgoing.single().mark)
        assertEquals("yes, 7", vm.state.value.outgoing.single().text)
        advanceUntilIdle()
        val post = line.calls.single { it.method == "POST" }
        assertEquals(mapOf("g" to g, "text" to "yes, 7", "nonce" to "nonceaaaaaaa"), post.form)
        assertEquals(2, line.count("/light/thread?"))
        // not in the thread yet (a dry-run Mac, or Messages still writing): kept, marked sent
        assertEquals(Mark.Sent, vm.state.value.outgoing.single().mark)
    }

    @Test fun aSentReplyGoesOnceTheThreadHasIt() = test {
        line.on("/light/thread?", json = threadJson, once = true)
        line.on("/light/thread?", json = threadJson.replace("]}", """,{"id":103,"me":true,"who":"","at":1763300003,"text":"yes, 7","kind":"text"}]}"""))
        line.on("/light/send", json = """{"v":1,"state":"sent","error":""}""")
        val vm = threadVm()
        vm.reload(); advanceUntilIdle()
        vm.reply("yes, 7"); advanceUntilIdle()
        assertTrue(vm.state.value.outgoing.isEmpty())
        assertEquals(103L, vm.state.value.messages.last().id)
    }

    @Test fun failedSendKeepsTheWordsAndRetriesWithTheSameNonce() = test {
        line.on("/light/thread?", json = threadJson)
        line.on("/light/send", json = """{"state":"failed","error":"not-delivered"}""", once = true)
        line.fail("/light/send", once = true) { LineFailure.StationAway() }
        line.on("/light/send", json = """{"state":"sent","error":""}""")
        val vm = threadVm()
        vm.reload(); advanceUntilIdle()
        vm.reply("yes, 7"); advanceUntilIdle()
        val out = vm.state.value.outgoing.single()
        assertEquals(Mark.NotSent, out.mark)
        assertEquals("yes, 7", out.text)
        vm.retry(out.nonce); advanceUntilIdle()
        assertEquals(Mark.NotSent, vm.state.value.outgoing.single().mark)
        assertEquals(Status.StationAway, vm.state.value.outgoing.single().why)
        vm.retry(out.nonce); advanceUntilIdle()
        val nonces = line.calls.filter { it.method == "POST" }.map { it.form["nonce"] }
        assertEquals(listOf("nonceaaaaaaa", "nonceaaaaaaa", "nonceaaaaaaa"), nonces)
        assertEquals(Mark.Sent, vm.state.value.outgoing.single().mark)
    }

    @Test fun unconfirmedPollsThreeTimesThenSettles() = test {
        line.on("/light/thread?", json = threadJson)
        line.on("/light/send", json = """{"state":"unconfirmed","error":""}""")
        line.on("/light/sent", status = 404, json = """{"state":"","error":"no-send"}""", once = true)
        line.on("/light/sent", json = """{"state":"unconfirmed","error":""}""")
        val vm = threadVm()
        vm.reload(); advanceUntilIdle()
        vm.reply("yes, 7"); runCurrent()
        assertEquals(0, line.count("/light/sent"))
        advanceTimeBy(4_001); runCurrent()
        assertEquals(1, line.count("/light/sent"))
        assertEquals("/light/sent?nonce=nonceaaaaaaa", line.calls.last().path)
        advanceUntilIdle()
        assertEquals(3, line.count("/light/sent"))
        assertEquals(Mark.NotConfirmed, vm.state.value.outgoing.single().mark)
        assertEquals(1, line.count("/light/send"))
    }

    @Test fun unconfirmedThatTurnsSentReloads() = test {
        line.on("/light/thread?", json = threadJson)
        line.on("/light/send", json = """{"state":"unconfirmed","error":""}""")
        line.on("/light/sent", json = """{"state":"unconfirmed","error":""}""", once = true)
        line.on("/light/sent", json = """{"state":"sent","error":""}""")
        val vm = threadVm()
        vm.reload(); advanceUntilIdle()
        vm.reply("yes, 7"); advanceUntilIdle()
        assertEquals(2, line.count("/light/sent"))
        assertEquals(2, line.count("/light/thread?"))
        assertEquals(Mark.Sent, vm.state.value.outgoing.single().mark)
    }

    @Test fun doneTellsTheMacThenLeaves() = test {
        line.on("/light/thread?", json = threadJson)
        line.on("/light/done", json = """{"v":1,"ok":true}""")
        val vm = threadVm()
        vm.reload(); advanceUntilIdle()
        assertFalse(vm.state.value.closed)
        vm.done(); advanceUntilIdle()
        assertEquals(mapOf("g" to g), line.calls.single { it.method == "POST" }.form)
        assertEquals("/light/done", line.calls.last().path)
        assertTrue(vm.state.value.closed)
        assertNull(vm.state.value.status)
    }

    @Test fun doneThatFailsSaysSoAndStaysThenTryAgainDoesItAgain() = test {
        line.on("/light/thread?", json = threadJson)
        line.fail("/light/done", once = true) { LineFailure.StationAway() }
        line.on("/light/done", json = """{"v":1,"ok":true}""")
        val vm = threadVm()
        vm.reload(); advanceUntilIdle()
        vm.done(); advanceUntilIdle()
        assertEquals(Status.StationAway, vm.state.value.status)
        assertFalse(vm.state.value.closed)
        assertEquals(2, vm.state.value.messages.size)
        vm.tryAgain(); advanceUntilIdle()
        assertEquals(2, line.count("/light/done"))
        assertEquals(1, line.count("/light/thread?"))
        assertTrue(vm.state.value.closed)
    }

    @Test fun doneOnAThreadTheMacNoLongerHasIsNotFound() = test {
        line.on("/light/thread?", json = threadJson)
        line.on("/light/done", status = 404, json = """{"v":1,"ok":false,"error":"no-thread"}""")
        val vm = threadVm()
        vm.reload(); advanceUntilIdle()
        vm.done(); advanceUntilIdle()
        assertEquals(Status.NotFound, vm.state.value.status)
        assertFalse(vm.state.value.closed)
    }

    @Test fun doneUnderThePaywall() = test {
        line.on("/light/thread?", json = threadJson)
        line.on("/light/done", status = 402, json = """{"paywall":true,"v":1}""")
        val vm = threadVm()
        vm.reload(); advanceUntilIdle()
        vm.done(); advanceUntilIdle()
        assertEquals(Status.Paywall, vm.state.value.status)
        assertFalse(vm.state.value.closed)
    }

    @Test fun paywallOnTheThread() = test {
        line.on("/light/thread?", status = 402, json = """{"paywall":true}""")
        val vm = threadVm()
        vm.reload(); advanceUntilIdle()
        assertEquals(Status.Paywall, vm.state.value.status)
    }

    @Test fun unknownThreadIsNotFound() = test {
        line.on("/light/thread?", status = 404, json = """{"error":"no-thread"}""")
        val vm = threadVm()
        vm.reload(); advanceUntilIdle()
        assertEquals(Status.NotFound, vm.state.value.status)
    }

    @Test fun aReplyAnHourAfterTheLastMessageGetsTheTimeAboveIt() = test {
        line.on("/light/thread?", json = threadJson)
        line.on("/light/send", json = """{"v":1,"state":"sent","error":""}""")
        // the last message was at 1763299200
        val late = ThreadViewModel(api, g, "Maya", now = { 1_763_299_200 + GAP_SECONDS + 60 }, nonce = { "nonceaaaaaaa" })
        late.reload(); advanceUntilIdle()
        late.reply("still on?")
        assertEquals(listOf(Gap.Time), outgoingGaps(late.state.value.messages, late.state.value.outgoing))
        advanceUntilIdle()
        // marked as before
        assertEquals(Mark.Sent, late.state.value.outgoing.single().mark)
        assertEquals(listOf(Gap.Time), outgoingGaps(late.state.value.messages, late.state.value.outgoing))

        val soon = threadVm()
        soon.reload(); advanceUntilIdle()
        soon.reply("yes")
        assertEquals(listOf(Gap.Same), outgoingGaps(soon.state.value.messages, soon.state.value.outgoing))
        advanceUntilIdle()
    }

    // ---- find and new

    private val findJson = """{"results":[
        {"g":"iMessage;-;+15550001111","handle":"+15550001111","name":"Maya Chen","sub":"(555) 000-1111"},
        {"g":"iMessage;+;chat777","handle":"","name":"Studio","sub":"A group of 2"},
        {"g":"","handle":"+15559998888","name":"(555) 999-8888","sub":"Send to this one"}]}"""

    @Test fun findThenOpen() = test {
        line.on("/light/find", json = findJson)
        val vm = FindViewModel(api, forNew = false)
        vm.search("ma ya"); advanceUntilIdle()
        assertEquals("/light/find?q=ma+ya", line.calls.single().path)
        val r = vm.state.value.results
        assertEquals(3, r.size)
        assertFalse(vm.state.value.editing)
        assertEquals(Pick.Thread("iMessage;-;+15550001111", "Maya Chen"), vm.pick(r[0]))
        assertEquals(Pick.Thread("iMessage;+;chat777", "Studio"), vm.pick(r[1]))
        assertEquals(Pick.Write("+15559998888", "(555) 999-8888"), vm.pick(r[2]))
    }

    private val findWithMessagesJson = """{"results":[
        {"g":"iMessage;-;+15550001111","handle":"+15550001111","name":"Maya Chen","sub":"(555) 000-1111"}],
        "messages":[
        {"g":"iMessage;+;chat777","name":"Studio","group":true,"id":101,"me":false,"who":"Jules","at":1763299100,"snip":"load-in moved to 4"},
        {"g":"iMessage;-;+15550001111","name":"Maya Chen","group":false,"id":33,"me":true,"who":"","at":1763290000,"snip":"see you at the load-in"}]}"""

    @Test fun searchShowsNamesThenMessagesAndOpensAtTheMessage() = test {
        line.on("/light/find", json = findWithMessagesJson)
        val vm = FindViewModel(api, forNew = false)
        vm.search("load-in"); advanceUntilIdle()
        assertEquals(listOf("Maya Chen"), vm.state.value.results.map { it.name })
        val hits = vm.state.value.messages
        assertEquals(listOf(101L, 33L), hits.map { it.id })
        assertEquals("load-in moved to 4", hits[0].snip)
        assertTrue(hits[0].group)
        assertEquals(FindExit.OpenAt("iMessage;+;chat777", "Studio", 101), vm.open(hits[0]))
    }

    @Test fun newMessagePickingShowsNamesOnly() = test {
        line.on("/light/find", json = findWithMessagesJson)
        val vm = FindViewModel(api, forNew = true)
        vm.search("load-in"); advanceUntilIdle()
        assertEquals(1, vm.state.value.results.size)
        assertTrue(vm.state.value.messages.isEmpty())
    }

    @Test fun nothingFoundOnlyWhenNeitherNamesNorMessages() = test {
        line.on("/light/find", json = """{"results":[],"messages":[]}""", once = true)
        line.on("/light/find", json = """{"results":[],"messages":[{"g":"g1","name":"A","group":false,"id":1,"me":false,"who":"A","at":1,"snip":"x"}]}""")
        val vm = FindViewModel(api, forNew = false)
        vm.search("zz"); advanceUntilIdle()
        assertTrue(vm.state.value.nothing)
        vm.search("x"); advanceUntilIdle()
        assertFalse(vm.state.value.nothing)
    }

    private val aroundJson = """{"v":1,"g":"$g","name":"Maya","group":false,"more":true,"more_after":true,
        "messages":[{"id":100,"me":true,"who":"","at":1763299000,"text":"on my way","kind":"text"},
                    {"id":101,"me":false,"who":"Maya","at":1763299100,"text":"coming at 7?","kind":"text"},
                    {"id":102,"me":true,"who":"","at":1763299200,"text":"yes","kind":"text"}]}"""

    @Test fun aThreadOpenedAtAMessageHoldsItAndPagesLater() = test {
        line.on("/light/thread?g=iMessage%3B-%3B%2B15550001111&after=102",
            json = """{"v":1,"g":"$g","name":"Maya","more":true,"more_after":false,
                "messages":[{"id":103,"me":false,"who":"Maya","at":1763299300,"text":"great","kind":"text"}]}""")
        line.on("/light/thread?g=iMessage%3B-%3B%2B15550001111&around=101", json = aroundJson)
        val vm = ThreadViewModel(api, g, "Maya", now = { 1_763_300_000 }, at = 101)
        vm.reload(); advanceUntilIdle()
        assertEquals("/light/thread?g=iMessage%3B-%3B%2B15550001111&around=101", line.calls.single().path)
        val s = vm.state.value
        assertEquals(101L, s.focus)
        assertEquals(Aim.At(101L, 1), s.aim)
        assertTrue(s.more)
        assertTrue(s.moreAfter)
        vm.later(); advanceUntilIdle()
        assertEquals(listOf(100L, 101L, 102L, 103L), vm.state.value.messages.map { it.id })
        assertFalse(vm.state.value.moreAfter)
        // later pages go in below: the view stays at the message
        assertEquals(Aim.At(101L, 1), vm.state.value.aim)
    }

    @Test fun aReplyFromAThreadOpenedAtAMessageReloadsTheNewest() = test {
        line.on("/light/thread?g=iMessage%3B-%3B%2B15550001111&around=101", json = aroundJson)
        line.on("/light/thread?", json = threadJson)
        line.on("/light/send", json = """{"v":1,"state":"sent","error":""}""")
        val vm = ThreadViewModel(api, g, "Maya", now = { 1_763_300_000 }, nonce = { "nonceaaaaaaa" }, at = 101)
        vm.reload(); advanceUntilIdle()
        vm.reply("ok"); advanceUntilIdle()
        assertEquals("/light/thread?g=iMessage%3B-%3B%2B15550001111", line.calls.last().path)
        assertFalse(vm.state.value.moreAfter)
        // the reply scrolls to the end, and so does the newest page that follows it
        assertEquals(Aim.End(3), vm.state.value.aim)
    }

    @Test fun newWritesToThePersonButOpensAGroup() = test {
        val vm = FindViewModel(api, forNew = true)
        assertEquals(Pick.Write("+15550001111", "Maya"), vm.pick(Person("iMessage;-;+15550001111", "+15550001111", "Maya", "")))
        assertEquals(Pick.Thread("iMessage;+;chat777", "Studio"), vm.pick(Person("iMessage;+;chat777", "", "Studio", "")))
    }

    @Test fun findFailureHasItsLine() = test {
        line.fail("/light/find", once = true) { LineFailure.NoNetwork() }
        line.on("/light/find", json = """{"results":[]}""")
        val vm = FindViewModel(api, forNew = false)
        vm.search("maya"); advanceUntilIdle()
        assertEquals(Status.NoNetwork, vm.state.value.status)
        vm.tryAgain(); advanceUntilIdle()
        assertNull(vm.state.value.status)
        assertTrue(vm.state.value.searched)
    }

    @Test fun newMessageOpensTheThreadItNames() = test {
        line.on("/light/new", json = """{"state":"sent","error":"","g":"iMessage;-;+15559998888"}""")
        val vm = NewViewModel(api, "+15559998888", "Sam", nonce = { "noncecccccccc" })
        vm.send("hello"); advanceUntilIdle()
        assertEquals(mapOf("handle" to "+15559998888", "text" to "hello", "nonce" to "noncecccccccc"), line.calls.single().form)
        assertEquals(FindExit.Open("iMessage;-;+15559998888", "Sam", "hello"), vm.state.value.done)
    }

    @Test fun aThreadOpenedAfterNewShowsTheWordsAsSentUntilItHoldsThem() = test {
        line.on("/light/thread?", json = threadJson, once = true)
        line.on("/light/thread?", json = threadJson.replace("]}", """,{"id":103,"me":true,"who":"","at":1763300010,"text":"hello","kind":"text"}]}"""))
        val vm = ThreadViewModel(api, g, "Maya", now = { 1_763_300_000 }, sent = "hello")
        vm.reload(); advanceUntilIdle()
        assertEquals(listOf("hello" to Mark.Sent), vm.state.value.outgoing.map { it.text to it.mark })
        vm.reload(); advanceUntilIdle()
        assertTrue(vm.state.value.outgoing.isEmpty())
    }

    @Test fun newMessageWithoutAThreadGoesBackSent() = test {
        line.on("/light/new", json = """{"state":"sent","error":""}""")
        val vm = NewViewModel(api, "+15559998888", "Sam", nonce = { "noncecccccccc" })
        vm.send("hello"); advanceUntilIdle()
        assertEquals(FindExit.Sent, vm.state.value.done)
    }

    @Test fun newMessageFailureKeepsWordsAndNonce() = test {
        line.fail("/light/new", once = true) { LineFailure.Cut("x") }
        line.on("/light/new", json = """{"state":"sent","error":""}""")
        var n = 0
        val vm = NewViewModel(api, "+15559998888", "Sam", nonce = { "nonce${n++}xxxxx" })
        vm.send("hello"); advanceUntilIdle()
        assertEquals(Mark.NotSent, vm.state.value.mark)
        assertEquals("hello", vm.state.value.text)
        vm.retry(); advanceUntilIdle()
        assertEquals(listOf("nonce0xxxxx", "nonce0xxxxx"), line.calls.map { it.form["nonce"] })
        assertEquals(FindExit.Sent, vm.state.value.done)
    }

    @Test fun newMessageToNobodyIsNotSent() = test {
        line.on("/light/new", status = 404, json = """{"state":"failed","error":"no-person"}""")
        val vm = NewViewModel(api, "+1", "Sam", nonce = { "noncecccccccc" })
        vm.send("hello"); advanceUntilIdle()
        assertEquals(Mark.NotSent, vm.state.value.mark)
        assertEquals(Status.NotFound, vm.state.value.why)
    }

    // ---- send limits

    @Test fun sendLimitAnswersAreFailedSendsNamingWhy() = test {
        line.on("/light/send", status = 429, json = """{"v":1,"state":"failed","error":"slow","line":{}}""", once = true)
        line.on("/light/send", status = 400, json = """{"v":1,"state":"failed","error":"too-long","line":{}}""", once = true)
        line.on("/light/new", status = 429, json = """{"v":1,"state":"failed","error":"slow","line":{}}""", once = true)
        line.on("/light/new", status = 400, json = """{"v":1,"state":"failed","error":"too-long","line":{}}""", once = true)
        line.on("/light/send", status = 500, json = """{"state":"failed","error":"engine"}""")
        val slow = api.send(g, "hi", "nonceaaaaaaa")
        val long = api.send(g, "hi", "nonceaaaaaaa")
        assertEquals(SendAnswer(SendState.Failed, "slow"), slow)
        assertEquals(SendAnswer(SendState.Failed, "too-long"), long)
        assertEquals(Status.Slow, Status.ofSend(slow))
        assertEquals(Status.TooLong, Status.ofSend(long))
        assertEquals(Status.Slow, Status.ofSend(api.newMessage("+1", "hi", "nonceaaaaaaa")))
        assertEquals(Status.TooLong, Status.ofSend(api.newMessage("+1", "hi", "nonceaaaaaaa")))
        assertNull(Status.ofSend(SendAnswer(SendState.Failed, "not-delivered")))
        // the engine faulted before Messages had it: a station problem, retried with the same nonce
        val e = assertFailsWith<ApiProblem.StationTrouble> { api.send(g, "hi", "nonceaaaaaaa") }
        assertEquals(Status.StationAway, Status.of(e))
        assertEquals("Too many messages. Wait a minute.", Status.Slow.line)
        assertEquals("That message is too long.", Status.TooLong.line)
    }

    @Test fun aSlowReplyKeepsItsWordsAndTryAgainSendsTheSameNonce() = test {
        line.on("/light/thread?", json = threadJson)
        line.on("/light/send", status = 429, json = """{"v":1,"state":"failed","error":"slow","line":{}}""", once = true)
        line.on("/light/send", json = """{"state":"sent","error":""}""")
        val vm = threadVm()
        vm.reload(); advanceUntilIdle()
        vm.reply("yes, 7"); advanceUntilIdle()
        val out = vm.state.value.outgoing.single()
        assertEquals(Mark.NotSent, out.mark)
        assertEquals(Status.Slow, out.why)
        assertEquals("yes, 7", out.text)
        vm.retry(out.nonce); advanceUntilIdle()
        assertEquals(listOf("nonceaaaaaaa", "nonceaaaaaaa"), line.calls.filter { it.method == "POST" }.map { it.form["nonce"] })
        assertEquals(Mark.Sent, vm.state.value.outgoing.single().mark)
    }

    @Test fun aTooLongReplyGoesBackToTheDraftAndANewPressIsANewSend() = test {
        line.on("/light/thread?", json = threadJson)
        line.on("/light/send", status = 400, json = """{"v":1,"state":"failed","error":"too-long","line":{}}""", once = true)
        line.on("/light/send", json = """{"state":"sent","error":""}""")
        val vm = threadVm()
        vm.reload(); advanceUntilIdle()
        vm.reply("a very long reply"); advanceUntilIdle()
        val out = vm.state.value.outgoing.single()
        assertEquals(Mark.NotSent, out.mark)
        assertEquals(Status.TooLong, out.why)
        assertEquals("a very long reply", vm.state.value.draft)
        // the same words would be too long again: Try again does not send them
        vm.retry(out.nonce); advanceUntilIdle()
        assertEquals(1, line.count("/light/send"))
        vm.reply("shorter"); advanceUntilIdle()
        val posts = line.calls.filter { it.method == "POST" }
        assertEquals(listOf("nonceaaaaaaa", "noncebbbbbbb"), posts.map { it.form["nonce"] })
        assertEquals("shorter", posts.last().form["text"])
    }

    @Test fun anEngineFaultOnAReplyIsTriedAgainWithTheSameNonce() = test {
        line.on("/light/thread?", json = threadJson)
        line.on("/light/send", status = 500, json = """{"state":"failed","error":"engine"}""", once = true)
        line.on("/light/send", json = """{"state":"sent","error":""}""")
        val vm = threadVm()
        vm.reload(); advanceUntilIdle()
        vm.reply("yes, 7"); advanceUntilIdle()
        val out = vm.state.value.outgoing.single()
        assertEquals(Mark.NotSent, out.mark)
        assertEquals(Status.StationAway, out.why)
        vm.retry(out.nonce); advanceUntilIdle()
        assertEquals(listOf("nonceaaaaaaa", "nonceaaaaaaa"), line.calls.filter { it.method == "POST" }.map { it.form["nonce"] })
    }

    @Test fun aSlowNewMessageKeepsItsWordsAndTryAgainSendsTheSameNonce() = test {
        line.on("/light/new", status = 429, json = """{"v":1,"state":"failed","error":"slow","line":{}}""", once = true)
        line.on("/light/new", json = """{"state":"sent","error":""}""")
        var n = 0
        val vm = NewViewModel(api, "+15559998888", "Sam", nonce = { "nonce${n++}xxxxx" })
        vm.send("hello"); advanceUntilIdle()
        assertEquals(Mark.NotSent, vm.state.value.mark)
        assertEquals(Status.Slow, vm.state.value.why)
        assertEquals("hello", vm.state.value.text)
        vm.retry(); advanceUntilIdle()
        assertEquals(listOf("nonce0xxxxx", "nonce0xxxxx"), line.calls.map { it.form["nonce"] })
        assertEquals(FindExit.Sent, vm.state.value.done)
    }

    @Test fun aTooLongNewMessageKeepsItsWordsAndAnEditIsANewSend() = test {
        line.on("/light/new", status = 400, json = """{"v":1,"state":"failed","error":"too-long","line":{}}""", once = true)
        line.on("/light/new", json = """{"state":"sent","error":""}""")
        var n = 0
        val vm = NewViewModel(api, "+15559998888", "Sam", nonce = { "nonce${n++}xxxxx" })
        vm.send("a very long hello"); advanceUntilIdle()
        assertEquals(Mark.NotSent, vm.state.value.mark)
        assertEquals(Status.TooLong, vm.state.value.why)
        assertEquals("a very long hello", vm.state.value.text)
        vm.retry(); advanceUntilIdle()
        assertEquals(1, line.calls.size)
        vm.edit()
        vm.send("hello"); advanceUntilIdle()
        assertEquals(listOf("nonce0xxxxx", "nonce1xxxxx"), line.calls.map { it.form["nonce"] })
        assertEquals("hello", line.calls.last().form["text"])
        assertEquals(FindExit.Sent, vm.state.value.done)
    }

    // ---- pairing

    private val qr = "decaf://light?v=1&c=ABCDEFGH1JK1MNPQRSTVWXYZ01&s=0123456789abcdef&h=wss%3A%2F%2Fhallway.example&k="

    @Test fun pairingRunsOnAScanThatParses() = test {
        var asked = 0
        val vm = PairViewModel(pairer = { asked++; PairResult.Paired(pairing()) }, allowLocal = false)
        vm.scanned("hello"); advanceUntilIdle()
        assertEquals(Strings.PAIR_NOT_A_CODE, vm.state.value.problem)
        assertEquals(0, asked)
        vm.scanned(qr); advanceUntilIdle()
        assertEquals(1, asked)
        assertTrue(vm.state.value.paired)
    }

    @Test fun refusedOrFailedPairingSaysSoAndAllowsAnotherScan() = test {
        val results = mutableListOf<PairResult>(PairResult.Refused("mismatch"), PairResult.Failed(LineFailure.NoNetwork()))
        val vm = PairViewModel(pairer = { results.removeAt(0) }, allowLocal = false)
        vm.scanned(qr); advanceUntilIdle()
        assertEquals(Strings.PAIR_REFUSED, vm.state.value.problem)
        assertFalse(vm.state.value.working)
        vm.scanned(qr); advanceUntilIdle()
        assertEquals(Strings.NO_NETWORK, vm.state.value.problem)
        assertFalse(vm.state.value.paired)
    }

    private fun pairing() = Pairing("aaaaaaaabbbbbbbb", "0123456789abcdef", ByteArray(32), "wss://hallway.example")
}
