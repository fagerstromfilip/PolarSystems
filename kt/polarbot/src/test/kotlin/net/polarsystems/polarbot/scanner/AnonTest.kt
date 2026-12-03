package net.polarsystems.polarbot.scanner

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class AnonTest {
    private fun anon(s: String) = Anon.anonymize(s, emptyList()).value

    @Test
    fun urlUserinfoReplaced() {
        assertEquals("https://[name]@example.com", anon("https://alice@example.com"))
        assertEquals(
            "go to http://[name]@files.example/[path] now",
            anon("go to http://bob.smith:hunter2@files.example/a?b=1 now"),
        )
        assertEquals(
            "https://[name]@[name].example/[path]",
            Anon.anonymize("https://Sam@sam.example/x", listOf("sam")).value,
        )
        // No userinfo: unchanged scheme and host.
        assertEquals("https://example.com/[path]", anon("https://example.com/a"))
    }

    @Test
    fun anonymizeStripsIdsMentionsNamesPaths() {
        val text = "hey <@123456789012345678> and <@!123456789012345679>, ask <@&223456789012345678> " +
            "in <#323456789012345678>. Alice said user 423456789012345678 is BobTheBuilder " +
            "(bobby). Join discord.gg/AbCdEf or https://discord.com/invite/xyz123 and " +
            "claim at https://steamcommunity.com/gift/12345?ref=alice#top now! " +
            "mail me: alice.smith+spam@example.co.uk"
        val got = Anon.anonymize(text, listOf("Alice", "bobthebuilder", "bobby", "x")).value
        assertEquals(
            "hey [user] and [user], ask [role] in [channel]. [name] said user [id] is [name] " +
                "([name]). Join discord.gg/[invite] or https://discord.com/invite/[invite] and " +
                "claim at https://steamcommunity.com/[path] now! mail me: [email]",
            got,
        )
        for (leak in listOf("1234567890", "Alice", "alice", "Bob", "AbCdEf", "xyz123", "gift", "example")) {
            assertFalse(got.contains(leak), "$leak leaked in $got")
        }
    }

    @Test
    fun mentionsNeedDigitsAndClosingBracket() {
        assertEquals("<@> <#abc> <@&12", anon("<@> <#abc> <@&12"))
        assertEquals("x[user]y", anon("x<@1>y"))
    }

    @Test
    fun only17To20DigitRunsAreIds() {
        assertEquals("1234567890123456", anon("1234567890123456"))
        assertEquals("[id]", anon("12345678901234567"))
        assertEquals("[id]", anon("12345678901234567890"))
        assertEquals("123456789012345678901", anon("123456789012345678901"))
        assertEquals("id:[id].", anon("id:123456789012345678."))
        assertEquals("costs 100 dollars", anon("costs 100 dollars"))
    }

    @Test
    fun urlsKeepDomainOnly() {
        assertEquals("https://github.com/", anon("https://github.com/"))
        assertEquals("https://github.com", anon("https://github.com"))
        assertEquals("HTTPS://GitHub.com/[path]", anon("HTTPS://GitHub.com/a/b"))
        assertEquals("see youtu.be/[path].", anon("see youtu.be/dQw4w9WgXcQ."))
        assertEquals("[free](https://evil.example/[path])", anon("[free](https://evil.example/x)"))
        assertEquals("<https://a.example/[path]>", anon("<https://a.example/x?y=1>"))
        assertEquals("http://1.2.3.4:8080/[path]", anon("http://1.2.3.4:8080/login"))
        assertEquals("https://[name]@evil.example/[path]", anon("https://discord.com@evil.example/a"))
        assertEquals("https://discord.com/[path]", anon("https://discord.com/channels/1/2"))
        assertEquals("dsc.gg/[invite] https://www.discord.gg/[invite]", anon("dsc.gg/abc https://www.discord.gg/abc"))
        assertEquals("x.com/[path]", anon("x.com?q=secret"))
    }

    @Test
    fun plainTextUntouched() {
        for (s in listOf("hello world, how are you?", "version 1.5/2 is out", "and/or e.g. this", "@everyone free nitro", "a.b", "ünïcödé text ✓", "")) {
            assertEquals(s, anon(s))
        }
    }

    @Test
    fun namesOnWordBoundariesCaseInsensitive() {
        val names = listOf("Sam", "  ", "", "j", "Ölaf")
        assertEquals("[name] samantha SAM_x @[name]", Anon.anonymize("sam samantha SAM_x @Sam", names).value)
        assertEquals("[name] and [name]", Anon.anonymize("ölaf and ÖLAF", names).value)
        // One-letter and blank names are ignored.
        assertEquals("j is a letter", Anon.anonymize("j is a letter", names).value)
        // Host labels equal to a name are replaced.
        assertEquals("[name].carrd.co", Anon.anonymize("sam.carrd.co", names).value)
    }

    @Test
    fun placeholdersAreNotRescanned() {
        assertEquals("[user] [name]", Anon.anonymize("<@123> user", listOf("user", "id")).value)
        assertEquals("[id]", Anon.anonymize("123456789012345678", listOf("id")).value)
    }

    @Test
    fun emails() {
        assertEquals("[email]", anon("a@b.co"))
        assertEquals("contact: [email].", anon("contact: Bob_1@Mail.Example.org."))
        assertEquals("me@localhost", anon("me@localhost"))
        assertEquals("@here", anon("@here"))
    }

    @Test
    fun astralTextSurvivesIntact() {
        assertEquals("😀 hi [name] 😀", Anon.anonymize("😀 hi sam 😀", listOf("sam")).value)
    }

    @Test
    fun theAnonymizedTypeWrapsTheResult() {
        assertEquals("[user]", Anon.anonymize("<@1>", emptyList()).value)
    }
}
