package co.godecaf.light.ui

import android.text.format.DateFormat
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import co.godecaf.light.api.CodeRow
import co.godecaf.light.api.Kind
import co.godecaf.light.api.ListView
import co.godecaf.light.api.ThreadRow
import com.thelightphone.sdk.LightScreen
import com.thelightphone.sdk.SealedLightActivity
import com.thelightphone.sdk.ui.LightBarButton
import com.thelightphone.sdk.ui.LightBottomBar
import com.thelightphone.sdk.ui.LightIcons
import com.thelightphone.sdk.ui.LightLazyScrollView
import com.thelightphone.sdk.ui.LightText
import com.thelightphone.sdk.ui.LightTextVariant
import com.thelightphone.sdk.ui.gridUnitsAsDp
import com.thelightphone.sdk.ui.lightClickable

/**
 * Every list row, the Older row and the Settings row are this tall (LightLazyScrollView needs one
 * height): one line of the name, sized like Light's own one-line list rows (the ui-demo's 3.5).
 */
private const val ROW_UNITS = 3.5f

/**
 * The Codes view's rows (and its Loading, empty and Settings rows: one height per list): the code
 * in Heading, a size up from the names, over one Paragraph line.
 */
private const val CODE_ROW_UNITS = 5f

/** The device's own way of writing times and dates. */
internal fun deviceWhen() = When(best = { locale, skeleton -> DateFormat.getBestDateTimePattern(locale, skeleton) })

class ListScreen(
    sealedActivity: SealedLightActivity,
    private val wiring: Wiring,
) : LightScreen<ListExit, ListViewModel>(sealedActivity) {
    override val viewModelClass = ListViewModel::class.java

    override fun createViewModel() = ListViewModel(wiring.api, forget = { wiring.book.clear() })

    private fun openThread(g: String, name: String, sent: String = "", at: Long? = null) {
        navigateTo({ ThreadScreen(it, wiring, g, name, sent, at) })
    }

    private fun find(forNew: Boolean) {
        navigateTo({ FindScreen(it, wiring, forNew) }) { exit ->
            when (exit) {
                is FindExit.Open -> openThread(exit.g, exit.name, exit.sent)
                is FindExit.OpenAt -> openThread(exit.g, exit.name, at = exit.at)
                FindExit.Sent -> viewModel.noteSent()
            }
        }
    }

    @Composable
    override fun Content() {
        val state by viewModel.state.collectAsState()
        LaunchedEffect(state.unpaired) { if (state.unpaired) goBack(ListExit.Unpaired) }

        fun settings() {
            navigateTo({ SettingsScreen(it, wiring, state.limit) }) { unpair -> if (unpair) viewModel.unpair() }
        }

        // each view comes back where it was left; fresh rows that replaced it start at the top
        val view = state.view
        val codesView = view == ListView.Codes
        val rowUnits = if (codesView) CODE_ROW_UNITS else ROW_UNITS
        val clock = remember { deviceWhen() }
        val now = System.currentTimeMillis() / 1000
        val list = remember(view, state.replaced) {
            val at = viewModel.scrollOf(view)
            LazyListState(at.index, at.offset)
        }
        LaunchedEffect(list) {
            snapshotFlow { list.firstVisibleItemIndex to list.firstVisibleItemScrollOffset }
                .collect { (index, offset) -> viewModel.keepScroll(view, index, offset) }
        }

        Page {
            TopBar(Strings.TITLE, null)
            Tabs(state.view, state.limit, viewModel::show)
            Column(modifier = Modifier.weight(1f).fillMaxWidth()) {
                state.status?.let { status ->
                    StatusLine(
                        status = status,
                        onTryAgain = if (status == Status.Limited) null else viewModel::tryAgain,
                        modifier = Modifier.padding(bottom = 1f.gridUnitsAsDp()),
                    )
                }
                if (state.sentNote) {
                    LightText(
                        text = Strings.SENT_NOTE,
                        variant = LightTextVariant.Copy,
                        lighten = true,
                        modifier = Modifier.padding(start = 1f.gridUnitsAsDp(), bottom = 1f.gridUnitsAsDp()),
                    )
                }
                LightLazyScrollView(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    listState = list,
                    uniformItemHeightGridUnits = rowUnits,
                ) {
                    if (codesView) {
                        items(state.codes.size) { i ->
                            val code = state.codes[i]
                            CodeRowView(code, clock.row(code.at, now))
                        }
                    } else {
                        items(state.rows.size, key = { state.rows[it].g }) { i ->
                            val row = state.rows[i]
                            ThreadRowView(row) { openThread(row.g, row.name) }
                        }
                    }
                    if (state.firstLoad) {
                        item { TextRow(Strings.LOADING, rowUnits, lighten = true) }
                    }
                    val empty = if (codesView) state.codes.isEmpty() else state.rows.isEmpty()
                    if (state.loaded && empty && state.status == null) {
                        item { TextRow(emptyLine(state.view), rowUnits, lighten = true) }
                    }
                    if (state.more) {
                        item { TextRow(Strings.OLDER, rowUnits, onClick = viewModel::older) }
                    }
                    if (state.settled) {
                        // set apart from the rows: its words sit at the foot of a full row
                        item { TextRow(Strings.SETTINGS, rowUnits, lighten = true, onClick = ::settings, align = Alignment.BottomStart) }
                    }
                }
            }
            LightBottomBar(
                items = listOf(
                    LightBarButton.LightIcon(icon = LightIcons.SEARCH, contentDescription = Strings.FIND, onClick = { find(false) }),
                    LightBarButton.LightIcon(icon = LightIcons.COMPOSE_MESSAGE, contentDescription = Strings.NEW, onClick = { find(true) }),
                ),
            )
        }
    }
}

