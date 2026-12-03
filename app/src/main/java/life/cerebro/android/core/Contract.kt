package life.cerebro.android.core

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeParseException

// Pairing API contract v0.1 + v0.2 (CONTRACT.md, CONTRACT-v2.md) and the Android push-token form
// (docs/CONTRACT-ANDROID.md). Field names are the wire names.

val ContractJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    explicitNulls = false
}

@Serializable
data class PairRequest(
    @SerialName("pairing_token") val pairingToken: String,
    @SerialName("device_name") val deviceName: String,
    @SerialName("app_version") val appVersion: String,
    @SerialName("push_public_key") val pushPublicKey: String? = null,
    val platform: String = "android",
)

@Serializable
data class PairResponse(
    @SerialName("device_id") val deviceId: String,
    val credential: String,
    @SerialName("server_name") val serverName: String,
    @SerialName("server_url") val serverUrl: String,
)

@Serializable
data class WhoAmIResponse(
    @SerialName("device_id") val deviceId: String,
    @SerialName("device_name") val deviceName: String,
    @SerialName("server_name") val serverName: String,
)

@Serializable
data class PairedDevice(
    @SerialName("device_id") val deviceId: String,
    @SerialName("device_name") val deviceName: String,
    val platform: String,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("last_seen_at") val lastSeenAt: String? = null,
    @SerialName("app_version") val appVersion: String? = null,
) {
    val lastSeen: Instant? get() = lastSeenAt?.let(ContractDate::parse)
}

@Serializable
data class DevicesResponse(val devices: List<PairedDevice>)

/** `POST /devices/{id}/push-token`, FCM form. The APNs form (`apns_token` + `environment`) is iOS only. */
@Serializable
data class PushTokenRequest(
    @SerialName("fcm_token") val fcmToken: String,
    val platform: String = "android",
)

@Serializable
data class ApiErrorBody(val error: String? = null)

/** The backend is Python; timestamps may or may not carry fractional seconds or a zone. */
object ContractDate {
    fun parse(s: String): Instant? {
        try {
            return OffsetDateTime.parse(s).toInstant()
        } catch (_: DateTimeParseException) {
        }
        return try {
            // Naive timestamps (no offset) are treated as UTC.
            LocalDateTime.parse(s).toInstant(ZoneOffset.UTC)
        } catch (_: DateTimeParseException) {
            null
        }
    }
}
