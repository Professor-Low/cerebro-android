#!/usr/bin/env python3
"""In-memory mock of the Cerebro pairing API (CONTRACT.md v0.1) plus a dummy frontend page.

Lets the companion apps be tested end to end before the real backend lands. Standard library only.

    python3 tools/mock-server.py                      # http://0.0.0.0:59000, cookie session mode
    python3 tools/mock-server.py --session-mode localstorage --port 59001
    python3 tools/mock-server.py --approval manual    # CONTRACT-v2 §5: new devices wait for Allow
    python3 tools/mock-server.py --approval 15        # ...and the "computer" clicks Allow after 15 s

It prints a fresh cerebro://pair link at startup (and on every POST /api/remote-access/init).
"Desktop session" auth for /init and device management is the header `Authorization: Bearer desktop`.
With --approval, a new device's credential answers only /whoami (403 approval_pending) until
POST /api/remote-access/devices/{id}/approve (or the --approval delay); /deny or 10 minutes deletes it.
"""
import argparse
import base64
import hashlib
import html
import json
import re
import secrets
import socket
import sys
import threading
import time
import uuid
from datetime import datetime, timedelta, timezone
from http.cookies import SimpleCookie
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, quote, urlparse

PAIR_TTL = timedelta(minutes=10)
FCM_TOKEN_RE = re.compile(r"[A-Za-z0-9_:.\-]{32,4096}")  # same bound as the desktop backend
RATE_LIMIT = 10  # /pair attempts per minute per IP
SESSION_COOKIE = "cerebro_session"
TOKEN_KEY = "cerebro_token"  # what the real frontend keeps in localStorage


def now():
    return datetime.now(timezone.utc)


def iso(dt):
    return dt.isoformat().replace("+00:00", "Z")


def b64url(n):
    return base64.urlsafe_b64encode(secrets.token_bytes(n)).rstrip(b"=").decode()


def sha(s):
    return hashlib.sha256(s.encode()).hexdigest()


class State:
    def __init__(self, server_url, server_name, session_mode, approval="none"):
        self.server_url = server_url
        self.approval = approval  # "none" | "manual" | seconds until auto-approve
        self.server_name = server_name
        self.session_mode = session_mode
        self.lock = threading.Lock()
        self.pair_tokens = {}   # sha256(token) -> expires_at
        self.devices = {}       # device_id -> record (incl. credential_hash)
        self.sessions = {}      # session value -> device_id
        self.attempts = {}      # ip -> [timestamps]

    def issue(self):
        token = b64url(32)
        with self.lock:
            self.pair_tokens[sha(token)] = now() + PAIR_TTL
        qr = "cerebro://pair?v=1&u={}&t={}&n={}".format(
            quote(self.server_url, safe=""), token, quote(self.server_name, safe=""))
        return qr, now() + PAIR_TTL

    def device_for_credential(self, credential):
        h = sha(credential)
        with self.lock:
            for dev_id in [k for k, d in self.devices.items() if not d["approved"] and now() >= d["pending_until"]]:
                del self.devices[dev_id]   # nobody clicked Allow in time
                print("[mock] pending %s expired" % dev_id, flush=True)
            for d in self.devices.values():
                if d["credential_hash"] == h:
                    d["last_seen_at"] = iso(now())
                    return d
        return None

    def rate_limited(self, ip):
        t = time.time()
        with self.lock:
            hits = [x for x in self.attempts.get(ip, []) if t - x < 60]
            hits.append(t)
            self.attempts[ip] = hits
            return len(hits) > RATE_LIMIT

    def is_pending(self, d):
        with self.lock:
            if not d["approved"] and d["approve_at"] and now() >= d["approve_at"]:
                d["approved"] = True
                print("[mock] auto-approved %s" % d["device_id"], flush=True)
            return not d["approved"]


PUBLIC_DEVICE_KEYS = ("device_id", "device_name", "platform", "created_at", "last_seen_at", "app_version")


