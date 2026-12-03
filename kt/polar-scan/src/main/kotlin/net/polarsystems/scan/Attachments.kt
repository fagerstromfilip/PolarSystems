package net.polarsystems.scan

/**
 * Attachment metadata rules for dry-run analysis (`/scanner analyze`). Port of `attachments.rs`.
 *
 * Only the file name, the content type Discord reports and the size are looked at; no file is ever
 * downloaded. The live scanner does not use these rules yet.
 *
 * Content analysis (text in images, known-bad hashes, NSFW) is a later release: every report
 * carries a [ContentAnalysis] slot that is [ContentAnalysis.Pending] for images today, so an
 * analyzer can fill it in without changing the callers.
 */

/** What Discord tells us about an attachment. [size] is Rust's `u64`, clamped to [Long.MAX_VALUE]. */
data class AttachmentMeta(
    val filename: String,
    /** The MIME type Discord reports (from the uploader; not verified by Discord). */
    val contentType: String?,
    val size: Long,
)

/** Broad file class, from the extension or the content type. [id] is the Fluent key suffix. */
enum class AttachmentClass(val id: String) {
    Image("image"),
    Video("video"),
    Audio("audio"),

    /** Programs and installers (`.exe`, `.scr`, `.msi`, `.apk`, `.bat`, ...). */
    Executable("executable"),

    /** Scripts that run when opened (`.js`, `.vbs`, `.ps1`, `.hta`, ...). */
    Script("script"),
    Archive("archive"),
    Document("document"),
    Other("other"),
    ;

    internal fun runsCode(): Boolean = this == Executable || this == Script
}

/** Result of looking inside the file. Only metadata is rated today. */
sealed interface ContentAnalysis {
    /** Nothing to look at for this kind of file. */
    data object NotApplicable : ContentAnalysis

    /** An image: content analysis is not available yet. */
    data object Pending : ContentAnalysis

    /** Signals from a content analyzer (reserved for the image analyzer). */
    data class Analyzed(val signals: List<Signal>) : ContentAnalysis
}

/** Everything found about one attachment. */
data class AttachmentReport(
    val filename: String,
    val attachmentClass: AttachmentClass,
    val size: Long,
    /** Metadata signals (extension, double extension, type mismatch). */
    val signals: List<Signal>,
    val content: ContentAnalysis,
) {
    /** Metadata signals plus any content-analysis signals. */
    fun allSignals(): List<Signal> = signals + ((content as? ContentAnalysis.Analyzed)?.signals ?: emptyList())
}

private const val EXECUTABLE_WEIGHT = 4.0f
internal const val SCRIPT_WEIGHT = 2.5f
private const val DOUBLE_EXTENSION_WEIGHT = 5.0f
private const val TYPE_MISMATCH_WEIGHT = 2.5f

/** Longest extension considered (longer "extensions" are just dotted names). */
private const val MAX_EXTENSION_LEN = 10

private val EXECUTABLE = setOf(
    "exe", "scr", "msi", "msix", "com", "pif", "cpl", "apk", "xapk", "ipa", "bat", "cmd", "dll",
    "jar", "lnk", "dmg", "pkg", "deb", "rpm", "appimage", "run",
)
private val SCRIPT = setOf("js", "jse", "vbs", "vbe", "ps1", "psm1", "wsf", "wsh", "hta", "reg", "scf")
private val IMAGE = setOf("png", "jpg", "jpeg", "gif", "webp", "bmp", "heic", "heif", "avif", "tif", "tiff", "svg")
private val VIDEO = setOf("mp4", "mov", "webm", "mkv", "avi", "m4v")
private val AUDIO = setOf("mp3", "ogg", "wav", "flac", "m4a", "opus", "aac")
private val ARCHIVE = setOf("zip", "rar", "7z", "tar", "gz", "tgz", "bz2", "xz", "iso")
private val DOCUMENT = setOf("pdf", "txt", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "odt", "rtf", "csv", "md")

private fun classOfExtension(ext: String): AttachmentClass = when (ext) {
    in EXECUTABLE -> AttachmentClass.Executable
    in SCRIPT -> AttachmentClass.Script
    in IMAGE -> AttachmentClass.Image
    in VIDEO -> AttachmentClass.Video
    in AUDIO -> AttachmentClass.Audio
    in ARCHIVE -> AttachmentClass.Archive
    in DOCUMENT -> AttachmentClass.Document
    else -> AttachmentClass.Other
}

