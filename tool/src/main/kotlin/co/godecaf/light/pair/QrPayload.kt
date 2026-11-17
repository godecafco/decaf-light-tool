package co.godecaf.light.pair

import co.godecaf.light.line.Address
import co.godecaf.light.line.Derive
import java.net.URLDecoder

/**
 * The station's QR: `decaf://light?v=1&c=<26-char code>&s=<station install id>&h=<hallway wss url>&k=<keeper url>`.
 * `h` and `k` are URL-encoded; `k` may be empty (or absent). Anything else is refused: an
 * unknown or repeated key, another version, a code that is not 26 of Crockford's characters,
 * a hallway that is not `wss://` and a host.
 */
data class QrPayload(
    /** Normalised: 26 characters of Crockford's alphabet. */
    val code: String,
    val station: String,
    val hallway: String,
    val keeper: String,
) {
    override fun toString(): String = "QrPayload(station=$station, hallway=$hallway)"

    companion object {
        private const val PREFIX = "decaf://light?"
        private val KEYS = setOf("v", "c", "s", "h", "k")

        fun parse(text: String, allowLocal: Boolean = false): QrPayload? {
            val t = text.trim()
            if (!t.startsWith(PREFIX) || t.length > 1024) return null
            val fields = HashMap<String, String>()
            for (part in t.substring(PREFIX.length).split('&')) {
                val eq = part.indexOf('=')
                if (eq <= 0) return null
                val key = part.substring(0, eq)
                if (key !in KEYS || key in fields) return null
                val value = try {
                    URLDecoder.decode(part.substring(eq + 1), "UTF-8")
                } catch (_: IllegalArgumentException) {
                    return null
                }
                fields[key] = value
            }
            if (fields["v"] != "1") return null
            val code = Derive.normalizeCode(fields["c"] ?: return null)
            if (!Derive.validCode(code)) return null
            val station = fields["s"] ?: return null
            if (!Derive.validInstall(station)) return null
            val hallway = fields["h"] ?: return null
            if (!Address.validHallway(hallway, allowLocal)) return null
            val keeper = fields["k"].orEmpty()
            if (keeper.isNotEmpty() && !Address.validKeeper(keeper, allowLocal)) return null
            return QrPayload(code, station, hallway, keeper)
        }
    }
}
