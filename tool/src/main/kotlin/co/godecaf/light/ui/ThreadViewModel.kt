package co.godecaf.light.ui

import androidx.lifecycle.viewModelScope
import co.godecaf.light.api.LightApi
import co.godecaf.light.api.Message
import co.godecaf.light.api.SendAnswer
import co.godecaf.light.api.SendState
import com.thelightphone.sdk.LightViewModel
import com.thelightphone.sdk.SimpleLightScreen
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class Mark { Sending, Sent, NotSent, NotConfirmed }

/** A reply this phone sent, shown under the thread until a reload brings it back as a message. */
data class Outgoing(
    val nonce: String,
    val text: String,
    val at: Long,
    val mark: Mark,
    /** Why it was not sent, when the line itself stood in the way. */
    val why: Status? = null,
)

data class ThreadState(
    val g: String,
    val name: String,
    val group: Boolean = false,
    val messages: List<Message> = emptyList(),
    val outgoing: List<Outgoing> = emptyList(),
    val more: Boolean = false,
    val loaded: Boolean = false,
    val loading: Boolean = false,
    val status: Status? = null,
    /**
     * Where the screen scrolls: the end when the newest page arrives or a reply goes, the
     * message the thread was opened at, or the same place after Earlier adds older messages above.
     */
    val aim: Aim = Aim.Stay,
    /** Later messages exist: the thread was opened at a message, and there is more after it. */
    val moreAfter: Boolean = false,
    /** The message the thread was opened at. */
    val focus: Long? = null,
    /** Text typed into Reply and left without sending. */
    val draft: String = "",
    /** Done is on its way to the Mac. */
    val doing: Boolean = false,
    /** The Mac took Done: the screen goes back to the list. */
    val closed: Boolean = false,
    /** The status line is about Done, so Try again presses Done again. */
    val doneFailed: Boolean = false,
)

/**
 * One conversation. Loads once when opened (and again after a confirmed send); a reply shows at
 * once as sending, then sent, or not sent with its words kept and Try again sending the same
 * nonce, so a retry after a dropped answer never sends twice.
 */
