package co.godecaf.light.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import com.thelightphone.sdk.LightScreen
import com.thelightphone.sdk.SealedLightActivity
import com.thelightphone.sdk.ui.LightBarButton
import com.thelightphone.sdk.ui.LightBottomBar
import com.thelightphone.sdk.ui.LightText
import com.thelightphone.sdk.ui.LightTextVariant
import com.thelightphone.sdk.ui.gridUnitsAsDp

/**
 * Which Mac this phone is paired with, what it keeps, and Unpair at the bottom, behind the
 * confirm step. Answers true when the person confirmed Unpair; the list does the forgetting.
 */
class SettingsScreen(
    sealedActivity: SealedLightActivity,
    private val wiring: Wiring,
    /** The last list answer said All is off. */
    private val limit: Boolean,
) : LightScreen<Boolean, SettingsViewModel>(sealedActivity) {
    override val viewModelClass = SettingsViewModel::class.java

    override fun createViewModel() = SettingsViewModel(read = { wiring.book.read() }, limit = limit)

    private fun unpair() {
        navigateTo({ ConfirmUnpairScreen(it) }) { yes -> if (yes) goBack(true) }
    }

    @Composable
    override fun Content() {
        val state by viewModel.state.collectAsState()
        Page {
            TopBar(Strings.SETTINGS, onBack = { goBack(false) })
            Column(
                modifier = Modifier.weight(1f).fillMaxWidth().padding(horizontal = 1f.gridUnitsAsDp()),
                verticalArrangement = Arrangement.spacedBy(1f.gridUnitsAsDp()),
            ) {
                state.pairedWith?.let { LightText(text = it, variant = LightTextVariant.Copy) }
                state.limited?.let { LightText(text = it, variant = LightTextVariant.Copy) }
                LightText(text = state.keepsNothing, variant = LightTextVariant.Paragraph, lighten = true)
            }
            LightBottomBar(items = listOf(LightBarButton.Text(text = Strings.UNPAIR, onClick = ::unpair)))
        }
    }
}
