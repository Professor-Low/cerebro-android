# Pairing contract: the Android additions

The Android app speaks the same pairing API as the iOS app: `CONTRACT.md` v0.1 plus `CONTRACT-v2.md` (the
`https://www.cerebro.life/pair#v=2&…` QR, tailnet-only `u`, the approval wait). Two things differ, both already on the
desktop's `main` (Cerebro-life-desktop PR #505, `backend-src/routers/remote_access.py`).

## 1. `POST /api/remote-access/pair`: `platform: "android"`

```json
{"pairing_token": "…", "device_name": "Alex's Pixel 9", "platform": "android", "app_version": "1.0.0"}
```

No other change. `push_public_key` is not sent (end-to-end push encryption is a later phase on both platforms).

## 2. `POST /api/remote-access/devices/{id}/push-token`: the FCM form

Auth: the device's own credential (or a desktop session). Two body forms; the `fcm_token` key selects FCM.

| Form | Body | Stored as |
|---|---|---|
| APNs (iOS, unchanged) | `{"apns_token": "<hex>", "environment": "sandbox" \| "production"}` | `apns_token` (lowercased), `apns_environment` |
| **FCM (Android)** | `{"fcm_token": "<token>", "platform": "android"}` | `fcm_token`, exactly as given (case kept) |

Validation (desktop and `tools/mock-server.py` agree):

| Request | Response |
|---|---|
| valid FCM body | `204`, token stored. APNs fields on the same device are left alone |
| `fcm_token` not matching `[A-Za-z0-9_:.\-]{32,4096}` | `400 {"error": "invalid_fcm_token"}` |
| `platform` missing or not `"android"` | `400 {"error": "invalid_platform"}` |
| both `fcm_token` and `apns_token` | `400 {"error": "ambiguous_push_token"}` |
| unknown device | `404 {"error": "not_found"}` |
| no / bad credential, another device's id | `401 not_authenticated` / `403 forbidden` |

Tokens are stored only. Nothing sends pushes yet on either platform, and tokens never appear in `GET /devices`.

The app uploads the token after every unlock when it changed (or the server, device or credential changed), and
again from `FirebaseMessagingService.onNewToken` when FCM rotates it.

## 3. Notification payload (for the future sender)

The app shows data messages itself and routes their tap. A sender should use:

```json
{"message": {"token": "<fcm_token>", "data": {"title": "Cerebro", "body": "Your report is ready", "url": "/chat/123"}}}
```

`url` is resolved against the paired server and opened in the web view only when it's same-origin (the frontend's
`window.cerebroOpenNotifUrl(url)` if it exists, else a navigation). This matches the iOS `PushRegistrar`.
A `notification` block also works: Android draws it while the app is in the background, and the `url` data key arrives
on the launch intent.

## Verified

- `MockServerIntegrationTest` (JVM, real `CerebroClient`) walks pair → approve → whoami → devices → FCM token →
  invalid FCM token (`400 invalid_fcm_token`) → session bootstrap → revoke against `tools/mock-server.py` in both
  session modes (CI), and against the desktop's own `routers/remote_access.py` from `main`, served on loopback with a
  throwaway device store (Dec 2 2026, 1/1 passed).
