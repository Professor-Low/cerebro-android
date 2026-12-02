package life.cerebro.android.core

import life.cerebro.android.core.SessionBootstrap.Outcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionBootstrapTest {
    private val server = "http://100.64.0.1:59000"

    private fun classify(status: Int, headers: Map<String, List<String>>, body: String = ""): Outcome =
        SessionBootstrap.classify(status, { name ->
            headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value.orEmpty()
        }, body, server)

    @Test fun redirectWithCookieIsCookiePath() {
        val o = classify(302, mapOf("Location" to listOf("/"), "Set-Cookie" to listOf("cerebro_session=abc; Path=/; HttpOnly; SameSite=Lax")))
        o as Outcome.Cookies
        assertEquals(listOf("cerebro_session"), o.setCookies.map(SessionBootstrap::cookieName))
        assertEquals("abc", SessionBootstrap.cookieValue(o.setCookies.first()))
        assertEquals("http://100.64.0.1:59000/", o.landing)
    }

    @Test fun everySetCookieIsKept() {
        val o = classify(302, mapOf("set-cookie" to listOf("a=1; Path=/", "b=2; Path=/")), "") as Outcome.Cookies
        assertEquals(listOf("a", "b"), o.setCookies.map(SessionBootstrap::cookieName))
    }

    @Test fun redirectKeepsSameOriginPathAndRefusesOtherOrigins() {
        assertEquals("http://100.64.0.1:59000/chat?x=1", (classify(303, mapOf("Location" to listOf("/chat?x=1"))) as Outcome.Cookies).landing)
        assertEquals("http://100.64.0.1:59000/", (classify(302, mapOf("Location" to listOf("https://evil.example/"))) as Outcome.Cookies).landing)
        assertEquals("http://100.64.0.1:59000/", (classify(302, mapOf("Location" to listOf("//evil.example/x"))) as Outcome.Cookies).landing)
        assertEquals("http://100.64.0.1:59000/", (classify(302, emptyMap()) as Outcome.Cookies).landing)
    }

    @Test fun htmlIsLocalStoragePath() {
        val html = "<script>localStorage.setItem('cerebro_token','x');location.replace('/')</script>"
        val o = classify(200, mapOf("Content-Type" to listOf("text/html; charset=utf-8")), html) as Outcome.Html
        assertEquals(html, o.html)
        assertEquals("http://100.64.0.1:59000", o.baseUrl)
    }

    @Test fun otherOutcomes() {
        assertEquals(Outcome.Unauthorized, classify(401, emptyMap()))
        assertEquals(Outcome.Unauthorized, classify(403, emptyMap()))
        assertEquals(Outcome.Failed(404), classify(404, emptyMap()))
        assertEquals(Outcome.Failed(200), classify(200, mapOf("Content-Type" to listOf("application/json")), "{}"))
    }

    @Test fun sameOrigin() {
        assertTrue(SessionBootstrap.sameOrigin("http://100.64.0.1:59000/x", server))
        assertFalse(SessionBootstrap.sameOrigin("http://100.64.0.1:59001/", server))
        assertFalse(SessionBootstrap.sameOrigin("https://100.64.0.1:59000/", server))
        assertTrue(SessionBootstrap.sameOrigin("https://a.ts.net/", "https://A.ts.net:443"))
        assertFalse(SessionBootstrap.sameOrigin("javascript:alert(1)", server))
    }

    @Test fun originDropsPathAndKeepsPort() {
        assertEquals("https://box.tail0000.ts.net", SessionBootstrap.originUrl("https://Box.tail0000.ts.net/base/"))
        assertEquals("http://100.64.0.1:59000", SessionBootstrap.originUrl("http://100.64.0.1:59000/x?y#z"))
    }
}
