# Google Play: policy notes, permission text and Data Safety

Everything Play Console asks for that isn't code. Copy the text blocks as they are.

## Minimum functionality (why this isn't "just a web view")

Play rejects apps that only wrap a website. Cerebro Companion is a client for software the user runs on their own
computer, and it does real native work around that:

1. **QR pairing with the camera** (CameraX + an on-device barcode model) plus deep links (`cerebro://pair`) and App
   Links (`https://www.cerebro.life/pair`), with strict link validation (tailnet-only servers, single-use codes).
2. **A per-device credential sealed in the Android Keystore**, optionally behind the screen lock / a strong biometric
   (BiometricPrompt). The credential is never visible to the web content and never backed up.
3. **A native approval flow**: after pairing, the computer must click Allow; the app waits, polls and explains.
4. **Tailscale awareness**: detects whether this device is on a tailnet, a two-step setup guide, an offline screen
   ("Is Tailscale on?") with Get / Open Tailscale, and automatic reconnect when the user comes back.
5. **Native Settings**: server, this device, the list of every paired device, screen-lock toggle, notification state,
   unpair with server-side revocation, version, support and privacy links.
6. **Push notifications** (FCM) with tap routing into the right page.
7. **OS integration the web can't do**: downloads to the share sheet or the Downloads folder, the camera and file
   pickers for uploads, microphone/camera grants for voice and video, Custom Tabs for outside links, JS dialogs,
   pull-to-refresh, a two-finger press-and-hold that opens native Settings, and a `window.CerebroNative` bridge.

Reviewers can't reach a home server. Without a demo server, add this to **App access**: "The app connects to Cerebro,
desktop software the user runs on their own computer over their private Tailscale network. To review: install
Cerebro desktop, open Settings → Remote Access and scan the QR code, or tap *Enter server address manually* and paste
the pairing link." If a public demo server exists later, give its address and a pairing code there instead.

## Permissions: justification text

| Permission | When it's asked | Text for Play Console / the store listing |
|---|---|---|
| `CAMERA` | When the pair screen first shows the scanner; again only if a page asks for a photo or video | "Used to scan the pairing QR code shown by Cerebro on your computer, and to take photos or video you choose to send to your own Cerebro. Images are processed on the device or sent only to your own computer." |
| `RECORD_AUDIO` | Only when your Cerebro page asks for the microphone (voice input) | "Used only when you start voice input in Cerebro. Audio goes directly to your own computer over your private network." |
| `POST_NOTIFICATIONS` | Once, right after pairing | "Lets your Cerebro notify you when something needs your attention." |
| `USE_BIOMETRIC` | Never prompted as a permission; the prompt appears at launch when the lock is on | "Lets you lock Cerebro Companion behind your fingerprint, face or screen lock." |
| `INTERNET`, `ACCESS_NETWORK_STATE` | Install time | Connects to your own computer; detects whether Tailscale is on. |

`MODIFY_AUDIO_SETTINGS` comes with WebRTC audio (routing to the speaker). Merged in by libraries:
`USE_FINGERPRINT` (androidx.biometric, for Android 9), `WAKE_LOCK` and `com.google.android.c2dm.permission.RECEIVE`
(Firebase Messaging). No location, contacts, storage, phone or SMS
permissions. Saving to Downloads uses MediaStore (no storage permission). The app queries one package
(`com.tailscale.ipn`) to offer "Open Tailscale".

**Cleartext traffic.** The network security config allows plain HTTP because a Cerebro server is usually
`http://100.x.y.z:59000` on the user's tailnet: Tailscale already encrypts that hop with WireGuard, and a tailnet IP
can't get a public certificate. Pairing links (v2) only accept tailnet addresses (100.64.0.0/10 or `*.ts.net` over HTTPS).

## Data Safety form

The developer runs no servers and receives nothing: the app talks only to the user's own computer, chosen by the
user, which Google counts as not collected ("sent directly to a server the user controls and chooses"). Nothing from
pairing, the credential or the web content is collected.

The one exception is push. The 1.0 bundle includes the Firebase config, so Firebase Cloud Messaging creates a Firebase
installation ID and a registration token on the device, and Google processes them to deliver notifications. Answer:

| Question | Answer |
|---|---|
| Does your app collect or share any of the required user data types? | **Yes** |
| Data type | **Device or other IDs** (only) |
| Collected / shared | Collected, **not shared** |
| Processed ephemerally | No |
| Required or optional | Required (the token is how the user's computer reaches the phone) |
| Purpose | **App functionality** (push notifications) |
| Encrypted in transit | Yes (WireGuard via Tailscale; HTTPS for `*.ts.net` and Google) |
| Users can request deletion | Yes. Unpair in Settings erases everything on the phone and revokes it on the computer |

No analytics, no ads, no crash reporting SDKs, no advertising ID (the merged manifest has no `AD_ID` permission).
If you'd rather answer "No data collected", build without `app/google-services.json` (push off, Settings says so).

## Content rating, target audience, ads

- Content rating questionnaire: utility / productivity, no user-generated content shown to others, no violence etc.
  It is a client for the user's own software. Expected rating: Everyone.
- Target audience: 18+ (it's a remote for desktop software; avoids the Families policy).
- Ads: No.
- Government / financial / health features: none.

## Store listing (draft)

- **App name:** Cerebro Companion
- **Short description (80):** Your Cerebro, in your pocket. Pair by QR and reach it over your private tailnet.
- **Full description:** Cerebro Companion connects your phone or tablet to Cerebro running on your own computer.
  Scan the QR code from Cerebro → Settings → Remote Access, confirm on your computer, and your Cerebro opens here,
  signed in. The connection runs over Tailscale, so nothing is exposed to the internet and nothing passes through our
  servers. Lock it behind your fingerprint, see every paired device, get notifications, unpair any time.
  Requires Cerebro desktop and a free Tailscale account.
- **Category:** Productivity. **Contact:** support address from cerebro.life/contact. **Privacy policy:** https://cerebro.life/privacy
- **Hi-res icon:** `docs/store/icon-512.png`. **Feature graphic** (1024×500) and phone/tablet screenshots: from the
  `emulator-screenshots` CI artifact; Play wants at least 2 phone shots plus 7" and 10" tablet shots for tablet listing.

## Before upload

- Play Console → create app `life.cerebro.android` → enroll in **Play App Signing** (default) → upload
  `cerebro-companion-1.0.0.aab` (signed with the upload key) to Internal testing first.
- Copy **App signing key certificate → SHA-256** from Play Console → App integrity into `docs/assetlinks.json` (replace
  `PLAY_APP_SIGNING_KEY_SHA256_FROM_PLAY_CONSOLE`), then publish that file at
  `https://www.cerebro.life/.well-known/assetlinks.json` (cerebro-life-website), served as `application/json` with no
  redirect. Only `www` is auto-verified (the QR uses www; the apex redirects, which the verifier doesn't follow).
  Check with `adb shell pm verify-app-links --re-verify life.cerebro.android` then `pm get-app-links life.cerebro.android`.
  Without it the QR link opens the browser page, whose "Open Companion" button (`cerebro://pair`) still works.
