package co.godecaf.light

import co.godecaf.light.pair.QrPayload
import java.net.URLEncoder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class QrPayloadTest {
    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
    private val good = "decaf://light?v=1&c=ABCDEFGH1JK1MNPQRSTVWXYZ01&s=0123456789abcdef" +
        "&h=${enc("wss://hallway.godecaf.co")}&k=${enc("https://keeper.godecaf.co")}"

    @Test
    fun acceptsTheContractsText() {
        val q = assertNotNull(QrPayload.parse(good))
        assertEquals("ABCDEFGH1JK1MNPQRSTVWXYZ01", q.code)
        assertEquals("0123456789abcdef", q.station)
        assertEquals("wss://hallway.godecaf.co", q.hallway)
        assertEquals("https://keeper.godecaf.co", q.keeper)
    }

    @Test
    fun acceptsAnEmptyOrAbsentKeeperAndALooseCode() {
        assertEquals("", assertNotNull(QrPayload.parse(good.substringBefore("&k=") + "&k=")).keeper)
        assertEquals("", assertNotNull(QrPayload.parse(good.substringBefore("&k="))).keeper)
        val loose = good.replace("ABCDEFGH1JK1MNPQRSTVWXYZ01", "abcd-efgh-ijkl-mnpq-rstv-wxyz-o1")
        assertEquals("ABCDEFGH1JK1MNPQRSTVWXYZ01", assertNotNull(QrPayload.parse(loose)).code)
    }

    @Test
    fun refusesAnythingElse() {
        val bad = listOf(
            "",
            "https://example.com",
            good.replace("decaf://light?", "decaf://window?"),
            good.replace("v=1", "v=2"),
            good.replace("v=1&", ""),
            good.replace("ABCDEFGH1JK1MNPQRSTVWXYZ01", "ABCDEFGH1JK1MNPQRSTVWXYZ0"), // 25
            good.replace("ABCDEFGH1JK1MNPQRSTVWXYZ01", "ABCDEFGH1JK1MNPQRSTVWXYZ0U"), // not Crockford
            good.replace("s=0123456789abcdef", "s=../etc"),
            good.replace("s=0123456789abcdef&", ""),
            good.replace(enc("wss://hallway.godecaf.co"), enc("ws://hallway.godecaf.co")),
            good.replace(enc("wss://hallway.godecaf.co"), enc("wss://hallway.godecaf.co/path")),
            good.replace(enc("wss://hallway.godecaf.co"), enc("https://hallway.godecaf.co")),
            good.replace(enc("https://keeper.godecaf.co"), enc("http://keeper.godecaf.co")),
            good.replace(enc("https://keeper.godecaf.co"), enc("https://keeper.godecaf.co/")),
            "$good&x=1",
            "$good&v=1",
            "$good&",
            good.replace("&s=", "&s"),
        )
        for (text in bad) assertNull(QrPayload.parse(text), text)
    }

    @Test
    fun aLocalHallwayOnlyWhenAllowed() {
        val local = good.replace(enc("wss://hallway.godecaf.co"), enc("ws://10.0.2.2:8787"))
            .replace(enc("https://keeper.godecaf.co"), enc("http://10.0.2.2:8788"))
        assertNull(QrPayload.parse(local))
        assertNotNull(QrPayload.parse(local, allowLocal = true))
    }
}
