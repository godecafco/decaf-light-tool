package co.godecaf.light.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.thelightphone.sdk.SealedLightActivity
import com.thelightphone.sdk.SimpleLightScreen
import com.thelightphone.sdk.ui.LightBarButton
import com.thelightphone.sdk.ui.LightBottomBar

/** The confirm step, in the pattern of Light's own Authenticator remove screen. Answers true to unpair. */
class ConfirmUnpairScreen(sealedActivity: SealedLightActivity) : SimpleLightScreen<Boolean>(sealedActivity) {
    @Composable
    override fun Content() {
        Page {
            TopBar(Strings.UNPAIR, onBack = { goBack(false) })
            CenterLine(Strings.UNPAIR_CONFIRM, Modifier.weight(1f).fillMaxWidth())
            LightBottomBar(items = listOf(LightBarButton.Text(text = Strings.UNPAIR_YES, onClick = { goBack(true) })))
        }
    }
}
