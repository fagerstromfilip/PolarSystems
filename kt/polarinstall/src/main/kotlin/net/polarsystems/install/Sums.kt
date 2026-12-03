package net.polarsystems.install

import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest

class VerificationException(msg: String) : Exception(msg)

/** Parsed `sha256sum` output: file name to lowercase hex digest. */
class Sums(val entries: Map<String, String>) {
    companion object
}

private val sumLine = Regex("([0-9a-fA-F]{64}) [ *]([^/\\\\.][^/\\\\]*)")

fun Sums.Companion.parse(text: String): Sums {
    val entries = LinkedHashMap<String, String>()
    text.lines().forEachIndexed { i, raw ->
        val line = raw.trimEnd('\r')
        if (line.isBlank()) return@forEachIndexed
        val m = sumLine.matchEntire(line)
            ?: throw IllegalArgumentException("malformed sums file at line ${i + 1}: $line")
        if (m.groupValues[2] in entries)
            throw IllegalArgumentException("duplicate name ${m.groupValues[2]} at line ${i + 1}")
        entries[m.groupValues[2]] = m.groupValues[1].lowercase()
    }
    return Sums(entries)
}

fun sha256(file: Path): String {
    val digest = MessageDigest.getInstance("SHA-256")
    Files.newInputStream(file).use { input ->
        val buf = ByteArray(64 * 1024)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            digest.update(buf, 0, n)
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

fun Sums.verify(name: String, file: Path) {
    val expected = entries[name] ?: throw VerificationException("$name is not listed in the sums file")
    val actual = sha256(file)
    if (actual != expected) throw VerificationException("$name: expected sha256 $expected but got $actual")
}
