package co.godecaf.light.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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

/** More than this between two messages puts the time between them. */
private const val GAP_SECONDS = 3600L

/** How far below the top a message opened from Search sits. */
private const val FOCUS_LEAD_UNITS = 4f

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
        var focusY by remember { mutableIntStateOf(0) }
        val lead = with(LocalDensity.current) { FOCUS_LEAD_UNITS.gridUnitsAsDp().roundToPx() }

        LaunchedEffect(state.closed) { if (state.closed) goBack() }

        LaunchedEffect(state.toEnd) {
            // after the new content has been measured
            withFrameNanos { }
            withFrameNanos { }
            scroll.scrollTo(scroll.maxValue)
        }

        LaunchedEffect(state.toFocus) {
            if (state.toFocus == 0) return@LaunchedEffect
            withFrameNanos { }
            withFrameNanos { }
            // the message a little below the top, so what led up to it shows too
            scroll.scrollTo((focusY - lead).coerceIn(0, scroll.maxValue))
        }

        Page {
            TopBar(state.name, onBack = { goBack() })
            state.status?.let {
                StatusLine(it, viewModel::tryAgain, Modifier.padding(bottom = 1f.gridUnitsAsDp()))
            }
            LightScrollView(modifier = Modifier.weight(1f).fillMaxWidth(), scrollState = scroll) {
                Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 1f.gridUnitsAsDp())) {
                    if (state.more) {
                        TextAction(Strings.EARLIER, viewModel::earlier, Modifier.padding(bottom = 1.5f.gridUnitsAsDp()))
                    }
                    var prev: Message? = null
                    state.messages.forEach { m ->
                        val gap = prev == null || m.at - prev!!.at > GAP_SECONDS
                        if (gap) Separator(clock.separator(m.at, now))
                        val newRun = gap || prev?.me != m.me || prev?.who != m.who
                        if (newRun && !gap) Spacer1()
                        if (state.group && !m.me && newRun && m.who.isNotEmpty()) {
                            LightText(text = m.who, variant = LightTextVariant.Paragraph, lighten = true)
                        }
                        val place = if (m.id == state.focus) {
                            Modifier.onGloballyPositioned { focusY = it.positionInParent().y.toInt() }
                        } else {
                            Modifier
                        }
                        Said(mine = m.me, text = words(m), lighten = m.kind != Kind.Text, modifier = place)
                        prev = m
                    }
                    if (state.moreAfter) {
                        TextAction(Strings.LATER, viewModel::later, Modifier.padding(top = 1.5f.gridUnitsAsDp()))
                    }
                    state.outgoing.forEach { out ->
                        Spacer1()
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

@Composable
private fun Spacer1() {
    Spacer(Modifier.height(1f.gridUnitsAsDp()))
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
        modifier = modifier.fillMaxWidth().padding(top = 0.25f.gridUnitsAsDp()),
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