class ThreadViewModel(
    private val api: LightApi,
    g: String,
    name: String,
    private val now: () -> Long = { System.currentTimeMillis() / 1000 },
    private val nonce: () -> String = LightApi::nonce,
    sent: String = "",
    /** A message id (a search hit): the thread opens at it instead of at the newest. */
    at: Long? = null,
) : LightViewModel<Unit>() {
    /** Used once, on the first load that succeeds; every later reload is the newest page. */
    private var anchor: Long? = at

    private val _state = MutableStateFlow(
        ThreadState(
            g = g,
            name = name,
            outgoing = if (sent.isBlank()) emptyList() else listOf(Outgoing("", sent.trim(), now(), Mark.Sent)),
        ),
    )
    val state: StateFlow<ThreadState> = _state.asStateFlow()
    private var opened = false

    override fun onScreenShow(screen: SimpleLightScreen<Unit>) {
        // shown again after the Reply editor: nothing to fetch
        if (opened) return
        opened = true
        reload()
    }

    fun tryAgain() = if (_state.value.doneFailed) done() else reload()

    /** Done on the Mac, as the desk's Done: on success the screen leaves; on failure it stays with the line. */
    fun done() {
        val s = _state.value
        if (s.doing || s.closed) return
        _state.update { it.copy(doing = true, status = null, doneFailed = false) }
        viewModelScope.launch {
            try {
                api.done(s.g)
                _state.update { it.copy(doing = false, closed = true) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val status = Status.of(e)
                _state.update { it.copy(doing = false, status = status, doneFailed = true) }
            }
        }
    }

    fun keepDraft(text: String) = _state.update { it.copy(draft = text) }

    fun reload() {
        _state.update { it.copy(loading = true) }
        val at = anchor
        viewModelScope.launch {
            try {
                if (at != null) {
                    val c = api.thread(_state.value.g, around = at)
                    anchor = null
                    _state.update { s ->
                        s.copy(
                            name = c.name.ifEmpty { s.name },
                            group = c.group,
                            messages = c.messages,
                            more = c.more,
                            moreAfter = c.moreAfter,
                            loaded = true,
                            loading = false,
                            status = null,
                            doneFailed = false,
                            focus = at,
                            aim = Aim.At(at, s.aim.seq + 1),
                        )
                    }
                    return@launch
                }
                val c = api.thread(_state.value.g)
                _state.update { s ->
                    s.copy(
                        name = c.name.ifEmpty { s.name },
                        group = c.group,
                        messages = c.messages,
                        more = c.more,
                        moreAfter = false,
                        loaded = true,
                        loading = false,
                        status = null,
                        doneFailed = false,
                        // a reply that came back as a message no longer needs its own line;
                        // one Messages has not written yet stays, marked sent
                        outgoing = s.outgoing.filter { it.mark != Mark.Sent || !landed(it, c.messages) },
                        aim = Aim.End(s.aim.seq + 1),
                    )
                }
            } catch (e: Exception) {
                fail(e)
            }
        }
    }

    fun earlier() {
        val s = _state.value
        val first = s.messages.firstOrNull() ?: return
        if (!s.more || s.loading) return
        _state.update { it.copy(loading = true) }
        viewModelScope.launch {
            try {
                val c = api.thread(s.g, before = first.id)
                _state.update { st ->
                    val known = st.messages.map { it.id }.toSet()
                    val older = c.messages.filter { it.id !in known }
                    st.copy(
                        messages = older + st.messages,
                        more = c.more,
                        loading = false,
                        status = null,
                        // the message that was first stays where it was on screen
                        aim = if (older.isEmpty()) st.aim else Aim.Hold(first.id, st.aim.seq + 1),
                    )
                }
            } catch (e: Exception) {
                fail(e)
            }
        }
    }

    /** The page after the last message, on a thread opened at a message. */
    fun later() {
        val s = _state.value
        val last = s.messages.lastOrNull() ?: return
        if (!s.moreAfter || s.loading) return
        _state.update { it.copy(loading = true) }
        viewModelScope.launch {
            try {
                val c = api.thread(s.g, after = last.id)
                _state.update { st ->
                    val known = st.messages.map { it.id }.toSet()
                    st.copy(messages = st.messages + c.messages.filter { it.id !in known }, moreAfter = c.moreAfter, loading = false, status = null)
                }
            } catch (e: Exception) {
                fail(e)
            }
        }
    }

    /** From the Reply editor. Blank text does nothing. */
    fun reply(text: String) {
        val words = text.trim()
        if (words.isEmpty()) return
        val out = Outgoing(nonce(), words, now(), Mark.Sending)
        _state.update { it.copy(outgoing = it.outgoing + out, draft = "", aim = Aim.End(it.aim.seq + 1)) }
        post(out.nonce)
    }

    /** Try again on a reply marked not sent: the same words, the same nonce. Not for words too long to go. */
    fun retry(nonce: String) {
        val out = _state.value.outgoing.firstOrNull { it.nonce == nonce } ?: return
        if (out.mark != Mark.NotSent || out.why == Status.TooLong) return
        mark(nonce, Mark.Sending)
        post(nonce)
    }

    private fun post(nonce: String) {
        val out = _state.value.outgoing.first { it.nonce == nonce }
        viewModelScope.launch {
            val answer: SendAnswer = try {
                api.send(_state.value.g, out.text, nonce)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                mark(nonce, Mark.NotSent, Status.of(e))
                return@launch
            }
            settle(nonce, answer)
        }
    }

    private suspend fun settle(nonce: String, first: SendAnswer) {
        var answer = first
        var tries = 0
        while (answer.state == SendState.Unconfirmed && tries < POLLS) {
            delay(POLL_MS)
            tries++
            answer = try {
                api.sent(nonce)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                SendAnswer(SendState.Unconfirmed)
            }
        }
        when (answer.state) {
            SendState.Sent -> {
                mark(nonce, Mark.Sent)
                reload()
            }
            SendState.Failed -> {
                val why = Status.ofSend(answer)
                mark(nonce, Mark.NotSent, why)
                // too long: the words go back to Reply to be shortened, and send again with a new nonce
                if (why == Status.TooLong) {
                    val words = _state.value.outgoing.first { it.nonce == nonce }.text
                    _state.update { if (it.draft.isBlank()) it.copy(draft = words) else it }
                }
            }
            SendState.Unconfirmed -> mark(nonce, Mark.NotConfirmed)
        }
    }

    /** The reply is in the thread now: a message of mine with the same words, from about when it was sent. */
    private fun landed(out: Outgoing, messages: List<Message>): Boolean =
        messages.any { it.me && it.text.trim() == out.text && it.at >= out.at - LANDED_SLACK_SECONDS }

    private fun mark(nonce: String, mark: Mark, why: Status? = null) = _state.update { s ->
        s.copy(outgoing = s.outgoing.map { if (it.nonce == nonce) it.copy(mark = mark, why = why) else it })
    }

    private fun fail(e: Exception) {
        val status = Status.of(e)
        _state.update { it.copy(loading = false, status = status, doneFailed = false) }
    }

    companion object {
        const val POLLS = 3
        const val POLL_MS = 4_000L

        /** The phone's clock and the Mac's may differ a little. */
        const val LANDED_SLACK_SECONDS = 300L
    }
}
