package net.polarsystems.install

import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.GZIPOutputStream
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TarTest {
    private val tmp: Path = createTempDirectory("tartest-")

    @AfterTest
    fun cleanup() {
        Files.walk(tmp).use { w -> w.sorted(Comparator.reverseOrder()).forEach(Files::delete) }
    }

    @Test
    fun extractsTreeWithExecutableBit() {
        val src = tmp.resolve("src")
        Files.createDirectories(src.resolve("deploy/linux"))
        Files.writeString(src.resolve("deploy/linux/deps.sh"), "#!/bin/sh\necho hi\n")
        src.resolve("deploy/linux/deps.sh").toFile().setExecutable(true)
        Files.writeString(src.resolve("deploy/config.toml"), "x = 1\n")
        val longName = "kt/" + "a".repeat(120) + "/config.example.toml"
        Files.createDirectories(src.resolve(longName).parent)
        Files.writeString(src.resolve(longName), "long\n")
        val archive = tmp.resolve("a.tar.gz")
        val p = ProcessBuilder("tar", "--format=gnu", "-czf", archive.toString(), "-C", src.toString(), "deploy", "kt")
            .inheritIO().start()
        assertEquals(0, p.waitFor())

        val dest = tmp.resolve("dest")
        Files.createDirectories(dest)
        extractTarGz(archive, dest)

        assertEquals("#!/bin/sh\necho hi\n", Files.readString(dest.resolve("deploy/linux/deps.sh")))
        assertTrue(Files.isExecutable(dest.resolve("deploy/linux/deps.sh")))
        assertEquals("x = 1\n", Files.readString(dest.resolve("deploy/config.toml")))
        assertFalse(Files.isExecutable(dest.resolve("deploy/config.toml")))
        assertEquals("long\n", Files.readString(dest.resolve(longName)))
    }

    @Test
    fun dotDirectoryEntryIsSkipped() {
        val src = tmp.resolve("src")
        Files.createDirectories(src.resolve("deploy"))
        Files.writeString(src.resolve("deploy/a.txt"), "a\n")
        val archive = tmp.resolve("dot.tar.gz")
        assertEquals(0, ProcessBuilder("tar", "-C", src.toString(), "-czf", archive.toString(), ".").inheritIO().start().waitFor())
        val dest = tmp.resolve("dest")
        Files.createDirectories(dest)
        extractTarGz(archive, dest)
        assertEquals("a\n", Files.readString(dest.resolve("deploy/a.txt")))
    }

    @Test
    fun acceptsSignedChecksum() {
        // A name byte >= 0x80 makes the signed and unsigned sums differ.
        val archive = tmp.resolve("signed.tar.gz")
        Files.write(archive, gzip(tarEntry("caf\u00e9.txt", "ok".toByteArray(), '0', signed = true) + ByteArray(1024)))
        val dest = tmp.resolve("dest")
        Files.createDirectories(dest)
        extractTarGz(archive, dest)
        assertEquals("ok", Files.readString(dest.resolve("caf\u00e9.txt")))
    }

    @Test
    fun rejectsParentSegments() {
        val archive = tmp.resolve("evil.tar.gz")
        Files.write(archive, gzip(tarEntry("../evil", "pwned\n".toByteArray(), '0') + ByteArray(1024)))
        val dest = tmp.resolve("dest")
        Files.createDirectories(dest)
        assertFailsWith<IllegalArgumentException> { extractTarGz(archive, dest) }
        assertFalse(Files.exists(tmp.resolve("evil")))
    }

    @Test
    fun rejectsSymlinks() {
        val archive = tmp.resolve("link.tar.gz")
        Files.write(archive, gzip(tarEntry("link", ByteArray(0), '2', linkName = "/etc/passwd") + ByteArray(1024)))
        val dest = tmp.resolve("dest")
        Files.createDirectories(dest)
        assertFailsWith<IllegalArgumentException> { extractTarGz(archive, dest) }
    }

    private fun gzip(bytes: ByteArray): ByteArray =
        ByteArrayOutputStream().also { b -> GZIPOutputStream(b).use { it.write(bytes) } }.toByteArray()

    /** One ustar header plus padded content. */
    private fun tarEntry(name: String, content: ByteArray, type: Char, linkName: String = "", signed: Boolean = false): ByteArray {
        val h = ByteArray(512)
        fun put(off: Int, s: String) = s.toByteArray().copyInto(h, off)
        put(0, name)
        put(100, "0000644\u0000")
        put(108, "0000000\u0000")
        put(116, "0000000\u0000")
        put(124, "%011o\u0000".format(content.size))
        put(136, "00000000000\u0000")
        h[156] = type.code.toByte()
        put(157, linkName)
        put(257, "ustar\u0000")
        put(263, "00")
        for (i in 148 until 156) h[i] = ' '.code.toByte()
        val sum = if (signed) h.sumOf { it.toInt() } else h.sumOf { it.toInt() and 0xff }
        put(148, "%06o\u0000 ".format(sum))
        val padded = ByteArray((content.size + 511) / 512 * 512)
        content.copyInto(padded)
        return h + padded
    }
}
