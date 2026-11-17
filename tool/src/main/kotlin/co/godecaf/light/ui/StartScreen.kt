package co.godecaf.light.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import com.thelightphone.sdk.InitialScreen
import com.thelightphone.sdk.SealedLightActivity
import com.thelightphone.sdk.SimpleLightScreen

/**
 * Not seen: it sends the person to pairing or to the list, and back between them after a pair
 * or an unpair. Backing out of either leaves the tool.
 */
@InitialScreen
class StartScreen(sealedActivity: SealedLightActivity) : SimpleLightScreen<Unit>(sealedActivity) {
    private enum class Next { Pair, List }

    private val wiring by lazy { Wiring.of(lightContext) }
    private var turn by mutableIntStateOf(0)
    private var handled = -1
    private var away = false
    private var next: Next? = null

    override fun willShow() {
        // back from pairing or the list; their result (if any) arrives right after this
        if (away) {
            away = false
            turn++
        }
    }

    @Composable
    override fun Content() {
        Page {}
        val t = turn
        LaunchedEffect(t) {
            if (t == handled) return@LaunchedEffect
            handled = t
            val go = if (t == 0) {
                if (wiring.book.read() == null) Next.Pair else Next.List
            } else {
                next
            }
            next = null
            when (go) {
                Next.Pair -> {
                    away = true
                    navigateTo({ PairScreen(it, wiring) }) { paired -> if (paired) next = Next.List }
                }
                Next.List -> {
                    away = true
                    navigateTo({ ListScreen(it, wiring) }) { exit -> if (exit == ListExit.Unpaired) next = Next.Pair }
                }
                null -> goBack()
            }
        }
    }
}
