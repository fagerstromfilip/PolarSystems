package net.polarsystems.polarbot.cli

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import net.polarsystems.polarbot.config.Config
import net.polarsystems.polarbot.config.DatabaseConfig
import net.polarsystems.polarbot.db.Db
import net.polarsystems.polarbot.db.ScanRepo
import net.polarsystems.polarbot.db.TrainingExample
import net.polarsystems.polarbot.db.TrainingVerdict
import net.polarsystems.polarbot.db.count
import net.polarsystems.polarbot.scanner.Anon
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ExportTrainingTest {
    @TempDir
    lateinit var dir: Path

    private fun configWithExamples(n: Int): Config {
        val config = Config(database = DatabaseConfig(dir.resolve("polarbot.db")))
        Db.open(config.database.path).use { db ->
            val repo = ScanRepo(db)
            repeat(n) { i ->
                repo.insertTrainingExample(
                    Anon.anonymize("free nitro $i <@123456789012345678> https://evil.example/x", emptyList()),
                    "scam",
                    TrainingVerdict.VIOLATION,
                )
            }
        }
        return config
    }

    private fun remaining(config: Config): Long = Db.open(config.database.path).use { it.count("SELECT COUNT(*) FROM training_examples") }

    @Test
    fun exportWritesPrivateJsonlAndDeletesRows() {
        val config = configWithExamples(3)
        val out = dir.resolve("out.jsonl")
        assertEquals(3, exportTraining(config, out))

        val lines = out.readText().lines().filter { it.isNotEmpty() }.map { Json.parseToJsonElement(it).jsonObject }
        assertEquals(3, lines.size)
        assertEquals("free nitro 0 [user] https://evil.example/[path]", lines[0].getValue("text").jsonPrimitive.content)
        assertEquals("scam", lines[0].getValue("category").jsonPrimitive.content)
        assertEquals("violation", lines[0].getValue("verdict").jsonPrimitive.content)
        assertTrue(lines[0].getValue("created_at").jsonPrimitive.long > 0)
        assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(out)))
        assertEquals(0, remaining(config))

        // Nothing left: a second export writes an empty file.
        val out2 = dir.resolve("out2.jsonl")
        assertEquals(0, exportTraining(config, out2))
        assertEquals("", out2.readText())
    }

    @Test
    fun existingOutFileIsKeptAndRowsStay() {
        val config = configWithExamples(2)
        val out = dir.resolve("out.jsonl")
        out.writeText("earlier export\n")
        assertFailsWith<ExportException> { exportTraining(config, out) }
        assertEquals("earlier export\n", out.readText())
        assertEquals(2, remaining(config))
    }

    @Test
    fun unwritableOutKeepsRows() {
        val config = configWithExamples(2)
        val out = dir.resolve("missing-dir").resolve("out.jsonl")
        assertFailsWith<ExportException> { exportTraining(config, out) }
        assertFalse(out.exists())
        assertEquals(2, remaining(config))
    }

    @Test
    fun missingDatabaseIsNotCreated() {
        val config = Config(database = DatabaseConfig(dir.resolve("nope.db")))
        assertFailsWith<ExportException> { exportTraining(config, dir.resolve("out.jsonl")) }
        assertFalse(config.database.path.exists())
        assertFalse(dir.resolve("out.jsonl").exists())
    }

    @Test
    fun linesAreWhatSerdeJsonWrites() {
        val e = TrainingExample(7, "a\"b\\c\nd\te\u0001é😀/", "scam", TrainingVerdict.OK, 86_400)
        assertEquals(
            """{"id":7,"text":"a\"b\\c\nd\te\u0001é😀/","category":"scam","verdict":"ok","created_at":86400}""",
            toJsonLine(e),
        )
    }
}
