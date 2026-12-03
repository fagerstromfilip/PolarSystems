package net.polarsystems.install

import java.nio.CharBuffer
import java.nio.charset.StandardCharsets
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.AclEntry
import java.nio.file.attribute.AclEntryPermission
import java.nio.file.attribute.AclEntryType
import java.nio.file.attribute.AclFileAttributeView
import java.nio.file.attribute.FileAttribute
import java.nio.file.attribute.PosixFilePermissions

internal fun defaultWriteToken(path: Path, token: CharArray) {
    val buf = StandardCharsets.UTF_8.encode(CharBuffer.wrap(token))
    val bytes = ByteArray(buf.remaining()).also { buf.get(it) }
    try {
        Files.write(path, bytes)
    } finally {
        bytes.fill(0)
        if (buf.hasArray()) buf.array().fill(0)
    }
}

/**
 * The bot token in a file only its owner can read, inside a private temporary directory: [path] goes
 * to the install scripts (`--token-file`) so the token never appears in a command line.
 * [close] deletes the directory; a shutdown hook does the same if the JVM exits first.
 */
internal class PrivateTokenFile private constructor(private val dir: Path, val path: Path) : AutoCloseable {
    private val hook = Thread { deleteTree(dir) }
    private var hookAdded = false
    private var closed = false

    /** Deletes the directory; [onLeftover] gets it when something could not be removed. */
    fun close(onLeftover: (Path) -> Unit) {
        if (closed) return
        closed = true
        if (!deleteTree(dir)) onLeftover(dir)
        if (hookAdded) {
            try {
                Runtime.getRuntime().removeShutdownHook(hook)
            } catch (_: IllegalStateException) {
                // already shutting down
            }
        }
    }

    override fun close() = close { System.err.println("warning: could not remove temporary directory $it; delete it manually") }

    companion object {
        private val posix = "posix" in FileSystems.getDefault().supportedFileAttributeViews()

        /** Writes [token] with [writeToken]; on any failure nothing is left behind and the exception propagates. */
        fun create(token: CharArray, writeToken: (Path, CharArray) -> Unit = ::defaultWriteToken): PrivateTokenFile {
            val dir = if (posix) Files.createTempDirectory("polarinstall-", attr("rwx------"))
            else Files.createTempDirectory("polarinstall-").also(::ownerOnlyAcl)
            val file = PrivateTokenFile(dir, dir.resolve("token"))
            try {
                Runtime.getRuntime().addShutdownHook(file.hook)
                file.hookAdded = true
                if (posix) Files.createFile(file.path, attr("rw-------"))
                else Files.createFile(file.path).also(::ownerOnlyAcl)
                writeToken(file.path, token)
                return file
            } catch (e: Throwable) {
                file.close { System.err.println("warning: could not remove temporary directory $it; delete it manually") }
                throw e
            }
        }

        /** Deletes [dir] and everything in it; true when nothing is left. */
        private fun deleteTree(dir: Path): Boolean {
            runCatching {
                Files.walk(dir).use { w -> w.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) } }
            }
            return !Files.exists(dir)
        }

        private fun attr(perms: String): FileAttribute<*> =
            PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString(perms))

        private fun ownerOnlyAcl(path: Path) {
            val view = Files.getFileAttributeView(path, AclFileAttributeView::class.java) ?: return
            val entry = AclEntry.newBuilder()
                .setType(AclEntryType.ALLOW)
                .setPrincipal(view.owner)
                .setPermissions(*AclEntryPermission.values())
                .build()
            view.acl = listOf(entry)
        }
    }
}
