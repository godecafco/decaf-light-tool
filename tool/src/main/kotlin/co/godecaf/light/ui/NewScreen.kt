package co.godecaf.light.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import com.thelightphone.sdk.LightScreen
import com.thelightphone.sdk.SealedLightActivity
import com.thelightphone.sdk.ui.LightBarButton
import com.thelightphone.sdk.ui.LightBottomBar
import com.thelightphone.sdk.ui.LightIcons
import com.thelightphone.sdk.ui.LightText
import com.thelightphone.sdk.ui.LightTextVariant
import com.thelightphone.sdk.ui.gridUnitsAsDp

/**
 * A first message to one person: the editor, then the words with sending / not sent under them.
 * Answers where to go once it went: the thread when the station named one, else the list.
 */
class NewScreen(
    sealedActivity: SealedLightActivity,
    private val wiring: Wiring,
    private val handle: String,
    private val name: String,
) : LightScreen<FindExit, NewViewModel>(sealedActivity) {
    override val viewModelClass = NewViewModel::class.java

    override fun createViewModel() = NewViewModel(wiring.api, handle, name)

    @Composable
    override fun Content() {
        val state by viewModel.state.collectAsState()
        LaunchedEffect(state.done) { state.done?.let { goBack(it) } }

        if (state.editing) {
            val text = rememberTextFieldState(state.text)
            Page {
                Editor(
                    title = state.name,
                    state = text,
                    submitLabel = Strings.SEND,
                    submitIcon = LightIcons.SEND,
                    singleLine = false,
                    onSubmit = viewModel::send,
                    onBack = {
                        viewModel.keepDraft(text.text.toString())
                        goBack()
                    },
                )
            }
            return
        }
        Page {
            TopBar(state.name, onBack = { goBack() })
            Column(
                modifier = Modifier.weight(1f).fillMaxWidth().padding(horizontal = 1f.gridUnitsAsDp()),
                horizontalAlignment = Alignment.End,
            ) {
                LightText(
                    text = state.text,
                    variant = LightTextVariant.Copy,
                    align = TextAlign.End,
                    lighten = state.mark != Mark.NotSent,
                )
                when (state.mark) {
                    Mark.Sending -> LightText(text = Strings.SENDING, variant = LightTextVariant.Paragraph, lighten = true)
                    Mark.NotConfirmed -> LightText(text = Strings.NOT_CONFIRMED, variant = LightTextVariant.Paragraph, lighten = true)
                    Mark.NotSent -> {
                        LightText(text = Strings.NOT_SENT, variant = LightTextVariant.Paragraph)
                        state.why?.let {
                            LightText(text = it.line, variant = LightTextVariant.Paragraph, lighten = true, align = TextAlign.End)
                        }
                        if (state.why != Status.TooLong) {
                            TextAction(Strings.TRY_AGAIN, viewModel::retry, variant = LightTextVariant.Paragraph)
                        }
                    }
                    Mark.Sent, null -> Unit
                }
            }
            if (state.mark == Mark.NotSent) {
                LightBottomBar(items = listOf(LightBarButton.Text(text = Strings.EDIT, onClick = viewModel::edit)))
            }
        }
    }
}
