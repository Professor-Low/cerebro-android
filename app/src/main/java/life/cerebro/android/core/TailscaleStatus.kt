package life.cerebro.android.core

import java.net.Inet6Address
import java.net.InetAddress
import java.net.NetworkInterface

/**
 * Whether this device has a tailnet address right now. A hint for the UI only: nothing is ever blocked on it,
 * because the VPN can be up on a tailnet that doesn't include the computer, or detection can simply miss.
 * The live Android probe (ConnectivityManager + interfaces) is in `app/TailscaleProbe.kt`; this is the pure part.
 */
object TailscaleStatus {
    const val PACKAGE = "com.tailscale.ipn"
    const val PLAY_URL = "https://play.google.com/store/apps/details?id=$PACKAGE"
    const val MARKET_URL = "market://details?id=$PACKAGE"

    /** Interface name prefixes of mobile data on Android kernels. Carriers hand out 100.64/10 there (carrier NAT). */
    private val CELLULAR_PREFIXES = listOf("rmnet", "ccmni", "pdp_ip", "wwan", "v4-rmnet", "clat", "seth", "rev_rmnet", "r_rmnet")

    /** 100.64.0.0/10, the CGNAT block Tailscale assigns IPv4 tailnet addresses from. */
    fun isTailnetIPv4(bytes: ByteArray): Boolean =
        bytes.size == 4 && (bytes[0].toInt() and 0xFF) == 100 && (bytes[1].toInt() and 0xC0) == 0x40

    /** fd7a:115c:a1e0::/48, Tailscale's IPv6 ULA prefix. */
    fun isTailnetIPv6(bytes: ByteArray): Boolean =
        bytes.size == 16 && bytes.copyOfRange(0, 6).contentEquals(TAILNET_V6_PREFIX)

    private val TAILNET_V6_PREFIX = byteArrayOf(0xFD.toByte(), 0x7A, 0x11, 0x5C, 0xA1.toByte(), 0xE0.toByte())

    fun isCellularInterface(name: String): Boolean = CELLULAR_PREFIXES.any { name.startsWith(it) }

    /**
     * Whether an address on [interfaceName] counts. Some carriers hand out 100.64/10 on cellular, so an IPv4 there
     * is carrier NAT, not Tailscale. The IPv6 prefix is Tailscale's own and counts anywhere.
     */
    fun isTailnetAddress(bytes: ByteArray, interfaceName: String): Boolean {
        if (isTailnetIPv6(bytes)) return true
        return isTailnetIPv4(bytes) && !isCellularInterface(interfaceName)
    }

    /** Parses a textual address (no zone, no prefix length) to its bytes; null when it isn't one. Never does DNS. */
    fun bytesOf(address: String): ByteArray? {
        if (PairingLink.isIPv4(address)) return address.split('.').map { it.toInt().toByte() }.toByteArray()
        if (!address.contains(':') || address.any { !(it.isLetterOrDigit() || it == ':' || it == '.') }) return null
        if (address.any { it.isLetter() && it.lowercaseChar() !in 'a'..'f' }) return null
        return try {
            (InetAddress.getByName(address) as? Inet6Address)?.address   // a literal: parsed, not resolved
        } catch (_: Exception) {
            null
        }
    }

    /** Every tailnet address on an up interface, as interface name + address bytes. */
    fun interfaceAddresses(): List<Pair<String, ByteArray>> = try {
        NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            .filter { runCatching { it.isUp }.getOrDefault(false) }
            .flatMap { nif -> nif.inetAddresses.toList().map { nif.name to it.address } }
            .filter { (name, bytes) -> isTailnetAddress(bytes, name) }
    } catch (_: Exception) {
        emptyList()
    }
}
