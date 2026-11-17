package co.godecaf.light

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import co.godecaf.light.store.DataStoreBook
import co.godecaf.light.store.KeySealer
import co.godecaf.light.store.MemoryBook
import co.godecaf.light.store.Pairing
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking

class BookTest {
    private val pairing = Pairing(
        installId = "aaaaaaaabbbbbbbb",
        stationId = "0123456789abcdef",
        pairKey = ByteArray(32) { it.toByte() },
        hallwayUrl = "wss://hallway.example",
        keeperUrl = "https://keeper.example",
        roomEpoch = 4,
        tickets = listOf("dht1.a.b", "dht1.c.d"),
        stationName = "Studio Mac",
    )

    /** Stands in for the Keystore: XOR, so the test can see the key is not stored as it is. */
    private class XorSealer : KeySealer {
        override fun seal(plain: ByteArray) = ByteArray(plain.size) { (plain[it].toInt() xor 0x5a).toByte() }
        override fun open(sealed: ByteArray) = seal(sealed)
    }

    @Test
    fun dataStoreBookRoundTripsAndSealsTheKey() = runBlocking {
        val dir = Files.createTempDirectory("book").toFile()
        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        try {
            val file = File(dir, "book.preferences_pb")
            val store = PreferenceDataStoreFactory.create(scope = scope, produceFile = { file })
            val book = DataStoreBook(store, XorSealer())
            assertNull(book.read())
            book.write(pairing)
            assertEquals(pairing, book.read())
            val updated = book.update { it.copy(roomEpoch = 5, tickets = emptyList()) }
            assertEquals(5, updated!!.roomEpoch)
            assertEquals(pairing.copy(roomEpoch = 5, tickets = emptyList()), book.read())
            // the pair key's bytes are not on disk as they are
            val disk = file.readBytes()
            assertFalse(String(disk, Charsets.ISO_8859_1).contains(java.util.Base64.getEncoder().encodeToString(pairing.pairKey)))
            book.clear()
            assertNull(book.read())
            assertNull(book.update { it.copy(roomEpoch = 9) })
        } finally {
            scope.cancel()
            dir.deleteRecursively()
        }
    }

    @Test
    fun memoryBook() = runBlocking {
        val book = MemoryBook()
        assertNull(book.update { it })
        book.write(pairing)
        assertTrue(book.read() == pairing)
        book.clear()
        assertNull(book.read())
    }
}
