package life.cerebro.android

import android.content.Context
import android.content.Intent
import android.graphics.Point
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.test.rule.GrantPermissionRule
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.UiSelector
import androidx.test.uiautomator.Until
import life.cerebro.android.app.CredentialStore
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import android.webkit.WebView
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * End to end on an emulator against tools/mock-server.py running on the host (10.0.2.2), like the iOS ui-smoke:
 * manual pairing, confirm, "Confirm on your computer", signed-in web view, Settings by the two-finger hold and by the
 * JS bridge, JS dialogs, relaunch, Unpair (server-side DELETE), relaunch stays unpaired; then the offline screen.
 * Screenshots of every step go to the app's external files dir (`screens/`), which CI pulls into an artifact.
 *
 * Instrumentation args: `mockServer` (approval 15 s), `deadServer` (a second mock this test stops), `shotPrefix`.
 */
@RunWith(AndroidJUnit4::class)
class PairingFlowTest {
    @get:Rule val camera: GrantPermissionRule = GrantPermissionRule.grant(android.Manifest.permission.CAMERA)

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val args = InstrumentationRegistry.getArguments()
    private val device = UiDevice.getInstance(instrumentation)
    private val context: Context = instrumentation.targetContext
    private val http = OkHttpClient()
    private val mock = args.getString("mockServer").orEmpty().trimEnd('/')
    private val prefix = args.getString("shotPrefix") ?: "cookie"
    private val shots = File(context.getExternalFilesDir(null), "screens").apply { mkdirs() }

    @Before fun reset() {
        assumeTrue("pass -e mockServer http://10.0.2.2:<port>", mock.isNotEmpty())
        // A clean slate in-process: no pairing, no web data, tips unseen.
        CredentialStore(context).wipe()
        listOf("push", "ui").forEach { context.getSharedPreferences(it, Context.MODE_PRIVATE).edit().clear().commit() }
        instrumentation.runOnMainSync {
            android.webkit.CookieManager.getInstance().removeAllCookies(null)
            android.webkit.WebStorage.getInstance().deleteAllData()
        }
        device.pressHome()
    }

    // ---- helpers

    /** A real relaunch: finish every activity of ours (new model, new WebView, one window), then start fresh. */
    private fun finishActivities() {
        val stages = listOf(Stage.PRE_ON_CREATE, Stage.CREATED, Stage.STARTED, Stage.RESUMED, Stage.PAUSED, Stage.STOPPED, Stage.RESTARTED)
        fun aliveOnMain() = stages.flatMap { ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(it) }
        fun alive(): List<android.app.Activity> {
            var list = emptyList<android.app.Activity>()
            instrumentation.runOnMainSync { list = aliveOnMain() }
            return list
        }
        instrumentation.runOnMainSync { aliveOnMain().forEach { it.finish() } }
        val deadline = SystemClock.uptimeMillis() + 10_000
        while (alive().isNotEmpty() && SystemClock.uptimeMillis() < deadline) SystemClock.sleep(100)
    }

    private fun launch(tailscale: String = "off") {
        finishActivities()
        val intent = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            .putExtra("tailscaleOverride", tailscale)
        context.startActivity(intent)
        device.wait(Until.hasObject(By.pkg(context.packageName).depth(0)), 10_000)
    }

    /**
     * UiAutomation caches accessibility nodes and Compose's updates don't always invalidate them: a dump once showed
     * Settings unscrolled and "Loading…" while the screenshot taken just before showed it scrolled and loaded.
     */
    private fun fresh() {
        if (android.os.Build.VERSION.SDK_INT >= 34) runCatching { instrumentation.uiAutomation.clearCache() }
    }

    private fun find(selector: BySelector, timeout: Long): UiObject2? {
        val deadline = SystemClock.uptimeMillis() + timeout
        do {
            fresh()
            device.findObject(selector)?.let { return it }
            SystemClock.sleep(250)
        } while (SystemClock.uptimeMillis() < deadline)
        return null
    }

