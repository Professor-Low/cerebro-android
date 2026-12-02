package life.cerebro.android.core

import java.net.URI

/** How `GET /api/remote-access/session` logged the web view in (CONTRACT.md, "Web session bootstrap"). */
object SessionBootstrap {
    sealed interface Outcome {
        /** 3xx: raw `Set-Cookie` values to copy into the WebView's cookie store, then load [landing]. */
        data class Cookies(val setCookies: List<String>, val landing: String) : Outcome
        /** 200 text/html: a page that writes the token into localStorage and redirects; load it at the server origin. */
        data class Html(val html: String, val baseUrl: String) : Outcome
        data object Unauthorized : Outcome
        data class Failed(val status: Int) : Outcome
    }

    const val RETURN_PATH = "/"

    /** [header] returns every value of a (case-insensitive) response header. */
    fun classify(status: Int, header: (String) -> List<String>, body: String, serverUrl: String): Outcome = when (status) {
        in 300..399 -> Outcome.Cookies(header("Set-Cookie"), landing(header("Location").firstOrNull(), serverUrl))
        in 200..299 -> {
            val type = header("Content-Type").firstOrNull().orEmpty().lowercase()
            if (type.isEmpty() || type.contains("text/html")) Outcome.Html(body, originUrl(serverUrl)) else Outcome.Failed(status)
        }
        401, 403 -> Outcome.Unauthorized
        else -> Outcome.Failed(status)
    }

    /** Resolves the redirect target, refusing to leave the server's origin. */
    fun landing(location: String?, serverUrl: String): String {
        val root = originUrl(serverUrl) + "/"
        if (location.isNullOrBlank()) return root
        val target = try {
            URI(root).resolve(location.trim()).toString()
        } catch (_: Exception) {
            return root
        }
        return if (sameOrigin(target, serverUrl)) target else root
    }

    /** `scheme://host[:port]`, no path and no trailing slash. */
    fun originUrl(url: String): String {
        val p = UrlParts.parse(url) ?: return url.trimEnd('/')
        return p.scheme.lowercase() + "://" + p.host.lowercase() + (p.port?.let { ":$it" } ?: "")
    }

    fun sameOrigin(a: String, b: String): Boolean {
        val pa = UrlParts.parse(a) ?: return false
        val pb = UrlParts.parse(b) ?: return false
        if (pa.authority == null || pb.authority == null) return false
        fun port(p: UrlParts): Int? = p.port ?: when (p.scheme.lowercase()) {
            "https" -> 443
            "http" -> 80
            else -> null
        }
        return pa.scheme.equals(pb.scheme, ignoreCase = true) &&
            pa.host.equals(pb.host, ignoreCase = true) &&
            port(pa) == port(pb)
    }

    /** The cookie's name, for logging and tests (`name=value; attrs`). */
    fun cookieName(setCookie: String): String = setCookie.substringBefore(';').substringBefore('=').trim()

    fun cookieValue(setCookie: String): String = setCookie.substringBefore(';').substringAfter('=', "").trim()
}
