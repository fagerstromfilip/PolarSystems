package net.polarsystems.install

import org.jline.keymap.BindingReader
import org.jline.keymap.KeyMap
import org.jline.terminal.Attributes
import org.jline.terminal.Terminal
import org.jline.utils.AttributedString
import org.jline.utils.AttributedStyle
import org.jline.utils.InfoCmp
import java.io.BufferedReader
import java.io.Console
import java.io.PrintStream

/** The user ended the input (end of file, Ctrl-C) or a question cannot be asked here. */
class PromptAborted(msg: String = "aborted") : Exception(msg)

interface Prompter {
    /** Index of the chosen option. */
    fun select(title: String, options: List<String>, default: Int): Int

    /** Indexes of the ticked items. An item with a non-null second value is unavailable for that reason. */
    fun checkboxes(title: String, items: List<Pair<String, String?>>, checked: Set<Int>): Set<Int>

    fun confirm(q: String, default: Boolean): Boolean

    /** A line of text (a folder path). */
    fun text(q: String): String = throw PromptAborted("no text input")

    /** Hidden input; the caller wipes the returned array. */
    fun secret(q: String): CharArray
}

/** Line-based prompts for terminals without cursor control (and for tests). */
class NumberedPrompter(
    private val input: BufferedReader,
    private val out: PrintStream,
    private val console: Console?,
) : Prompter {

    private fun readLine(prompt: String): String {
        out.print(prompt)
        out.flush()
        return (input.readLine() ?: throw PromptAborted("end of input")).trim()
    }

    override fun select(title: String, options: List<String>, default: Int): Int {
        out.println(title)
        options.forEachIndexed { i, o -> out.println("  ${i + 1}) $o") }
        while (true) {
            val line = readLine("Choose 1-${options.size} [${default + 1}]: ")
            if (line.isEmpty()) return default
            val n = line.toIntOrNull()
            if (n != null && n in 1..options.size) return n - 1
            out.println("Please enter a number from 1 to ${options.size}.")
        }
    }

    override fun checkboxes(title: String, items: List<Pair<String, String?>>, checked: Set<Int>): Set<Int> {
        val ticked = checked.toSortedSet()
        while (true) {
            out.println(title)
            items.forEachIndexed { i, (name, reason) ->
                val box = when {
                    reason != null -> "[-]"
                    i in ticked -> "[x]"
                    else -> "[ ]"
                }
                out.println("  ${i + 1}) $box $name" + (reason?.let { " ($it)" } ?: ""))
            }
            val line = readLine("Type a number to tick or untick it, Enter when done: ")
            if (line.isEmpty()) return ticked
            val n = line.toIntOrNull()
            if (n == null || n !in 1..items.size) {
                out.println("Please enter a number from 1 to ${items.size}.")
                continue
            }
            val (name, reason) = items[n - 1]
            when {
                reason != null -> out.println("$name is not available: $reason")
                !ticked.remove(n - 1) -> ticked += n - 1
            }
        }
    }

    override fun confirm(q: String, default: Boolean): Boolean {
        while (true) {
            when (readLine("$q ${if (default) "[Y/n]" else "[y/N]"}: ").lowercase()) {
                "" -> return default
                "y", "yes" -> return true
                "n", "no" -> return false
                else -> out.println("Please answer y or n.")
            }
        }
    }

    override fun text(q: String): String = readLine("$q: ")

    override fun secret(q: String): CharArray {
        if (console == null) {
            out.println("Cannot ask for \"$q\" without a terminal; pass --token-file FILE instead.")
            throw PromptAborted("no terminal for hidden input")
        }
        return console.readPassword("%s: ", q) ?: throw PromptAborted("end of input")
    }
}

/** Arrow-key menus on a real terminal: Up/Down move, Space ticks, Enter confirms, digits jump/tick. */
class JLinePrompter(private val terminal: Terminal) : Prompter {

    private enum class Key { UP, DOWN, SPACE, ENTER, ABORT, OTHER }

    private val keys = KeyMap<Key>().apply {
        bind(Key.UP, "\u001b[A", "\u001bOA", "k")
        bind(Key.DOWN, "\u001b[B", "\u001bOB", "j")
        KeyMap.key(terminal, InfoCmp.Capability.key_up)?.let { bind(Key.UP, it) }
        KeyMap.key(terminal, InfoCmp.Capability.key_down)?.let { bind(Key.DOWN, it) }
        bind(Key.SPACE, " ")
        bind(Key.ENTER, "\r", "\n")
        bind(Key.ABORT, "\u0003", "\u0004")
        unicode = Key.OTHER
        nomatch = Key.OTHER
    }

    private val writer get() = terminal.writer()
    private var drawn = 0

    private fun <T> raw(block: () -> T): T {
        val saved: Attributes = terminal.enterRawMode()
        // Ctrl-C arrives as a key so the terminal is always restored.
        terminal.attributes = Attributes(terminal.attributes).apply { setLocalFlag(Attributes.LocalFlag.ISIG, false) }
        try {
            return block()
        } finally {
            terminal.attributes = saved
            drawn = 0
        }
    }

    private fun draw(lines: List<AttributedString>) {
        if (drawn > 0) writer.print("\u001b[${drawn}A")
        for (l in lines) writer.print("\r\u001b[2K" + l.toAnsi(terminal) + "\r\n")
        writer.flush()
        drawn = lines.size
    }

