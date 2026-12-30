package dev.danya.tastebuds.core.vibes

import java.security.MessageDigest
import java.util.HexFormat

/** Which version of a text has computed something. Only what has the same version can be compared. */
data class TableVersion(
    /** A higher number replaces what a lower one has computed. Raise it in the text, also when the code that uses it changes. */
    val number: Int,
    /** Two texts can get the same number, for example when a change is taken back and another one follows. */
    val checksum: String,
) {
    override fun toString() = "$number-$checksum"
}

/** A resource whose first line is its version, `version 3 1f0c21aa`: a number, and the checksum of everything below it. */
internal class VersionedText(
    val version: TableVersion,
    val text: String,
) {
    companion object {
        private val VERSION = Regex("""version (\d+) ([0-9a-f]{8})""")

        fun load(path: String): VersionedText {
            val (firstLine, text) = checkNotNull(VersionedText::class.java.getResource(path)).readText().split('\n', limit = 2)
            val match = checkNotNull(VERSION.matchEntire(firstLine)) { "$path has to begin with its version" }
            val (number, checksum) = match.destructured
            val hash = MessageDigest.getInstance("SHA-256").digest(text.toByteArray())
            val expected = HexFormat.of().formatHex(hash, 0, checksum.length / 2)
            // Without a higher number, what the old text has computed would stay in use.
            check(checksum == expected) { "$path has changed: raise the number in its first line, and write $expected behind it" }
            return VersionedText(TableVersion(number.toInt(), checksum), text)
        }
    }
}
