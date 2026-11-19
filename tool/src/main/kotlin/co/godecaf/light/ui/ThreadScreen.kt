package co.godecaf.light.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import co.godecaf.light.api.Kind
import co.godecaf.light.api.Message
import com.thelightphone.sdk.LightScreen
import com.thelightphone.sdk.SealedLightActivity
import com.thelightphone.sdk.ui.LightBarButton
import com.thelightphone.sdk.ui.LightBottomBar
import com.thelightphone.sdk.ui.LightScrollView
import com.thelightphone.sdk.ui.LightText
import com.thelightphone.sdk.ui.LightTextVariant
import com.thelightphone.sdk.ui.gridUnitsAsDp

/** How far below the top a message opened from Search sits. */
private const val FOCUS_LEAD_UNITS = 4f

/** Room above the first line and below the last, so neither is cut by the bars. */
private const val EDGE_TOP_UNITS = 0.5f
private const val EDGE_BOTTOM_UNITS = 1f

/** Messages are not as wide as the screen, so mine and theirs read as two sides. */
private const val MESSAGE_MAX_UNITS = 19f

/**
 * One conversation. Messages vary in height, so this is a [LightScrollView] (not the lazy one,
 * which needs one row height), paged 30 at a time by the station with Earlier at the top.
 */
class ThreadScreen(
    sealedActivity: SealedLightActivity,
    private val wiring: Wiring,
    private val g: String,
    private val name: String,
    /** Words a first message just sent from New, shown as sent until the thread holds them. */
    private val sent: String = "",
    /** A message id from Search: the thread opens there, with it in view. */
    private val at: Long? = null,
) : LightScreen<Unit, ThreadViewModel>(sealedActivity) {
    override val viewModelClass = ThreadViewModel::class.java

    override fun createViewModel() = ThreadViewModel(wiring.api, g, name, sent = sent, at = at)

    private fun openReply(title: String, draft: String) {
        navigateTo({ ReplyScreen(it, title, draft, viewModel::keepDraft) }) { text -> viewModel.reply(text) }
    }

    @Composable
    override fun Content() {
        val state by viewModel.state.collectAsState()
        val scroll = rememberScrollState()
        val clock = remember { deviceWhen() }
        val now = System.currentTimeMillis() / 1000
        val lead = with(LocalDensity.current) { FOCUS_LEAD_UNITS.gridUnitsAsDp().roundToPx() }
        // the top of each message within the content, as last laid out
        val ys = remember { mutableStateMapOf<Long, Int>() }
        // how far below the top of the view the first message was when Earlier was pressed
        var held by remember { mutableIntStateOf(0) }
        // a finger on the conversation: stop moving it until the next aim
        var touched by remember { mutableStateOf(false) }

        LaunchedEffect(state.closed) { if (state.closed) goBack() }

        LaunchedEffect(state.aim) {
            val aim = state.aim
            if (aim == Aim.Stay) return@LaunchedEffect
            touched = false
            val id = aim.aimedId
            // follow the measured content, not one guess at it: text, the bars and the window can
            // all settle a frame or two later, and the last line must end above the bottom bar
            snapshotFlow { scroll.maxValue to id?.let { ys[it] } }.collect { (max, y) ->
                if (touched || max == Int.MAX_VALUE) return@collect
                val target = aimTarget(aim, max, y, lead, held) ?: return@collect
                if (target != scroll.value) scroll.scrollTo(target)
            }
        }

        Page {
            TopBar(state.name, onBack = { goBack() })
            state.status?.let {
                StatusLine(it, viewModel::tryAgain, Modifier.padding(bottom = 1f.gridUnitsAsDp()))
            }
            LightScrollView(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .pointerInput(Unit) {
                        awaitPointerEventScope {
                            while (true) {
                                val e = awaitPointerEvent(PointerEventPass.Initial)
                                if (e.type == PointerEventType.Press) touched = true
                            }
                        }
                    },
                scrollState = scroll,
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(
                        start = 1f.gridUnitsAsDp(),
                        end = 1f.gridUnitsAsDp(),
                        top = EDGE_TOP_UNITS.gridUnitsAsDp(),
                        bottom = EDGE_BOTTOM_UNITS.gridUnitsAsDp(),
                    ),
                ) {
                    if (state.more) {
                        TextAction(
                            Strings.EARLIER,
                            onClick = {
                                held = (state.messages.firstOrNull()?.let { ys[it.id] } ?: 0) - scroll.value
                                viewModel.earlier()
                            },
                            modifier = Modifier.padding(bottom = 1.5f.gridUnitsAsDp()),
                        )
                    }
                    var prev: Message? = null
                    state.messages.forEach { m ->
                        val gap = gapBefore(prev, m)
                        when (gap) {
                            Gap.First, Gap.Time -> Separator(clock.separator(m.at, now))
                            Gap.Same, Gap.Turn -> Space(gap)
                        }
                        if (state.group && !m.me && gap != Gap.Same && m.who.isNotEmpty()) {
                            LightText(
                                text = m.who,
                                variant = LightTextVariant.Paragraph,
                                lighten = true,
                                modifier = Modifier.padding(bottom = 0.25f.gridUnitsAsDp()),
                            )
                        }
                        val id = m.id
                        Said(
                            mine = m.me,
                            text = words(m),
                            lighten = m.kind != Kind.Text,
                            modifier = Modifier.onPlaced {
                                val y = it.positionInParent().y.toInt()
                                if (ys[id] != y) ys[id] = y
                            },
                        )
                        prev = m
                    }
                    if (state.moreAfter) {
                        TextAction(Strings.LATER, viewModel::later, Modifier.padding(top = 1.5f.gridUnitsAsDp()))
                    }
                    if (state.loading && !state.loaded) {
                        LightText(text = Strings.LOADING, variant = LightTextVariant.Copy, lighten = true)
                    }
                    val gaps = outgoingGaps(state.messages, state.outgoing)
                    state.outgoing.forEachIndexed { i, out ->
                        when (val gap = gaps[i]) {
                            Gap.First, Gap.Time -> Separator(clock.separator(out.at, now))
                            Gap.Same, Gap.Turn -> Space(gap)
                        }
                        Said(mine = true, text = out.text, lighten = out.mark == Mark.Sending || out.mark == Mark.NotConfirmed)
                        OutgoingMark(out) { viewModel.retry(out.nonce) }
                    }
                }
            }
            LightBottomBar(
                items = listOf(
                    LightBarButton.Text(text = Strings.REPLY, onClick = { openReply(state.name, state.draft) }),
                    LightBarButton.Text(text = Strings.DONE, onClick = viewModel::done),
                ),
            )
        }
    }
}

