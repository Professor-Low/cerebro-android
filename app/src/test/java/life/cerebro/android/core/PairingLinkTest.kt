package life.cerebro.android.core

import life.cerebro.android.core.PairingLink.ParseError
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.net.URLEncoder

/** Every case of the iOS app's PairingLinkTests.swift, ported 1:1 (LAN examples use 10/8 and 172.16/12). */
class PairingLinkTest {
    private fun assertParseError(text: String, expected: ParseError) {
        try {
            PairingLink.parse(text)
            fail("expected $expected for $text")
        } catch (e: ParseError) {
            assertEquals(text, expected, e)
        }
    }

    private fun assertManualError(server: String, code: String, expected: ParseError) {
        try {
            PairingLink.manual(server, code)
            fail("expected $expected for $server / $code")
        } catch (e: ParseError) {
            assertEquals(expected, e)
        }
    }

    @Test fun parsesContractExample() {
        val link = PairingLink.parse("cerebro://pair?v=1&u=http%3A%2F%2F100.101.102.103%3A59000&t=abc_DEF-123&n=Alex%27s%20Desktop")
        assertEquals(1, link.version)
        assertEquals("http://100.101.102.103:59000", link.serverUrl)
        assertEquals("abc_DEF-123", link.token)
        assertEquals("Alex's Desktop", link.serverName)
        assertEquals("Alex's Desktop", link.displayName)
    }

    @Test fun acceptsFormEncodingAndSurroundingWhitespace() {
        val link = PairingLink.parse("  CEREBRO://PAIR?u=https%3A%2F%2Fbox.tail1234.ts.net%2F&t=tok&n=Home+Box&v=1\n")
        assertEquals("https://box.tail1234.ts.net", link.serverUrl)
        assertEquals("Home Box", link.serverName)
    }

    @Test fun missingVersionDefaultsToOne() {
        assertEquals(1, PairingLink.parse("cerebro://pair?u=http%3A%2F%2F100.64.0.1%3A59000&t=x").version)
    }

    @Test fun missingNameFallsBackToHost() {
        val link = PairingLink.parse("cerebro://pair?v=1&u=http%3A%2F%2F100.64.0.1%3A59000&t=x")
        assertNull(link.serverName)
        assertEquals("100.64.0.1", link.displayName)
    }

    @Test fun rejections() {
        listOf(
            "https://example.com/pair?t=x" to ParseError.NotCerebroLink,
            "cerebro://other?u=http%3A%2F%2Fa&t=x" to ParseError.NotCerebroLink,
            "not a url at all" to ParseError.NotCerebroLink,
            "cerebro://pair?v=3&u=http%3A%2F%2F100.64.0.1&t=x" to ParseError.UnsupportedVersion(3),
            "cerebro://pair?v=1&t=x" to ParseError.MissingServerUrl,
            "cerebro://pair?v=1&u=ftp%3A%2F%2Fhost&t=x" to ParseError.InvalidServerUrl,
            "cerebro://pair?v=1&u=javascript%3Aalert(1)&t=x" to ParseError.InvalidServerUrl,
            "cerebro://pair?v=1&u=http%3A%2F%2F100.64.0.1" to ParseError.MissingToken,
            "cerebro://pair?v=1&u=http%3A%2F%2F100.64.0.1&t=" to ParseError.MissingToken,
        ).forEach { (text, expected) -> assertParseError(text, expected) }
    }

    @Test fun manualWithPastedLinkIgnoresTypedServer() {
        val link = PairingLink.manual("wrong.example", "cerebro://pair?v=1&u=http%3A%2F%2F100.64.0.9%3A59000&t=tok")
        assertEquals("http://100.64.0.9:59000", link.serverUrl)
        assertEquals("tok", link.token)
    }

    @Test fun manualWithPastedWebLinkIgnoresTypedServer() {
        val link = PairingLink.manual("wrong.example", "  https://www.cerebro.life/pair#v=2&u=http%3A%2F%2F100.64.0.10%3A59000&t=tok_2\n")
        assertEquals(2, link.version)
        assertEquals("http://100.64.0.10:59000", link.serverUrl)
        assertEquals("tok_2", link.token)
        // A pasted web link is held to the v2 rules, not treated as a bare code for the typed server.
        assertManualError("100.64.0.10", "https://cerebro.life/pair#v=2&u=http%3A%2F%2F10.1.2.5%3A59000&t=tok", ParseError.InvalidServerUrl)
    }

