package co.godecaf.light.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import co.godecaf.light.DebugHooks
import com.thelightphone.sdk.LightQrCodeScanner
import com.thelightphone.sdk.LightScreen
import com.thelightphone.sdk.SealedLightActivity
import com.thelightphone.sdk.SimpleLightScreen
import com.thelightphone.sdk.ui.LightBarButton
import com.thelightphone.sdk.ui.LightBottomBar
import com.thelightphone.sdk.ui.LightText
import com.thelightphone.sdk.ui.LightTextVariant
import com.thelightphone.sdk.ui.LightTheme
import com.thelightphone.sdk.ui.LightThemeController
import com.thelightphone.sdk.ui.LightThemeTokens
import com.thelightphone.sdk.ui.gridUnitsAsDp

/** One line of explanation and Scan. Answers true once paired. */
class PairScreen(
    sealedActivity: SealedLightActivity,
    private val wiring: Wiring,
) : LightScreen<Boolean, PairViewModel>(sealedActivity) {
    override val viewModelClass = PairViewModel::class.java

    override fun createViewModel() = PairViewModel(
        pairer = { wiring.pair(it) },
        allowLocal = wiring.allowLocal,
        debugText = { DebugHooks.pairText(wiring.filesDir) },
        debugUsed = { DebugHooks.pairUsed(wiring.filesDir) },
    )

    @Composable
    override fun Content() {
        val state by viewModel.state.collectAsState()
        LaunchedEffect(state.paired) { if (state.paired) goBack(true) }

        Page {
            TopBar(Strings.TITLE, null)
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 1f.gridUnitsAsDp()),
            ) {
                LightText(text = Strings.PAIR_EXPLAIN, variant = LightTextVariant.Copy)
                val below = when {
                    state.working -> Strings.PAIR_WORKING
                    else -> state.problem
                }
                if (below != null) {
                    LightText(
                        text = below,
                        variant = LightTextVariant.Copy,
                        lighten = state.working,
                        modifier = Modifier.padding(top = 1.5f.gridUnitsAsDp()),
                    )
                }
            }
            LightBottomBar(
                items = listOf(
                    LightBarButton.Text(
                        text = Strings.PAIR_SCAN,
                        enabled = !state.working,
                        onClick = { navigateTo({ ScanScreen(it) }) { text -> viewModel.scanned(text) } },
                    ),
                ),
            )
        }
    }
}

/** The SDK's QR scanner, full screen; answers the text of the first code it sees. */
class ScanScreen(sealedActivity: SealedLightActivity) : SimpleLightScreen<String>(sealedActivity) {
    @Composable
    override fun Content() {
        val themeColors by LightThemeController.colors.collectAsState()
        var scanned by remember { mutableStateOf<String?>(null) }
        LightTheme(colors = themeColors) {
            LightQrCodeScanner(
                title = Strings.PAIR_SCAN_TITLE,
                onScanned = { scanned = it },
                onBack = { goBack() },
                modifier = Modifier.background(LightThemeTokens.colors.background),
            )
        }
        LaunchedEffect(scanned) {
            val text = scanned ?: return@LaunchedEffect
            goBack(text)
        }
    }
}
