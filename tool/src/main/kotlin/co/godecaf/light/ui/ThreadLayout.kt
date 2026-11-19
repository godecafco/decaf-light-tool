package co.godecaf.light.ui

import co.godecaf.light.api.Message

/** More than this between two messages puts the time between them. */
const val GAP_SECONDS = 3600L

/** What sits between a message and the one before it. */
enum class Gap(
    /** Space above the message, in grid units; the time line brings its own. */
    val units: Float,
) {
    /** The first message: the time goes above it. */
    First(0f),

    /** More than an hour since the one before: the time goes between them. */
    Time(0f),

    /** The same person again: a clear break, so two messages never read as one. */
    Same(0.75f),

    /** The other side, or another person in a group: a little more. */
    Turn(1.25f),
}

/** The space before [m], given the message drawn above it. */
fun gapBefore(prev: Message?, m: Message): Gap = when {
    prev == null -> Gap.First
    m.at - prev.at > GAP_SECONDS -> Gap.Time
    prev.me != m.me || prev.who != m.who -> Gap.Turn
    else -> Gap.Same
}

/**
 * The space before a reply sent from this phone, shown under the thread. It counts as said at
 * [at] (when this phone sent it), so the hour rule puts the time above it as it would a message.
 */
fun gapBeforeOutgoing(prevMine: Boolean?, prevAt: Long? = null, at: Long = 0): Gap = when {
    prevMine == null -> Gap.First
    prevAt != null && at - prevAt > GAP_SECONDS -> Gap.Time
    prevMine -> Gap.Same
    else -> Gap.Turn
}

/** The space before each of [outgoing], drawn in order under [messages]. */
fun outgoingGaps(messages: List<Message>, outgoing: List<Outgoing>): List<Gap> {
    var prevMine: Boolean? = messages.lastOrNull()?.me
    var prevAt: Long? = messages.lastOrNull()?.at
    return outgoing.map { out ->
        gapBeforeOutgoing(prevMine, prevAt, out.at).also {
            prevMine = true
            prevAt = out.at
        }
    }
}

/**
 * Where the conversation is scrolled to. Each new one has a higher [seq], so the same aim twice
 * (two sends in a row) still moves the view.
 */
sealed interface Aim {
    val seq: Int

    /** Leave the view where it is. */
    data object Stay : Aim {
        override val seq = 0
    }

    /** The very end: the last line fully above the bottom bar. */
    data class End(override val seq: Int) : Aim

    /** A message (a search hit), a little below the top so what led up to it shows. */
    data class At(val id: Long, override val seq: Int) : Aim

    /** Older messages went in above: [id] stays where it was on screen. */
    data class Hold(val id: Long, override val seq: Int) : Aim
}

/**
 * The scroll offset for [aim] once the content is measured, or null when there is nothing to do yet.
 *
 * [max] is the furthest the view scrolls; [y] the top of the aimed message within the content
 * (null until it is laid out); [lead] how far below the top a search hit sits; [held] how far below
 * the top of the view the held message was before older messages went in above it.
 */
fun aimTarget(aim: Aim, max: Int, y: Int?, lead: Int, held: Int): Int? = when (aim) {
    Aim.Stay -> null
    is Aim.End -> max
    is Aim.At -> y?.let { (it - lead).coerceIn(0, max) }
    is Aim.Hold -> y?.let { (it - held).coerceIn(0, max) }
}

/** The message an aim is about, if any. */
val Aim.aimedId: Long?
    get() = when (this) {
        is Aim.At -> id
        is Aim.Hold -> id
        else -> null
    }
