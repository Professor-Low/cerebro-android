package life.cerebro.android.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TailscaleStatusTest {
    private fun tailnet(address: String, on: String = "tun0"): Boolean {
        val bytes = TailscaleStatus.bytesOf(address) ?: throw AssertionError("$address didn't parse")
        return TailscaleStatus.isTailnetAddress(bytes, on)
    }

    @Test fun ipv4RangeEdges() {
        assertTrue(tailnet("100.64.0.0"))
        assertTrue(tailnet("100.101.102.103"))
        assertTrue(tailnet("100.127.255.255"))
        assertFalse(tailnet("100.63.255.255"))
        assertFalse(tailnet("100.128.0.0"))
        assertFalse(tailnet("10.0.0.5"))
        assertFalse(tailnet("172.16.0.21"))
        assertFalse(tailnet("127.0.0.1"))
        assertFalse(tailnet("101.64.0.1"))
    }

    @Test fun ipv6Prefix() {
        assertTrue(tailnet("fd7a:115c:a1e0::1"))
        assertTrue(tailnet("fd7a:115c:a1e0:ab12:4843:cd96:6258:b240"))
        assertFalse(tailnet("fd7a:115c:a1e1::1"))
        assertFalse(tailnet("fd7a:115d:a1e0::1"))
        assertFalse(tailnet("fe80::1"))
        assertFalse(tailnet("2001:db8::1"))
        assertFalse(tailnet("::1"))
    }

    @Test fun carrierNatOnCellularIsNotTailscale() {
        assertFalse(tailnet("100.70.1.2", on = "rmnet_data0"))
        assertFalse(tailnet("100.70.1.2", on = "ccmni1"))
        assertFalse(tailnet("100.70.1.2", on = "v4-rmnet_data2"))
        assertTrue(tailnet("100.70.1.2", on = "tun0"))
        assertTrue(tailnet("fd7a:115c:a1e0::9", on = "rmnet_data0"))
    }

    @Test fun byteLengthsMustMatchTheFamily() {
        assertFalse(TailscaleStatus.isTailnetIPv4(byteArrayOf(100, 64, 0)))
        assertFalse(TailscaleStatus.isTailnetIPv6(byteArrayOf(0xFD.toByte(), 0x7A, 0x11, 0x5C, 0xA1.toByte(), 0xE0.toByte())))
        assertNull(TailscaleStatus.bytesOf("100.64.0"))
        assertNull(TailscaleStatus.bytesOf("not an address"))
        assertNull(TailscaleStatus.bytesOf("example.com"))
    }

    @Test fun liveScanOnlyReportsTailnetAddresses() {
        for ((name, bytes) in TailscaleStatus.interfaceAddresses()) {
            assertTrue(TailscaleStatus.isTailnetAddress(bytes, name))
        }
    }
}