def make_handler(state):
    class Handler(BaseHTTPRequestHandler):
        server_version = "CerebroMock/0.1"

        def log_message(self, fmt, *args):
            sys.stderr.write("[mock] %s %s\n" % (self.address_string(), fmt % args))

        # ---- helpers
        def send_json(self, status, obj=None, headers=None):
            body = b"" if obj is None else json.dumps(obj).encode()
            self.send_response(status)
            if obj is not None:
                self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(body)))
            for k, v in (headers or {}).items():
                self.send_header(k, v)
            self.end_headers()
            self.wfile.write(body)

        def send_html(self, status, text, headers=None):
            body = text.encode()
            self.send_response(status)
            self.send_header("Content-Type", "text/html; charset=utf-8")
            self.send_header("Content-Length", str(len(body)))
            self.send_header("Cache-Control", "no-store")
            for k, v in (headers or {}).items():
                self.send_header(k, v)
            self.end_headers()
            self.wfile.write(body)

        def body_json(self):
            n = int(self.headers.get("Content-Length") or 0)
            if not n:
                return {}
            try:
                return json.loads(self.rfile.read(n))
            except ValueError:
                return None

        def bearer(self):
            h = self.headers.get("Authorization", "")
            return h[7:].strip() if h.startswith("Bearer ") else None

        def is_desktop(self):
            return self.bearer() == "desktop"

        def device(self):
            cred = self.bearer()
            return state.device_for_credential(cred) if cred and cred != "desktop" else None

        def pending(self, d):
            """True (and a 403 sent) when d is paired but not yet allowed on the "computer"."""
            if d and state.is_pending(d):
                self.send_json(403, {"error": "approval_pending"})
                return True
            return False

        def session_device(self):
            cookie = SimpleCookie(self.headers.get("Cookie", ""))
            if SESSION_COOKIE in cookie:
                with state.lock:
                    dev_id = state.sessions.get(cookie[SESSION_COOKIE].value)
                    return state.devices.get(dev_id)
            return None

        # ---- routing
        def do_GET(self):
            url = urlparse(self.path)
            p = url.path
            if p == "/api/remote-access/whoami":
                d = self.device()
                if not d:
                    return self.send_json(401, {"error": "unauthorized"})
                if self.pending(d):
                    return
                return self.send_json(200, {"device_id": d["device_id"], "device_name": d["device_name"],
                                            "server_name": state.server_name})
            if p == "/api/remote-access/devices":
                d = None if self.is_desktop() else self.device()
                if not (self.is_desktop() or d):
                    return self.send_json(401, {"error": "unauthorized"})
                if self.pending(d):
                    return
                with state.lock:
                    devs = [{k: d.get(k) for k in PUBLIC_DEVICE_KEYS} for d in state.devices.values()]
                return self.send_json(200, {"devices": devs})
            if p == "/api/remote-access/session":
                return self.session(parse_qs(url.query).get("return", ["/"])[0])
            if p == "/__mock/devices" and self.is_desktop():
                # Test hook: what the "computer" stored, push tokens included (never part of the contract listing).
                with state.lock:
                    devs = [{k: d.get(k) for k in PUBLIC_DEVICE_KEYS + ("fcm_token", "apns_token")} for d in state.devices.values()]
                return self.send_json(200, {"devices": devs})
            if p == "/download.txt":
                body = b"Downloaded from the Cerebro mock server.\n"
                self.send_response(200)
                self.send_header("Content-Type", "text/plain")
                self.send_header("Content-Disposition", 'attachment; filename="cerebro-mock.txt"')
                self.send_header("Content-Length", str(len(body)))
                self.end_headers()
                return self.wfile.write(body)
            if p in ("/", "/index.html") or not p.startswith("/api/"):
                return self.send_html(200, page(self.session_device()))
            return self.send_json(404, {"error": "not_found"})

        def do_POST(self):
            p = urlparse(self.path).path
            if p == "/api/remote-access/init":
                if not self.is_desktop():
                    return self.send_json(401, {"error": "unauthorized"})
                qr, exp = state.issue()
                print("\n[mock] pairing link:\n  " + qr + "\n", flush=True)
                host = urlparse(state.server_url).hostname or ""
                return self.send_json(200, {"qr": qr, "expires_at": iso(exp), "server_url": state.server_url,
                                            "tailscale": {"running": host.startswith("100."), "ip": host,
                                                          "dns_name": None}})
            if p == "/api/remote-access/pair":
                return self.pair()
            if p == "/__mock/stop" and self.is_desktop():
                # Test hook: the "computer" goes away (UI tests photograph the offline screen).
                self.send_json(204)
                threading.Thread(target=self.server.shutdown, daemon=True).start()
                return
            parts = p.strip("/").split("/")
            if len(parts) == 5 and parts[:3] == ["api", "remote-access", "devices"] and parts[4] == "push-token":
                return self.push_token(parts[3])
            if len(parts) == 5 and parts[:3] == ["api", "remote-access", "devices"] and parts[4] in ("approve", "deny"):
                return self.decide(parts[3], parts[4] == "approve")
            return self.send_json(404, {"error": "not_found"})

        def do_DELETE(self):
            parts = urlparse(self.path).path.strip("/").split("/")
            if len(parts) == 4 and parts[:3] == ["api", "remote-access", "devices"]:
                dev_id = parts[3]
                d = self.device()
                if not (self.is_desktop() or (d and d["device_id"] == dev_id)):
                    return self.send_json(401, {"error": "unauthorized"})
                if self.pending(d):
                    return
                with state.lock:
                    if state.devices.pop(dev_id, None) is None:
                        return self.send_json(404, {"error": "not_found"})
                    for s in [s for s, v in state.sessions.items() if v == dev_id]:
                        del state.sessions[s]
                print("[mock] revoked " + dev_id, flush=True)
                return self.send_json(204)
            return self.send_json(404, {"error": "not_found"})

        # ---- endpoints
        def pair(self):
            if state.rate_limited(self.client_address[0]):
                return self.send_json(429, {"error": "rate_limited"})
            body = self.body_json()
            if not isinstance(body, dict) or not body.get("pairing_token"):
                return self.send_json(400, {"error": "bad_request"})
            h = sha(body["pairing_token"])
            with state.lock:
                exp = state.pair_tokens.pop(h, None)   # single use, even when expired
            if not exp or exp < now():
                return self.send_json(401, {"error": "invalid_or_expired_token"})
            dev_id = "dev_" + str(uuid.uuid4())
            credential = b64url(32)
            with state.lock:
                state.devices[dev_id] = {
                    "device_id": dev_id, "device_name": str(body.get("device_name") or "Unnamed device"),
                    "platform": str(body.get("platform") or "unknown"), "app_version": body.get("app_version"),
                    "push_public_key": body.get("push_public_key"), "created_at": iso(now()), "last_seen_at": iso(now()),
                    "credential_hash": sha(credential), "apns_token": None, "apns_environment": None, "fcm_token": None,
                    "approved": state.approval == "none", "pending_until": now() + PAIR_TTL,
                    "approve_at": (now() + timedelta(seconds=float(state.approval))
                                   if state.approval not in ("none", "manual") else None),
                }
            print("[mock] paired %s (%s)" % (dev_id, body.get("device_name")), flush=True)
            reply = {"device_id": dev_id, "credential": credential,
                     "server_name": state.server_name, "server_url": state.server_url}
            if state.approval != "none":
                reply["approval"] = "pending"
                print("[mock] %s waits for approval: curl -X POST -H 'Authorization: Bearer desktop' "
                      "%s/api/remote-access/devices/%s/approve" % (dev_id, state.server_url, dev_id), flush=True)
            return self.send_json(200, reply)

        def decide(self, dev_id, allow):
            if not self.is_desktop():
                return self.send_json(401, {"error": "unauthorized"})
            with state.lock:
                d = state.devices.get(dev_id)
                if d is None:
                    return self.send_json(404, {"error": "not_found"})
                if allow:
                    d["approved"] = True
                else:
                    del state.devices[dev_id]
            print("[mock] %s %s" % ("approved" if allow else "denied", dev_id), flush=True)
            return self.send_json(204)

        def push_token(self, dev_id):
            d = self.device()
            if not (self.is_desktop() or (d and d["device_id"] == dev_id)):
                return self.send_json(401, {"error": "unauthorized"})
            if self.pending(d):
                return
            body = self.body_json()
            # Two forms, validated like the desktop backend: FCM (Android) or APNs (iOS); both keys is ambiguous.
            if isinstance(body, dict) and "fcm_token" in body:
                if "apns_token" in body:
                    return self.send_json(400, {"error": "ambiguous_push_token"})
                tok = body["fcm_token"]
                if not isinstance(tok, str) or not FCM_TOKEN_RE.fullmatch(tok):
                    return self.send_json(400, {"error": "invalid_fcm_token"})
                if body.get("platform") != "android":
                    return self.send_json(400, {"error": "invalid_platform"})
                with state.lock:
                    if dev_id not in state.devices:
                        return self.send_json(404, {"error": "not_found"})
                    state.devices[dev_id]["fcm_token"] = tok
                print("[mock] push token for %s: %s… (fcm)" % (dev_id, tok[:12]), flush=True)
                return self.send_json(204)
            if not isinstance(body, dict) or not body.get("apns_token") or body.get("environment") not in ("sandbox", "production"):
                return self.send_json(400, {"error": "bad_request"})
            with state.lock:
                if dev_id not in state.devices:
                    return self.send_json(404, {"error": "not_found"})
                state.devices[dev_id]["apns_token"] = body["apns_token"]
                state.devices[dev_id]["apns_environment"] = body["environment"]
            print("[mock] push token for %s: %s… (%s)" % (dev_id, body["apns_token"][:12], body["environment"]), flush=True)
            return self.send_json(204)

        def session(self, ret):
            if not ret.startswith("/") or ret.startswith("//"):
                ret = "/"
            d = self.device()
            if not d:
                return self.send_json(401, {"error": "unauthorized"})
            if self.pending(d):
                return
            sid = b64url(24)
            with state.lock:
                state.sessions[sid] = d["device_id"]
            if state.session_mode == "cookie":
                self.send_response(302)
                self.send_header("Location", ret)
                self.send_header("Set-Cookie", "%s=%s; Path=/; HttpOnly; SameSite=Lax" % (SESSION_COOKIE, sid))
                self.send_header("Content-Length", "0")
                return self.end_headers()
            # localStorage mode: hand the page a token, then go where we were told.
            return self.send_html(200, "<!doctype html><script>localStorage.setItem(%s,%s);"
                                       "document.cookie=%s;location.replace(%s)</script>" % (
                                           json.dumps(TOKEN_KEY), json.dumps(sid),
                                           json.dumps("%s=%s; path=/" % (SESSION_COOKIE, sid)), json.dumps(ret)))

    return Handler


