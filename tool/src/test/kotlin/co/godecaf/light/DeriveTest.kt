package co.godecaf.light

import co.godecaf.light.line.Derive
import co.godecaf.light.line.Ticket
import co.godecaf.light.pair.Words
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** hallway/spec.md §2 and §3, and shell/words-vectors.json. */
class DeriveTest {
    private val pairKey = hexBytes("000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f")

    @Test
    fun roomsForEpochs() {
        assertEquals("YSMIJpLp3aRbOAGGskVMMDFkDBTSJ5fqEh-a9ZPgCZU", Derive.room(pairKey, 0))
        assertEquals("_VMdIY6IdTMoT4mEEaOyB562l6QRkrq1T31sANrULS4", Derive.room(pairKey, 1))
        assertEquals("pLQtNDxhM8PUv7gWe7OwJMeSiZOJB007Gfm008Ps4P8", Derive.room(pairKey, 7))
    }

    @Test
    fun stationSecretShowsTheHkdfIsTheSpecs() {
        // the station's secret, derived with a non-empty salt, pins the HKDF's salt handling too
        val seed = hexBytes("202122232425262728292a2b2c2d2e2f303132333435363738393a3b3c3d3e3f")
        val room = Derive.room(pairKey, 1)
        val secret = Derive.base64url(Derive.hkdf(seed, room.toByteArray(), "decaf-hallway-station-v1"))
        assertEquals("nc9HY7zUEQ2K69OdhF6MYxE3gYP9dm17aZOtm4T_SBo", secret)
        assertEquals(
            "3ac271e6857d5bf4b0a3c52101268670ba1a6ee7749929db7a391d5f060336eb",
            Derive.hex(Derive.sha256(secret.toByteArray())),
        )
    }

    @Test
    fun theLongCodesRoomAndMacs() {
        val code = "ABCD-EFGH-1JK1-MNPQ-RSTV-WXYZ-01"
        val transcript = ByteArray(64) { (0x40 + it).toByte() }
        assertEquals("ntyws_cMsq49jOGiZSbNjZYgeZpN941-8aU0kw3beTA", Derive.codeRoom(code))
        assertEquals(
            "688b39cecc06711e0402e043f7f1c45d3f464a869071c725fc9adf592b436f3b",
            Derive.codeMac(code, "window", transcript),
        )
        assertEquals(
            "ffe8cdb534d1c50238e5cbe041a957aecd48d71b336cc945d83246fdda2a18b9",
            Derive.codeMac(code, "station", transcript),
        )
        // the same code typed loosely names the same room
        assertEquals(Derive.codeRoom(code), Derive.codeRoom("abcd efgh ijki mnpq rstv wxyz o1"))
    }

    @Test
    fun normalizeCodeIsTheEngines() {
        assertEquals("ABCDEFGH1JK1MNPQRSTVWXYZ01", Derive.normalizeCode("abcd-efgh-ijkl mnpq-rstv-wxyz-o1"))
        assertTrue(Derive.validCode(Derive.normalizeCode("ABCD-EFGH-1JK1-MNPQ-RSTV-WXYZ-01")))
        assertTrue(!Derive.validCode("ABCDEFGH1JK1MNPQRSTVWXYZ0U")) // U is not Crockford
        assertTrue(!Derive.validCode("ABCDEFGH1JK1MNPQRSTVWXYZ0"))
    }

    @Test
    fun everyWordsVector() {
        val words = assertNotNull(Words.parse(wordsText()))
        val doc = Json.parseToJsonElement(resource("words-vectors.json")) as JsonObject
        assertEquals(1296, doc["words"]!!.jsonPrimitive.content.toInt())
        val cases = doc["cases"]!!.jsonArray
        assertTrue(cases.size >= 5)
        for (c in cases) {
            val o = c.jsonObject
            fun h(k: String) = hexBytes(o[k]!!.jsonPrimitive.content)
            assertEquals(o["a_public"]!!.jsonPrimitive.content, Derive.hex(Derive.publicKey(h("a_private"))))
            assertEquals(o["b_public"]!!.jsonPrimitive.content, Derive.hex(Derive.publicKey(h("b_private"))))
            val fromA = assertNotNull(Derive.pair(h("a_private"), h("b_public"), words.list))
            val fromB = assertNotNull(Derive.pair(h("b_private"), h("a_public"), words.list))
            assertEquals(o["pair_key"]!!.jsonPrimitive.content, Derive.hex(fromA.pairKey))
            assertEquals(o["four_words"]!!.jsonPrimitive.content, fromA.words)
            assertEquals(Derive.hex(fromA.pairKey), Derive.hex(fromB.pairKey))
            assertEquals(Derive.hex(fromA.transcript), Derive.hex(fromB.transcript))
            assertEquals(64, fromA.transcript.size)
        }
    }

    @Test
    fun wordsWire() {
        assertEquals("yoyo", Words.wire("Yo-Yo"))
        assertEquals("tshirt", Words.wire("t-shirt 1"))
        assertNull(Words.parse("# just a comment\nword\n"))
    }

    @Test
    fun theSpecsTicket() {
        val text = "dht1.eyJ2IjoxLCJyb29tIjoiWVNNSUpwTHAzYVJiT0FHR3NrVk1NREZrREJUU0o1ZnFFaC1hOVpQZ0NaVSIsImtpbmQiOiJwYWlyIiwiZXhwIjo0MTAyNDQ0ODAwfQ.wOYPjANNggHEQOb5MqlJ9NnpiLY5hiy719komW353TxMFrBxK3QWvkawcq1Z-wS3_spMAWzZufFrgZ66NwNxDA"
        val t = assertNotNull(Ticket.read(text))
        assertEquals("YSMIJpLp3aRbOAGGskVMMDFkDBTSJ5fqEh-a9ZPgCZU", t.room)
        assertEquals("pair", t.kind)
        assertEquals(4102444800L, t.exp)
        assertNull(Ticket.read("dht2." + text.removePrefix("dht1.")))
        assertNull(Ticket.read(text + "x".repeat(600)))
    }
}
