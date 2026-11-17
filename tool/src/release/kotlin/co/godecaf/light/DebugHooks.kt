package co.godecaf.light

import java.io.File

/** Release builds: no debug pairing, no local addresses. The debug twin is in src/debug. */
object DebugHooks {
    const val ALLOW_LOCAL = false

    @Suppress("UNUSED_PARAMETER")
    fun pairText(filesDir: File): String? = null

    @Suppress("UNUSED_PARAMETER")
    fun pairUsed(filesDir: File) = Unit
}
