package life.cerebro.android.core

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

/**
 * An absolute URL split into its RFC 3986 parts, nothing decoded. Deliberately small and strict so the
 * pairing rules (PairingLink) behave the same as the iOS app's URLComponents, without java.net.URI's
 * quirks (it drops hosts with underscores and decodes behind your back).
 */
data class UrlParts(
    val scheme: String,
    /** Null when the URL has no `//authority` (`javascript:`, `mailto:`). */
    val authority: String?,
    val userInfo: String?,
    val host: String,
    /** The port digits as written; null when absent or empty (`host:`). */
    val port: Int?,
    val path: String,
    val query: String?,
    val fragment: String?,
) {
    companion object {
        private val schemeRe = Regex("^([A-Za-z][A-Za-z0-9+.-]*):")
        /** Characters URLComponents refuses anywhere in a URL string. */
        private const val ILLEGAL = " \"<>\\^`{|}\t\r\n"

        fun parse(text: String): UrlParts? {
            if (text.any { it in ILLEGAL || it.code < 0x20 || it.code > 0x7E }) return null
            val m = schemeRe.find(text) ?: return null
            val scheme = m.groupValues[1]
            var rest = text.substring(m.range.last + 1)

            var fragment: String? = null
            rest.indexOf('#').takeIf { it >= 0 }?.let { fragment = rest.substring(it + 1); rest = rest.substring(0, it) }
            var query: String? = null
            rest.indexOf('?').takeIf { it >= 0 }?.let { query = rest.substring(it + 1); rest = rest.substring(0, it) }

            if (!rest.startsWith("//")) {
                return UrlParts(scheme, null, null, "", null, rest, query, fragment)
            }
            rest = rest.substring(2)
            val slash = rest.indexOf('/')
            val authority = if (slash >= 0) rest.substring(0, slash) else rest
            val path = if (slash >= 0) rest.substring(slash) else ""

            val at = authority.lastIndexOf('@')
            val userInfo = if (at >= 0) authority.substring(0, at) else null
            val hostPort = if (at >= 0) authority.substring(at + 1) else authority

            val host: String
            val portText: String?
            if (hostPort.startsWith("[")) {
                val close = hostPort.indexOf(']')
                if (close < 0) return null
                host = hostPort.substring(0, close + 1)
                val after = hostPort.substring(close + 1)
                portText = when {
                    after.isEmpty() -> null
                    after.startsWith(":") -> after.substring(1)
                    else -> return null
                }
            } else {
                val colon = hostPort.lastIndexOf(':')
                host = if (colon >= 0) hostPort.substring(0, colon) else hostPort
                portText = if (colon >= 0) hostPort.substring(colon + 1) else null
            }
            val port = when {
                portText.isNullOrEmpty() -> null
                portText.all { it in '0'..'9' } && portText.length <= 9 -> portText.toInt()
                else -> return null
            }
            return UrlParts(scheme, authority, userInfo, host, port, path, query, fragment)
        }

        /**
         * Percent-decodes [raw] (`+` is a space, as in form encoding). Malformed escapes or invalid UTF-8 leave the
         * text as it was, like Foundation's `removingPercentEncoding ?? s`.
         */
        fun formDecode(raw: String): String {
            val s = raw.replace("+", "%20")
            return percentDecode(s) ?: s
        }

        fun percentDecode(s: String): String? {
            if ('%' !in s) return s
            val out = ByteArrayOutputStream(s.length)
            var i = 0
            while (i < s.length) {
                val c = s[i]
                if (c == '%') {
                    if (i + 2 >= s.length) return null
                    val hi = Character.digit(s[i + 1], 16)
                    val lo = Character.digit(s[i + 2], 16)
                    if (hi < 0 || lo < 0) return null
                    out.write(hi * 16 + lo)
                    i += 3
                } else {
                    out.write(c.toString().toByteArray(Charsets.UTF_8))
                    i++
                }
            }
            val decoder = Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
            return try {
                decoder.decode(ByteBuffer.wrap(out.toByteArray())).toString()
            } catch (_: CharacterCodingException) {
                null
            }
        }
    }
}