    private fun line(text: String, style: AttributedStyle = AttributedStyle.DEFAULT) = AttributedString(text, style)
    private val bold = AttributedStyle.BOLD
    private val faint = AttributedStyle.DEFAULT.faint()
    private val current = AttributedStyle.DEFAULT.inverse()

    private fun readKey(reader: BindingReader): Pair<Key, String> {
        val k = reader.readBinding(keys) ?: throw PromptAborted("end of input")
        if (k == Key.ABORT) throw PromptAborted("cancelled")
        return k to reader.lastBinding.orEmpty()
    }

    override fun select(title: String, options: List<String>, default: Int): Int = raw { selectLoop(title, options, default) }

    private fun selectLoop(title: String, options: List<String>, default: Int): Int {
        val reader = BindingReader(terminal.reader())
        var pos = default
        while (true) {
            draw(listOf(line(title, bold)) + options.mapIndexed { i, o ->
                line("${if (i == pos) ">" else " "} ${i + 1}) $o", if (i == pos) current else AttributedStyle.DEFAULT)
            } + line("Up/Down to move, Enter to choose", faint))
            val (k, s) = readKey(reader)
            when (k) {
                Key.UP -> pos = (pos - 1 + options.size) % options.size
                Key.DOWN -> pos = (pos + 1) % options.size
                Key.ENTER -> return pos
                else -> s.toIntOrNull()?.takeIf { it in 1..options.size }?.let { pos = it - 1 }
            }
        }
    }

    override fun checkboxes(title: String, items: List<Pair<String, String?>>, checked: Set<Int>): Set<Int> =
        raw { checkboxLoop(title, items, checked) }

    private fun checkboxLoop(title: String, items: List<Pair<String, String?>>, checked: Set<Int>): Set<Int> {
        val reader = BindingReader(terminal.reader())
        val ticked = checked.toSortedSet()
        var pos = 0
        var status = ""
        fun toggle(i: Int) {
            val (name, reason) = items[i]
            status = if (reason != null) "$name is not available: $reason" else ""
            if (reason == null && !ticked.remove(i)) ticked += i
        }
        while (true) {
            draw(listOf(line(title, bold)) + items.mapIndexed { i, (name, reason) ->
                val box = if (reason != null) "[-]" else if (i in ticked) "[x]" else "[ ]"
                val text = "${if (i == pos) ">" else " "} ${i + 1}) $box $name" + (reason?.let { " ($it)" } ?: "")
                line(text, if (i == pos) current else if (reason != null) faint else AttributedStyle.DEFAULT)
            } + line(status.ifEmpty { "Up/Down to move, Space to tick, Enter when done" }, faint))
            val (k, s) = readKey(reader)
            when (k) {
                Key.UP -> pos = (pos - 1 + items.size) % items.size
                Key.DOWN -> pos = (pos + 1) % items.size
                Key.SPACE -> toggle(pos)
                Key.ENTER -> return ticked
                else -> s.toIntOrNull()?.takeIf { it in 1..items.size }?.let { pos = it - 1; toggle(pos) }
            }
        }
    }

    override fun confirm(q: String, default: Boolean): Boolean = raw { confirmLoop(q, default) }

    private fun confirmLoop(q: String, default: Boolean): Boolean {
        writer.print("$q ${if (default) "[Y/n]" else "[y/N]"} ")
        writer.flush()
        val reader = BindingReader(terminal.reader())
        while (true) {
            val (k, s) = readKey(reader)
            val answer = when {
                k == Key.ENTER -> default
                s.equals("y", ignoreCase = true) -> true
                s.equals("n", ignoreCase = true) -> false
                else -> null
            } ?: continue
            writer.print((if (answer) "yes" else "no") + "\r\n")
            writer.flush()
            return answer
        }
    }

    override fun text(q: String): String = raw {
        writer.print("$q: ")
        writer.flush()
        val r = terminal.reader()
        val sb = StringBuilder()
        while (true) {
            val c = r.read()
            when {
                c < 0 || c == 3 || c == 4 -> throw PromptAborted("cancelled")
                c == '\r'.code || c == '\n'.code -> break
                c == 127 || c == 8 -> if (sb.isNotEmpty()) { sb.setLength(sb.length - 1); writer.print("\b \b"); writer.flush() }
                c >= 32 -> { sb.append(c.toChar()); writer.print(c.toChar()); writer.flush() }
            }
        }
        writer.print("\r\n")
        writer.flush()
        sb.toString().trim()
    }

    override fun secret(q: String): CharArray = raw {
        writer.print("$q: ")
        writer.flush()
        val r = terminal.reader()
        var buf = CharArray(128)
        var n = 0
        try {
            while (true) {
                val c = r.read()
                when {
                    c < 0 || c == 3 || c == 4 -> throw PromptAborted("cancelled")
                    c == '\r'.code || c == '\n'.code -> break
                    c == 127 || c == 8 -> if (n > 0) buf[--n] = '\u0000'
                    c < 32 -> {}
                    else -> {
                        if (n == buf.size) {
                            val bigger = buf.copyOf(buf.size * 2)
                            buf.fill('\u0000')
                            buf = bigger
                        }
                        buf[n++] = c.toChar()
                    }
                }
            }
            writer.print("\r\n")
            writer.flush()
            buf.copyOf(n)
        } finally {
            buf.fill('\u0000')
        }
    }
}
