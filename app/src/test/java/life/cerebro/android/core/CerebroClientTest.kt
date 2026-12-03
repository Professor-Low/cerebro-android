package life.cerebro.android.core

import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.util.concurrent.TimeUnit

/** CerebroClient against a scripted server: paths, headers, bodies and the error mapping. */
class CerebroClientTest {
    private lateinit var server: MockWebServer
    private lateinit var client: CerebroClient

    @Before fun setUp() {
        server = MockWebServer()
        server.start()
        client = CerebroClient(server.url("/").toString())   // trailing slash on purpose: endpoint() trims it
    }

    @After fun tearDown() {
        server.close()
    }

    private fun json(code: Int, body: String, vararg headers: Pair<String, String>) = MockResponse.Builder()
        .code(code).body(body).addHeader("Content-Type", "application/json")
        .apply { headers.forEach { (k, v) -> addHeader(k, v) } }
        .build()

    private fun empty(code: Int, vararg headers: Pair<String, String>) = MockResponse.Builder()
        .code(code).apply { headers.forEach { (k, v) -> addHeader(k, v) } }.build()

    private inline fun <reified E : Throwable> expect(block: () -> Unit): E {
        try {
            block()
        } catch (e: Throwable) {
            if (e is E) return e
            throw AssertionError("expected ${E::class.simpleName}, got $e", e)
        }
        fail("expected ${E::class.simpleName}")
        throw IllegalStateException()
    }

    @Test fun pairPostsTheContractBodyWithoutCredential() = runBlocking<Unit> {
        server.enqueue(json(200, """{"device_id":"dev_1","credential":"c","server_name":"Desk","server_url":"http://100.64.0.1:59000"}"""))
        val r = client.pair(PairRequest(pairingToken = "tok", deviceName = "Pixel", appVersion = "1.0.0"))
        assertEquals("dev_1", r.deviceId)
        val req = server.takeRequest()
        assertEquals("POST", req.method)
        assertEquals("/api/remote-access/pair", req.url.encodedPath)
        assertNull(req.headers["Authorization"])
        assertTrue(req.headers["Content-Type"]!!.startsWith("application/json"))
        val body = req.body!!.utf8()
        assertTrue(body, body.contains("\"pairing_token\":\"tok\"") && body.contains("\"platform\":\"android\""))
    }

    @Test fun whoamiSendsBearer() = runBlocking<Unit> {
        server.enqueue(json(200, """{"device_id":"dev_1","device_name":"Pixel","server_name":"Desk"}"""))
        assertEquals("Desk", client.whoami("cred").serverName)
        val req = server.takeRequest()
        assertEquals("GET", req.method)
        assertEquals("Bearer cred", req.headers["Authorization"])
        assertEquals("/api/remote-access/whoami", req.url.encodedPath)
    }

    @Test fun errorMapping() = runBlocking<Unit> {
        server.enqueue(json(401, """{"error":"invalid_credential"}"""))
        assertEquals(CerebroApiException.Unauthorized("invalid_credential"), expect<CerebroApiException.Unauthorized> { runBlocking { client.whoami("c") } })

        server.enqueue(json(403, """{"error":"approval_pending"}"""))
        expect<CerebroApiException.ApprovalPending> { runBlocking { client.whoami("c") } }

        server.enqueue(json(403, """{"error":"tailnet_only"}"""))
        assertEquals(CerebroApiException.Http(403, "tailnet_only"), expect<CerebroApiException.Http> { runBlocking { client.whoami("c") } })

        server.enqueue(json(429, """{"error":"rate_limited"}"""))
        assertEquals(429, expect<CerebroApiException.Http> { runBlocking { client.whoami("c") } }.status)

        server.enqueue(MockResponse.Builder().code(500).body("<html>oops</html>").build())
        assertEquals(CerebroApiException.Http(500, null), expect<CerebroApiException.Http> { runBlocking { client.whoami("c") } })

        server.enqueue(json(200, """{"nope":true}"""))
        expect<CerebroApiException.InvalidResponse> { runBlocking { client.whoami("c") } }
    }

