package life.cerebro.android.core

import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * The whole CONTRACT.md flow through the real CerebroClient against `tools/mock-server.py` (CI starts it in both
 * session modes) or a real Cerebro desktop backend. Runs only when `-PmockServer=<url to reach it>` is passed.
 * `-PdesktopToken=<session JWT>` replaces the mock's literal `desktop` bearer; a real desktop's QR names its tailnet
 * address, so the link is validated as-is and the calls go to the `mockServer` URL (loopback counts as tailnet there).
 */
class MockServerIntegrationTest {
    private val base = System.getProperty("mockServer").orEmpty().trimEnd('/')
    private val desktopToken = System.getProperty("desktopToken").orEmpty().ifEmpty { "desktop" }
    private val isMock = desktopToken == "desktop"
    private val http = OkHttpClient.Builder().followRedirects(false).build()

    private fun desktop(method: String, path: String): Pair<Int, String> {
        val body = if (method == "POST") ByteArray(0).toRequestBody("application/json".toMediaType()) else null
        val req = Request.Builder().url(base + path).method(method, body).header("Authorization", "Bearer $desktopToken").build()
        return http.newCall(req).execute().use { it.code to it.body.string() }
    }

    private fun newLink(): PairingLink {
        val (code, body) = desktop("POST", "/api/remote-access/init")
        assertEquals(200, code)
        val qr = Regex("\"qr\":\\s*\"([^\"]+)\"").find(body)!!.groupValues[1]
        return PairingLink.parse(qr)
    }

    @Test fun fullContractFlow() = runBlocking<Unit> {
        assumeTrue("set -PmockServer to run", base.isNotEmpty())
        val link = newLink()
        assertEquals(if (isMock) 1 else 2, link.version)
        val client = CerebroClient(if (isMock) link.serverUrl else base)

        val paired = client.pair(PairRequest(pairingToken = link.token, deviceName = "CI Pixel", appVersion = "1.0.0"))
        // Single use: the same token is refused the second time.
        try {
            client.pair(PairRequest(pairingToken = link.token, deviceName = "again", appVersion = "1.0.0"))
            throw AssertionError("token was reusable")
        } catch (e: CerebroApiException.Unauthorized) {
            assertTrue(e.error.orEmpty().isNotEmpty())
        }

        // --approval manual|N keeps the device pending until the "computer" clicks Allow.
        try {
            client.whoami(paired.credential)
        } catch (e: CerebroApiException.ApprovalPending) {
            assertEquals(204, desktop("POST", "/api/remote-access/devices/${paired.deviceId}/approve").first)
        }
        val me = client.whoami(paired.credential)
        assertEquals(paired.deviceId, me.deviceId)
        assertEquals("CI Pixel", me.deviceName)

        val devices = client.devices(paired.credential)
        assertTrue(devices.toString(), devices.any { it.deviceId == paired.deviceId && it.platform == "android" })

        // The Android push-token form; the mock validates it like the desktop backend does.
        client.registerPushToken(paired.deviceId, "dGVzdC1mY20tdG9rZW4:APA91bH-Example_Token.Value-0123456789", paired.credential)
        try {
            client.registerPushToken(paired.deviceId, "short", paired.credential)
            throw AssertionError("bad token accepted")
        } catch (e: CerebroApiException.Http) {
            assertEquals(CerebroApiException.Http(400, "invalid_fcm_token"), e)
        }

        when (val o = client.bootstrapSession(paired.credential)) {
            is SessionBootstrap.Outcome.Cookies -> {
                assertEquals(listOf("cerebro_session"), o.setCookies.map(SessionBootstrap::cookieName))
                assertTrue(SessionBootstrap.sameOrigin(o.landing, client.serverUrl))
                val cookie = o.setCookies.first().substringBefore(';')
                val page = http.newCall(Request.Builder().url(o.landing).header("Cookie", cookie).build()).execute().use { it.body.string() }
                if (isMock) assertTrue("signed-in page", page.contains("Signed in as <b>CI Pixel</b>"))
            }
            is SessionBootstrap.Outcome.Html -> {
                assertTrue(o.html.contains("localStorage.setItem"))
                assertEquals(SessionBootstrap.originUrl(client.serverUrl), o.baseUrl)
            }
            else -> throw AssertionError("unexpected $o")
        }

        client.revoke(paired.deviceId, paired.credential)
        try {
            client.whoami(paired.credential)
            throw AssertionError("revoked credential still works")
        } catch (_: CerebroApiException.Unauthorized) {
        }
        assertEquals(SessionBootstrap.Outcome.Unauthorized, client.bootstrapSession(paired.credential))
    }
}
