package co.godecaf.light.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.thelightphone.sdk.SealedLightActivity
import com.thelightphone.sdk.SimpleLightScreen
import com.thelightphone.sdk.rememberKeyboardOptions
import com.thelightphone.sdk.ui.LightIconConfiguration
import com.thelightphone.sdk.ui.LightIcons
import com.thelightphone.sdk.ui.LightTextInputEditor
import com.thelightphone.sdk.ui.LightThemeTokens

/**
 * The SDK's full-screen editor for a reply. Answers the words on Send; going back keeps them
 * as the thread's draft for next time.
 */
class ReplyScreen(
    sealedActivity: SealedLightActivity,
    private val title: String,
    private val draft: String,
    private val keepDraft: (String) -> Unit,
) : SimpleLightScreen<String>(sealedActivity) {
    @Composable
    override fun Content() {
        val text = rememberTextFieldState(draft)
        Page {
            Editor(
                title = title,
                state = text,
                submitLabel = Strings.SEND,
                submitIcon = LightIcons.SEND,
                singleLine = false,
                onSubmit = { words ->
                    if (words.isNotBlank()) {
                        keepDraft("")
                        goBack(words)
                    }
                },
                onBack = {
                    keepDraft(text.text.toString())
                    goBack()
                },
            )
        }
    }
}

/** LightTextInputEditor with the keyboard options the SDK asks for, used by Reply, Find and New. */
@Composable
fun Editor(
    title: String,
    state: TextFieldState,
    submitLabel: String,
    submitIcon: LightIconConfiguration?,
    singleLine: Boolean,
    onSubmit: (String) -> Unit,
    onBack: () -> Unit,
) {
    val keyboard = rememberKeyboardOptions()
    LightTextInputEditor(
        title = title,
        state = state,
        keyboardOptionsFlow = keyboard,
        onSubmit = { onSubmit(it.toString()) },
        onBack = onBack,
        submitLabel = submitLabel,
        submitIcon = submitIcon,
        singleLine = singleLine,
        autoCapitalize = !singleLine,
        modifier = Modifier.background(LightThemeTokens.colors.background),
    )
}