/** Class of a MIME type (`image/png; charset=...` → Image); `Other` when it says nothing specific. */
private fun classOfContentType(contentType: String): AttachmentClass {
    val mime = asciiLowercase(contentType.substringBefore(';').trim(::isRustWhitespace))
    val slash = mime.indexOf('/')
    val top = if (slash < 0) mime else mime.substring(0, slash)
    val sub = if (slash < 0) "" else mime.substring(slash + 1)
    return when (top) {
        "image" -> AttachmentClass.Image
        "video" -> AttachmentClass.Video
        "audio" -> AttachmentClass.Audio
        "application" -> when (sub) {
            "x-msdownload", "x-msdos-program", "x-msi", "x-ms-installer", "vnd.microsoft.portable-executable",
            "x-executable", "x-dosexec", "vnd.android.package-archive", "java-archive", "x-apple-diskimage",
            -> AttachmentClass.Executable
            "javascript", "x-javascript", "x-sh", "x-bat", "hta" -> AttachmentClass.Script
            "zip", "x-zip-compressed", "x-rar-compressed", "vnd.rar", "x-7z-compressed", "gzip", "x-tar" ->
                AttachmentClass.Archive
            "pdf", "msword" -> AttachmentClass.Document
            else -> AttachmentClass.Other
        }
        "text" -> when (sub) {
            "javascript", "vbscript" -> AttachmentClass.Script
            else -> AttachmentClass.Document
        }
        else -> AttachmentClass.Other
    }
}

private fun isAsciiAlnum(c: Char): Boolean = c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9'

/**
 * Lowercase extensions of [filename], last first, ignoring trailing dots and spaces (Windows drops
 * them, so `a.exe. ` runs as `a.exe`). Only plausible extensions count.
 */
internal fun extensions(filename: String): List<String> {
    val name = asciiLowercase(filename.trimEnd('.', ' '))
    val parts = name.split('.')
    if (parts.size < 2) return emptyList()
    // Every kept part is ASCII, so its UTF-16 length is Rust's byte length.
    return parts.drop(1).asReversed().takeWhile { e -> e.length in 1..MAX_EXTENSION_LEN && e.all(::isAsciiAlnum) }
}

private fun signal(kind: SignalKind, weight: Float, key: String, args: List<Pair<String, String>>) =
    Signal(kind, weight, Reason(key, args))

/** Rates one attachment from its metadata. */
fun analyzeAttachment(meta: AttachmentMeta): AttachmentReport {
    val exts = extensions(meta.filename)
    val extClass = exts.firstOrNull()?.let(::classOfExtension) ?: AttachmentClass.Other
    val mimeClass = meta.contentType?.let(::classOfContentType) ?: AttachmentClass.Other
    // The extension decides what the file does when opened; the content type is only a fallback for
    // names without a known extension.
    val attachmentClass = if (extClass == AttachmentClass.Other) mimeClass else extClass

    val signals = ArrayList<Signal>()
    val ext = exts.firstOrNull()
    if (ext != null) {
        when (extClass) {
            AttachmentClass.Executable -> signals += signal(
                SignalKind.ExecutableAttachment, EXECUTABLE_WEIGHT, "scan-reason-attachment-executable", listOf("extension" to ext),
            )
            AttachmentClass.Script -> signals += signal(
                SignalKind.ExecutableAttachment, SCRIPT_WEIGHT, "scan-reason-attachment-script", listOf("extension" to ext),
            )
            else -> {}
        }
        // `photo.png.exe`: a harmless-looking extension in front of one that runs code.
        val decoy = exts.getOrNull(1)
        if (extClass.runsCode() && decoy != null &&
            classOfExtension(decoy) !in setOf(AttachmentClass.Other, AttachmentClass.Executable, AttachmentClass.Script)
        ) {
            signals += signal(
                SignalKind.DoubleExtension, DOUBLE_EXTENSION_WEIGHT, "scan-reason-attachment-double-extension",
                listOf("shown" to decoy, "extension" to ext),
            )
        }
    }
    // The uploader's content type and the extension disagree about what the file is, and one of them
    // says it runs code (an image/png that is really a .exe, or the reverse).
    val contentType = meta.contentType
    if (extClass != AttachmentClass.Other && mimeClass != AttachmentClass.Other && extClass != mimeClass &&
        (extClass.runsCode() || mimeClass.runsCode()) && contentType != null
    ) {
        signals += signal(
            SignalKind.AttachmentTypeMismatch, TYPE_MISMATCH_WEIGHT, "scan-reason-attachment-type-mismatch",
            listOf("extension" to (ext ?: ""), "type" to contentType.codePointsPrefix(64)),
        )
    }

    return AttachmentReport(
        filename = meta.filename,
        attachmentClass = attachmentClass,
        size = meta.size,
        signals = signals,
        content = if (attachmentClass == AttachmentClass.Image) ContentAnalysis.Pending else ContentAnalysis.NotApplicable,
    )
}

/** The first [n] code points (Rust's `chars().take(n)`). */
private fun String.codePointsPrefix(n: Int): String {
    if (codePointCount(0, length) <= n) return this
    return substring(0, offsetByCodePoints(0, n))
}
