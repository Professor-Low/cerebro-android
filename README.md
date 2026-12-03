# Cerebro Companion for Android

A native Kotlin shell around your own Cerebro. It pairs with the desktop app by QR code, keeps a per-device credential
in the Android Keystore behind your screen lock, and runs the Cerebro frontend unmodified in a WebView over your
Tailscale network. It is the Android counterpart of the Cerebro iOS companion and behaves the same way.

- Android 9+ (minSdk 28), target/compile SDK 37, phones and tablets, Kotlin + Jetpack Compose (Material 3)
- Package `life.cerebro.android`, app name "Cerebro Companion"
- Pairing API: `CONTRACT.md` v0.1 + `CONTRACT-v2.md`, plus the FCM push-token form in [docs/CONTRACT-ANDROID.md](docs/CONTRACT-ANDROID.md)
- Works with any Cerebro desktop. No accounts, no analytics, no servers of ours in the path

## Architecture

```
 Launch
   │  SharedPreferences "record" (Keystore AES, no prompt)
   ├── none ─────────────────────────────────────────────► PairScreen ◄──── 401 anywhere / Unpair
   │                                                           │ QR scan · manual entry · cerebro:// · App Link
   ▼                                                           ▼
 BiometricPrompt (strong biometric or screen lock)       PairConfirmSheet ── POST /pair ──► Keystore save
   │  RSA-OAEP key bound to that unlock opens the credential   │          (+ POST_NOTIFICATIONS ask)
   ▼                                                           │
 GET /whoami ── 403 approval_pending ──► AwaitingApproval (polls every 2 s, 10 min)
   │      └──── unreachable ──► UnreachableScreen ("Is Tailscale on?", Retry; auto-retry on resume)
   │ 200
   ▼
 WebShell (WebView, persistent CookieManager + DOM storage)
   GET /session?return=/ (redirects off) ─┬─ 3xx + Set-Cookie → CookieManager → load landing (same origin only)
                                          └─ 200 text/html    → loadDataWithBaseURL at the server origin (localStorage)
 FCM token → POST /devices/{id}/push-token {"fcm_token", "platform": "android"}   (only when built with Firebase config)
```

| Path | What it does |
|---|---|
| `core/PairingLink.kt` | Parses `cerebro://pair?v=1&u=&t=&n=`, v2 (`https://www.cerebro.life/pair#v=2&…`, `cerebro://pair?v=2&…`) and the manual "address + pasted code" form. Same rules as iOS, every iOS test case ported |
| `core/UrlParts.kt` | A strict URL splitter, so link validation matches iOS `URLComponents` instead of `java.net.URI`'s quirks |
| `core/Contract.kt` | kotlinx.serialization types for every contract endpoint |
| `core/CerebroClient.kt` | OkHttp client (no cookies, 15 s timeouts); maps 401 / 403 `approval_pending` / HTTP errors / transport failures |
| `core/SessionBootstrap.kt` | Classifies the `/session` response (cookie vs localStorage); same-origin guard on redirects |
| `core/TailscaleStatus.kt`, `app/TailscaleProbe.kt` | Is this device on a tailnet? A VPN network or an up interface with 100.64.0.0/10 (not on mobile data: carrier NAT) or `fd7a:115c:a1e0::/48`. Get / Open Tailscale |
| `app/CredentialStore.kt` | The pairing in app-private prefs: record + unprotected credential under a Keystore AES-GCM key; a protected credential under an auth-bound Keystore RSA key. Never backed up |
| `app/DeviceAuth.kt` | BiometricPrompt: `BIOMETRIC_STRONG or DEVICE_CREDENTIAL` (Android 11+), `BIOMETRIC_WEAK or DEVICE_CREDENTIAL` (9-10) |
| `app/AppModel.kt` | The launch → lock → whoami → (approval wait) → web / pair state machine, unpair, lock toggle |
| `push/` | FCM registration, token upload, notification channel, tap routing (same-origin `url` only) |
| `web/WebShellController.kt` | WebView host: bootstrap, pull-to-refresh, Custom Tabs for outside links, JS dialogs, file inputs + camera, getUserMedia grants, downloads → Share / Save to Downloads, `window.CerebroNative` bridge, two-finger hold |
| `ui/` | Compose screens: pair (CameraX + ML Kit bundled barcode model), manual entry, confirm, lock, approval wait, offline, Settings |
| `app/src/test/` | JVM tests: link parsing, contract codables, client vs MockWebServer, session bootstrap, Tailscale classifier, and the whole contract against the mock server |
| `app/src/androidTest/` | Emulator end to end against the mock server (UiAutomator), with screenshots |
| `tools/mock-server.py` | In-memory contract server + test page (stdlib only), from the iOS repo, plus the FCM push-token form |

### Native features (the Play "minimum functionality" defense)
QR pairing with the camera, screen-lock gate on a Keystore credential, native Settings (server, this device, paired
devices list, lock toggle, notification status, unpair with server-side revocation, version), push notifications,
offline screen with Tailscale guidance, Share / Save to Downloads, camera + microphone for the user's own pages.
Details and the Play Console text: [docs/PLAY-POLICY.md](docs/PLAY-POLICY.md).

