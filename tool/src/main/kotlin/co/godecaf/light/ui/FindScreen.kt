package co.godecaf.light.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import co.godecaf.light.api.MessageHit
import co.godecaf.light.api.Person
import com.thelightphone.sdk.LightScreen
import com.thelightphone.sdk.SealedLightActivity
import com.thelightphone.sdk.ui.LightBarButton
import com.thelightphone.sdk.ui.LightBottomBar
import com.thelightphone.sdk.ui.LightIcons
import com.thelightphone.sdk.ui.LightScrollView
import com.thelightphone.sdk.ui.LightText
import com.thelightphone.sdk.ui.LightTextVariant
import com.thelightphone.sdk.ui.gridUnitsAsDp
import com.thelightphone.sdk.ui.lightClickable

private const val RESULT_UNITS = 5f
private const val HIT_UNITS = 6.5f

/**
 * The editor, then what matched: people and groups by name first, then messages by their words.
 * A name opens its conversation (or writes a first message to someone with none); a message
 * opens its conversation at that message. New always writes to the person and shows names only.
 */
class FindScreen(
    sealedActivity: SealedLightActivity,
    private val wiring: Wiring,
    private val forNew: Boolean,
) : LightScreen<FindExit, FindViewModel>(sealedActivity) {
    override val viewModelClass = FindViewModel::class.java

    override fun createViewModel() = FindViewModel(wiring.api, forNew)

    private fun choose(p: Person) {
        when (val pick = viewModel.pick(p)) {
            is Pick.Thread -> goBack(FindExit.Open(pick.g, pick.name))
            is Pick.Write -> navigateTo({ NewScreen(it, wiring, pick.handle, pick.name) }) { exit -> goBack(exit) }
        }
    }

    @Composable
    override fun Content() {
        val state by viewModel.state.collectAsState()
        if (state.editing) {
            key(state.query) {
                val text = rememberTextFieldState(state.query)
                Page {
                    Editor(
                        title = if (forNew) Strings.NEW_TITLE else Strings.FIND_TITLE,
                        state = text,
                        submitLabel = Strings.FIND,
                        submitIcon = LightIcons.SEARCH,
                        singleLine = true,
                        onSubmit = { q -> if (q.isNotBlank()) viewModel.search(q) },
                        onBack = { if (state.query.isNotEmpty()) viewModel.cancelEdit() else goBack() },
                    )
                }
            }
            return
        }
        val clock = remember { deviceWhen() }
        val now = System.currentTimeMillis() / 1000
        Page {
            TopBar(state.query, onBack = { goBack() })
            Column(modifier = Modifier.weight(1f).fillMaxWidth()) {
                state.status?.let { StatusLine(it, viewModel::tryAgain) }
                if (state.nothing) {
                    CenterLine(Strings.FIND_NONE, Modifier.weight(1f))
                } else if (state.loading && state.results.isEmpty() && state.messages.isEmpty()) {
                    LightText(
                        text = Strings.LOADING,
                        variant = LightTextVariant.Copy,
                        lighten = true,
                        modifier = Modifier.padding(horizontal = 1f.gridUnitsAsDp()),
                    )
                } else {
                    // rows of two heights, at most 32 of them: a plain scroll, not the lazy one
                    LightScrollView(modifier = Modifier.weight(1f).fillMaxWidth(), scrollState = rememberScrollState()) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            state.results.forEach { p -> ResultRow(p) { choose(p) } }
                            state.messages.forEach { hit ->
                                HitRow(hit, clock.row(hit.at, now)) { goBack(viewModel.open(hit)) }
                            }
                        }
                    }
                }
            }
            LightBottomBar(items = listOf(LightBarButton.Text(text = Strings.FIND_AGAIN, onClick = viewModel::edit)))
        }
    }
}

/** A message that matched: its conversation and when, then the words round the match, lighter. */
@Composable
private fun HitRow(hit: MessageHit, time: String, onClick: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .height(HIT_UNITS.gridUnitsAsDp())
            .lightClickable(onClick = onClick)
            .padding(horizontal = 1f.gridUnitsAsDp()),
        verticalArrangement = Arrangement.Center,
    ) {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
            LightText(
                text = hit.name,
                variant = LightTextVariant.Copy,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(end = 1f.gridUnitsAsDp()),
            )
            LightText(text = time, variant = LightTextVariant.Paragraph, lighten = true, maxLines = 1)
        }
        LightText(text = hit.snip, variant = LightTextVariant.Paragraph, lighten = true, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun ResultRow(p: Person, onClick: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .height(RESULT_UNITS.gridUnitsAsDp())
            .lightClickable(onClick = onClick)
            .padding(horizontal = 1f.gridUnitsAsDp()),
        verticalArrangement = Arrangement.Center,
    ) {
        LightText(text = p.name, variant = LightTextVariant.Copy, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (p.sub.isNotEmpty()) {
            LightText(text = p.sub, variant = LightTextVariant.Paragraph, lighten = true, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
