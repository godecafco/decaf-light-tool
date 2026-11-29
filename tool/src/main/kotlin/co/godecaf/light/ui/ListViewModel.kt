package co.godecaf.light.ui

import androidx.lifecycle.viewModelScope
import co.godecaf.light.api.ApiProblem
import co.godecaf.light.api.CodeRow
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

/** Where a view was scrolled to: the first row in sight, and how far it was scrolled past. */
data class Scroll(val index: Int = 0, val offset: Int = 0)

data class ListState(
    val view: ListView = ListView.Important,
    /** The Mac has turned All off: the tab is hidden. */
    val limit: Boolean = false,
    val rows: List<ThreadRow> = emptyList(),
    /** The Codes view's rows, newest first; empty on the other views. */
    val codes: List<CodeRow> = emptyList(),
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
    /** Goes up each time fresh rows replace the shown ones: the screen goes back to the top. */
    val replaced: Int = 0,
) {
    /** The view has nothing to show yet and is asking for it: the Loading line. */
    val firstLoad: Boolean get() = loading && !loaded

    /** Done asking, one way or the other: the Settings row may show. */
    val settled: Boolean get() = loaded || (!loading && status != null)
}

/**
 * The list. Loads when the screen is shown (first open, and back from a thread), never on a
 * timer. Each view keeps the rows it last loaded, the pages loaded and where it was scrolled, in
 * memory only: switching back to a view shows them at once and asks for the first page quietly,
 * changing nothing when its head is the same.
 */
