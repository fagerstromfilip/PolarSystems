package net.polarsystems.scan

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Port of the `attachments.rs` tests. */
class AttachmentsTest {
    private fun meta(filename: String, contentType: String? = null) = AttachmentMeta(filename, contentType, 1)

    private fun kinds(r: AttachmentReport) = r.signals.map { it.kind }

    @Test
    fun extensionsLastFirstAndPlausibleOnly() {
        assertEquals(listOf("exe", "png"), extensions("photo.png.exe"))
        assertEquals(listOf("exe", "png"), extensions("Photo.PNG.EXE. . "))
        assertEquals(emptyList(), extensions("noext"))
        assertEquals(listOf("pdf"), extensions("my file (1).final draft.pdf"))
        assertEquals(listOf("bashrc"), extensions(".bashrc"))
    }

    @Test
    fun ordinaryFilesRaiseNothing() {
        for ((name, ct) in listOf(
            "cat.png" to "image/png",
            "clip.mp4" to "video/mp4",
            "notes.txt" to "text/plain; charset=utf-8",
            "report.pdf" to "application/pdf",
            "mod-pack.zip" to "application/zip",
            "photo.jpg" to "image/png",
            "v1.2.3.tar.gz" to null,
            "README" to null,
        )) {
            val r = analyzeAttachment(meta(name, ct))
            assertTrue(r.signals.isEmpty(), "$name: ${r.signals}")
        }
    }

    @Test
    fun executablesScriptsAndDoubleExtensions() {
        var r = analyzeAttachment(meta("FreeNitro.exe"))
        assertEquals(AttachmentClass.Executable, r.attachmentClass)
        assertEquals(listOf(SignalKind.ExecutableAttachment), kinds(r))
        assertEquals(ContentAnalysis.NotApplicable, r.content)

        r = analyzeAttachment(meta("invoice.vbs"))
        assertEquals(AttachmentClass.Script, r.attachmentClass)
        assertEquals(SCRIPT_WEIGHT, r.signals[0].weight)

        r = analyzeAttachment(meta("photo.png.exe", "application/x-msdownload"))
        assertEquals(listOf(SignalKind.ExecutableAttachment, SignalKind.DoubleExtension), kinds(r))
        assertTrue(("shown" to "png") in r.signals[1].detail.args)

        // Two code extensions are not a decoy.
        r = analyzeAttachment(meta("setup.msi.exe"))
        assertEquals(listOf(SignalKind.ExecutableAttachment), kinds(r))
        for (name in listOf("game.apk", "run.bat", "x.scr", "a.ps1", "page.hta")) {
            assertFalse(analyzeAttachment(meta(name)).signals.isEmpty(), name)
        }
    }

    @Test
    fun contentTypeMismatch() {
        // Claims to be an image, named like a program.
        var r = analyzeAttachment(meta("cute.exe", "image/png"))
        assertTrue(SignalKind.AttachmentTypeMismatch in kinds(r))
        // Named like an image, typed as a program.
        r = analyzeAttachment(meta("cute.png", "application/x-msdownload"))
        assertEquals(listOf(SignalKind.AttachmentTypeMismatch), kinds(r))
        assertEquals(AttachmentClass.Image, r.attachmentClass)
        // Mismatch between harmless types is not flagged.
        r = analyzeAttachment(meta("clip.mp4", "image/gif"))
        assertTrue(r.signals.isEmpty())
        // The class falls back to the content type when the name says nothing.
        r = analyzeAttachment(meta("download", "application/x-msdownload"))
        assertEquals(AttachmentClass.Executable, r.attachmentClass)
    }

    @Test
    fun imagesAwaitContentAnalysis() {
        val r = analyzeAttachment(meta("screenshot.webp", "image/webp"))
        assertEquals(AttachmentClass.Image, r.attachmentClass)
        assertEquals(ContentAnalysis.Pending, r.content)
        assertEquals(0, r.allSignals().size)
        val analyzed = r.copy(
            content = ContentAnalysis.Analyzed(listOf(Signal(SignalKind.ScamPhrase, 1.0f, Reason("scan-reason-scam-phrase", emptyList())))),
        )
        assertEquals(1, analyzed.allSignals().size)
    }

    // --- Kotlin-side checks of byte/char and trimming details ---

    @Test
    fun mismatchTypeIsCutAtSixtyFourCodePoints() {
        val ascii = analyzeAttachment(meta("a.exe", "image/" + "x".repeat(100)))
        assertEquals(64, ascii.signals.last().detail.args.last().second.length)
        // Astral characters are two UTF-16 units each; the cut counts code points.
        val emoji = analyzeAttachment(meta("a.exe", "image/" + "\uD83D\uDE00".repeat(100))).signals.last().detail.args.last().second
        assertEquals(64, emoji.codePointCount(0, emoji.length))
    }

    @Test
    fun audioAndArchiveClassesComeFromTheExtensionOrType() {
        assertEquals(AttachmentClass.Audio, analyzeAttachment(meta("song.mp3")).attachmentClass)
        assertEquals(AttachmentClass.Audio, analyzeAttachment(meta("song", "audio/ogg")).attachmentClass)
        assertEquals(ContentAnalysis.NotApplicable, analyzeAttachment(meta("song.mp3")).content)
        assertEquals(AttachmentClass.Archive, analyzeAttachment(meta("a", "application/x-7z-compressed")).attachmentClass)
    }

    @Test
    fun contentTypeIsTrimmedAndCaseInsensitive() {
        assertEquals(AttachmentClass.Image, analyzeAttachment(meta("x", "  IMAGE/PNG ; charset=x")).attachmentClass)
        assertEquals(AttachmentClass.Executable, analyzeAttachment(meta("x", "Application/X-MSDownload")).attachmentClass)
        assertEquals(AttachmentClass.Document, analyzeAttachment(meta("x", "text/plain")).attachmentClass)
        assertEquals(AttachmentClass.Other, analyzeAttachment(meta("x", "garbage")).attachmentClass)
    }
}
