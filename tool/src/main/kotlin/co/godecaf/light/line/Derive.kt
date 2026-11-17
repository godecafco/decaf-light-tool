package co.godecaf.light.line

import java.security.MessageDigest
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import org.bouncycastle.crypto.agreement.X25519Agreement
import org.bouncycastle.crypto.params.X25519PrivateKeyParameters
import org.bouncycastle.crypto.params.X25519PublicKeyParameters

/**
 * Every name and key the line derives, exactly as `shell/line.swift` does
 * (`Hallway.room/codeRoom/codeMAC`, `Agreement.derive`) and as
 * `hallway/spec.md` §2 and `shell/words-vectors.json` pin them.
 */
object Derive {
    /** What one finished agreement gives both ends. */
    class Agreed(val pairKey: ByteArray, val words: String, val transcript: ByteArray) {
        operator fun component1() = pairKey
        operator fun component2() = words
        operator fun component3() = transcript
    }

    private const val CROCKFORD = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"

    /** HKDF-SHA256 (RFC 5869). An empty salt is HashLen zero bytes, as the RFC says. */
    fun hkdf(ikm: ByteArray, salt: ByteArray, info: ByteArray, length: Int = 32): ByteArray {
        require(length in 1..(255 * 32))
        val prk = hmac(if (salt.isEmpty()) ByteArray(32) else salt, ikm)
        val out = java.io.ByteArrayOutputStream()
        var t = ByteArray(0)
        var i = 1
        while (out.size() < length) {
            t = hmac(prk, t + info + byteArrayOf(i.toByte()))
            out.write(t)
            i++
        }
        return out.toByteArray().copyOf(length)
    }

    fun hkdf(ikm: ByteArray, salt: ByteArray, info: String, length: Int = 32): ByteArray =
        hkdf(ikm, salt, info.toByteArray(Charsets.UTF_8), length)

    fun hmac(key: ByteArray, data: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(data)
    }

