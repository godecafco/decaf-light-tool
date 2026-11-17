package co.godecaf.light

import java.io.File

/**
 * Debug builds only (this file is in the `debug` source set; `release` has a twin that does
 * nothing). Pairs the emulator without a camera: push the QR text into the tool's files dir,
 *
 *   adb shell "run-as co.godecaf.light sh -c 'cat > files/debug-pair.txt'" < qr.txt
 *
 * and open the tool. Local (`ws://`, loopback) hallways and keepers are allowed.
 */
object DebugHooks {
    const val ALLOW_LOCAL = true

    /** The QR text from `files/debug-pair.txt`, or null when there is none. */
    fun pairText(filesDir: File): String? =
        File(filesDir, FILE).takeIf { it.isFile }?.readText()?.trim()?.takeIf { it.isNotEmpty() }

    /** Removes the file once it has paired, so an unpair does not pair again by itself. */
    fun pairUsed(filesDir: File) {
        File(filesDir, FILE).delete()
    }

    private const val FILE = "debug-pair.txt"
}
