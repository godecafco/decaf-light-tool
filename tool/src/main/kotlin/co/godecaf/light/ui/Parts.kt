package co.godecaf.light.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import com.thelightphone.sdk.ui.LightBarButton
import com.thelightphone.sdk.ui.LightIcons
import com.thelightphone.sdk.ui.LightText
import com.thelightphone.sdk.ui.LightTextVariant
import com.thelightphone.sdk.ui.LightTheme
import com.thelightphone.sdk.ui.LightThemeController
import com.thelightphone.sdk.ui.LightThemeTokens
import com.thelightphone.sdk.ui.LightTopBar
import com.thelightphone.sdk.ui.LightTopBarCenter
import com.thelightphone.sdk.ui.gridUnitsAsDp
import com.thelightphone.sdk.ui.lightClickable

/** Light's theme and background around a screen, the way the SDK's examples do it. */
@Composable
fun Page(content: @Composable ColumnScope.() -> Unit) {
    val themeColors by LightThemeController.colors.collectAsState()
    LightTheme(colors = themeColors) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(LightThemeTokens.colors.background),
            content = content,
        )
    }
}

/** The one top bar: a back arrow when there is somewhere to go back to, and the title. */
@Composable
fun TopBar(title: String, onBack: (() -> Unit)?) {
    LightTopBar(
        leftButton = onBack?.let { LightBarButton.LightIcon(icon = LightIcons.BACK, onClick = it) },
        center = LightTopBarCenter.Text(title),
        modifier = Modifier.padding(bottom = 1f.gridUnitsAsDp()),
    )
}

/** A plain text action: underlined, like a link. */
@Composable
fun TextAction(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, variant: LightTextVariant = LightTextVariant.Copy) {
    LightText(text = text, variant = variant, underline = true, modifier = modifier.lightClickable(onClick = onClick))
}

/** One status sentence, and Try again under it when there is something to try. */
@Composable
fun StatusLine(status: Status, onTryAgain: (() -> Unit)?, modifier: Modifier = Modifier) {
    Column(modifier = modifier.fillMaxWidth().padding(horizontal = 1f.gridUnitsAsDp())) {
        LightText(text = status.line, variant = LightTextVariant.Copy)
        if (onTryAgain != null) {
            TextAction(Strings.TRY_AGAIN, onTryAgain, Modifier.padding(top = 0.5f.gridUnitsAsDp()))
        }
    }
}

/** A calm sentence in the middle of an empty area. */
@Composable
fun CenterLine(text: String, modifier: Modifier = Modifier, action: (@Composable () -> Unit)? = null) {
    Box(modifier = modifier.fillMaxWidth().padding(horizontal = 2f.gridUnitsAsDp()), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            LightText(text = text, variant = LightTextVariant.Copy, align = TextAlign.Center)
            if (action != null) {
                Box(Modifier.padding(top = 1f.gridUnitsAsDp())) { action() }
            }
        }
    }
}
