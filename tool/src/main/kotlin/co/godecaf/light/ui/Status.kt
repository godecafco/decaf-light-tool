package co.godecaf.light.ui

import co.godecaf.light.api.ApiProblem
import co.godecaf.light.api.SendAnswer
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

    /** A send the engine held back: too many lately. Nothing went; Try again resends the same nonce. */
    Slow(Strings.SLOW),

    /** A send over the engine's length limit. Nothing went; the words go back to be shortened. */
    TooLong(Strings.TOO_LONG),
    ;

    companion object {
        /** Why a `failed` send answer did not go, when it is one the person can act on. */
        fun ofSend(answer: SendAnswer): Status? = when (answer.error) {
            "slow" -> Slow
            "too-long" -> TooLong
            else -> null
        }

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
