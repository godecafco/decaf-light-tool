package co.godecaf.light.pair

import co.godecaf.light.line.Derive

/**
 * The published word list (`assets/words.txt`, a copy of the Decaf repo's `shell/words.txt`):
 * every line that is not blank and not a `#` comment, 1,296 of them.
 * Load it with `Words.parse(String(lightContext.readAsset("words.txt")))`.
 */
class Words private constructor(val list: List<String>) {
    operator fun get(i: Int): String = list[i]

    companion object {
        const val COUNT = Derive.WORD_COUNT

        /** Null unless the text holds exactly the published number of words. */
        fun parse(text: String): Words? {
            val out = text.split('\n').map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }
            return if (out.size == COUNT) Words(out) else null
        }

        /** The form a word takes on the wire and on both screens: letters a-z only. */
        fun wire(word: String): String = Derive.wireWord(word)
    }
}
