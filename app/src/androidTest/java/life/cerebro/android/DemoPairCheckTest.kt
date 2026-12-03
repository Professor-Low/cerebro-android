package life.cerebro.android

import android.content.Context
import android.content.Intent
import android.graphics.Point
import android.os.SystemClock
import android.webkit.WebView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.UiSelector
import androidx.test.uiautomator.Until
import kotlinx.coroutines.runBlocking
import life.cerebro.android.app.CredentialStore
import life.cerebro.android.core.CerebroClient
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The App Review path against the real public demo server: "Enter server address manually", server + reviewer code,
 * Continue, Pair, signed-in web view, Settings (two-finger hold), Unpair (server-side DELETE), back on the pair screen.
 *
 * Arg `demoServer` (e.g. demo.cerebro.life). The reviewer code is read from /data/local/tmp/demo_code (pushed by the
 * workflow from a secret) and deleted right away, so it never appears in instrumentation args, logs or screenshots.
 * No window dumps: the manual sheet would contain the code.
 */
@RunWith(AndroidJUnit4::class)
class DemoPairCheckTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val args = InstrumentationRegistry.getArguments()
    private val device = UiDevice.getInstance(instrumentation)
    private val context: Context = instrumentation.targetContext
    private val server = args.getString("demoServer").orEmpty()
    private val shots = File(context.getExternalFilesDir(null), "screens").apply { mkdirs() }
    private val deviceName = "Android Demo Check"

    @Before fun reset() {
        assumeTrue("pass -e demoServer <host>", server.isNotEmpty())
        CredentialStore(context).wipe()
        listOf("push", "ui").forEach { context.getSharedPreferences(it, Context.MODE_PRIVATE).edit().clear().commit() }
        instrumentation.runOnMainSync {
            android.webkit.CookieManager.getInstance().removeAllCookies(null)
            android.webkit.WebStorage.getInstance().deleteAllData()
        }
        device.pressHome()
    }

    /** A failed run must not leave a device paired on the public demo: revoke with the stored credential if one is left. */
    @After fun revokeLeftover() {
        val record = CredentialStore(context).loadRecord() ?: return
        runCatching {
            val credential = CredentialStore(context).loadCredential()
            runBlocking { CerebroClient(record.serverUrl).revoke(record.deviceId, credential) }
        }.onSuccess { log("cleanup: revoked leftover device") }.onFailure { log("cleanup: revoke failed: ${it.javaClass.simpleName}") }
        CredentialStore(context).wipe()
    }

    private fun log(msg: String) = android.util.Log.i("DemoPairCheck", msg)

    private fun readCode(): String {
        val code = device.executeShellCommand("cat /data/local/tmp/demo_code").trim()
        device.executeShellCommand("rm -f /data/local/tmp/demo_code")
        assertTrue("no reviewer code pushed", code.isNotEmpty())
        return code
    }

    private fun launch() {
        val intent = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            .putExtra("tailscaleOverride", "off")   // a reviewer has no Tailscale
        context.startActivity(intent)
        device.wait(Until.hasObject(By.pkg(context.packageName).depth(0)), 10_000)
    }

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

    /** [safeShot]: false while the manual sheet (which holds the code) may be on screen. */
    private fun waitFor(selector: BySelector, timeout: Long = 15_000, safeShot: Boolean = true): UiObject2 =
        find(selector, timeout) ?: run {
            if (safeShot) shot("FAILED-${System.currentTimeMillis()}")
            throw AssertionError("not found within ${timeout}ms: $selector")
        }

    private fun shot(name: String) {
        device.waitForIdle(2_000)
        SystemClock.sleep(1_000)
        device.takeScreenshot(File(shots, "demo-$name.png"))
    }

    private fun swipeUntil(selector: BySelector): UiObject2 {
        repeat(8) {
            find(selector, 500)?.let { return it }
            device.swipe(device.displayWidth / 2, device.displayHeight * 3 / 4, device.displayWidth / 2, device.displayHeight / 3, 25)
            device.waitForIdle(1_000)
        }
        return waitFor(selector, 3_000)
    }

    private fun findWebView(): WebView? {
        var found: WebView? = null
        instrumentation.runOnMainSync {
            fun walk(v: android.view.View) {
                if (found != null) return
                if (v is WebView && v.isAttachedToWindow) { found = v; return }
                if (v is android.view.ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
            }
            listOf(Stage.RESUMED, Stage.PAUSED, Stage.STARTED).forEach { stage ->
                ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(stage).forEach { walk(it.window.decorView) }
            }
        }
        return found
    }

    private fun js(script: String): String? {
        val web = findWebView() ?: return null
        val latch = CountDownLatch(1)
        var out: String? = null
        instrumentation.runOnMainSync { web.evaluateJavascript(script) { out = it; latch.countDown() } }
        latch.await(5, TimeUnit.SECONDS)
        return out
    }

    private fun jsString(script: String): String = js(script)?.let {
        runCatching { org.json.JSONArray("[$it]").getString(0) }.getOrNull()
    }.orEmpty()

    private val allowSel = By.res("com.android.permissioncontroller:id/permission_allow_button")

    /** Signed in = the page at the server origin, not /session, a stored token, no VISIBLE password field (the signed-in
     *  app keeps a hidden one in the DOM), real content. */
    private fun waitSignedIn(timeout: Long = 90_000) {
        val probe = """
            (function(){
              var t = '';
              try { t = localStorage.getItem('cerebro_token') || ''; } catch (e) {}
              return JSON.stringify({href: location.href, token: t.length > 0, pw: Array.prototype.some.call(document.querySelectorAll('input[type=password]'),
                                         function(e){ return e.getClientRects().length > 0; }),
                                     text: document.body ? document.body.innerText.length : 0});
            })()
        """.trimIndent()
        val deadline = SystemClock.uptimeMillis() + timeout
        var last = ""
        while (SystemClock.uptimeMillis() < deadline) {
            find(allowSel, 0)?.click()
            last = jsString(probe)
            val o = runCatching { org.json.JSONObject(last) }.getOrNull()
            if (o != null && o.optString("href").contains(server) && !o.optString("href").contains("/session") &&
                o.optBoolean("token") && !o.optBoolean("pw") && o.optInt("text") > 40) {
                log("signed in: $last")
                return
            }
            SystemClock.sleep(1_000)
        }
        shot("FAILED-signed-in")
        throw AssertionError("never signed in within ${timeout}ms; last probe: $last")
    }

    private fun twoFingerHold() {
        val web = device.findObject(UiSelector().resourceId("web.shell"))
        val b = web.visibleBounds
        val p1 = Point(b.centerX() - 120, b.centerY())
        val p2 = Point(b.centerX() + 120, b.centerY())
        web.performTwoPointerGesture(p1, p2, p1, p2, 220)
    }

    @Test fun pairWithDemoThenUnpair() {
        launch()
        waitFor(By.res("pair.scanner"))
        shot("01-pair-screen")

        // "Enter server address manually"
        swipeUntil(By.res("pair.manual")).click()
        waitFor(By.res("manual.server")).text = server
        shot("02-manual-server-only")                         // before the code goes in
        waitFor(By.res("manual.code"), safeShot = false).text = readCode()
        waitFor(By.res("manual.continue"), safeShot = false).click()   // "Continue"

        waitFor(By.res("confirm.sheet"), 15_000, safeShot = false)
        val tailscaleNote = find(By.res("confirm.tailscaleOff"), 1_000) != null
        log("confirm sheet: tailscale note shown = $tailscaleNote")
        waitFor(By.res("confirm.deviceName")).text = deviceName
        shot("03-confirm")
        waitFor(By.res("confirm.pair")).click()             // "Pair"

        waitFor(By.res("web.shell"), 60_000)
        waitSignedIn()
        log("page text head: " + jsString("document.body.innerText.slice(0, 400)").replace("\n", " | "))
        shot("04-web-signed-in")

        // Settings by the two-finger press-and-hold.
        twoFingerHold()
        waitFor(By.res("settings.screen"), 10_000)
        waitFor(By.text("Connected"), 15_000)
        shot("05-settings")
        swipeUntil(By.textContains(deviceName))
        shot("06-settings-this-device")

        // Unpair: the server-side DELETE.
        swipeUntil(By.textStartsWith("Unpair This")).click()
        waitFor(By.text("Unpair this ${life.cerebro.android.core.Messages.device}?"))
        shot("07-unpair-confirm")
        waitFor(By.text("Unpair")).click()
        waitFor(By.res("pair.scanner"), 20_000)
        assertTrue("credential erased", CredentialStore(context).loadRecord() == null)
        shot("08-unpaired")
        log("unpaired, back on the pair screen")
    }
}