    @Test fun manualWithBareToken() {
        val ip = PairingLink.manual("100.70.1.2", " tok ")
        assertEquals("http://100.70.1.2:59000", ip.serverUrl)
        assertEquals("tok", ip.token)
        assertEquals("http://100.70.1.2:8080", PairingLink.manual("100.70.1.2:8080", "tok").serverUrl)
        assertEquals("https://box.tail1234.ts.net", PairingLink.manual("Box.tail1234.ts.net/", "tok").serverUrl)
        assertEquals("http://localhost:59000", PairingLink.manual("http://localhost:59000", "tok").serverUrl)
    }

    @Test fun manualRejections() {
        assertManualError("", "tok", ParseError.MissingServerUrl)
        assertManualError("100.64.0.1", "  ", ParseError.MissingToken)
    }

    @Test fun tailnetRange() {
        assertTrue(PairingLink.isTailnetIp("100.64.0.1"))
        assertTrue(PairingLink.isTailnetIp("100.127.255.254"))
        assertFalse(PairingLink.isTailnetIp("100.128.0.1"))
        assertFalse(PairingLink.isTailnetIp("100.63.255.255"))
        assertFalse(PairingLink.isTailnetIp("172.16.0.70"))
        assertFalse(PairingLink.isTailnetIp("box.ts.net"))
        assertFalse(PairingLink.isTailnetIp("100.64.0"))
        assertFalse(PairingLink.isTailnetIp("100.64.0.256"))
    }

    /** The confirm sheet's "Tailscale looks off" note is skipped only for these. */
    @Test fun publicHttps() {
        assertTrue(PairingLink.isPublicHttps("https://demo.cerebro.life"))
        assertTrue(PairingLink.isPublicHttps("https://cerebro.example.com:8443/base"))
        listOf(
            "http://demo.cerebro.life", "https://my-laptop.tail0000.ts.net", "https://100.64.0.1:59000", "https://172.16.0.70",
            "https://[fd7a:115c:a1e0::1]", "https://localhost:59000", "https://desk", "https://desk.local", "https://nas.lan",
            "https://box.home.arpa",
        ).forEach { assertFalse(it, PairingLink.isPublicHttps(it)) }
    }

    // ---- v2 (CONTRACT-v2 §1, §4)

    private val tailnetName = "https%3A%2F%2Fmy-laptop.tail0000.ts.net"
    private val token = "Zm9vYmFyYmF6cXV4cXV1eGNvcmdlZ3JhdWx0Z2FycGx5"   // 43 chars, base64url

    @Test fun parsesV2WebLinkOnWww() {
        val link = PairingLink.parse("https://www.cerebro.life/pair#v=2&u=$tailnetName&t=$token&n=My%20Laptop&p=google")
        assertEquals(2, link.version)
        assertEquals("https://my-laptop.tail0000.ts.net", link.serverUrl)
        assertEquals(token, link.token)
        assertEquals("My Laptop", link.serverName)
        assertEquals("google", link.provider)
    }

    @Test fun parsesV2WebLinkOnApexWithFormEncodingAndTailnetIp() {
        val link = PairingLink.parse("https://cerebro.life/pair/#v=2&u=http%3A%2F%2F100.64.0.10%3A59000%2F&t=$token&n=Home+Box%21")
        assertEquals("http://100.64.0.10:59000", link.serverUrl)
        assertEquals("Home Box!", link.serverName)
        assertNull(link.provider)
        assertEquals("Home Box!", link.displayName)
    }

    @Test fun v2HostIsCaseInsensitiveAndSchemeTooButPathIsExact() {
        val link = PairingLink.parse("HTTPS://WWW.Cerebro.Life/pair#v=2&u=HTTPS%3A%2F%2FMy-Laptop.Tail0000.TS.NET%3A8443&t=$token")
        assertEquals("https://my-laptop.tail0000.ts.net:8443", link.serverUrl)
        assertParseError("https://www.cerebro.life/PAIR#v=2&u=$tailnetName&t=$token", ParseError.NotCerebroLink)
    }

    @Test fun parsesV2CustomScheme() {
        val link = PairingLink.parse("cerebro://pair?v=2&u=$tailnetName&t=$token&n=Desk&p=passkey")
        assertEquals(2, link.version)
        assertEquals("https://my-laptop.tail0000.ts.net", link.serverUrl)
        assertEquals("Desk", link.serverName)
        assertEquals("passkey", link.provider)
    }

