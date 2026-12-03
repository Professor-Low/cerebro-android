package life.cerebro.android.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import okhttp3.Call
import okhttp3.CookieJar
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.net.UnknownServiceException
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException

/** Why talking to the server failed at the transport level (Tailscale off, server down, DNS). */
enum class Unreachable { TIMED_OUT, CANNOT_CONNECT, CANNOT_FIND_HOST, SECURE_CONNECTION_FAILED, CLEARTEXT_BLOCKED, OTHER }

sealed class CerebroApiException(message: String? = null) : Exception(message) {
    /** 401: the pairing token is bad/used, or this device's credential was revoked. */
    data class Unauthorized(val error: String?) : CerebroApiException(error)
    /** 403 `approval_pending`: paired, but the computer hasn't clicked Allow yet (CONTRACT-v2 §5). */
    data object ApprovalPending : CerebroApiException("approval_pending") { private fun readResolve(): Any = ApprovalPending }
    data class Http(val status: Int, val error: String?) : CerebroApiException("HTTP $status $error")
    data object InvalidResponse : CerebroApiException("invalid response") { private fun readResolve(): Any = InvalidResponse }
    data class NetworkFailure(val kind: Unreachable) : CerebroApiException(kind.name)
}

/** The pairing API (CONTRACT.md). One instance per server. Never stores or sends cookies. */
class CerebroClient(val serverUrl: String, private val http: OkHttpClient = sharedHttp) {
    private val noRedirects = http.newBuilder().followRedirects(false).followSslRedirects(false).build()

    fun endpoint(path: String): String = serverUrl.trimEnd('/') + "/api/remote-access/" + path

    // ---- Contract calls

    suspend fun pair(body: PairRequest): PairResponse =
        send("POST", "pair", ContractJson.encodeToString(PairRequest.serializer(), body), null, PairResponse.serializer())

    suspend fun whoami(credential: String): WhoAmIResponse =
        send("GET", "whoami", null, credential, WhoAmIResponse.serializer())

    suspend fun devices(credential: String): List<PairedDevice> =
        send("GET", "devices", null, credential, DevicesResponse.serializer()).devices

    suspend fun revoke(deviceId: String, credential: String) {
        sendNoContent("DELETE", "devices/${escape(deviceId)}", null, credential)
    }

    suspend fun registerPushToken(deviceId: String, fcmToken: String, credential: String) {
        val body = ContractJson.encodeToString(PushTokenRequest.serializer(), PushTokenRequest(fcmToken))
        sendNoContent("POST", "devices/${escape(deviceId)}/push-token", body, credential)
    }

    /** `GET /session?return=/` without following its redirect, so the Set-Cookie on the 3xx is ours to read. */
    suspend fun bootstrapSession(credential: String, returnPath: String = SessionBootstrap.RETURN_PATH): SessionBootstrap.Outcome {
        val url = endpoint("session").toHttpUrlOrNull()?.newBuilder()?.addQueryParameter("return", returnPath)?.build()
            ?: throw CerebroApiException.NetworkFailure(Unreachable.OTHER)
        val req = Request.Builder().url(url)
            .header("Authorization", "Bearer $credential")
            .header("Accept", "text/html")
            .build()
        return perform(noRedirects.newCall(req)) { r ->
            SessionBootstrap.classify(
                status = r.code,
                header = { name -> r.headers(name) },
                body = r.body.string(),
                serverUrl = serverUrl,
            )
        }
    }

    // ---- Plumbing

    private fun request(method: String, path: String, json: String?, credential: String?): Request {
        val url = endpoint(path).toHttpUrlOrNull() ?: throw CerebroApiException.NetworkFailure(Unreachable.OTHER)
        val b = Request.Builder().url(url).header("Accept", "application/json")
        if (credential != null) b.header("Authorization", "Bearer $credential")
        val body = json?.toRequestBody(JSON)
        b.method(method, body ?: if (method == "POST") ByteArray(0).toRequestBody(null) else null)
        return b.build()
    }

    private suspend fun <R> send(method: String, path: String, json: String?, credential: String?, out: KSerializer<R>): R {
        val text = checked(request(method, path, json, credential))
        return try {
            ContractJson.decodeFromString(out, text)
        } catch (_: SerializationException) {
            throw CerebroApiException.InvalidResponse
        } catch (_: IllegalArgumentException) {
            throw CerebroApiException.InvalidResponse
        }
    }

    private suspend fun sendNoContent(method: String, path: String, json: String?, credential: String?) {
        checked(request(method, path, json, credential))
    }

    private suspend fun checked(req: Request): String = perform(http.newCall(req)) { r ->
        val text = r.body.string()
        if (r.code !in 200..299) {
            val err = try {
                ContractJson.decodeFromString(ApiErrorBody.serializer(), text).error
            } catch (_: Exception) {
                null
            }
            if (r.code == 401) throw CerebroApiException.Unauthorized(err)
            if (r.code == 403 && err == "approval_pending") throw CerebroApiException.ApprovalPending
            throw CerebroApiException.Http(r.code, err)
        }
        text
    }

    private suspend fun <T> perform(call: Call, read: (Response) -> T): T = withContext(Dispatchers.IO) {
        try {
            call.execute().use(read)
        } catch (e: CerebroApiException) {
            throw e
        } catch (e: IOException) {
            throw CerebroApiException.NetworkFailure(classify(e))
        }
    }

    companion object {
        private val JSON = "application/json".toMediaType()

        val sharedHttp: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .cookieJar(CookieJar.NO_COOKIES)
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(15, TimeUnit.SECONDS)
                .writeTimeout(15, TimeUnit.SECONDS)
                .callTimeout(20, TimeUnit.SECONDS)
                .build()
        }

        private fun escape(s: String): String =
            java.net.URLEncoder.encode(s, "UTF-8").replace("+", "%20")

        fun classify(e: IOException): Unreachable = when (e) {
            is SocketTimeoutException -> Unreachable.TIMED_OUT
            is UnknownHostException -> Unreachable.CANNOT_FIND_HOST
            is NoRouteToHostException, is ConnectException -> Unreachable.CANNOT_CONNECT
            is SSLException -> Unreachable.SECURE_CONNECTION_FAILED
            is UnknownServiceException -> Unreachable.CLEARTEXT_BLOCKED
            is InterruptedIOException -> Unreachable.TIMED_OUT   // OkHttp's call timeout
            else -> Unreachable.OTHER
        }
    }
}