class ListViewModel(
    private val api: LightApi,
    /** Forgets the station (clears the book). */
    private val forget: suspend () -> Unit = {},
) : LightViewModel<ListExit>() {
    private val _state = MutableStateFlow(ListState())
    val state: StateFlow<ListState> = _state.asStateFlow()
    private var job: Job? = null

    /** What each view last showed. A view is here once it has answered. */
    private class Kept(val rows: List<ThreadRow>, val more: Boolean, val next: String?, val scroll: Scroll)

    private val kept = HashMap<ListView, Kept>()

    /** What the Codes view last showed, and where it was scrolled; null until it has answered. */
    private var keptCodes: List<CodeRow>? = null
    private var codesScroll = Scroll()

    /** The views remembered now; for tests. */
    internal val remembered: Set<ListView>
        get() = kept.keys.toSet() + (if (keptCodes != null) setOf(ListView.Codes) else emptySet())

    override fun onScreenShow(screen: SimpleLightScreen<ListExit>) {
        _state.update { it.copy(sentNote = false) }
        reload()
    }

    fun show(view: ListView) {
        if (view == ListView.All && _state.value.limit) return
        job?.cancel()
        val k = kept[view]
        val codes = if (view == ListView.Codes) keptCodes else null
        _state.update {
            it.copy(
                view = view,
                rows = k?.rows.orEmpty(),
                codes = codes.orEmpty(),
                more = k?.more ?: false,
                next = k?.next,
                loaded = if (view == ListView.Codes) codes != null else k != null,
                loading = false,
                status = null,
            )
        }
        reload()
    }

    fun tryAgain() = reload()

    /** Where [view] was scrolled to when last seen. */
    fun scrollOf(view: ListView): Scroll =
        if (view == ListView.Codes) codesScroll else kept[view]?.scroll ?: Scroll()

    /** The screen reports where the person has scrolled the view it shows. */
    fun keepScroll(view: ListView, index: Int, offset: Int) {
        if (view == ListView.Codes) {
            if (keptCodes != null) codesScroll = Scroll(index, offset)
            return
        }
        val k = kept[view] ?: return
        kept[view] = Kept(k.rows, k.more, k.next, Scroll(index, offset))
    }

    /**
     * Confirmed on the unpair screen. In the view model's scope: the answer arrives while this
     * screen is coming back, when a scope remembered by its composition is already gone.
     */
    fun unpair() {
        job?.cancel()
        kept.clear()
        keptCodes = null
        codesScroll = Scroll()
        _state.update { it.copy(rows = emptyList(), codes = emptyList(), more = false, next = null, loaded = false, loading = false) }
        viewModelScope.launch {
            forget()
            _state.update { it.copy(unpaired = true) }
        }
    }

    fun noteSent() = _state.update { it.copy(sentNote = true) }

    /** The first page of the current view: quiet when it has rows to show, else the first load. */
    fun reload() = load(older = false)

    /** Older pages: also while a quiet refresh is out (it gives way), not twice at once. */
    fun older() {
        if (!_state.value.more || (pagingOlder && _state.value.loading)) return
        load(older = true)
    }

    private var pagingOlder = false

    private fun load(older: Boolean) {
        if (_state.value.view == ListView.Codes) {
            if (!older) loadCodes()
            return
        }
        job?.cancel()
        pagingOlder = older
        val view = _state.value.view
        // the station's exact cursor; a station without one pages by the last row's second
        val before = if (older) _state.value.next ?: _state.value.rows.lastOrNull()?.at?.toString() else null
        _state.update { it.copy(loading = true) }
        job = viewModelScope.launch {
            try {
                val page = api.threads(view, before)
                _state.update {
                    // the limit line stays only on the Important it fell back to
                    val status = if (it.status == Status.Limited && it.view == ListView.Important) Status.Limited else null
                    val next = when {
                        older -> it.copy(
                            rows = it.rows + page.threads.filter { r -> it.rows.none { o -> o.g == r.g } },
                            more = page.more,
                            next = page.next,
                        )
                        !it.loaded -> it.copy(rows = page.threads, more = page.more, next = page.next)
                        sameHead(it.rows, page.threads) -> {
                            // nothing a person can see changed: the rows, the pages and the scroll stay
                            val head = page.threads
                            val all = it.rows.size == head.size
                            it.copy(
                                rows = head + it.rows.drop(head.size),
                                more = if (all) page.more else it.more,
                                next = if (all) page.next else it.next,
                            )
                        }
                        else -> {
                            kept.remove(view)
                            it.copy(rows = page.threads, more = page.more, next = page.next, replaced = it.replaced + 1)
                        }
                    }
                    next.copy(limit = page.limit, loaded = true, loading = false, status = status)
                }
                keep(view)
            } catch (e: ApiProblem.Limited) {
                // All was turned off on the Mac since the tab was shown
                kept.remove(ListView.All)
                val k = kept[ListView.Important]
                _state.update {
                    it.copy(
                        view = ListView.Important,
                        limit = true,
                        rows = k?.rows.orEmpty(),
                        more = k?.more ?: false,
                        next = k?.next,
                        loaded = k != null,
                        status = Status.Limited,
                    )
                }
                // this job is ending: the next load must not cancel it from inside
                job = null
                pagingOlder = false
                load(older = false)
            } catch (e: LineFailure.NotPaired) {
                _state.update { it.copy(loading = false, unpaired = true) }
            } catch (e: Exception) {
                // the rows on screen stay; the line and Try again go above them
                val status = Status.of(e)
                _state.update { it.copy(loading = false, status = status) }
            }
        }
    }

    /**
     * The Codes view, asked of `/light/codes`: one page, no Older. Quiet when it has rows to show;
     * the same codes change nothing, new ones replace them from the top. A Mac without the route
     * (an older Decaf, 404) says it could not do that.
     */
    private fun loadCodes() {
        job?.cancel()
        pagingOlder = false
        _state.update { it.copy(loading = true) }
        job = viewModelScope.launch {
            try {
                val codes = api.codes()
                _state.update {
                    if (it.view != ListView.Codes) return@update it
                    val fresh = it.loaded && it.codes != codes
                    it.copy(
                        codes = codes,
                        more = false,
                        next = null,
                        loaded = true,
                        loading = false,
                        status = null,
                        replaced = if (fresh) it.replaced + 1 else it.replaced,
                    )
                }
                if (_state.value.view == ListView.Codes) {
                    if (keptCodes != null && keptCodes != codes) codesScroll = Scroll()
                    keptCodes = codes
                }
            } catch (e: LineFailure.NotPaired) {
                _state.update { it.copy(loading = false, unpaired = true) }
            } catch (e: ApiProblem.NotFound) {
                _state.update { it.copy(loading = false, status = Status.Trouble) }
            } catch (e: Exception) {
                val status = Status.of(e)
                _state.update { it.copy(loading = false, status = status) }
            }
        }
    }

    /** Keeps what [view] shows now, with the scroll it had unless its rows were replaced. */
    private fun keep(view: ListView) {
        val s = _state.value
        if (s.view != view) return
        kept[view] = Kept(s.rows, s.more, s.next, kept[view]?.scroll ?: Scroll())
    }

    private companion object {
        /** The fresh first page reads the same as the top of what is shown. */
        fun sameHead(shown: List<ThreadRow>, fresh: List<ThreadRow>): Boolean = when {
            fresh.isEmpty() -> shown.isEmpty()
            else -> fresh.size <= shown.size && fresh.indices.all { looksSame(shown[it], fresh[it]) }
        }

        /**
         * The same conversation, under the same name, with the same newest message time. A row shows
         * only its name, but a new message moves it, so the time still tells a changed list.
         */
        fun looksSame(a: ThreadRow, b: ThreadRow): Boolean = a.g == b.g && a.name == b.name && a.at == b.at
    }
}
