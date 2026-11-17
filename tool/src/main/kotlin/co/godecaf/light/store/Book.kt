package co.godecaf.light.store

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import java.nio.ByteBuffer
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** What the phone keeps about its one station. */
data class Pairing(
    /** This phone's install id: the TLS-PSK identity and the station's name for it. */
    val installId: String,
    /** The station's install id. */
    val stationId: String,
    /** 32 bytes; the PSK and the root of the room name. */
    val pairKey: ByteArray,
    val hallwayUrl: String,
    /** "" when there is none. */
    val keeperUrl: String = "",
    val roomEpoch: Int = 0,
    /** The station's tickets for this phone's rooms, as `"line"` handed them. */
    val tickets: List<String> = emptyList(),
    /** The station's own word for itself, from the agreement's answer. */
    val stationName: String = "",
) {
    override fun equals(other: Any?): Boolean = other is Pairing && installId == other.installId &&
        stationId == other.stationId && pairKey.contentEquals(other.pairKey) && hallwayUrl == other.hallwayUrl &&
        keeperUrl == other.keeperUrl && roomEpoch == other.roomEpoch && tickets == other.tickets &&
        stationName == other.stationName

    override fun hashCode(): Int = installId.hashCode() * 31 + stationId.hashCode()

    override fun toString(): String = "Pairing(install=$installId, station=$stationId, epoch=$roomEpoch)"
}

/** The phone's book. Null from [read] means not paired. */
interface Book {
    suspend fun read(): Pairing?
    suspend fun write(pairing: Pairing)

    /** Read, change, write, atomically. Nothing happens (and null comes back) when not paired. */
    suspend fun update(transform: (Pairing) -> Pairing): Pairing?
    suspend fun clear()
}

/** For tests, and for nothing else. */
class MemoryBook(initial: Pairing? = null) : Book {
    private val mutex = Mutex()
    private var value: Pairing? = initial

    override suspend fun read(): Pairing? = mutex.withLock { value }
    override suspend fun write(pairing: Pairing) = mutex.withLock { value = pairing }
    override suspend fun update(transform: (Pairing) -> Pairing): Pairing? = mutex.withLock {
        value?.let(transform)?.also { value = it }
    }
    override suspend fun clear() = mutex.withLock { value = null }
}

/** Seals the pair key at rest. */
interface KeySealer {
    fun seal(plain: ByteArray): ByteArray
    fun open(sealed: ByteArray): ByteArray
}

/** AES-256-GCM under a key that lives in the Android Keystore and never leaves it. */
class KeystoreSealer(private val alias: String = "decaf_pair_key") : KeySealer {
    private fun key(): SecretKey {
        val store = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (store.getEntry(alias, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return generator.generateKey()
    }

    override fun seal(plain: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val iv = cipher.iv
        val body = cipher.doFinal(plain)
        return ByteBuffer.allocate(iv.size + body.size).put(iv).put(body).array()
    }

    override fun open(sealed: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, sealed, 0, IV))
        return cipher.doFinal(sealed, IV, sealed.size - IV)
    }

    private companion object {
        const val KEYSTORE = "AndroidKeyStore"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV = 12
    }
}

/**
 * The book in the tool's DataStore (`lightContext.dataStore`), every key under `decaf.`.
 * The pair key is sealed by [KeySealer]; a key that no longer opens (the Keystore was reset)
 * reads as not paired.
 */
class DataStoreBook(
    private val store: DataStore<Preferences>,
    private val sealer: KeySealer = KeystoreSealer(),
) : Book {
    private val mutex = Mutex()

    override suspend fun read(): Pairing? = mutex.withLock { decode(store.data.first()) }

    override suspend fun write(pairing: Pairing) = mutex.withLock { put(pairing) }

    override suspend fun update(transform: (Pairing) -> Pairing): Pairing? = mutex.withLock {
        val now = decode(store.data.first()) ?: return@withLock null
        val next = transform(now)
        if (next != now) put(next)
        next
    }

    override suspend fun clear() = mutex.withLock {
        store.edit { prefs -> ALL.forEach { prefs.remove(it) }; prefs.remove(EPOCH) }
        Unit
    }

    private suspend fun put(p: Pairing) {
        val sealed = Base64.getEncoder().encodeToString(sealer.seal(p.pairKey))
        store.edit { prefs ->
            prefs[INSTALL] = p.installId
            prefs[STATION] = p.stationId
            prefs[KEY] = sealed
            prefs[HALLWAY] = p.hallwayUrl
            prefs[KEEPER] = p.keeperUrl
            prefs[EPOCH] = p.roomEpoch
            prefs[TICKETS] = p.tickets.joinToString("\n")
            prefs[NAME] = p.stationName
        }
    }

    private fun decode(prefs: Preferences): Pairing? {
        val install = prefs[INSTALL] ?: return null
        val station = prefs[STATION] ?: return null
        val sealed = prefs[KEY] ?: return null
        val key = try {
            sealer.open(Base64.getDecoder().decode(sealed))
        } catch (_: Exception) {
            return null
        }
        if (key.size != 32) return null
        return Pairing(
            installId = install,
            stationId = station,
            pairKey = key,
            hallwayUrl = prefs[HALLWAY].orEmpty(),
            keeperUrl = prefs[KEEPER].orEmpty(),
            roomEpoch = prefs[EPOCH] ?: 0,
            tickets = prefs[TICKETS].orEmpty().split('\n').filter { it.isNotEmpty() },
            stationName = prefs[NAME].orEmpty(),
        )
    }

    private companion object {
        val INSTALL = stringPreferencesKey("decaf.install_id")
        val STATION = stringPreferencesKey("decaf.station_id")
        val KEY = stringPreferencesKey("decaf.pair_key")
        val HALLWAY = stringPreferencesKey("decaf.hallway_url")
        val KEEPER = stringPreferencesKey("decaf.keeper_url")
        val EPOCH = intPreferencesKey("decaf.room_epoch")
        val TICKETS = stringPreferencesKey("decaf.hallway_tickets")
        val NAME = stringPreferencesKey("decaf.station_name")
        val ALL = listOf(INSTALL, STATION, KEY, HALLWAY, KEEPER, TICKETS, NAME)
    }
}