private fun emptyLine(view: ListView) = when (view) {
    ListView.Important -> Strings.EMPTY_IMPORTANT
    ListView.Unread -> Strings.EMPTY_UNREAD
    ListView.All -> Strings.EMPTY_ALL
    ListView.Codes -> Strings.CODES_EMPTY
}

/**
 * Plain words across the top of the content; the selected one underlined. Codes shows whatever
 * the Mac's All setting is. The four words in Copy, 1.5 units apart, come to about 900 of the
 * 1,000 px between the side margins on the 1080-wide screen, so the spacing stays as it was.
 */
@Composable
private fun Tabs(selected: ListView, limit: Boolean, onSelect: (ListView) -> Unit) {
    val views = ListView.entries.filter { it != ListView.All || !limit }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 1f.gridUnitsAsDp(), end = 1f.gridUnitsAsDp(), bottom = 1f.gridUnitsAsDp()),
        horizontalArrangement = Arrangement.spacedBy(1.5f.gridUnitsAsDp()),
    ) {
        views.forEach { view ->
            LightText(
                text = when (view) {
                    ListView.Important -> Strings.VIEW_IMPORTANT
                    ListView.Unread -> Strings.VIEW_UNREAD
                    ListView.All -> Strings.VIEW_ALL
                    ListView.Codes -> Strings.VIEW_CODES
                },
                variant = LightTextVariant.Copy,
                maxLines = 1,
                underline = view == selected,
                lighten = view != selected,
                modifier = Modifier.lightClickable { onSelect(view) },
            )
        }
    }
}

/** A conversation in the list: its name only, on one line, cut with an ellipsis — as on the Mac. */
@Composable
private fun ThreadRowView(row: ThreadRow, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(ROW_UNITS.gridUnitsAsDp())
            .lightClickable(onClick = onClick)
            .padding(horizontal = 1f.gridUnitsAsDp()),
        contentAlignment = Alignment.CenterStart,
    ) {
        LightText(text = row.name, variant = LightTextVariant.Copy, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/**
 * A code: the code itself in Heading, the most prominent thing in the row, then one lighter line
 * with who sent it and when. Not a conversation: it opens nothing.
 */
@Composable
private fun CodeRowView(code: CodeRow, time: String) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .height(CODE_ROW_UNITS.gridUnitsAsDp())
            .padding(horizontal = 1f.gridUnitsAsDp()),
        verticalArrangement = Arrangement.Center,
    ) {
        LightText(text = code.code, variant = LightTextVariant.Heading, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
            LightText(
                text = code.from,
                variant = LightTextVariant.Paragraph,
                lighten = true,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(end = 1f.gridUnitsAsDp()),
            )
            LightText(text = time, variant = LightTextVariant.Paragraph, lighten = true, maxLines = 1)
        }
    }
}

@Composable
private fun TextRow(
    text: String,
    units: Float = ROW_UNITS,
    lighten: Boolean = false,
    onClick: (() -> Unit)? = null,
    align: Alignment = Alignment.CenterStart,
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(units.gridUnitsAsDp())
            .let { if (onClick != null) it.lightClickable(onClick = onClick) else it }
            .padding(horizontal = 1f.gridUnitsAsDp()),
        contentAlignment = align,
    ) {
        LightText(text = text, variant = LightTextVariant.Copy, lighten = lighten, underline = onClick != null && !lighten)
    }
}

/** The one word a message that is not words stands for in the thread; "" for words. */
internal fun kindWord(kind: Kind): String = when (kind) {
    Kind.Text -> ""
    Kind.Photo -> Strings.KIND_PHOTO
    Kind.Video -> Strings.KIND_VIDEO
    Kind.Audio -> Strings.KIND_AUDIO
    Kind.File -> Strings.KIND_FILE
}