    @Test fun v2WebLinkWithoutVersionIsV2AndQueryIsIgnored() {
        val link = PairingLink.parse("https://www.cerebro.life/pair?u=http%3A%2F%2F10.1.2.5&t=evil#u=$tailnetName&t=$token")
        assertEquals(2, link.version)
        assertEquals("https://my-laptop.tail0000.ts.net", link.serverUrl)
        assertEquals(token, link.token)
    }

    @Test fun v2OptionalFieldsAreSanitised() {
        val long = "a".repeat(200)
        val link = PairingLink.parse("https://www.cerebro.life/pair#v=2&u=$tailnetName&t=$token&n=$long&p=me%40example.com")
        assertEquals(PairingLink.MAX_NAME_LENGTH, link.serverName?.length)
        assertNull("unknown providers (never an email) are dropped", link.provider)

        val blank = PairingLink.parse("https://www.cerebro.life/pair#v=2&u=$tailnetName&t=$token&n=%20%20&p=GitHub")
        assertNull(blank.serverName)
        assertEquals("my-laptop.tail0000.ts.net", blank.displayName)
        assertEquals("github", blank.provider)
    }

    @Test fun v2DropsServerQueryAndFragment() {
        val link = PairingLink.parse("cerebro://pair?v=2&u=http%3A%2F%2F100.100.1.2%3A59000%2F%3Fx%3D1%23frag&t=$token")
        assertEquals("http://100.100.1.2:59000", link.serverUrl)
    }