    @Test fun devicesRevokeAndPushToken() = runBlocking<Unit> {
        server.enqueue(json(200, """{"devices":[{"device_id":"dev 1/x","device_name":"Pixel","platform":"android"}]}"""))
        server.enqueue(empty(204))
        server.enqueue(empty(204))
        val devices = client.devices("c")
        client.revoke(devices.first().deviceId, "c")
        client.registerPushToken("dev_1", "fcm:token", "c")

        assertEquals("/api/remote-access/devices", server.takeRequest().url.encodedPath)
        val revoke = server.takeRequest()
        assertEquals("DELETE", revoke.method)
        assertEquals("/api/remote-access/devices/dev%201%2Fx", revoke.url.encodedPath)
        val push = server.takeRequest()
        assertEquals("POST", push.method)
        assertEquals("/api/remote-access/devices/dev_1/push-token", push.url.encodedPath)
        assertEquals("""{"fcm_token":"fcm:token","platform":"android"}""", push.body!!.utf8())
    }

    @Test fun sessionBootstrapDoesNotFollowRedirects() = runBlocking<Unit> {
        server.enqueue(empty(302, "Location" to "/chat", "Set-Cookie" to "cerebro_session=s1; Path=/; HttpOnly"))
        val o = client.bootstrapSession("cred") as SessionBootstrap.Outcome.Cookies
        assertEquals(listOf("cerebro_session"), o.setCookies.map(SessionBootstrap::cookieName))
        assertTrue(o.landing.endsWith("/chat"))
        val req = server.takeRequest()
        assertEquals("/api/remote-access/session", req.url.encodedPath)
        assertEquals("/", req.url.queryParameter("return"))
        assertEquals("text/html", req.headers["Accept"])
        assertEquals(1, server.requestCount)   // the 302 was not followed
    }

    @Test fun sessionBootstrapHtml() = runBlocking<Unit> {
        server.enqueue(MockResponse.Builder().code(200).addHeader("Content-Type", "text/html").body("<script></script>").build())
        val o = client.bootstrapSession("cred") as SessionBootstrap.Outcome.Html
        assertEquals("<script></script>", o.html)
        assertEquals(SessionBootstrap.originUrl(server.url("/").toString()), o.baseUrl)
    }

    @Test fun unreachableServerIsANetworkFailure() = runBlocking<Unit> {
        val port = server.port
        server.close()
        val e = expect<CerebroApiException.NetworkFailure> { runBlocking { CerebroClient("http://127.0.0.1:$port").whoami("c") } }
        assertEquals(Unreachable.CANNOT_CONNECT, e.kind)
        assertTrue(Messages.isNoReply(e))
    }

    @Test fun messagesForPairingFailures() {
        assertEquals(Messages.NO_REPLY, Messages.pairing(CerebroApiException.NetworkFailure(Unreachable.TIMED_OUT), "h"))
        assertEquals(Messages.CODE_ALREADY_USED, Messages.pairing(CerebroApiException.Unauthorized(null), "h", afterNoReply = true))
        assertTrue(Messages.pairing(CerebroApiException.Unauthorized(null), "h").startsWith("This code has expired"))
        assertTrue(Messages.connect(CerebroApiException.Http(403, "tailnet_only"), "h").contains("tailnet"))
        assertEquals("That isn't a Cerebro pairing code.", Messages.parse(PairingLink.ParseError.NotCerebroLink))
        assertTrue(Messages.parse(PairingLink.ParseError.UnsupportedVersion(3)).contains("Update the app"))
    }

    @Test(timeout = 10_000) fun slowServerTimesOutInsteadOfHanging() = runBlocking<Unit> {
        server.enqueue(MockResponse.Builder().code(200).headersDelay(30, TimeUnit.SECONDS).build())
        val fast = CerebroClient(server.url("/").toString(), CerebroClient.sharedHttp.newBuilder().readTimeout(1, TimeUnit.SECONDS).build())
        assertEquals(Unreachable.TIMED_OUT, expect<CerebroApiException.NetworkFailure> { runBlocking { fast.whoami("c") } }.kind)
    }
}
