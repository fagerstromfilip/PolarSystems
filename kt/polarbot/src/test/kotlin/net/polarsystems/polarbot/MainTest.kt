package net.polarsystems.polarbot

import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class MainTest {
    @Test
    fun parsesArgsLikeRust() {
        assertEquals(Cli.Run(null), parseArgs(emptyArray()))
        assertEquals(Cli.Run(Path.of("a.toml")), parseArgs(arrayOf("--config", "a.toml")))
        assertEquals(Cli.Run(Path.of("a.toml")), parseArgs(arrayOf("--config=a.toml")))
        assertEquals(
            Cli.ExportTraining(Path.of("x.jsonl"), null),
            parseArgs(arrayOf("export-training", "--out", "x.jsonl")),
        )
        assertEquals(
            Cli.ExportTraining(Path.of("x.jsonl"), Path.of("c.toml")),
            parseArgs(arrayOf("export-training", "--out", "x.jsonl", "--config", "c.toml")),
        )
        assertNotNull(assertIs<Cli.Usage>(parseArgs(arrayOf("--bogus"))).error)
        assertNotNull(assertIs<Cli.Usage>(parseArgs(arrayOf("--config"))).error)
        assertNotNull(assertIs<Cli.Usage>(parseArgs(arrayOf("export-training"))).error)
        assertNull(assertIs<Cli.Usage>(parseArgs(arrayOf("--help"))).error)
        assertNull(assertIs<Cli.Usage>(parseArgs(arrayOf("-h"))).error)
    }
}
