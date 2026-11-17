package co.godecaf.light.ui

import androidx.lifecycle.viewModelScope
import co.godecaf.light.api.LightApi
import co.godecaf.light.api.MessageHit
import co.godecaf.light.api.Person
import com.thelightphone.sdk.LightViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Where the list goes after Find or New. */
sealed class FindExit {
    /** `sent`: words a first message just sent, shown in the thread until it holds them. */
    data class Open(val g: String, val name: String, val sent: String = "") : FindExit()

    /** A conversation opened at one message (a search hit). */
    data class OpenAt(val g: String, val name: String, val at: Long) : FindExit()
    data object Sent : FindExit()
}

/** What tapping a result leads to. */
sealed class Pick {
    data class Thread(val g: String, val name: String) : Pick()
    data class Write(val handle: String, val name: String) : Pick()
}

data class FindState(
    /** True while the editor is up; false shows the results. */
    val editing: Boolean = true,
    val query: String = "",
    val results: List<Person> = emptyList(),
    /** Messages whose words matched; always empty on the New road. */
    val messages: List<MessageHit> = emptyList(),
    val searched: Boolean = false,
    val loading: Boolean = false,
    val status: Status? = null,
) {
    /** Asked, and neither a name nor a message matched. */
    val nothing: Boolean get() = searched && results.isEmpty() && messages.isEmpty()
}

/**
 * Search: people and groups by name, then messages by their words. `forNew` is the New road:
 * names only, a person is written to by handle even when a conversation exists, and only a
 * group (no handle) opens its thread.
 */
class FindViewModel(private val api: LightApi, val forNew: Boolean) : LightViewModel<FindExit>() {
    private val _state = MutableStateFlow(FindState())
    val state: StateFlow<FindState> = _state.asStateFlow()
    private var job: Job? = null

    fun edit() = _state.update { it.copy(editing = true) }

    /** Back out of the editor to the results it came from. */
    fun cancelEdit() = _state.update { it.copy(editing = false) }

    fun search(text: String) {
        val q = text.trim()
        _state.update {
            it.copy(editing = false, query = q, results = emptyList(), messages = emptyList(), searched = false, loading = true, status = null)
        }
        job?.cancel()
        job = viewModelScope.launch {
            try {
                val found = api.find(q)
                _state.update {
                    it.copy(
                        results = found.people,
                        messages = if (forNew) emptyList() else found.messages,
                        searched = true,
                        loading = false,
                    )
                }
            } catch (e: Exception) {
                val status = Status.of(e)
                _state.update { it.copy(loading = false, status = status) }
            }
        }
    }

    fun tryAgain() = search(_state.value.query)

    /** A message match opens its conversation at that message. */
    fun open(hit: MessageHit): FindExit = FindExit.OpenAt(hit.g, hit.name, hit.id)

    fun pick(p: Person): Pick = when {
        forNew && p.handle.isNotEmpty() -> Pick.Write(p.handle, p.name)
        p.g.isNotEmpty() -> Pick.Thread(p.g, p.name)
        else -> Pick.Write(p.handle, p.name)
    }
}