def page(device):
    who = html.escape(device["device_name"]) if device else None
    status = ("Signed in as <b>%s</b> (cookie session)" % who) if who else "No session cookie."
    return """<!doctype html>
<html><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1, viewport-fit=cover">
<meta name="theme-color" content="#050508">
<title>Cerebro (mock)</title>
<style>
  :root { color-scheme: dark; }
  body { margin: 0; background: #050508; color: #f4f4f5; font: 16px/1.55 -apple-system, "SF Pro Text", Inter, sans-serif;
         padding: calc(env(safe-area-inset-top) + 24px) 20px calc(env(safe-area-inset-bottom) + 24px); }
  h1 { font-size: 22px; margin: 0 0 4px; }
  p, li { color: #a1a1aa; } b { color: #f4f4f5; }
  .card { background: #0c0c14; border: 1px solid rgba(255,255,255,.08); border-radius: 14px; padding: 16px; margin: 16px 0; }
  a { color: #a78bfa; } code { font-size: 13px; }
  button, input { font: inherit; }
</style></head>
<body>
  <h1>Cerebro mock frontend</h1>
  <p>%s</p>
  <div class="card">localStorage <code>cerebro_token</code>: <b id="tok">…</b></div>
  <div class="card"><ul>
    <li><a href="https://tailscale.com/kb/1017/install">External link</a> → should open in a browser tab</li>
    <li><a href="https://example.com/" target="_blank">target=_blank external</a></li>
    <li><a href="/download.txt">Download a file</a> → should offer Share / Save</li>
    <li><a href="mailto:test@example.com">mailto link</a></li>
  </ul>
  <p><input type="file" accept="image/*"> photo/camera picker</p>
  <p><button onclick="alert('alert works')">alert()</button>
     <button onclick="document.getElementById('c').textContent = confirm('confirm?')">confirm()</button> <span id="c"></span></p>
  <p><button onclick="window.CerebroNative && CerebroNative.openSettings()">Open native settings (bridge)</button></p>
  </div>
  <p>Loaded at <span id="t"></span>. Pull down to refresh.</p>
<script>
  document.getElementById('tok').textContent = localStorage.getItem('cerebro_token') ? 'set' : 'not set';
  document.getElementById('t').textContent = new Date().toLocaleTimeString();
</script>
</body></html>""" % status


