package life.cerebro.android.core

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** Wire format of CONTRACT.md v0.1 + the Android push-token form. If these fail, the app and the desktop disagree. */
class ContractTest {
    private fun json(s: String): JsonObject = ContractJson.parseToJsonElement(s).jsonObject

    @Test fun pairRequestKeys() {
        val body = json(ContractJson.encodeToString(PairRequest.serializer(),
            PairRequest(pairingToken = "tok", deviceName = "Alex's Pixel", appVersion = "1.0.0")))
        assertEquals(setOf("pairing_token", "device_name", "platform", "app_version"), body.keys)
        assertEquals("tok", body["pairing_token"]!!.jsonPrimitive.content)
        assertEquals("Alex's Pixel", body["device_name"]!!.jsonPrimitive.content)
        assertEquals("android", body["platform"]!!.jsonPrimitive.content)
        assertEquals("1.0.0", body["app_version"]!!.jsonPrimitive.content)
    }

    @Test fun pairRequestIncludesPushKeyWhenPresent() {
        val body = json(ContractJson.encodeToString(PairRequest.serializer(),
            PairRequest(pairingToken = "t", deviceName = "d", appVersion = "1", pushPublicKey = "BASE64")))
        assertEquals("BASE64", body["push_public_key"]!!.jsonPrimitive.content)
    }

    @Test fun pairResponse() {
        val r = ContractJson.decodeFromString(PairResponse.serializer(),
            """{"device_id":"dev_8c1e","credential":"c_secret","server_name":"Desk","server_url":"http://100.64.0.1:59000","approval":"pending"}""")
        assertEquals(PairResponse("dev_8c1e", "c_secret", "Desk", "http://100.64.0.1:59000"), r)
    }

    @Test fun whoAmI() {
        assertEquals(WhoAmIResponse("dev_1", "Pixel", "Desk"),
            ContractJson.decodeFromString(WhoAmIResponse.serializer(), """{"device_id":"dev_1","device_name":"Pixel","server_name":"Desk"}"""))
    }

    @Test fun devicesToleratesNullsAndExtraFields() {
        val r = ContractJson.decodeFromString(DevicesResponse.serializer(), """
        {"devices":[
          {"device_id":"dev_1","device_name":"iPhone","platform":"ios","created_at":"2026-11-22T19:00:00.123456+00:00",
           "last_seen_at":"2026-11-22T20:00:00Z","app_version":"0.1.0","extra":true},
          {"device_id":"dev_2","device_name":"Pixel","platform":"android","created_at":null,"last_seen_at":null,"app_version":null}
        ]}
        """)
        assertEquals(listOf("dev_1", "dev_2"), r.devices.map { it.deviceId })
        assertNotNull(r.devices[0].lastSeen)
        assertNull(r.devices[1].lastSeen)
        assertNull(r.devices[1].appVersion)
    }

    @Test fun pushTokenRequestIsTheFcmForm() {
        val body = json(ContractJson.encodeToString(PushTokenRequest.serializer(), PushTokenRequest("fcm:abc")))
        assertEquals(JsonObject(mapOf("fcm_token" to JsonPrimitive("fcm:abc"), "platform" to JsonPrimitive("android"))), body)
    }

    @Test fun errorBody() {
        assertEquals("invalid_or_expired_token",
            ContractJson.decodeFromString(ApiErrorBody.serializer(), """{"error":"invalid_or_expired_token"}""").error)
        assertNull(ContractJson.decodeFromString(ApiErrorBody.serializer(), """{"detail":"x"}""").error)
    }

    @Test fun contractDates() {
        assertNotNull(ContractDate.parse("2026-11-22T19:00:00Z"))
        assertNotNull(ContractDate.parse("2026-11-22T19:00:00.123Z"))
        assertNotNull(ContractDate.parse("2026-11-22T19:00:00+00:00"))
        assertNotNull(ContractDate.parse("2026-11-22T19:00:00.123456"))
        assertNull(ContractDate.parse("yesterday"))
        assertEquals(ContractDate.parse("2026-11-22T19:00:00Z"), ContractDate.parse("2026-11-22T19:00:00"))
    }
}
