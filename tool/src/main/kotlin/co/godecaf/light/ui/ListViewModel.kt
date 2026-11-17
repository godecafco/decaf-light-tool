package co.godecaf.light.ui

import androidx.lifecycle.viewModelScope
import co.godecaf.light.api.ApiProblem
import co.godecaf.light.api.LightApi
import co.godecaf.light.api.ListView
import co.godecaf.light.api.ThreadRow
import co.godecaf.light.line.LineFailure
import com.thelightphone.sdk.LightViewModel
import com.thelightphone.sdk.SimpleLightScreen
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** What the list screen hands back to the start screen. */
enum class ListExit { Unpaired }

data class ListState(
    val view: ListView = ListView.Important,
    /** The Mac has turned All off: the tab is hidden. */
    val limit: Boolean = false,
    val rows: List<ThreadRow> = emptyList(),
    val more: Boolean = false,
    /** The station's cursor for the page after [rows]; null when it sent none. */
    val next: String? = null,
    /** True once the current view has answered at least once. */
    val loaded: Boolean = false,
    val loading: Boolean = false,
    val status: Status? = null,
    /** "Sent." after a new message that did not come back with a thread. */
    val sentNote: Boolean = false,
    /** The book is empty: the screen goes back to pairing. */
    val unpaired: Boolean = false,
)

/**
 * The list. Loads when the screen is shown (first open, and back from a thread), never on a
 * timer. Rows live in memory only.
 */
class ListViewModel(
    private val api: LightApi,
    /** Forgets the station (clears the book). */
    private val forget: suspend () -> Unit = {},
) : LightViewModel<ListExit>() {
    private val _state = MutableStateFlow(ListState())
    val state: StateFlow<ListState> = _state.asStateFlow()
    private var job: Job? = null

    override fun onScreenShow(screen: SimpleLightScreen<ListExit>) {
        _state.update { it.copy(sentNote = false) }
        reload()
    }

    fun show(view: ListView) {
        if (view == ListView.All && _state.value.limit) return
        _state.update { it.copy(view = view, rows = emptyList(), more = false, next = null, loaded = false, status = null) }
        reload()
    }

    fun tryAgain() = reload()

    /**
     * Confirmed on the unpair screen. In the view model's scope: the answer arrives while this
     * screen is coming back, when a scope remembered by its composition is already gone.
     */
    fun unpair() {
        job?.cancel()
        viewModelScope.launch {
            forget()
            _state.update { it.copy(unpaired = true) }
        }
    }

    fun noteSent() = _state.update { it.copy(sentNote = true) }

    fun reload() = load(older = false)

    fun older() {
        if (!_state.value.more || _state.value.loading) return
        load(older = true)
    }

    private fun load(older: Boolean) {
        job?.cancel()
        val view = _state.value.view
        // the station's exact cursor; a station without one pages by the last row's second
        val before = if (older) _state.value.next ?: _state.value.rows.lastOrNull()?.at?.toString() else null
        _state.update { it.copy(loading = true) }
        job = viewModelScope.launch {
            try {
                val page = api.threads(view, before)
                _state.update {
                    it.copy(
                        limit = page.limit,
                        rows = if (older) it.rows + page.threads.filter { r -> it.rows.none { o -> o.g == r.g } } else page.threads,
                        more = page.more,
                        next = page.next,
                        loaded = true,
                        loading = false,
                        // the limit line stays only on the Important it fell back to
                        status = if (it.status == Status.Limited && it.view == ListView.Important) Status.Limited else null,
                    )
                }
            } catch (e: ApiProblem.Limited) {
                // All was turned off on the Mac since the tab was shown
                _state.update {
                    it.copy(
                        view = ListView.Important, limit = true, rows = emptyList(), more = false, next = null, loaded = false,
                        status = Status.Limited,
                    )
                }
                reloadImportantAfterLimit()
            } catch (e: LineFailure.NotPaired) {
                _state.update { it.copy(loading = false, unpaired = true) }
            } catch (e: Exception) {
                val status = Status.of(e)
                _state.update { it.copy(loading = false, status = status) }
            }
        }
    }

    private fun reloadImportantAfterLimit() {
        job = viewModelScope.launch {
            try {
                val page = api.threads(ListView.Important, null)
                _state.update {
                    it.copy(limit = true, rows = page.threads, more = page.more, next = page.next, loaded = true, loading = false)
                }
            } catch (e: LineFailure.NotPaired) {
                _state.update { it.copy(loading = false, unpaired = true) }
            } catch (e: Exception) {
                val status = Status.of(e)
                _state.update { it.copy(loading = false, status = status) }
            }
        }
    }
}
