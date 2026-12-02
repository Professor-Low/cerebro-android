package life.cerebro.android.core

/**
 * A parsed pairing link. Same rules as the iOS app's `PairingLink.swift`:
 * - v1: `cerebro://pair?v=1&u=<server>&t=<token>&n=<name>` (CONTRACT.md, "QR payload").
 * - v2: `https://www.cerebro.life/pair#v=2&u=…&t=…&n=…&p=…` (App Link, params in the fragment, which browsers
 *   never send to cerebro.life), also `https://cerebro.life/pair#…` and `cerebro://pair?v=2&…` (CONTRACT-v2 §1, §4).
 *   v2 only accepts tailnet servers: an `http(s)://` 100.64.0.0/10 IPv4 or an `https://<name>.ts.net` host.
 * - v3 and up: [ParseError.UnsupportedVersion] ("update the app").
 */
data class PairingLink(
    val version: Int = SUPPORTED_VERSION,
    /** Normalized `scheme://host[:port][/path]`, no trailing slash. */
    val serverUrl: String,
    val token: String,
    val serverName: String?,
    /** v2 `p`: how the computer signed in to Tailscale (display only). */
    val provider: String? = null,
) {
    sealed class ParseError : Exception() {
        data object NotCerebroLink : ParseError() { private fun readResolve(): Any = NotCerebroLink }
        data class UnsupportedVersion(val version: Int) : ParseError()
        data object MissingServerUrl : ParseError() { private fun readResolve(): Any = MissingServerUrl }
        data object InvalidServerUrl : ParseError() { private fun readResolve(): Any = InvalidServerUrl }
        data object MissingToken : ParseError() { private fun readResolve(): Any = MissingToken }
        data object InvalidToken : ParseError() { private fun readResolve(): Any = InvalidToken }
    }

    val serverHost: String? get() = UrlParts.parse(serverUrl)?.host?.removeSurrounding("[", "]")

    /** Name to show before pairing: the server's display name, else its host. */
    val displayName: String get() = serverName ?: serverHost ?: serverUrl

    companion object {
        const val SCHEME = "cerebro"
        const val HOST = "pair"
        /** The version a `cerebro://` link without `v` is read as. */
        const val SUPPORTED_VERSION = 1
        const val LATEST_VERSION = 2
        /** Hosts whose `/pair` page carries a v2 link in its fragment (assetlinks.json on these claims `/pair`). */
        val WEB_HOSTS = setOf("cerebro.life", "www.cerebro.life")
        const val WEB_PATH = "/pair"
        /** Login providers the computer's Tailscale may report (`p`); anything else is dropped. */
        val KNOWN_PROVIDERS = setOf("google", "microsoft", "github", "apple", "passkey", "oidc")
        const val MAX_NAME_LENGTH = 80
        /** Cerebro's default backend port, assumed when a bare tailnet/LAN IP is typed by hand. */
        const val DEFAULT_PORT = 59000

        /** Parses the exact text a QR code, a deep link or an App Link hands us. */
        fun parse(text: String): PairingLink {
            val trimmed = text.trim()
            val comps = UrlParts.parse(trimmed) ?: throw ParseError.NotCerebroLink

            val params: List<Pair<String, String>>
            val isWebLink: Boolean
            if (comps.scheme.lowercase() == SCHEME && comps.authority != null && comps.host.lowercase() == HOST) {
                // Accept form encoding ('+' for space) as well as %20.
                params = splitParams(comps.query ?: "")
                isWebLink = false
            } else if (isWebPairLink(comps)) {
                // Only the fragment is read; a query on the page URL is ignored.
                params = splitParams(comps.fragment ?: "")
                isWebLink = true
            } else {
                throw ParseError.NotCerebroLink
            }

            val query = HashMap<String, String>()
            for ((name, value) in params) query[name] = value   // last one wins (v1 behaviour)

            // The web form only exists for v2, so it defaults to 2; `cerebro://` keeps defaulting to 1.
            val version = query["v"]?.toIntOrNull() ?: if (isWebLink) LATEST_VERSION else SUPPORTED_VERSION
            return when {
                version == 1 && !isWebLink -> {
                    val u = query["u"]?.takeIf { it.isNotEmpty() } ?: throw ParseError.MissingServerUrl
                    val server = normalizeServerUrl(u) ?: throw ParseError.InvalidServerUrl
                    val token = query["t"]?.trim()?.takeIf { it.isNotEmpty() } ?: throw ParseError.MissingToken
                    PairingLink(version, server, token, query["n"]?.takeIf { it.isNotEmpty() })
                }
                version == 2 -> {
                    // A repeated key means someone spliced values into the link: refuse rather than guess which one wins.
                    val names = params.map { it.first }
                    if (names.toSet().size != names.size) throw ParseError.NotCerebroLink
                    val u = query["u"]?.takeIf { it.isNotEmpty() } ?: throw ParseError.MissingServerUrl
                    val server = normalizeTailnetServerUrl(u) ?: throw ParseError.InvalidServerUrl
                    val token = query["t"]?.trim()?.takeIf { it.isNotEmpty() } ?: throw ParseError.MissingToken
                    if (!isWellFormedToken(token)) throw ParseError.InvalidToken
                    val name = query["n"]?.trim()?.let { takeCodePoints(it, MAX_NAME_LENGTH) }?.takeIf { it.isNotEmpty() }
                    val provider = query["p"]?.lowercase()?.takeIf { it in KNOWN_PROVIDERS }
                    PairingLink(version, server, token, name, provider)
                }
                else -> throw ParseError.UnsupportedVersion(version)
            }
        }

        /**
         * The manual path: a server address typed by hand plus either the pasted QR text or the bare token.
         * When the pasted text is a full pairing link (`cerebro://` or the cerebro.life page), its server wins.
         */
        fun manual(server: String, code: String): PairingLink {
            val c = code.trim()
            if (c.lowercase().startsWith("$SCHEME:") || isWebPairLink(c)) return parse(c)
            if (server.isBlank()) throw ParseError.MissingServerUrl
            val url = normalizeServerUrl(server, assumeScheme = true) ?: throw ParseError.InvalidServerUrl
            if (c.isEmpty()) throw ParseError.MissingToken
            return PairingLink(serverUrl = url, token = c, serverName = null)
        }

        // ---- Link recognition

        /** Whether the app should try to parse this URL at all (deep links, links tapped in the web view). */
        fun isPairingUrl(url: String): Boolean {
            val p = UrlParts.parse(url.trim()) ?: return false
            val scheme = p.scheme.lowercase()
            if (scheme == SCHEME) return true
            return (scheme == "https" || scheme == "http") && p.host.lowercase() in WEB_HOSTS
        }

        /** Text naming the cerebro.life pair page with any http(s) scheme; the strict checks happen in [isWebPairLink]. */
        fun isWebPairLink(text: String): Boolean {
            val p = UrlParts.parse(text.trim()) ?: return false
            val scheme = p.scheme.lowercase()
            return (scheme == "https" || scheme == "http") && p.host.lowercase() in WEB_HOSTS
        }

        /** Exactly `https://cerebro.life/pair` or `https://www.cerebro.life/pair` (optional trailing slash): no userinfo, no port. */
        private fun isWebPairLink(p: UrlParts): Boolean =
            p.scheme.lowercase() == "https" && p.authority != null && p.host.lowercase() in WEB_HOSTS &&
                p.userInfo == null && p.port == null && (p.path == WEB_PATH || p.path == "$WEB_PATH/")

        /** `k=v` pairs joined by `&`, values percent-encoded; `+` is a space. */
        private fun splitParams(raw: String): List<Pair<String, String>> =
            raw.split('&').filter { it.isNotEmpty() }.map { pair ->
                val eq = pair.indexOf('=')
                if (eq < 0) UrlParts.formDecode(pair) to ""
                else UrlParts.formDecode(pair.substring(0, eq)) to UrlParts.formDecode(pair.substring(eq + 1))
            }

        private fun takeCodePoints(s: String, n: Int): String =
            if (s.codePointCount(0, s.length) <= n) s else s.substring(0, s.offsetByCodePoints(0, n))

        /** v2 tokens are base64url (43 chars for 32 bytes); only the alphabet and a sane length are enforced. */
        fun isWellFormedToken(token: String): Boolean =
            token.length in 1..256 && token.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '-' || it == '_' }

        // ---- Server URLs

        /**
         * Returns `scheme://host[:port][/path]` with no trailing slash, or null if it isn't an http(s) URL.
         * With [assumeScheme], a bare host gets `http://` for IPs (plus Cerebro's port) and `https://` for names.
         */
        fun normalizeServerUrl(raw: String, assumeScheme: Boolean = false): String? {
            var text = raw.trim()
            if (assumeScheme && !text.contains("://")) {
                val hostPart = text.split('/', limit = 2).first()
                val hostOnly = hostPart.split(':').first()
                text = if (isIPv4(hostOnly)) {
                    "http://" + hostPart + (if (hostPart.contains(':')) "" else ":$DEFAULT_PORT") + text.substring(hostPart.length)
                } else {
                    "https://$text"
                }
            }
            val p = UrlParts.parse(text) ?: return null
            val scheme = p.scheme.lowercase()
            if (scheme != "http" && scheme != "https") return null
            if (p.authority == null || p.host.isEmpty()) return null
            val path = p.path.trimEnd('/')
            val user = p.userInfo?.let { "$it@" } ?: ""
            val port = p.port?.let { ":$it" } ?: ""
            return "$scheme://$user${p.host.lowercase()}$port$path"
        }

        /**
         * The v2 rule (stricter than v1): `http(s)://<100.64.0.0/10 IPv4>[:port]` or `https://<name>.ts.net[:port]`,
         * no userinfo, no percent-escapes or brackets in the authority. Query and fragment are dropped.
         */
        fun normalizeTailnetServerUrl(raw: String): String? {
            val text = raw.trim()
            val sep = text.indexOf("://")
            if (sep < 0) return null
            val authority = text.substring(sep + 3).takeWhile { it !in "/?#" }
            if (authority.isEmpty() || authority.any { it in "@%\\[]" }) return null
            val url = normalizeServerUrl(text) ?: return null
            val p = UrlParts.parse(url) ?: return null
            if (p.userInfo != null) return null
            p.port?.let { if (it !in 1..65535) return null }
            val host = p.host
            // Leading zeros are refused: some resolvers read them as octal.
            if (isTailnetIp(host) && host.split('.').none { it.length > 1 && it.startsWith("0") }) return url
            if (p.scheme == "https" && isTailnetName(host)) return url
            return null
        }

        fun isIPv4(s: String): Boolean {
            val parts = s.split('.')
            return parts.size == 4 && parts.all { p ->
                p.isNotEmpty() && p.length <= 3 && p.all { it in '0'..'9' } && p.toInt() <= 255
            }
        }

        /** True for 100.64.0.0/10, the CGNAT range Tailscale assigns tailnet IPs from. */
        fun isTailnetIp(host: String): Boolean {
            if (!isIPv4(host)) return false
            val o = host.split('.').map { it.toInt() }
            return o[0] == 100 && o[1] in 64..127
        }

        /** True for a MagicDNS name: at least one label before `.ts.net`, every label plain LDH (letters, digits, hyphen). */
        fun isTailnetName(host: String): Boolean {
            val h = host.lowercase()
            if (!h.endsWith(".ts.net")) return false
            val labels = h.split('.')
            return labels.size >= 3 && labels.all { label ->
                label.isNotEmpty() && label.length <= 63 && !label.startsWith("-") && !label.endsWith("-") &&
                    label.all { it in 'a'..'z' || it in '0'..'9' || it == '-' }
            }
        }

        /**
         * True for an https server on the public internet (such as a hosted demo), which needs no Tailscale.
         * Tailnet addresses, IP literals, bare hostnames and `.local`/`.lan`/`.home.arpa`-style names all count as private.
         */
        fun isPublicHttps(url: String): Boolean {
            val p = UrlParts.parse(url) ?: return false
            val host = p.host.lowercase()
            if (p.scheme.lowercase() != "https" || host.isEmpty()) return false
            if (isIPv4(host) || host.contains(':') || host.startsWith("[") || host == "ts.net" || host.endsWith(".ts.net")) return false
            val labels = host.split('.').filter { it.isNotEmpty() }
            if (labels.size < 2) return false
            return labels.last() !in PRIVATE_SUFFIXES
        }

        private val PRIVATE_SUFFIXES = setOf("local", "lan", "home", "internal", "localdomain", "localhost", "arpa", "test")
    }
}