**Opening Settings:** press and hold with **two fingers** anywhere on the web view. A one-time tip explains this on
first launch. Settings is also a gear on the offline screen, and the frontend can call
`window.CerebroNative.openSettings()` (`CerebroNative.platform === 'android'`).

## Pairing links, App Links and the approval wait

The desktop's QR encodes a web page (CONTRACT-v2 §1), so a phone without the app still gets setup steps:

    https://www.cerebro.life/pair#v=2&u=<server url>&t=<token>&n=<name>&p=<provider>

Everything after `#` is a URL fragment, which browsers never send to cerebro.life. With the app installed and the
site's `assetlinks.json` published, Android opens the link straight in the app (App Link, `www` auto-verified).
Without it the page's "Open Companion" button uses `cerebro://pair?v=1&…`, which the app always handles.

What `PairingLink` accepts (identical to iOS):

| Link | Rules |
|---|---|
| `cerebro://pair?v=1&…` | Any http/https server (the confirm sheet warns off-tailnet). A missing `v` means 1. Repeated keys: last wins |
| `https://www.cerebro.life/pair#…`, `https://cerebro.life/pair#…`, `cerebro://pair?v=2&…` | v2. https only for the page, host exactly one of the two, path exactly `/pair` (or `/pair/`), no userinfo or port; params only from the fragment (`+` = space, percent-decoded); a missing `v` on the page means 2; any repeated key is rejected |
| v2 `u` (server) | `http(s)://` + a 100.64.0.0/10 IPv4 (no leading-zero octets), or `https://<name>.ts.net`; optional port. No userinfo, `%`, `\` or brackets in the authority; query/fragment dropped. LAN, loopback, public hosts, IPv6, `javascript:`/`file:`/`data:` are rejected |
| v2 `t`, `n`, `p` | `t` must be base64url (≤ 256 chars). `n` is trimmed to 80 characters and only shown as text. `p` is kept only if it is one of `google microsoft github apple passkey oidc` |
| v3 and up | "This pairing code is from a newer Cerebro. Update the app." |

**Approval wait.** After `POST /pair` the computer keeps the new device pending until someone clicks **Allow** there.
The app shows "Confirm on your computer" and polls `GET /whoami` every 2 s: 403 `approval_pending` keeps waiting, 200
opens the web view, 401 (denied or expired) or 10 minutes after pairing goes back to the pair screen with "Your
computer didn't allow this phone. Scan a new code to try again." Network errors keep waiting. Cancel erases the
pairing on the phone. A relaunch mid-wait lands back on the same screen.

**No reply.** A `/pair` that times out or can't connect says "Your computer didn't reply in time…". The computer may
have saved that pairing anyway (spending the single-use code), so a 401 later in the same session says the code was
already used.

## Tailscale on the pair screen

The pair screen is a two-step guide above the scanner: **1 Turn on Tailscale** (Get Tailscale → Play Store
`com.tailscale.ipn`, Open Tailscale; a green check once this device has a tailnet address) and **2 Scan the code on
your computer**. Detection is re-read on resume and every 2 s while the pair screen is up. It is a hint only: the
scanner and manual entry always work. The confirm sheet warns before Pair when Tailscale looks off (except for public
https servers), and the offline screen carries the same two buttons and retries by itself when you come back.

Debug builds take an intent extra `tailscaleOverride` (`on`/`off`) to fake either state (emulators have no tailnet).

## Security model

- The credential is sealed by the Android Keystore and never leaves the device. Backup and device-to-device transfer
  exclude all app data, so a restored phone has to pair again.
- With **Require screen lock** on (the default whenever a screen lock exists), the credential is encrypted to an
  auth-bound RSA key: opening it needs a strong biometric or the screen lock within the last 30 s, and the key dies if
  the screen lock is removed (the app then asks to pair again). Sealing uses only the public key, so pairing never
  fails for want of a prompt.
- The WebView never sees the bearer credential, only the session the server hands out at `/session`. Outside links
  open in Custom Tabs; `intent:` links become plain VIEW intents (no components, no extras). The JS bridge and the
  document-start script are origin-scoped to the paired server.
- Plain HTTP is allowed because tailnet servers are `http://100.x.y.z:59000`; Tailscale encrypts that hop. v2 links
  only accept tailnet addresses.

## Build

```bash
./gradlew testDebugUnitTest lintDebug assembleDebug     # JDK 17, Android SDK with platforms;android-37.1
```

On an ARM64 Linux host, pass a native aapt2: `-Pandroid.aapt2FromMavenOverride=/path/to/arm64/aapt2`.

**CI** (`.github/workflows/android.yml`, every push and PR):
- *Unit tests + lint + mock-server integration*: all JVM tests, lint, a debug build, then `MockServerIntegrationTest`
  walks the full contract with the real client against `tools/mock-server.py` in cookie mode and in localStorage mode
  with manual approval.