    fun sha256(data: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(data)

    fun base64url(data: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(data)

    /** base64url without padding, strictly: only the URL alphabet, or null. */
    fun unbase64url(s: String): ByteArray? {
        if (s.isEmpty() || !s.all { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' || it == '-' || it == '_' }) {
            return null
        }
        return try {
            Base64.getUrlDecoder().decode(s)
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    fun hex(data: ByteArray): String = buildString(data.size * 2) {
        for (b in data) append("%02x".format(b.toInt() and 0xff))
    }

    fun unhex(s: String): ByteArray? {
        if (s.length % 2 != 0) return null
        val out = ByteArray(s.length / 2)
        for (i in out.indices) {
            val hi = Character.digit(s[2 * i], 16)
            val lo = Character.digit(s[2 * i + 1], 16)
            if (hi < 0 || lo < 0) return null
            out[i] = ((hi shl 4) or lo).toByte()
        }
        return out
    }

    /** Constant time, over the bytes as given. */
    fun same(a: ByteArray, b: ByteArray): Boolean = MessageDigest.isEqual(a, b)

    /** Two MACs in hex, compared in constant time, case ignored. */
    fun sameMac(a: String, b: String): Boolean =
        a.isNotEmpty() && same(a.lowercase().toByteArray(Charsets.US_ASCII), b.lowercase().toByteArray(Charsets.US_ASCII))

    /** One pair's room: HKDF(pair key, no salt, "decaf-room-v1:<epoch>"). */
    fun room(pairKey: ByteArray, epoch: Int): String =
        base64url(hkdf(pairKey, ByteArray(0), "decaf-room-v1:$epoch"))

    /** The engine's `normalize_link_code`: spaces and hyphens dropped, upper case, O as zero, I and L as one. */
    fun normalizeCode(raw: String): String = buildString {
        for (ch in raw.uppercase()) {
            if (ch == '-' || ch.isWhitespace()) continue
            append(
                when (ch) {
                    'O' -> '0'
                    'I', 'L' -> '1'
                    else -> ch
                },
            )
        }
    }

    /** A normalised long code: 26 characters of Crockford's alphabet. */
    fun validCode(code: String): Boolean = code.length == 26 && code.all { it in CROCKFORD }

    fun codeRoom(code: String): String =
        base64url(hkdf(normalizeCode(code).toByteArray(Charsets.UTF_8), ByteArray(0), "decaf-code-room-v1"))

    /** HMAC-SHA256(code key, "decaf-code-<side>-v1" || transcript), hex. `side` is "window" or "station". */
    fun codeMac(code: String, side: String, transcript: ByteArray): String {
        val key = hkdf(normalizeCode(code).toByteArray(Charsets.UTF_8), ByteArray(0), "decaf-code-mac-v1")
        return hex(hmac(key, "decaf-code-$side-v1".toByteArray(Charsets.UTF_8) + transcript))
    }

    fun commitment(publicKey: ByteArray): ByteArray = sha256(publicKey)

    /** A fresh X25519 private key, 32 bytes. */
    fun newPrivateKey(random: java.security.SecureRandom = java.security.SecureRandom()): ByteArray =
        X25519PrivateKeyParameters(random).encoded

    fun publicKey(privateKey: ByteArray): ByteArray =
        X25519PrivateKeyParameters(privateKey, 0).generatePublicKey().encoded

    /**
     * The agreement (D7):
     * shared = X25519(mine, theirs); salt = min(pubs) || max(pubs);
     * pairKey = HKDF(shared, salt, "decaf-pair-v1", 32); seed = HKDF(shared, salt, "decaf-words-v1", 8);
     * four words at (seed[2i] << 8 | seed[2i+1]) mod 1296. Null when the far key is no key.
     */
    fun pair(myPrivate: ByteArray, theirPublic: ByteArray, words: List<String>): Agreed? {
        if (myPrivate.size != 32 || theirPublic.size != 32 || words.size != WORD_COUNT) return null
        val shared = ByteArray(32)
        try {
            val agreement = X25519Agreement()
            agreement.init(X25519PrivateKeyParameters(myPrivate, 0))
            agreement.calculateAgreement(X25519PublicKeyParameters(theirPublic, 0), shared, 0)
        } catch (_: IllegalStateException) {
            return null
        }
        val mine = publicKey(myPrivate)
        val salt = if (less(mine, theirPublic)) mine + theirPublic else theirPublic + mine
        val key = hkdf(shared, salt, "decaf-pair-v1", 32)
        val seed = hkdf(shared, salt, "decaf-words-v1", 8)
        val picked = (0 until 4).map { i ->
            val n = ((seed[2 * i].toInt() and 0xff) shl 8) or (seed[2 * i + 1].toInt() and 0xff)
            wireWord(words[n % WORD_COUNT])
        }
        return Agreed(key, picked.joinToString(" "), salt)
    }

    const val WORD_COUNT = 1296

    /** The form a word takes on the wire: lower case letters a-z only (`Words.wire`). */
    fun wireWord(word: String): String = word.lowercase().filter { it in 'a'..'z' }

    private fun less(a: ByteArray, b: ByteArray): Boolean {
        for (i in 0 until minOf(a.size, b.size)) {
            val x = a[i].toInt() and 0xff
            val y = b[i].toInt() and 0xff
            if (x != y) return x < y
        }
        return a.size < b.size
    }

    /** An install id as either Mac mints one is 16 hex; up to 64 of [A-Za-z0-9_-] is the most any end may claim. */
    fun validInstall(install: String): Boolean =
        install.length in 1..64 && install.all { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' || it == '-' || it == '_' }

    /** 16 random lowercase hex. */
    fun newInstallId(random: java.security.SecureRandom = java.security.SecureRandom()): String {
        val b = ByteArray(8)
        random.nextBytes(b)
        return hex(b)
    }
}