    private fun waitFor(selector: BySelector, timeout: Long = 15_000): UiObject2 =
        find(selector, timeout) ?: run {
            val tag = "FAILED-${System.currentTimeMillis()}"
            shot(tag)
            runCatching { device.dumpWindowHierarchy(File(shots, "$prefix-$tag.xml")) }
            throw AssertionError("not found within ${timeout}ms: $selector")
        }

    private fun shot(name: String) {
        device.waitForIdle(2_000)
        SystemClock.sleep(700)   // let transitions settle so the picture shows the end state
        device.takeScreenshot(File(shots, "$prefix-$name.png"))
    }

    private fun desktop(method: String, base: String, path: String): Pair<Int, String> {
        val body = if (method == "POST") ByteArray(0).toRequestBody("application/json".toMediaType()) else null
        val req = Request.Builder().url(base + path).method(method, body).header("Authorization", "Bearer desktop").build()
        // The emulator's network can still be settling right after boot.
        var last: Exception? = null
        repeat(5) {
            try {
                return http.newCall(req).execute().use { it.code to it.body.string() }
            } catch (e: java.io.IOException) {
                last = e
                SystemClock.sleep(3_000)
            }
        }
        throw last!!
    }

    private fun newLink(base: String = mock): String {
        val (code, body) = desktop("POST", base, "/api/remote-access/init")
        assertEquals(200, code)
        return Regex("\"qr\":\\s*\"([^\"]+)\"").find(body)!!.groupValues[1]
    }

    /** Compose only reports on-screen nodes: scroll the screen's scroller until [res] shows. */
    private fun scrollTo(res: String): UiObject2 = swipeUntil(By.res(res))

    private fun pairManually(link: String, name: String, shots: Boolean) {
        waitFor(By.res("pair.scanner"))
        scrollTo("pair.manual").click()
        waitFor(By.res("manual.code")).text = link
        if (shots) shot("02-manual-entry")
        waitFor(By.res("manual.continue")).click()
        waitFor(By.res("confirm.sheet"))
        waitFor(By.res("confirm.deviceName")).text = name
        if (shots) shot("03-confirm")
        waitFor(By.res("confirm.pair")).click()
    }

    // WebView's accessibility tree is partial and lags (nodes on screen go missing), so page checks and taps go
    // through the real WebView: JS reads the DOM, and taps are real touches at the element's screen position.

