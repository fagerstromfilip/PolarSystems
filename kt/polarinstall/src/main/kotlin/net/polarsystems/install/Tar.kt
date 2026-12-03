package net.polarsystems.install

import java.io.EOFException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.GZIPInputStream

private const val BLOCK = 512

/**
 * Unpacks a gzip-compressed ustar/GNU tar into [dest]. Only regular files and directories are
 * written; links, devices and any path that is absolute, has a `..` segment or would land outside
 * [dest] are rejected with [IllegalArgumentException]. Files whose mode has the owner-execute bit
 * are made executable.
 */
fun extractTarGz(archive: Path, dest: Path) {
    val root = dest.toAbsolutePath().normalize()
    GZIPInputStream(Files.newInputStream(archive)).buffered().use { input ->
        var longName: String? = null
        while (true) {
            val header = input.readNBytes(BLOCK)
            if (header.isEmpty()) return
            if (header.size < BLOCK) throw EOFException("truncated tar header")
            if (header.all { it.toInt() == 0 }) return
            verifyChecksum(header)

            val size = octal(header, 124, 12)
            val type = header[156].toInt().toChar()
            when (type) {
                'L' -> { longName = cString(readContent(input, size), 0, size.toInt()); continue }
                'x' -> { paxPath(readContent(input, size))?.let { longName = it }; continue }
                'g', 'K' -> { skipContent(input, size); continue }
            }

            val name = longName ?: headerName(header)
            longName = null
            if (type == '5' && isSelf(name)) {
                // `tar -C dir -czf x .` stores the root itself as "./".
                skipContent(input, size)
                continue
            }
            val target = safeTarget(root, name)
            when (type) {
                '0', '\u0000' -> {
                    Files.createDirectories(target.parent)
                    Files.newOutputStream(target).use { out -> copyExactly(input, out, size) }
                    skipPadding(input, size)
                    if (octal(header, 100, 8) and 0b001_000_000L != 0L) target.toFile().setExecutable(true)
                }
                '5' -> { Files.createDirectories(target); skipContent(input, size) }
                else -> throw IllegalArgumentException("unsupported tar entry type '$type' for $name")
            }
        }
    }
}

private fun safeTarget(root: Path, name: String): Path {
    require(name.isNotEmpty()) { "empty tar entry name" }
    require(!name.startsWith("/") && !name.startsWith("\\") && !Regex("^[A-Za-z]:").containsMatchIn(name)) {
        "absolute path in archive: $name"
    }
    val segments = name.split('/').filter { it.isNotEmpty() && it != "." }
    require(segments.none { it == ".." || '\\' in it }) { "unsafe path in archive: $name" }
    require(segments.isNotEmpty()) { "empty tar entry name" }
    val target = segments.fold(root) { acc, s -> acc.resolve(s) }.normalize()
    require(target.startsWith(root) && target != root) { "path outside the destination: $name" }
    return target
}

private fun isSelf(name: String): Boolean =
    !name.startsWith("/") && name.split('/').all { it.isEmpty() || it == "." }

private fun headerName(h: ByteArray): String {
    val name = cString(h, 0, 100)
    val posix = cString(h, 257, 6) == "ustar"
    val prefix = if (posix) cString(h, 345, 155) else ""
    return if (prefix.isEmpty()) name else "$prefix/$name"
}

private fun cString(b: ByteArray, off: Int, len: Int): String {
    var end = off
    while (end < off + len && end < b.size && b[end].toInt() != 0) end++
    return String(b, off, end - off, Charsets.UTF_8)
}

private fun octal(h: ByteArray, off: Int, len: Int): Long {
    require(h[off].toInt() and 0x80 == 0) { "unsupported (base-256) numeric field in tar header" }
    val s = cString(h, off, len).trim()
    if (s.isEmpty()) return 0
    return s.toLongOrNull(8) ?: throw IllegalArgumentException("bad octal field in tar header: $s")
}

private fun verifyChecksum(h: ByteArray) {
    val expected = octal(h, 148, 8)
    // POSIX says unsigned bytes; some old tars summed signed bytes. Accept either.
    var unsigned = 0L
    var signed = 0L
    for (i in h.indices) {
        val b = if (i in 148 until 156) ' '.code.toByte() else h[i]
        unsigned += b.toInt() and 0xff
        signed += b.toInt()
    }
    require(expected == unsigned || expected == signed) { "tar header checksum mismatch" }
}

/** The `path` record of a pax extended header, if any. */
private fun paxPath(data: ByteArray): String? {
    val text = String(data, Charsets.UTF_8)
    var i = 0
    while (i < text.length) {
        val space = text.indexOf(' ', i)
        if (space < 0) break
        val len = text.substring(i, space).toIntOrNull() ?: break
        val record = text.substring(space + 1, minOf(text.length, i + len)).removeSuffix("\n")
        if (record.startsWith("path=")) return record.removePrefix("path=")
        i += len
    }
    return null
}

private fun readContent(input: InputStream, size: Long): ByteArray {
    require(size <= 1 shl 20) { "tar metadata entry too large" }
    val data = input.readNBytes(size.toInt())
    if (data.size.toLong() != size) throw EOFException("truncated tar entry")
    skipPadding(input, size)
    return data
}

private fun copyExactly(input: InputStream, out: java.io.OutputStream, size: Long) {
    val buf = ByteArray(64 * 1024)
    var left = size
    while (left > 0) {
        val n = input.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
        if (n < 0) throw EOFException("truncated tar entry")
        out.write(buf, 0, n)
        left -= n
    }
}

private fun skipContent(input: InputStream, size: Long) {
    input.skipNBytes(size)
    skipPadding(input, size)
}

private fun skipPadding(input: InputStream, size: Long) {
    val rem = (size % BLOCK).toInt()
    if (rem != 0) input.skipNBytes((BLOCK - rem).toLong())
}
