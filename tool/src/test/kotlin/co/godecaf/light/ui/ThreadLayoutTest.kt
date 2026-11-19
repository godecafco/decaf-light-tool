package co.godecaf.light.ui

import co.godecaf.light.api.Kind
import co.godecaf.light.api.Message
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** 2026-11-19: two messages in a row from one person read as one paragraph, and the thread
 * opened with its last message under the bottom bar. */
class ThreadLayoutTest {
    private fun msg(id: Long, at: Long, me: Boolean = false, who: String = if (me) "" else "Maya") =
        Message(id, me, who, at, "words", Kind.Text)

    @Test fun theFirstMessageAndAnHourLaterGetTheTime() {
        assertEquals(Gap.First, gapBefore(null, msg(1, 1000)))
        assertEquals(Gap.Time, gapBefore(msg(1, 1000), msg(2, 1000 + GAP_SECONDS + 1)))
    }

    @Test fun theSamePersonAgainStillGetsABreak() {
        val g = gapBefore(msg(1, 1000), msg(2, 1060))
        assertEquals(Gap.Same, g)
        assertTrue(g.units >= 0.5f)
    }

    @Test fun theOtherSideOrAnotherPersonGetsMore() {
        assertEquals(Gap.Turn, gapBefore(msg(1, 1000), msg(2, 1060, me = true)))
        assertEquals(Gap.Turn, gapBefore(msg(1, 1000, me = true), msg(2, 1060)))
        assertEquals(Gap.Turn, gapBefore(msg(1, 1000, who = "Maya"), msg(2, 1060, who = "Sam")))
        assertTrue(Gap.Turn.units > Gap.Same.units)
    }

    @Test fun aReplyFromThisPhoneGetsTheSameBreaks() {
        assertEquals(Gap.First, gapBeforeOutgoing(null))
        assertEquals(Gap.Same, gapBeforeOutgoing(true))
        assertEquals(Gap.Turn, gapBeforeOutgoing(false))
    }

    @Test fun aReplyFromThisPhoneGetsTheTimeAnHourAfterTheMessageBefore() {
        assertEquals(Gap.Time, gapBeforeOutgoing(false, prevAt = 1000, at = 1000 + GAP_SECONDS + 1))
        assertEquals(Gap.Turn, gapBeforeOutgoing(false, prevAt = 1000, at = 1000 + GAP_SECONDS))
        val messages = listOf(msg(1, 1000))
        val sent = listOf(
            Outgoing("a", "hi", 1000 + 2 * GAP_SECONDS, Mark.Sent),
            Outgoing("b", "again", 1000 + 2 * GAP_SECONDS + 30, Mark.Sending),
            Outgoing("c", "later", 1000 + 4 * GAP_SECONDS, Mark.NotSent),
        )
        assertEquals(listOf(Gap.Time, Gap.Same, Gap.Time), outgoingGaps(messages, sent))
        assertEquals(listOf(Gap.First), outgoingGaps(emptyList(), sent.take(1)))
    }

    @Test fun theEndIsTheMeasuredEnd() {
        assertEquals(1800, aimTarget(Aim.End(1), max = 1800, y = null, lead = 160, held = 0))
        assertNull(aimTarget(Aim.Stay, max = 1800, y = null, lead = 160, held = 0))
    }

    @Test fun aSearchHitSitsALittleBelowTheTop() {
        assertNull(aimTarget(Aim.At(5, 1), max = 1800, y = null, lead = 160, held = 0))
        assertEquals(840, aimTarget(Aim.At(5, 1), max = 1800, y = 1000, lead = 160, held = 0))
        assertEquals(0, aimTarget(Aim.At(5, 1), max = 1800, y = 100, lead = 160, held = 0))
        assertEquals(1800, aimTarget(Aim.At(5, 1), max = 1800, y = 5000, lead = 160, held = 0))
    }

    @Test fun earlierKeepsTheMessageWhereItWasOnScreen() {
        // it was 120 below the top of the view; 2400 of older messages went in above it
        assertEquals(2400, aimTarget(Aim.Hold(5, 2), max = 5000, y = 2400 + 120, lead = 160, held = 120))
        assertNull(aimTarget(Aim.Hold(5, 2), max = 5000, y = null, lead = 160, held = 120))
    }

    @Test fun aimsOnlyNameAMessageWhenTheyAreAboutOne() {
        assertEquals(5L, Aim.At(5, 1).aimedId)
        assertEquals(5L, Aim.Hold(5, 1).aimedId)
        assertNull(Aim.End(1).aimedId)
    }
}
