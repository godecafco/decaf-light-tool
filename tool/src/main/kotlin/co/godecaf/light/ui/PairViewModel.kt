package co.godecaf.light.ui

import androidx.lifecycle.viewModelScope
import co.godecaf.light.line.LineFailure
import co.godecaf.light.pair.PairResult
import co.godecaf.light.pair.QrPayload
import com.thelightphone.sdk.LightViewModel
import com.thelightphone.sdk.SimpleLightScreen
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class PairState(
    val working: Boolean = false,
    val paired: Boolean = false,
    /** The one line under the explanation after a scan that did not pair; null before any. */
    val problem: String? = null,
)

/**
 * Pairing. A scanned text that parses runs the agreement; anything else is one plain line and
 * another scan. `debugText` is the debug build's `debug-pair.txt` (always null in release).
 */
class PairViewModel(
    private val pairer: suspend (QrPayload) -> PairResult,
    private val allowLocal: Boolean,
    private val debugText: () -> String? = { null },
    private val debugUsed: () -> Unit = {},
) : LightViewModel<Boolean>() {
    private val _state = MutableStateFlow(PairState())
    val state: StateFlow<PairState> = _state.asStateFlow()
    private var debugTried = false

    override fun onScreenShow(screen: SimpleLightScreen<Boolean>) {
        if (debugTried) return
        debugTried = true
        val text = debugText() ?: return
        scanned(text, fromDebug = true)
    }

    fun scanned(text: String) = scanned(text, fromDebug = false)

    private fun scanned(text: String, fromDebug: Boolean) {
        if (_state.value.working) return
        val qr = QrPayload.parse(text, allowLocal)
        if (qr == null) {
            _state.update { it.copy(problem = Strings.PAIR_NOT_A_CODE) }
            return
        }
        _state.update { it.copy(working = true, problem = null) }
        viewModelScope.launch {
            val result = try {
                pairer(qr)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                PairResult.Failed(LineFailure.Cut(e.message ?: "error"))
            }
            when (result) {
                is PairResult.Paired -> {
                    if (fromDebug) debugUsed()
                    _state.update { it.copy(working = false, paired = true) }
                }
                is PairResult.Refused -> _state.update { it.copy(working = false, problem = Strings.PAIR_REFUSED) }
                is PairResult.Failed -> {
                    val status = Status.of(result.failure)
                    val line = when (status) {
                        Status.StationAway, Status.Trouble -> Strings.PAIR_FAILED
                        else -> status.line
                    }
                    _state.update { it.copy(working = false, problem = line) }
                }
            }
        }
    }
}
