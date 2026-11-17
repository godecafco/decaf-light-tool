package co.godecaf.light.ui

import co.godecaf.light.api.ApiProblem
import co.godecaf.light.line.LineFailure
import kotlinx.coroutines.CancellationException

/** One plain line for whatever stood in the way. */
enum class Status(val line: String) {
    StationAway(Strings.STATION_AWAY),
    NoNetwork(Strings.NO_NETWORK),
    Busy(Strings.BUSY),
    NoTicket(Strings.NO_TICKET),
    Paywall(Strings.PAYWALL),
    NotPaired(Strings.NOT_PAIRED),
    Limited(Strings.LIMITED),
    NotFound(Strings.NOT_FOUND),
    Trouble(Strings.TROUBLE),
    ;

    companion object {
        /** Cancellation is rethrown: it is the screen going away, not a problem to show. */
        fun of(e: Throwable): Status {
            if (e is CancellationException) throw e
            return when (e) {
                is LineFailure.StationAway, is LineFailure.Cut -> StationAway
                is LineFailure.NoNetwork -> NoNetwork
                is LineFailure.Busy, is LineFailure.SlowDown -> Busy
                is LineFailure.NoTicket -> NoTicket
                is LineFailure.NotPaired -> NotPaired
                is ApiProblem.Paywall -> Paywall
                is ApiProblem.Limited -> Limited
                is ApiProblem.NotFound -> NotFound
                is ApiProblem.StationTrouble -> StationAway
                else -> Trouble
            }
        }
    }
}
