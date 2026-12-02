package life.cerebro.android.app

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import life.cerebro.android.core.TailscaleStatus

/** Live Tailscale detection and the two ways out (install it, open it). A hint only, never a gate. */
object TailscaleProbe {
    /** Debug builds and UI tests fake either state (emulators have no tailnet): intent extra `tailscaleOverride`. */
    @Volatile
    var override: Boolean? = null

    fun isOn(context: Context): Boolean = override ?: (viaVpnNetworks(context) || TailscaleStatus.interfaceAddresses().isNotEmpty())

    /** A VPN network (Tailscale is one) carrying a tailnet address. Works where interface enumeration is restricted. */
    @Suppress("DEPRECATION")
    private fun viaVpnNetworks(context: Context): Boolean = try {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        cm.allNetworks.any { n ->
            val caps = cm.getNetworkCapabilities(n) ?: return@any false
            if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return@any false
            val lp = cm.getLinkProperties(n) ?: return@any false
            lp.linkAddresses.any { TailscaleStatus.isTailnetAddress(it.address.address, lp.interfaceName ?: "tun") }
        }
    } catch (_: Exception) {
        false
    }

    fun isInstalled(context: Context): Boolean = try {
        context.packageManager.getPackageInfo(TailscaleStatus.PACKAGE, 0)
        true
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }

    /** The Play Store page (the Play app if present, else the web page). */
    fun openStore(context: Context) {
        val market = Intent(Intent.ACTION_VIEW, Uri.parse(TailscaleStatus.MARKET_URL)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            context.startActivity(market)
        } catch (_: ActivityNotFoundException) {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(TailscaleStatus.PLAY_URL)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    /** Opens Tailscale when installed; otherwise its store page, which offers Install. */
    fun open(context: Context) {
        val launch = context.packageManager.getLaunchIntentForPackage(TailscaleStatus.PACKAGE)
        if (launch != null) context.startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) else openStore(context)
    }
}