private fun words(m: Message): String = kindWord(m.kind).ifEmpty { m.text }

/** The break above a message; inside one message the lines keep their own tighter spacing. */
@Composable
private fun Space(gap: Gap) {
    if (gap.units > 0f) Spacer(Modifier.height(gap.units.gridUnitsAsDp()))
}

@Composable
private fun Separator(text: String) {
    LightText(
        text = text,
        variant = LightTextVariant.Paragraph,
        lighten = true,
        align = TextAlign.Center,
        modifier = Modifier.fillMaxWidth().padding(top = 1f.gridUnitsAsDp(), bottom = 1f.gridUnitsAsDp()),
    )
}

/** One message: theirs on the left, mine on the right. Plain text, nothing around it. */
@Composable
private fun Said(mine: Boolean, text: String, lighten: Boolean, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier.fillMaxWidth(),
        contentAlignment = if (mine) Alignment.CenterEnd else Alignment.CenterStart,
    ) {
        LightText(
            text = text,
            variant = LightTextVariant.Copy,
            lighten = lighten,
            align = if (mine) TextAlign.End else TextAlign.Start,
            modifier = Modifier.widthIn(max = MESSAGE_MAX_UNITS.gridUnitsAsDp()),
        )
    }
}

@Composable
private fun OutgoingMark(out: Outgoing, onTryAgain: () -> Unit) {
    Column(modifier = Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End) {
        when (out.mark) {
            Mark.Sending -> LightText(text = Strings.SENDING, variant = LightTextVariant.Paragraph, lighten = true)
            Mark.Sent -> LightText(text = Strings.SENT_NOTE, variant = LightTextVariant.Paragraph, lighten = true)
            Mark.NotConfirmed -> LightText(text = Strings.NOT_CONFIRMED, variant = LightTextVariant.Paragraph, lighten = true)
            Mark.NotSent -> {
                LightText(text = Strings.NOT_SENT, variant = LightTextVariant.Paragraph)
                out.why?.let {
                    LightText(text = it.line, variant = LightTextVariant.Paragraph, lighten = true, align = TextAlign.End)
                }
                // too long: no Try again; the words wait in Reply to be shortened
                if (out.why != Status.TooLong) {
                    TextAction(Strings.TRY_AGAIN, onTryAgain, variant = LightTextVariant.Paragraph)
                }
            }
        }
    }
}
