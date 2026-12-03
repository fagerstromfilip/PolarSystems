package net.polarsystems.scan

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Port of the URL tests of the `linkify` crate (tests/url.rs and tests/domains.rs, 0.10.0). Tests that need
 * the e-mail scanner (`without_protocol_and_email`) are not ported; the scanner never asks for e-mail links.
 * `linked` requires a scheme (linkify's default); the `NoScheme` variants find schemeless domains too.
 */
class LinkifyTest {
    private fun show(input: String, mustHaveScheme: Boolean, iri: Boolean = true): String {
        val sb = StringBuilder()
        var pos = 0
        for (m in Linkify.findUrls(input, mustHaveScheme, iri)) {
            sb.append(input, pos, m.start).append('|').append(input, m.start, m.end).append('|')
            pos = m.end
        }
        return sb.append(input, pos, input.length).toString()
    }

    private fun linked(input: String, expected: String) = assertEquals(expected, show(input, true), input)

    private fun notLinked(s: String) = linked(s, s)

    private fun linkedNoScheme(input: String, expected: String) = assertEquals(expected, show(input, false), input)

    private fun notLinkedNoScheme(s: String) = linkedNoScheme(s, s)

    @Test
    fun internationalNotAllowed() {
        fun check(input: String, expected: String) = assertEquals(expected, show(input, true, iri = false), input)
        check("http://\u00FC\u00F1\u00EE\u00E7\u00F8\u00F0\u00E9.com", "http://\u00FC\u00F1\u00EE\u00E7\u00F8\u00F0\u00E9.com")
        check("http://\u00FC\u00F1\u00EE\u00E7\u00F8\u00F0\u00E9.com/\u00E4", "http://\u00FC\u00F1\u00EE\u00E7\u00F8\u00F0\u00E9.com/\u00E4")
        check("http://example.org/\u00A1", "|http://example.org/|\u00A1")
        check("http://example.org/\u00A2", "|http://example.org/|\u00A2")
        check("http://example.org/\uD83D\uDE00", "|http://example.org/|\uD83D\uDE00")
        check("http://example.org/\u00A2/", "|http://example.org/|\u00A2/")
        check("http://xn--c1h.example.com/", "|http://xn--c1h.example.com/|")
    }

    @Test
    fun internationalNotAllowedWithoutProtocol() {
        fun check(input: String, expected: String) = assertEquals(expected, show(input, false, iri = false), input)
        check("\u00FC\u00F1\u00EE\u00E7\u00F8\u00F0\u00E9.com", "\u00FC\u00F1\u00EE\u00E7\u00F8\u00F0\u00E9.com")
        check("\u00FC\u00F1\u00EE\u00E7\u00F8\u00F0\u00E9.com/\u00E4", "\u00FC\u00F1\u00EE\u00E7\u00F8\u00F0\u00E9.com/\u00E4")
        check("example.org/\u00A1", "|example.org/|\u00A1")
        check("example.org/\u00A2", "|example.org/|\u00A2")
        check("example.org/\uD83D\uDE00", "|example.org/|\uD83D\uDE00")
        check("example.org/\u00A2/", "|example.org/|\u00A2/")
        check("xn--c1h.example.com/", "|xn--c1h.example.com/|")
    }

    @Test
    fun avoidMultipleMatchesWithoutProtocol() {
        val links = Linkify.findUrls("http://example.com", mustHaveScheme = false)
        assertEquals(1, links.size)
        assertEquals("http://example.com", "http://example.com".substring(links[0].start, links[0].end))
    }

    @Test
    fun internationalNotAllowedByDomainScanner() {
        val text = "\u00A1\u00A2example.com"
        val m = Linkify.findUrls(text, mustHaveScheme = false, iri = false).single()
        assertEquals("example.com", text.substring(m.start, m.end))
    }

    @Test
    fun internationalAllowedByDomainScanner() {
        val text = "\u00A1\u00A2example.com"
        val m = Linkify.findUrls(text, mustHaveScheme = false, iri = true).single()
        assertEquals(text, text.substring(m.start, m.end))
    }

    @Test
    fun noLinks() {
        notLinked("")
        notLinked("foo")
        notLinked(":")
        notLinked("://")
        notLinked(":::")
    }

    @Test
    fun schemes() {
        notLinked("://foo")
        notLinked("1://foo")
        notLinked("123://foo")
        notLinked("+://foo")
        notLinked("-://foo")
        notLinked(".://foo")
        notLinked("1abc://foo")
        linked("a://foo", "|a://foo|")
        linked("a123://foo", "|a123://foo|")
        linked("a123b://foo", "|a123b://foo|")
        linked("a+b://foo", "|a+b://foo|")
        linked("a-b://foo", "|a-b://foo|")
        linked("a.b://foo", "|a.b://foo|")
        linked("ABC://foo", "|ABC://foo|")
        linked(".http://example.org/", ".|http://example.org/|")
        linked("1.http://example.org/", "1.|http://example.org/|")
    }

    @Test
    fun authority() {
        notLinked("ab://")
        notLinked("file://")
        notLinked("file:// ")
        notLinked("\"file://\"")
        notLinked("\"file://...\", ")
        linked("file://somefile", "|file://somefile|")
        linked("file://../relative", "|file://../relative|")
        linked("http://a.", "|http://a|.")
    }

    @Test
    fun localLinks() {
        linked("http://127.0.0.1", "|http://127.0.0.1|")
        linked("http://127.0.0.1/", "|http://127.0.0.1/|")
    }

    @Test
    fun singleLinks() {
        linked("ab://c", "|ab://c|")
        linked("http://example.org/", "|http://example.org/|")
        linked("http://example.org/123", "|http://example.org/123|")
        linked("http://example.org/?foo=test&bar=123", "|http://example.org/?foo=test&bar=123|")
        linked("http://example.org/?foo=%20", "|http://example.org/?foo=%20|")
        linked("http://example.org/%3C", "|http://example.org/%3C|")
    }

    @Test
    fun singleLinksWithoutProtocol() {
        linkedNoScheme("example.org/", "|example.org/|")
        linkedNoScheme("example.org/123", "|example.org/123|")
        linkedNoScheme("example.org/?foo=test&bar=123", "|example.org/?foo=test&bar=123|")
        linkedNoScheme("example.org/?foo=%20", "|example.org/?foo=%20|")
        linkedNoScheme("example.org/%3C", "|example.org/%3C|")
    }

    @Test
    fun spaceCharactersStopUrl() {
        linked("foo http://example.org/", "foo |http://example.org/|")
        linked("http://example.org/ bar", "|http://example.org/| bar")
        linked("http://example.org/\tbar", "|http://example.org/|\tbar")
        linked("http://example.org/\nbar", "|http://example.org/|\nbar")
        linked("http://example.org/\u000Bbar", "|http://example.org/|\u000Bbar")
        linked("http://example.org/\u000Cbar", "|http://example.org/|\u000Cbar")
        linked("http://example.org/\rbar", "|http://example.org/|\rbar")
    }

    @Test
    fun spaceCharactersStopUrlWithoutProtocol() {
        linkedNoScheme("foo example.org/", "foo |example.org/|")
        linkedNoScheme("example.org/ bar", "|example.org/| bar")
        linkedNoScheme("example.org/\tbar", "|example.org/|\tbar")
        linkedNoScheme("example.org/\nbar", "|example.org/|\nbar")
        linkedNoScheme("example.org/\u000Bbar", "|example.org/|\u000Bbar")
        linkedNoScheme("example.org/\u000Cbar", "|example.org/|\u000Cbar")
        linkedNoScheme("example.org/\rbar", "|example.org/|\rbar")
    }

    @Test
    fun illegalCharactersStopUrl() {
        linked("http://example.org/<", "|http://example.org/|<")
        linked("http://example.org/>", "|http://example.org/|>")
        linked("http://example.org/<>", "|http://example.org/|<>")
        linked("http://example.org/\u0000", "|http://example.org/|\u0000")
        linked("http://example.org/\u000E", "|http://example.org/|\u000E")
        linked("http://example.org/\u007F", "|http://example.org/|\u007F")
        linked("http://example.org/\u009F", "|http://example.org/|\u009F")
        linked("http://example.org/foo|bar", "|http://example.org/foo||bar")
    }

    @Test
    fun illegalCharactersStopUrlWithoutProtocol() {
        linkedNoScheme("example.org/<", "|example.org/|<")
        linkedNoScheme("example.org/>", "|example.org/|>")
        linkedNoScheme("example.org/<>", "|example.org/|<>")
        linkedNoScheme("example.org/\u0000", "|example.org/|\u0000")
        linkedNoScheme("example.org/\u000E", "|example.org/|\u000E")
        linkedNoScheme("example.org/\u007F", "|example.org/|\u007F")
        linkedNoScheme("example.org/\u009F", "|example.org/|\u009F")
    }

    @Test
    fun delimiterAtEnd() {
        linked("http://example.org/.", "|http://example.org/|.")
        linked("http://example.org/..", "|http://example.org/|..")
        linked("http://example.org/,", "|http://example.org/|,")
        linked("http://example.org/:", "|http://example.org/|:")
        linked("http://example.org/?", "|http://example.org/|?")
        linked("http://example.org/!", "|http://example.org/|!")
        linked("http://example.org/;", "|http://example.org/|;")
    }

    @Test
    fun delimiterAtEndNoProtocol() {
        linkedNoScheme("example.org/.", "|example.org/|.")
        linkedNoScheme("example.org/..", "|example.org/|..")
        linkedNoScheme("example.org/,", "|example.org/|,")
        linkedNoScheme("example.org/:", "|example.org/|:")
        linkedNoScheme("example.org/?", "|example.org/|?")
        linkedNoScheme("example.org/!", "|example.org/|!")
        linkedNoScheme("example.org/;", "|example.org/|;")
    }

    @Test
    fun matchingPunctuation() {
        linked("http://example.org/a(b)", "|http://example.org/a(b)|")
        linked("http://example.org/a[b]", "|http://example.org/a[b]|")
        linked("http://example.org/a{b}", "|http://example.org/a{b}|")
        linked("http://example.org/a'b'", "|http://example.org/a'b'|")
        linked("(http://example.org/)", "(|http://example.org/|)")
        linked("[http://example.org/]", "[|http://example.org/|]")
        linked("{http://example.org/}", "{|http://example.org/|}")
        linked("\"http://example.org/\"", "\"|http://example.org/|\"")
        linked("'http://example.org/'", "'|http://example.org/|'")
    }

    @Test
    fun matchingPunctuationWithoutProtocol() {
        linkedNoScheme("example.org/a(b)", "|example.org/a(b)|")
        linkedNoScheme("example.org/a[b]", "|example.org/a[b]|")
        linkedNoScheme("example.org/a{b}", "|example.org/a{b}|")
        linkedNoScheme("example.org/a'b'", "|example.org/a'b'|")
        linkedNoScheme("(example.org/)", "(|example.org/|)")
        linkedNoScheme("[example.org/]", "[|example.org/|]")
        linkedNoScheme("{example.org/}", "{|example.org/|}")
        linkedNoScheme("\"example.org/\"", "\"|example.org/|\"")
        linkedNoScheme("'example.org/'", "'|example.org/|'")
    }

    @Test
    fun matchingPunctuationTricky() {
        linked("((http://example.org/))", "((|http://example.org/|))")
        linked("((http://example.org/a(b)))", "((|http://example.org/a(b)|))")
        linked("[(http://example.org/)]", "[(|http://example.org/|)]")
        linked("(http://example.org/).", "(|http://example.org/|).")
        linked("(http://example.org/.)", "(|http://example.org/|.)")
        linked("http://example.org/>", "|http://example.org/|>")
        linked("http://example.org/(", "|http://example.org/|(")
        linked("http://example.org/(.", "|http://example.org/|(.")
        linked("http://example.org/]()", "|http://example.org/|]()")
    }

    @Test
    fun matchingPunctuationTrickyWithoutProtocol() {
        linkedNoScheme("((example.org/))", "((|example.org/|))")
        linkedNoScheme("((example.org/a(b)))", "((|example.org/a(b)|))")
        linkedNoScheme("[(example.org/)]", "[(|example.org/|)]")
        linkedNoScheme("(example.org/).", "(|example.org/|).")
        linkedNoScheme("(example.org/.)", "(|example.org/|.)")
        linkedNoScheme("example.org/>", "|example.org/|>")
        linkedNoScheme("example.org/(", "|example.org/|(")
        linkedNoScheme("example.org/(.", "|example.org/|(.")
        linkedNoScheme("example.org/]()", "|example.org/|]()")
    }

    @Test
    fun singleQuote() {
        linked("'https://example.org'", "'|https://example.org|'")
        linked("\"https://example.org\"", "\"|https://example.org|\"")
        linked("''https://example.org''", "''|https://example.org|''")
        linked("'https://example.org''", "'|https://example.org|''")
        linked("'https://example.org", "'|https://example.org|")
        linked("http://example.org/'_(foo)", "|http://example.org/'_(foo)|")
        linked("http://example.org/'_(foo)'", "|http://example.org/'_(foo)'|")
        linked("http://example.org/''", "|http://example.org/''|")
        linked("http://example.org/'''", "|http://example.org/''|'")
        linked("http://example.org/'.", "|http://example.org/|'.")
        linked("http://example.org/'a", "|http://example.org/'a|")
        linked("http://example.org/it's", "|http://example.org/it's|")
    }

    @Test
    fun singleQuoteWithoutProtocol() {
        linkedNoScheme("example.org/'_(foo)", "|example.org/'_(foo)|")
        linkedNoScheme("example.org/'_(foo)'", "|example.org/'_(foo)'|")
        linkedNoScheme("example.org/''", "|example.org/''|")
        linkedNoScheme("example.org/'''", "|example.org/''|'")
        linkedNoScheme("example.org/'.", "|example.org/|'.")
        linkedNoScheme("example.org/'a", "|example.org/'a|")
        linkedNoScheme("example.org/it's", "|example.org/it's|")
    }

    @Test
    fun doubleQuote() {
        linked("http://example.org/\"a", "|http://example.org/|\"a")
        linked("http://example.org/\"a\"", "|http://example.org/|\"a\"")
    }

    @Test
    fun graveQuote() {
        linked("http://example.org/`a", "|http://example.org/|`a")
        linked("http://example.org/`a`", "|http://example.org/|`a`")
    }

    @Test
    fun asterisk() {
        linked("https://example.org*", "|https://example.org|*")
        linked("https://example.org/*", "|https://example.org/|*")
        linked("https://example.org/**", "|https://example.org/|**")
        linked("https://example.org/*/a", "|https://example.org/*/a|")
    }

    @Test
    fun graveQuoteWithoutProtocol() {
        linkedNoScheme("example.org/`a", "|example.org/|`a")
        linkedNoScheme("example.org/`a`", "|example.org/|`a`")
    }

    @Test
    fun html() {
        linked("http://example.org\">", "|http://example.org|\">")
        linked("http://example.org'>", "|http://example.org|'>")
        linked("http://example.org\"/>", "|http://example.org|\"/>")
        linked("http://example.org'/>", "|http://example.org|'/>")
        linked("http://example.org<p>", "|http://example.org|<p>")
        linked("http://example.org</p>", "|http://example.org|</p>")
    }

    @Test
    fun htmlNoProtocol() {
        linkedNoScheme("example.org\">", "|example.org|\">")
        linkedNoScheme("example.org'>", "|example.org|'>")
        linkedNoScheme("example.org\"/>", "|example.org|\"/>")
        linkedNoScheme("example.org'/>", "|example.org|'/>")
        linkedNoScheme("example.org<p>", "|example.org|<p>")
        linkedNoScheme("example.org</p>", "|example.org|</p>")
    }

    @Test
    fun css() {
        linked("http://example.org\");", "|http://example.org|\");")
        linked("http://example.org');", "|http://example.org|');")
    }

    @Test
    fun images() {
        linked("""<img src="http://example.org/test.svg">""", """<img src="|http://example.org/test.svg|">""")
    }

    @Test
    fun complexHtml() {
        linked("""<div><a href="http://example.org"></a></div>""", """<div><a href="|http://example.org|"></a></div>""")
        linked("""<div><a href="http://example.org"
        ></a></div>""", """<div><a href="|http://example.org|"
        ></a></div>""")
        linked("""<div>
       <img
         src="http://example.org/test3.jpg" />
     </div>""", """<div>
       <img
         src="|http://example.org/test3.jpg|" />
     </div>""")
    }

    @Test
    fun cssWithoutProtocol() {
        linkedNoScheme("example.org\");", "|example.org|\");")
        linkedNoScheme("example.org');", "|example.org|');")
    }

    @Test
    fun slash() {
        linked("http://example.org/", "|http://example.org/|")
        linked("http://example.org/a/", "|http://example.org/a/|")
        linked("http://example.org//", "|http://example.org//|")
    }

    @Test
    fun slashWithoutProtocol() {
        linkedNoScheme("example.org/", "|example.org/|")
        linkedNoScheme("example.org/a/", "|example.org/a/|")
        linkedNoScheme("example.org//", "|example.org//|")
    }

    @Test
    fun multiple() {
        linked("http://one.org/ http://two.org/", "|http://one.org/| |http://two.org/|")
        linked("http://one.org/ : http://two.org/", "|http://one.org/| : |http://two.org/|")
        linked("(http://one.org/)(http://two.org/)", "(|http://one.org/|)(|http://two.org/|)")
    }

    @Test
    fun multipleWithoutProtocol() {
        linkedNoScheme("one.org/ two.org/", "|one.org/| |two.org/|")
        linkedNoScheme("one.org/ : two.org/", "|one.org/| : |two.org/|")
        linkedNoScheme("(one.org/)(two.org/)", "(|one.org/|)(|two.org/|)")
    }

    @Test
    fun multipleMixedProtocol() {
        linkedNoScheme("http://one.org/ two.org/", "|http://one.org/| |two.org/|")
        linkedNoScheme("one.org/ : http://two.org/", "|one.org/| : |http://two.org/|")
        linkedNoScheme("(http://one.org/)(two.org/)", "(|http://one.org/|)(|two.org/|)")
    }

    @Test
    fun international() {
        linked("http://üñîçøðé.com", "|http://üñîçøðé.com|")
        linked("http://üñîçøðé.com/ä", "|http://üñîçøðé.com/ä|")
        linked("http://example.org/\u00A1", "|http://example.org/\u00A1|")
        linked("http://example.org/\u00A2", "|http://example.org/\u00A2|")
        linked("http://example.org/\uD83D\uDE00", "|http://example.org/\uD83D\uDE00|")
        linked("http://example.org/\u00A2/", "|http://example.org/\u00A2/|")
        linked("http://xn--c1h.example.com/", "|http://xn--c1h.example.com/|")
    }

    @Test
    fun internationalWithoutProtocol() {
        linkedNoScheme("üñîçøðé.com", "|üñîçøðé.com|")
        linkedNoScheme("üñîçøðé.com/ä", "|üñîçøðé.com/ä|")
        linkedNoScheme("example.org/\u00A1", "|example.org/\u00A1|")
        linkedNoScheme("example.org/\u00A2", "|example.org/\u00A2|")
        linkedNoScheme("example.org/\uD83D\uDE00", "|example.org/\uD83D\uDE00|")
        linkedNoScheme("example.org/\u00A2/", "|example.org/\u00A2/|")
        linkedNoScheme("xn--c1h.example.com/", "|xn--c1h.example.com/|")
    }

    @Test
    fun domainTldWithoutProtocolMustBeLong() {
        linkedNoScheme("example.", "example.")
        linkedNoScheme("example./", "example./")
        linkedNoScheme("foo.com.", "|foo.com|.")
        linkedNoScheme("example.c", "example.c")
        linkedNoScheme("example.co", "|example.co|")
        linkedNoScheme("example.com", "|example.com|")
        linkedNoScheme("e.com", "|e.com|")
        linkedNoScheme("exampl.e.c", "exampl.e.c")
        linkedNoScheme("exampl.e.co", "|exampl.e.co|")
        linkedNoScheme("e.xample.c", "e.xample.c")
        linkedNoScheme("e.xample.co", "|e.xample.co|")
        linkedNoScheme("v1.1.1", "v1.1.1")
    }

    @Test
    fun skipEmailsWithoutProtocol() {
        notLinkedNoScheme("foo.bar@example.org")
        notLinkedNoScheme("example.com@example.com")
    }

    @Test
    fun uriWithEmptyPathAndWithQuery() {
        linked("upi://pay?pa=XXXXXXX&pn=XXXXX", "|upi://pay?pa=XXXXXXX&pn=XXXXX|")
        linked("https://example.org?pa=XXXXXXX&pn=XXXXX", "|https://example.org?pa=XXXXXXX&pn=XXXXX|")
    }

    @Test
    fun fuzz() {
        notLinked("ab:/ϸ")
    }

    @Test
    fun domains_domainValid() {
        linkedNoScheme("9292.nl", "|9292.nl|")
        linkedNoScheme("a12.b-c.com", "|a12.b-c.com|")
    }

    @Test
    fun domains_domainInvalidTld() {
        notLinkedNoScheme("v1.2.3")
        notLinkedNoScheme("https://12-7.0.0.1/")
    }

    @Test
    fun domains_domainWithUserinfo() {
        linkedNoScheme("https://user:pass@example.com/", "|https://user:pass@example.com/|")
        linkedNoScheme("https://user:-.!\$@example.com/", "|https://user:-.!\$@example.com/|")
        linkedNoScheme("https://user:!\$&'()*+,;=@example.com/", "|https://user:!\$&'()*+,;=@example.com/|")
        notLinkedNoScheme("https://user:pass@ex@mple.com/")
    }

    @Test
    fun domains_domainWithPort() {
        linkedNoScheme("https://localhost:8080!", "|https://localhost:8080|!")
        linkedNoScheme("https://localhost:8080/", "|https://localhost:8080/|")
    }

    @Test
    fun domains_domainWithUserinfoAndPort() {
        linkedNoScheme("https://user:pass@example.com:8080/hi", "|https://user:pass@example.com:8080/hi|")
    }

    @Test
    fun domains_domainIpv4() {
        linkedNoScheme("https://127.0.0.1/", "|https://127.0.0.1/|")
        linkedNoScheme("1.0.0.0", "|1.0.0.0|")
        linkedNoScheme("1.0.0.0/foo/bar", "|1.0.0.0/foo/bar|")
        notLinkedNoScheme("1.0 ")
        notLinkedNoScheme("1.0.0")
        notLinkedNoScheme("1.0.0.0.0")
        notLinkedNoScheme("1.0.0.")
    }

    @Test
    fun domains_domainTrailingDot() {
        linkedNoScheme("https://example.com.:8080/test", "|https://example.com.:8080/test|")
    }

    @Test
    fun domains_domainDelimited() {
        linkedNoScheme("https://example.org'", "|https://example.org|'")
        linkedNoScheme("https://example.org'a@example.com", "|https://example.org'a@example.com|")
    }

    @Test
    fun domains_domainDelimitedMultiple() {
        linkedNoScheme("https://a.com'https://b.com", "https://a.com'|https://b.com|")
    }

    @Test
    fun domains_domainDots() {
        linkedNoScheme("https://example.com...", "|https://example.com|...")
    }

    @Test
    fun domains_domainLabelsCantBeEmpty() {
        notLinkedNoScheme("www.example..com")
        notLinkedNoScheme("https://.www.example.com")
    }

    @Test
    fun domains_domainLabelsCantStartWithHyphen() {
        notLinkedNoScheme("-a.com")
        notLinkedNoScheme("https://a.-b.com")
    }

    @Test
    fun domains_domainLabelsCantEndWithHyphen() {
        notLinkedNoScheme("a-.com")
        notLinkedNoScheme("a.b-.com")
        notLinkedNoScheme("https://a.b-.com")
        linkedNoScheme("https://example.com-/", "|https://example.com|-/")
        linkedNoScheme("https://example.org-", "|https://example.org|-")
    }

    @Test
    fun domains_domainCantContainAt() {
        notLinkedNoScheme("example.com@about")
        linkedNoScheme("example.com/@about", "|example.com/@about|")
        linkedNoScheme("https://example.com/@about", "|https://example.com/@about|")
    }

    @Test
    fun domains_domainCantEndNumeric() {
        notLinkedNoScheme("info@v1.1.1")
    }

    @Test
    fun domains_noAuthorityPart() {
        linkedNoScheme("file:///", "|file:///|")
        linkedNoScheme("file:///home/foo", "|file:///home/foo|")
        linkedNoScheme("file://localhost/home/foo", "|file://localhost/home/foo|")
    }

    @Test
    fun domains_authorityThatsNotDomain() {
        linkedNoScheme("facetime://+19995551234", "|facetime://+19995551234|")
    }

    @Test
    fun domains_authorityWithoutSlashShouldStopAtDelimiters() {
        linkedNoScheme("test://123'456!!!", "|test://123'456|!!!")
        linkedNoScheme("test://123'456...", "|test://123'456|...")
        linkedNoScheme("test://123'456!!!/", "|test://123'456!!!/|")
        linkedNoScheme("test://123'456.../", "|test://123'456.../|")
    }

    @Test
    fun domains_withoutSchemeShouldStop() {
        notLinkedNoScheme("1abc://example.com")
    }
}
