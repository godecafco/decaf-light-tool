package co.godecaf.light.ui

import androidx.lifecycle.viewModelScope
import co.godecaf.light.api.LightApi
import co.godecaf.light.api.SendAnswer
import co.godecaf.light.api.SendState
import com.thelightphone.sdk.LightViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class NewState(
    val handle: String,
    val name: String,
    /** The words, kept through every failure. */
    val text: String = "",
    val editing: Boolean = true,
    val mark: Mark? = null,
    val why: Status? = null,
    /** Set once the send went: where the screen goes next. */
    val done: FindExit? = null,
)

/** A first message to one person, by handle. Try again re-sends the same nonce. */
class NewViewModel(
    private val api: LightApi,
    handle: String,
    name: String,
    private val nonce: () -> String = LightApi::nonce,
) : LightViewModel<FindExit>() {
    private val _state = MutableStateFlow(NewState(handle, name))
    val state: StateFlow<NewState> = _state.asStateFlow()
    private var current: String? = null

    fun edit() = _state.update { it.copy(editing = true, mark = null, why = null) }

    fun keepDraft(text: String) = _state.update { it.copy(text = text) }

    fun send(text: String) {
        val words = text.trim()
        if (words.isEmpty()) return
        // new words, new nonce; the same words again (after Edit without changes) keep it
        if (current == null || words != _state.value.text) current = nonce()
        _state.update { it.copy(text = words, editing = false) }
        post()
    }

    /** Not for words too long to go: those are edited, and an edited send is a new nonce. */
    fun retry() {
        if (_state.value.mark != Mark.NotSent || _state.value.why == Status.TooLong) return
        post()
    }

    private fun post() {
        val n = current ?: return
        val s = _state.value
        _state.update { it.copy(mark = Mark.Sending, why = null) }
        viewModelScope.launch {
            var answer: SendAnswer = try {
                api.newMessage(s.handle, s.text, n)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val why = Status.of(e)
                _state.update { it.copy(mark = Mark.NotSent, why = why) }
                return@launch
            }
            var tries = 0
            while (answer.state == SendState.Unconfirmed && tries < ThreadViewModel.POLLS) {
                delay(ThreadViewModel.POLL_MS)
                tries++
                answer = try {
                    api.sent(n)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    SendAnswer(SendState.Unconfirmed)
                }
            }
            when (answer.state) {
                SendState.Sent -> _state.update {
                    it.copy(
                        mark = Mark.Sent,
                        done = if (answer.g.isNotEmpty()) FindExit.Open(answer.g, it.name, it.text) else FindExit.Sent,
                    )
                }
                SendState.Failed -> _state.update { it.copy(mark = Mark.NotSent, why = Status.ofSend(answer)) }
                SendState.Unconfirmed -> _state.update { it.copy(mark = Mark.NotConfirmed) }
            }
        }
    }
}