- *Emulator end to end*: a KVM x86_64 emulator (API 35) runs `PairingFlowTest` against three mock servers on the
  runner: manual pairing, confirm, "Confirm on your computer" (auto-Allow after 15 s), signed-in web view, Settings by
  the two-finger hold and by the JS bridge, a JS alert, relaunch with the saved credential, Unpair (server-side
  DELETE), relaunch stays unpaired, a v3 code, a device revoked from the computer, the offline screen, and unpair while
  offline, the screen-lock gate (PIN set on the emulator: relaunch → prompt → cancel → Unlock → PIN; Settings toggle
  off), and, when the build has the Firebase config, that the FCM token reaches the mock. Then the happy path again in
  localStorage mode. A second leg runs the main flow on a Pixel Tablet emulator (the wide layouts). Screenshots of
  every step are in the `emulator-screenshots-phone` and `emulator-screenshots-tablet` artifacts.

**Release** (`.github/workflows/release.yml`, on main): builds `bundleRelease`, signs it with the upload key from
GitHub secrets, verifies the signature and uploads `cerebro-companion-<version>.aab`. Locally, put a
`keystore.properties` (storeFile, storePassword, keyAlias, keyPassword) in the repo root (git-ignored) or set
`CEREBRO_UPLOAD_STORE_FILE` / `_STORE_PASSWORD` / `_KEY_ALIAS` / `_KEY_PASSWORD`, then `./gradlew bundleRelease`.

## Mock server

```bash
python3 tools/mock-server.py --port 59100                              # cookie session mode
python3 tools/mock-server.py --port 59100 --session-mode localstorage
python3 tools/mock-server.py --port 59100 --approval 15                # the "computer" clicks Allow after 15 s
```

It prints a `cerebro://pair?...` link valid for 10 minutes, single use; get a new one with
`curl -X POST -H 'Authorization: Bearer desktop' http://<ip>:59100/api/remote-access/init`. From an emulator the
host is `--server-url http://10.0.2.2:59100`. Paste the link into "Enter server address manually", or
`adb shell am start -d '<link>'`.

## What you supply

| Item | Where |
|---|---|
| **Firebase config** for push | In place (Firebase project `cerebro-companion`). Local builds: `app/google-services.json` (git-ignored). CI: the `GOOGLE_SERVICES_JSON` secret, written into the emulator and release jobs. To rotate: `gh secret set GOOGLE_SERVICES_JSON -R Professor-Low/cerebro-android < google-services.json`. The Google Services plugin is applied only when the file exists; a build without it has push off and Settings says "Not available". |
| **Play App Signing key SHA-256** | Play Console → App integrity, after the first upload. Put it in `docs/assetlinks.json` and publish that at `https://www.cerebro.life/.well-known/assetlinks.json`. The upload key's fingerprint is already in the file. |
| Upload key | Generated; kept outside the repo. CI reads `UPLOAD_KEYSTORE_B64`, `UPLOAD_STORE_PASSWORD`, `UPLOAD_KEY_ALIAS`, `UPLOAD_KEY_PASSWORD`. Losing it means a Play upload-key reset, not a lost app. |

### On-device checklist (what CI can't prove)
- [ ] Scan the QR from Cerebro → Settings → Remote Access → confirm sheet → **Pair** → "Confirm on your computer" → Allow → signed-in web view
- [ ] With push configured: the notification permission prompt after pairing; the desktop's device record gains an `fcm_token`
- [ ] Kill + relaunch → fingerprint / screen-lock prompt → straight into the web view
- [ ] Two-finger hold → Settings; the paired-devices list shows "This phone"; the lock toggle asks for the unlock
- [ ] Outside link → Custom Tab; download → Share / Save to Downloads; file input offers camera + files; voice input asks for the microphone once
- [ ] Turn Tailscale off → relaunch → "Can't reach …" → turn Tailscale on → switch back → reconnects by itself
- [ ] Settings → Unpair → the computer no longer lists the phone → pair screen; relaunch stays unpaired
- [ ] Tap the cerebro.life QR link in the camera app → opens the app (after assetlinks.json is published)

## What's stubbed or not done

| Item | State |
|---|---|
| Push **delivery** | The app registers and uploads the FCM token (with a Firebase config). Nothing sends pushes yet: the desktop only stores tokens. |
| End-to-end encrypted push (`push_public_key`) | Not sent, same as iOS (later phase). |
| App Links verification | Needs the Play app-signing SHA-256 in `assetlinks.json` and the file published on cerebro.life. |
| R8 shrinking | Off for 1.0 so the bundle is the same code CI runs on the emulator. |
| Device-only behaviour | Verified on the emulator: pairing in both session modes, the approval wait, Settings, unpair, offline, the screen-lock gate with a PIN, and FCM token registration (a real Firebase token reaches the mock as `{"fcm_token", "platform": "android"}`). Not verified on hardware yet: camera QR scanning of a real code, BiometricPrompt with a real fingerprint, receiving a push (nothing sends one yet), App Link verification, a real tailnet. |
