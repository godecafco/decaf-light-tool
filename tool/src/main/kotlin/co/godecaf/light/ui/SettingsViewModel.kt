package co.godecaf.light.ui

import androidx.lifecycle.viewModelScope
import co.godecaf.light.store.Pairing
import com.thelightphone.sdk.LightViewModel
import com.thelightphone.sdk.SimpleLightScreen
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class SettingsState(
    /** "Paired with" and the station's name; null when the book has no name for it. */
    val pairedWith: String? = null,
    /** The limit sentence, when the last list answer said All is off; else null. */
    val limited: String? = null,
    val keepsNothing: String = Strings.KEEPS_NOTHING,
)

/** What Settings says, top to bottom. Answers true when the person confirmed Unpair. */
class SettingsViewModel(
    private val read: suspend () -> Pairing?,
    limit: Boolean,
) : LightViewModel<Boolean>() {
    private val _state = MutableStateFlow(SettingsState(limited = if (limit) Strings.LIMITED else null))
    val state: StateFlow<SettingsState> = _state.asStateFlow()

    override fun onScreenShow(screen: SimpleLightScreen<Boolean>) = load()

    fun load() {
        viewModelScope.launch {
            val name = try {
                read()?.stationName.orEmpty().trim()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                ""
            }
            _state.update { it.copy(pairedWith = if (name.isEmpty()) null else Strings.PAIRED_WITH.format(name)) }
        }
    }
}
