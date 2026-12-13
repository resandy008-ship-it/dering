"""The laptop and the phone talking through a relay, sealed end to end.

Pairing = {room, key}, made once and kept in .pair.json; the setup link carries it to the phone.
Both keep a WebSocket open to the relay (worker/). The phone sends a request {rid, ts, method, path, body}
sealed for box "laptop"; the laptop runs it against its own HTTP server and sends the answer {status, body}
sealed for box <rid>. New calls are pushed to the phone sealed for box "ring", so nobody polls.

Sealing: HMAC-SHA256 in counter mode as the stream cipher, then HMAC-SHA256 over box + nonce + ciphertext
(encrypt-then-MAC, separate keys). shortcut: built from HMAC because Python's standard library has no AES;
switch to AES-GCM if the project ever takes a crypto dependency. The same code is in the app's Seal.java.
"""
import base64, hashlib, hmac, json, os, secrets, threading, time, urllib.error, urllib.parse, urllib.request
from pathlib import Path

import ws

MAX_AGE = 120  # seconds a request may be old: a replayed one is refused


def b64e(b):
    return base64.urlsafe_b64encode(b).rstrip(b"=").decode()


def b64d(s):
    return base64.urlsafe_b64decode(s + "=" * (-len(s) % 4))


def _keys(key):
    k = b64d(key)
    return hmac.new(k, b"enc", hashlib.sha256).digest(), hmac.new(k, b"mac", hashlib.sha256).digest()