    /** Like Swift's `addingPercentEncoding(withAllowedCharacters: .alphanumerics)`. */
    private fun encodeAllButAlphanumerics(s: String): String = buildString {
        for (b in s.toByteArray(Charsets.UTF_8)) {
            val c = b.toInt().toChar()
            if (b >= 0 && (c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9')) append(c) else append("%%%02X".format(b.toInt() and 0xFF))
        }
    }

    @Test fun v2RejectsHostileServers() {
        val servers = listOf(
            "javascript:alert(1)",
            "javascript://100.64.0.1/%0aalert(1)",
            "file:///etc/passwd",
            "data:text/html,<script>alert(1)</script>",
            "ftp://100.64.0.1",
            "ws://100.64.0.1:59000",
            "100.64.0.1:59000",                         // no scheme
            "http://10.1.2.5:59000",                    // LAN
            "http://10.0.0.2:59000",
            "http://127.0.0.1:59000",                   // loopback
            "http://localhost:59000",
            "https://example.com",                      // public
            "http://100.63.255.255",                    // just below 100.64/10
            "http://100.128.0.1",                       // just above
            "http://100.064.0.1",                       // leading zero (octal on some resolvers)
            "http://1684275201",                        // integer IPv4
            "http://100.64.1",
            "http://[fd7a:115c:a1e0::1]:59000",         // IPv6 is not part of v2
            "http://my-laptop.tail0000.ts.net",         // MagicDNS names need https
            "https://ts.net",                           // no label before .ts.net
            "https://.ts.net",
            "https://a..ts.net",
            "https://evilts.net",
            "https://ts.net.evil.com",
            "https://my-laptop.tail0000.ts.net.evil.com",
            "https://my-laptop.tail0000.ts.net.",
            "https://evil.com#.ts.net",
            "https://evil.com?.ts.net",
            "https://evil.com/.ts.net",
            "https://my-laptop.tail0000.ts.net@evil.com",
            "https://user:pass@my-laptop.tail0000.ts.net",
            "http://100.64.0.1@evil.com",
            "https://evil.com\\@my-laptop.tail0000.ts.net",
            "https://evil%2ecom.ts.net",
            "https://bad_label.ts.net",
            "https://-x.ts.net",
            "http://100.64.0.1:0",
            "http://100.64.0.1:99999",
        )
        for (server in servers) {
            val u = encodeAllButAlphanumerics(server)
            for (text in listOf("https://www.cerebro.life/pair#v=2&u=$u&t=$token", "cerebro://pair?v=2&u=$u&t=$token")) {
                assertParseError(text, ParseError.InvalidServerUrl)
            }
        }
    }

    @Test fun v2RejectsHostileLinks() {
        val good = "v=2&u=$tailnetName&t=$token"
        listOf(
            "http://www.cerebro.life/pair#$good" to ParseError.NotCerebroLink,             // not https
            "https://evil.com/pair#$good" to ParseError.NotCerebroLink,
            "https://cerebro.life.evil.com/pair#$good" to ParseError.NotCerebroLink,
            "https://evilcerebro.life/pair#$good" to ParseError.NotCerebroLink,
            "https://user@www.cerebro.life/pair#$good" to ParseError.NotCerebroLink,
            "https://www.cerebro.life:8443/pair#$good" to ParseError.NotCerebroLink,
            "https://www.cerebro.life/#$good" to ParseError.NotCerebroLink,
            "https://www.cerebro.life/pair/x#$good" to ParseError.NotCerebroLink,
            "https://www.cerebro.life/pairing#$good" to ParseError.NotCerebroLink,
            "javascript:alert(1)//https://www.cerebro.life/pair#$good" to ParseError.NotCerebroLink,
            "https://www.cerebro.life/pair#$good&u=http%3A%2F%2F100.64.0.9" to ParseError.NotCerebroLink,   // duplicate key
            "cerebro://pair?$good&t=other" to ParseError.NotCerebroLink,
            "https://www.cerebro.life/pair#v=3&u=$tailnetName&t=$token" to ParseError.UnsupportedVersion(3),
            "https://www.cerebro.life/pair#v=1&u=$tailnetName&t=$token" to ParseError.UnsupportedVersion(1),
            "https://www.cerebro.life/pair" to ParseError.MissingServerUrl,
            "https://www.cerebro.life/pair#v=2&t=$token" to ParseError.MissingServerUrl,
            "https://www.cerebro.life/pair#v=2&u=$tailnetName" to ParseError.MissingToken,
            "https://www.cerebro.life/pair#v=2&u=$tailnetName&t=" to ParseError.MissingToken,
            "https://www.cerebro.life/pair#v=2&u=$tailnetName&t=%3Cscript%3E" to ParseError.InvalidToken,
            "https://www.cerebro.life/pair#v=2&u=$tailnetName&t=a%20b" to ParseError.InvalidToken,
            "https://www.cerebro.life/pair#v=2&u=$tailnetName&t=${"a".repeat(300)}" to ParseError.InvalidToken,
        ).forEach { (text, expected) -> assertParseError(text, expected) }
    }

    @Test fun v1KeepsItsLooserServerRules() {
        // v1 links are parsed exactly as before v2 existed: a LAN host still parses (the confirm sheet warns).
        val lan = PairingLink.parse("cerebro://pair?v=1&u=http%3A%2F%2F10.1.2.5%3A59000&t=x")
        assertEquals("http://10.1.2.5:59000", lan.serverUrl)
        assertNull(lan.provider)
        val duplicate = PairingLink.parse("cerebro://pair?v=1&u=http%3A%2F%2F100.64.0.1&t=a&t=b")
        assertEquals("v1 keeps last-wins for repeated keys", "b", duplicate.token)
    }

    @Test fun pairingUrlRecognition() {
        assertTrue(PairingLink.isPairingUrl("cerebro://pair?v=1"))
        assertTrue(PairingLink.isPairingUrl("https://www.cerebro.life/pair#v=2"))
        assertTrue(PairingLink.isPairingUrl("https://cerebro.life/pair"))
        assertFalse(PairingLink.isPairingUrl("https://example.com/pair#v=2"))
        assertFalse(PairingLink.isPairingUrl("mailto:a@example.com"))
    }

    @Test fun tailnetNames() {
        assertTrue(PairingLink.isTailnetName("my-laptop.tail0000.ts.net"))
        assertTrue(PairingLink.isTailnetName("Box.TS.NET"))
        assertFalse(PairingLink.isTailnetName("ts.net"))
        assertFalse(PairingLink.isTailnetName(".ts.net"))
        assertFalse(PairingLink.isTailnetName("ts.net.evil.com"))
        assertFalse(PairingLink.isTailnetName("evilts.net"))
        assertFalse(PairingLink.isTailnetName("bad_label.ts.net"))
    }

    // ---- Android-only: the encoder used above must match Swift's, or the hostile-server cases test nothing.

    @Test fun hostileEncodingMatchesSwift() {
        assertEquals("http%3A%2F%2F100%2E64%2E0%2E1", encodeAllButAlphanumerics("http://100.64.0.1"))
        assertEquals(URLEncoder.encode("a b", "UTF-8"), "a+b")
        // Positive control: the same encoding of a good server parses, so the rejections above are about the server.
        for (good in listOf("https://my-laptop.tail0000.ts.net", "http://100.64.0.1:59000", "https://box.tail0000.ts.net:8443/")) {
            val u = encodeAllButAlphanumerics(good)
            assertEquals(2, PairingLink.parse("https://www.cerebro.life/pair#v=2&u=$u&t=$token").version)
            assertEquals(2, PairingLink.parse("cerebro://pair?v=2&u=$u&t=$token").version)
        }
    }
}