def guess_url(port):
    # Prefer a Tailscale (100.64/10) address, then any non-loopback one.
    ips = []
    try:
        for info in socket.getaddrinfo(socket.gethostname(), None, socket.AF_INET):
            ips.append(info[4][0])
    except OSError:
        pass
    try:
        s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        s.connect(("100.100.100.100", 80))
        ips.insert(0, s.getsockname()[0])
        s.close()
    except OSError:
        pass
    for ip in ips:
        a, b = (int(x) for x in ip.split(".")[:2])
        if a == 100 and 64 <= b <= 127:
            return "http://%s:%d" % (ip, port)
    for ip in ips:
        if not ip.startswith("127."):
            return "http://%s:%d" % (ip, port)
    return "http://127.0.0.1:%d" % port


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--host", default="0.0.0.0")
    ap.add_argument("--port", type=int, default=59000)
    ap.add_argument("--server-url", help="URL the phone should use (default: this machine's tailnet IP)")
    ap.add_argument("--name", default="Cerebro Mock")
    ap.add_argument("--session-mode", choices=("cookie", "localstorage"), default="cookie",
                    help="how /api/remote-access/session logs the web view in")
    ap.add_argument("--approval", default="none",
                    help="none (default: paired devices work at once), manual (wait for POST .../devices/{id}/approve), "
                         "or seconds after which the mock approves by itself")
    args = ap.parse_args()
    if args.approval not in ("none", "manual"):
        try:
            float(args.approval)
        except ValueError:
            ap.error("--approval must be none, manual or a number of seconds")

    state = State((args.server_url or guess_url(args.port)).rstrip("/"), args.name, args.session_mode, args.approval)
    server = ThreadingHTTPServer((args.host, args.port), make_handler(state))   # bound before the link is printed
    qr, exp = state.issue()
    print("Cerebro mock server on %s:%d (%s, session mode: %s)" % (args.host, args.port, state.server_url, args.session_mode))
    print("Pairing link (valid 10 min, single use; paste into the app's manual entry or render as a QR):\n  " + qr)
    print("New link: curl -s -X POST -H 'Authorization: Bearer desktop' %s/api/remote-access/init\n" % state.server_url,
          flush=True)
    server.serve_forever()


if __name__ == "__main__":
    main()