def _stream(ke, nonce, data):
    ks = b"".join(hmac.new(ke, nonce + i.to_bytes(4, "big"), hashlib.sha256).digest() for i in range((len(data) + 31) // 32))
    return bytes(a ^ b for a, b in zip(data, ks))


def seal(key, box, data, nonce=None):
    ke, km = _keys(key)
    nonce = nonce or os.urandom(16)
    ct = _stream(ke, nonce, data)
    tag = hmac.new(km, box.encode() + b"\0" + nonce + ct, hashlib.sha256).digest()
    return b64e(nonce + ct + tag)


def unseal(key, box, text):
    """Raises ValueError if the message was not sealed with this key for this box."""
    ke, km = _keys(key)
    raw = b64d(text)
    if len(raw) < 48:
        raise ValueError("too short")
    nonce, ct, tag = raw[:16], raw[16:-32], raw[-32:]
    if not hmac.compare_digest(tag, hmac.new(km, box.encode() + b"\0" + nonce + ct, hashlib.sha256).digest()):
        raise ValueError("bad seal")
    return _stream(ke, nonce, ct)


def pairing(path):
    p = Path(path)
    if not p.exists():
        p.write_text(json.dumps({"room": b64e(secrets.token_bytes(16)), "key": b64e(secrets.token_bytes(32))}))
    return json.loads(p.read_text())


def setup_link(relay, pair):
    """An https link on the relay; room and key stay in the #fragment, which browsers never send."""
    q = urllib.parse.urlencode({"relay": relay, "room": pair["room"], "key": pair["key"]})
    return f"{relay.rstrip('/')}/setup#{q}"


def ws_url(relay, room, side):
    base = relay.rstrip("/").replace("https://", "wss://", 1).replace("http://", "ws://", 1)
    return f"{base}/r/{room}?as={side}"


class Laptop:
    """Keeps the laptop's socket to the relay open, serves the phone's requests, and pushes rings to it."""

    def __init__(self, relay, pair, local, token, ringing=lambda: [], mcp=None):
        self.relay, self.room, self.key = relay.rstrip("/"), pair["room"], pair["key"]
        self.local, self.token, self.ringing = local, token, ringing  # ringing(): calls to push again after a reconnect
        self.sock, self.lock, self.seen = None, threading.Lock(), {}
        self.phone_away = 0.0  # when the relay last said no phone was connected to get a push
        self.mcp = mcp  # mcp(secret, body) -> (status, body): the connector for AI apps (worker/)

    def send(self, box, obj):
        frame = json.dumps({"box": box, "m": seal(self.key, box, json.dumps(obj).encode())})
        with self.lock:
            if not self.sock:
                raise ConnectionError("not connected to the relay")
            ws.send(self.sock, frame)

    def push(self, box, obj):
        """Best effort: a ring missed here is pushed again when the link comes back, and the app asks on connect."""
        try:
            self.send(box, obj)
        except Exception as e:
            print("relay push:", e, flush=True)

    def run_forever(self, stop=None):
        while not (stop and stop.is_set()):
            sock = None
            try:
                sock = ws.connect(ws_url(self.relay, self.room, "laptop"), timeout=70)  # pongs come every 30 s
                with self.lock:
                    self.sock = sock
                threading.Thread(target=self._ping, args=(sock,), daemon=True).start()
                for call in self.ringing():
                    self.push("ring", call)
                while (text := ws.recv(sock)) is not None:
                    if text != "pong":
                        self._handle(text)
            except Exception as e:
                print("relay:", e, flush=True)
            finally:
                with self.lock:
                    if self.sock is sock:
                        self.sock = None
                if sock:
                    sock.close()
            time.sleep(5)

    def _ping(self, sock):
        while self.sock is sock:
            time.sleep(30)
            try:
                with self.lock:
                    ws.send(sock, "ping")  # answered by the relay without waking it
            except OSError:
                return

    def _handle(self, text):
        try:
            f = json.loads(text)
            if "mcp" in f and self.mcp:
                threading.Thread(target=self._mcp, args=(f,), daemon=True).start()
                return
            if f.get("offline") == "phone":
                self.phone_away = time.time()
                print(time.strftime("%H:%M:%S"), "relay: HP tidak tersambung, dering tidak sampai", flush=True)
                return
        except (ValueError, AttributeError):
            return
        try:
            req = json.loads(unseal(self.key, "laptop", json.loads(text)["m"]))
        except (ValueError, KeyError, TypeError):
            return  # not ours: garbage from someone without the key
        now = time.time()
        for rid in [r for r, t in self.seen.items() if now - t > MAX_AGE]:
            del self.seen[rid]
        if abs(now - req.get("ts", 0)) > MAX_AGE or req.get("rid") in self.seen:
            return  # old or replayed
        self.seen[req["rid"]] = now
        threading.Thread(target=self._run, args=(req,), daemon=True).start()

    def _mcp(self, f):
        try:
            status, body = self.mcp(str(f.get("secret", "")), str(f.get("body", "")))
        except Exception as e:
            status, body = 500, json.dumps({"jsonrpc": "2.0", "id": None, "error": {"code": -32603, "message": str(e)}})
        frame = json.dumps({"mcpReply": f["mcp"], "status": status, "body": body})
        with self.lock:
            if self.sock:
                ws.send(self.sock, frame)

    def _run(self, req):
        try:
            body = None if req.get("body") is None else req["body"].encode()
            r = urllib.request.Request(self.local + req["path"], body, {"X-Token": self.token, "Content-Type": "application/json"},
                                       method=req["method"])
            try:
                with urllib.request.urlopen(r, timeout=200) as resp:
                    status, text = resp.status, resp.read().decode()
            except urllib.error.HTTPError as e:
                status, text = e.code, e.read().decode()
        except Exception as e:
            status, text = 502, json.dumps({"error": str(e)})
        self.push(req["rid"], {"status": status, "body": text})


class Phone:
    """What the app does (Seal.java + Api.java); used by the tests."""

    def __init__(self, relay, pair):
        self.key = pair["key"]
        self.sock = ws.connect(ws_url(relay, pair["room"], "phone"), timeout=30)
        self.inbox = []

    def request(self, method, path, body=None, timeout=200):
        rid = b64e(secrets.token_bytes(12))
        req = {"rid": rid, "ts": time.time(), "method": method, "path": path, "body": body}
        ws.send(self.sock, json.dumps({"reply": rid, "m": seal(self.key, "laptop", json.dumps(req).encode())}))
        frame = self.wait(rid, timeout)
        if frame.get("offline"):
            raise ConnectionError("laptop offline")
        r = json.loads(unseal(self.key, rid, frame["m"]))
        return r["status"], r["body"]

    def ring(self, timeout=30):
        return json.loads(unseal(self.key, "ring", self.wait("ring", timeout)["m"]))

    def wait(self, box, timeout):
        self.sock.settimeout(timeout)
        for f in self.inbox:
            if f.get("box") == box:
                self.inbox.remove(f)
                return f
        while True:
            text = ws.recv(self.sock, mask_replies=True)
            if text is None:
                raise ConnectionError("relay closed")
            if text == "pong":
                continue
            f = json.loads(text)
            if f.get("box") == box:
                return f
            self.inbox.append(f)

    def close(self):
        self.sock.close()