    private fun findWebView(): WebView? {
        var found: WebView? = null
        instrumentation.runOnMainSync {
            fun walk(v: android.view.View) {
                if (found != null) return
                if (v is WebView && v.isAttachedToWindow) { found = v; return }
                if (v is android.view.ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
            }
            // PAUSED too: a permission dialog on top pauses the activity while its page stays on screen.
            listOf(Stage.RESUMED, Stage.PAUSED, Stage.STARTED).forEach { stage ->
                ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(stage).forEach { walk(it.window.decorView) }
            }
        }
        return found
    }

    /** Evaluates [script] in the page; the JSON-encoded result, or null when there's no page. */
    private fun js(script: String): String? {
        val web = findWebView() ?: return null
        val latch = CountDownLatch(1)
        var out: String? = null
        instrumentation.runOnMainSync { web.evaluateJavascript(script) { out = it; latch.countDown() } }
        latch.await(5, TimeUnit.SECONDS)
        return out
    }

    private fun pageText(): String = js("document.body ? document.body.innerText : ''")?.let {
        runCatching { org.json.JSONArray("[$it]").getString(0) }.getOrNull()
    }.orEmpty()

    private fun webText(text: String, timeout: Long = 45_000) {
        val deadline = SystemClock.uptimeMillis() + timeout
        while (SystemClock.uptimeMillis() < deadline) {
            if (pageText().contains(text)) return
            SystemClock.sleep(500)
        }
        val tag = "FAILED-${System.currentTimeMillis()}"
        shot(tag)
        throw AssertionError("page never showed \"$text\" within ${timeout}ms; page text: ${pageText().take(300)}")
    }

    /** A real tap on the page's button or link whose text is [label]. */
    private fun tapWeb(label: String) {
        val quoted = org.json.JSONObject.quote(label)
        val rect = js("""
            (function(t){
              var el = Array.prototype.find.call(document.querySelectorAll('button,a'), function(e){ return e.textContent.trim() === t; });
              if (!el) return null;
              el.scrollIntoView({block: 'center'});
              var r = el.getBoundingClientRect();
              return JSON.stringify({x: r.left + r.width / 2, y: r.top + r.height / 2, d: window.devicePixelRatio});
            })($quoted)
        """.trimIndent())
        val json = rect?.takeIf { it != "null" }?.let { org.json.JSONObject(org.json.JSONArray("[$it]").getString(0)) }
            ?: throw AssertionError("no button or link \"$label\" on the page")
        val web = findWebView()!!
        val loc = IntArray(2)
        instrumentation.runOnMainSync { web.getLocationOnScreen(loc) }
        val x = loc[0] + (json.getDouble("x") * json.getDouble("d")).toInt()
        val y = loc[1] + (json.getDouble("y") * json.getDouble("d")).toInt()
        device.click(x, y)
    }

    /** The real gesture: two fingers held still for a second on the web view. */
    private fun twoFingerHold() {
        val web = device.findObject(UiSelector().resourceId("web.shell"))
        val b = web.visibleBounds
        val p1 = Point(b.centerX() - 120, b.centerY())
        val p2 = Point(b.centerX() + 120, b.centerY())
        web.performTwoPointerGesture(p1, p2, p1, p2, 220)
    }

    /** Plain swipes up the middle of the screen until [selector] shows (UiScrollable picks the wrong scroller here). */
    private fun swipeUntil(selector: BySelector): UiObject2 {
        repeat(8) {
            find(selector, 500)?.let { return it }
            device.swipe(device.displayWidth / 2, device.displayHeight * 3 / 4, device.displayWidth / 2, device.displayHeight / 3, 25)
            device.waitForIdle(1_000)
        }
        return waitFor(selector, 3_000)
    }

    private fun scrollToUnpair() {
        waitFor(By.text("Paired devices"))
        swipeUntil(By.textStartsWith("Unpair This")).click()
    }

    /** The system's PIN entry (BiometricPrompt with only a screen lock enrolled). Its window is secure, not hidden. */
    private fun waitForPinField(timeout: Long = 10_000): Boolean =
        find(By.clazz("android.widget.EditText").pkg("com.android.systemui"), timeout) != null ||
            find(By.clazz("android.widget.EditText"), 2_000) != null

    /**
     * Waits for the signed-in page. After pairing the app asks for POST_NOTIFICATIONS (unless already granted, as
     * with `adb install -g`): that prompt is photographed and allowed on the way.
     */
    private val allowSel = By.res("com.android.permissioncontroller:id/permission_allow_button")

    private fun acceptNotificationPrompt() {
        find(allowSel, 0)?.let {
            shot("05a-notification-permission")
            it.click()
            device.wait(Until.gone(allowSel), 5_000)
        }
    }

    /** [selector] on our screen, accepting the notification prompt if it comes up first. */
    private fun waitPastPrompt(selector: BySelector, timeout: Long): UiObject2 {
        val deadline = SystemClock.uptimeMillis() + timeout
        while (SystemClock.uptimeMillis() < deadline) {
            acceptNotificationPrompt()
            find(selector, 500)?.let { return it }
        }
        return waitFor(selector, 1_000)
    }

    private fun waitSignedIn(timeout: Long = 60_000) {
        val deadline = SystemClock.uptimeMillis() + timeout
        while (SystemClock.uptimeMillis() < deadline) {
            acceptNotificationPrompt()
            if (pageText().contains("Signed in as")) return
            SystemClock.sleep(500)
        }
        webText("Signed in as", 1_000)   // fails with a screenshot and the page text
    }

    private fun devicesOnMock(base: String = mock): String = desktop("GET", base, "/api/remote-access/devices").second

    // ---- tests

    @Test fun pairingFlowEndToEnd() {
        launch(tailscale = "off")
        waitFor(By.res("tailscale.step.off"))
        waitFor(By.res("pair.scanner"))
        shot("01-pair-screen")

        pairManually(newLink(), "CI Pixel", shots = true)

        // --approval 15 on the mock: the computer hasn't clicked Allow yet.
        waitPastPrompt(By.res("approval.screen"), 20_000)
        waitFor(By.text("Confirm on your computer"))
        shot("04-awaiting-approval")

        waitSignedIn()
        webText("CI Pixel")
        waitFor(By.res("web.tip"), 5_000)
        shot("05-web-signed-in")
        assertTrue(devicesOnMock().contains("\"platform\": \"android\""))

        // With a Firebase config in the build, the FCM token reaches the computer: {"fcm_token", "platform": "android"}.
        if (BuildConfig.PUSH_CONFIGURED) {
            val token = Regex("\"device_name\": \"CI Pixel\"[^}]*\"fcm_token\": \"([A-Za-z0-9_:.\\-]{32,})\"")
            val deadline = SystemClock.uptimeMillis() + 90_000
            var stored: String? = null
            while (stored == null && SystemClock.uptimeMillis() < deadline) {
                stored = token.find(desktop("GET", mock, "/__mock/devices").second)?.groupValues?.get(1)
                if (stored == null) SystemClock.sleep(2_000)
            }
            assertNotNull("FCM token never reached the mock", stored)
            android.util.Log.i("PairingFlowTest", "fcm token stored on the mock: ${stored!!.take(12)}… (${stored.length} chars)")
        }

        // Settings by the two-finger press-and-hold.
        twoFingerHold()
        waitFor(By.res("settings.screen"), 5_000)
        waitFor(By.text("This ${life.cerebro.android.core.Messages.device}"), 10_000)
        waitFor(By.text("Connected"))
        shot("06-settings")
        waitFor(By.res("settings.done")).click()
        device.wait(Until.gone(By.res("settings.screen")), 5_000)

        // JS dialogs.
        tapWeb("alert()")
        waitFor(By.text("alert works"))
        shot("07-js-alert")
        waitFor(By.text("OK")).click()

        // Relaunch: a fresh activity and model reconnect with the saved credential, no pairing.
        launch(tailscale = "on")
        waitSignedIn()
        shot("08-relaunch-signed-in")

        // Settings through the JS bridge, then Unpair (server-side DELETE).
        tapWeb("Open native settings (bridge)")
        waitFor(By.res("settings.screen"), 5_000)
        scrollToUnpair()
        waitFor(By.text("Unpair this ${life.cerebro.android.core.Messages.device}?"))
        shot("09-unpair-confirm")
        waitFor(By.text("Unpair")).click()   // the dialog is its own window: no resource ids there
        waitFor(By.res("pair.scanner"), 15_000)
        assertTrue("revoked on the mock", !devicesOnMock().contains("CI Pixel"))
        shot("10-unpaired")

        // Relaunch stays unpaired.
        launch(tailscale = "on")
        waitFor(By.res("tailscale.step.on"))
        shot("11-relaunch-unpaired-tailscale-on")
    }

    @Test fun badCodesAndRevokedDevice() {
        assumeTrue(prefix == "cookie")
        launch()
        // A code from a newer Cerebro.
        waitFor(By.res("pair.scanner"))
        scrollTo("pair.manual").click()
        waitFor(By.res("manual.code")).text = "cerebro://pair?v=3&u=http%3A%2F%2F100.64.0.1&t=x"
        waitFor(By.res("manual.continue")).click()
        waitFor(By.textContains("from a newer Cerebro"))
        shot("20-newer-code")
        waitFor(By.text("Cancel")).click()
        device.wait(Until.gone(By.res("manual.code")), 5_000)

        // Revoked on the computer while away -> relaunch lands on the pair screen with a notice.
        pairManually(newLink(), "Revoked Pixel", shots = false)
        waitSignedIn()
        val id = Regex("\"device_id\": \"(dev_[^\"]+)\", \"device_name\": \"Revoked Pixel\"").find(devicesOnMock())!!.groupValues[1]
        assertEquals(204, desktop("DELETE", mock, "/api/remote-access/devices/$id").first)
        launch()
        waitFor(By.res("pair.notice"), 20_000)
        waitFor(By.textContains("was unpaired from"))
        shot("21-revoked-notice")
    }

    @Test fun computerGoesAway() {
        val dead = args.getString("deadServer").orEmpty().trimEnd('/').takeIf { it.startsWith("http") }.orEmpty()
        assumeTrue("pass -e deadServer", dead.isNotEmpty() && prefix == "cookie")
        launch()
        pairManually(newLink(dead), "Offline Pixel", shots = false)
        waitSignedIn()
        assertEquals(204, desktop("POST", dead, "/__mock/stop").first)
        SystemClock.sleep(1_000)

        launch()
        waitFor(By.res("unreachable.screen"), 30_000)
        waitFor(By.text("Is Tailscale on?"))
        shot("30-unreachable")

        // Unpair while the computer is away: erased here, with the "still listed there" notice.
        waitFor(By.res("unreachable.settings")).click()
        waitFor(By.res("settings.screen"))
        scrollToUnpair()
        waitFor(By.text("Unpair")).click()   // the dialog is its own window: no resource ids there
        val notice = waitFor(By.res("pair.notice"), 30_000)
        assertNotNull(notice)
        waitFor(By.textContains("is still listed there"))
        shot("31-unpaired-offline")
    }

    /** The screen-lock gate: a PIN on the device makes the pairing auth-bound; relaunch asks for it; Settings turns it off. */
    @Test fun screenLockGate() {
        assumeTrue(prefix == "cookie")
        fun pin() { device.executeShellCommand("input text 1234"); SystemClock.sleep(300); device.pressEnter() }
        device.executeShellCommand("locksettings set-pin 1234")
        try {
            launch()
            pairManually(newLink(), "Locked Pixel", shots = false)
            waitSignedIn()
            assertTrue("sealed with the auth-bound key", CredentialStore(context).hasProtectedCredential)

            // Relaunch: the system PIN prompt comes up by itself (it's FLAG_SECURE, so screenshots of it are black).
            // Cancel it once to see the lock screen, then unlock from its button.
            launch()
            assertTrue("PIN prompt on relaunch", waitForPinField())
            // Cancel: the first back may only close the PIN keyboard. The lock screen stays, with its Unlock button.
            for (i in 1..3) {
                device.pressBack()
                if (find(By.res("lock.screen"), 2_000) != null) break
            }
            waitFor(By.res("lock.screen"))
            shot("40-lock-screen")
            waitFor(By.res("lock.unlock")).click()
            assertTrue("PIN prompt from Unlock", waitForPinField())
            pin()
            waitSignedIn()
            shot("41-unlocked")

            twoFingerHold()
            waitFor(By.res("settings.screen"), 5_000)
            val toggle = scrollTo("settings.lockToggle")
            assertTrue(toggle.isChecked)
            shot("42-settings-lock-on")
            toggle.click()
            assertTrue("PIN prompt from the toggle", waitForPinField())
            pin()
            find(By.res("settings.lockToggle").checked(false), 10_000)
                ?: throw AssertionError("toggle stayed on")
            assertTrue("re-sealed without the auth-bound key", !CredentialStore(context).hasProtectedCredential)
            shot("43-settings-lock-off")
        } finally {
            device.executeShellCommand("locksettings clear --old 1234")
        }
    }
}
