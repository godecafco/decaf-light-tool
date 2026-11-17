package co.godecaf.light.ui

import co.godecaf.light.DebugHooks
import co.godecaf.light.api.LightApi
import co.godecaf.light.line.LineClient
import co.godecaf.light.line.LineNet
import co.godecaf.light.pair.PairResult
import co.godecaf.light.pair.QrPayload
import co.godecaf.light.pair.Words
import co.godecaf.light.pair.pair
import co.godecaf.light.store.Book
import co.godecaf.light.store.DataStoreBook
import com.thelightphone.sdk.SealedLightContext
import java.io.File

/**
 * The tool's one book and one line, shared by every screen for the life of the process.
 * Nothing here is written anywhere but the book; messages live only in the view models.
 */
class Wiring private constructor(context: SealedLightContext) {
    val book: Book = DataStoreBook(context.dataStore)
    val filesDir: File = context.filesDir
    private val net = LineNet(allowLocal = DebugHooks.ALLOW_LOCAL)
    val api = LightApi(LineClient(book, net))
    private val words: Words? by lazy { Words.parse(String(context.readAsset("words.txt"))) }

    val allowLocal: Boolean get() = DebugHooks.ALLOW_LOCAL

    suspend fun pair(qr: QrPayload): PairResult {
        val w = words ?: return PairResult.Refused("words")
        return pair(qr, book, w, net = net)
    }

    companion object {
        @Volatile private var one: Wiring? = null

        fun of(context: SealedLightContext): Wiring =
            one ?: synchronized(this) { one ?: Wiring(context).also { one = it } }
    }
}
