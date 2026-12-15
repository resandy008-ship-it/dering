"""python test_relay.py: phone <-> relay <-> laptop, sealed, with a fake Claude (no tokens).
The relay here is a Python stand-in that forwards frames exactly like worker/src/index.js."""
import json, os, re, socketserver, tempfile, threading, time
import urllib.parse
from http.server import ThreadingHTTPServer
from pathlib import Path

os.environ["DERING_TOKEN"] = "test"
os.environ["DERING_BRAIN"] = "claude"  # the fake brain; also on machines without Claude Code (CI)
import pair, server, ws  # noqa: E402
import tempfile as _tmp, pathlib as _pl  # noqa: E402
_sandbox = _pl.Path(_tmp.mkdtemp())  # never the real phone: its Firebase token in .fcm would ring it
server.BELL_FILE = _sandbox / ".bell"
server.CALLS_LOG = _sandbox / "calls.log"
server.FCM_FILE, server.PUSH_FILE, server.NTFY_FILE, server.ANSWERS = (_sandbox / ".fcm", _sandbox / ".push",
                                                                     _sandbox / ".ntfy-topic", _sandbox / "answers")
server.PAUSE = 0  # no pause after the many declined test calls; tested on its own
server.GATE = False

# sealing: round trip, and refusals for the wrong key, the wrong box, or a changed byte
k1, k2 = pair.b64e(b"\1" * 32), pair.b64e(b"\2" * 32)
s = pair.seal(k1, "laptop", "halo ☎".encode() * 10)
assert pair.unseal(k1, "laptop", s) == "halo ☎".encode() * 10
for bad in (lambda: pair.unseal(k2, "laptop", s), lambda: pair.unseal(k1, "other", s),
            lambda: pair.unseal(k1, "laptop", s[:30] + ("A" if s[30] != "A" else "B") + s[31:])):
    try:
        bad()
        raise AssertionError("tampered message accepted")
    except ValueError:
        pass
# fixed vector, checked against Seal.java by the GitHub build
v = pair.seal(k1, "laptop", b'{"x":1}', nonce=b"\3" * 16)
assert v == "AwMDAwMDAwMDAwMDAwMDAwcClRmupx0pupOyjReamWFUJicZoRZDQP6bD9__bSNbPwyy4ioPmA", v

ROOMS = {}  # room -> {"laptop": [sock], "phone": [sock]}
RLOCK = threading.Lock()


class FakeRelay(socketserver.BaseRequestHandler):
    def handle(self):
        sock = self.request
        room, side = re.match(r"/r/([A-Za-z0-9_-]{8,64})\?as=(laptop|phone)$", ws.accept(sock)).groups()
        with RLOCK:
            ROOMS.setdefault(room, {"laptop": [], "phone": []})[side].append(sock)
        try:
            while (text := ws.recv(sock, mask_replies=False)) is not None:
                if text == "ping":
                    ws.send(sock, "pong", mask=False)
                    continue
                peers = ROOMS[room]["phone" if side == "laptop" else "laptop"]
                if not peers and side == "phone":
                    ws.send(sock, json.dumps({"box": json.loads(text)["reply"], "offline": True}), mask=False)
                for p in list(peers):
                    ws.send(p, text, mask=False)
        except (ConnectionError, OSError):
            pass
        finally:
            ROOMS[room][side].remove(sock)


relay = socketserver.ThreadingTCPServer(("127.0.0.1", 0), FakeRelay)
relay.daemon_threads = True
threading.Thread(target=relay.serve_forever, daemon=True).start()
R = f"http://127.0.0.1:{relay.server_address[1]}"

# laptop server with a fake Claude, connected to the relay
def fake_brain(call, said, on_sentence=None):
    reply = "Siap.\nFORWARD: kirim" if "kirim" in said else "Ada laporan. Mau saya kirim?"
    if on_sentence:
        server.speak_ready(reply + "\n", 0, on_sentence)
    return reply


server.brain = fake_brain
server.warm = lambda c: c["ready"].set()  # no real Claude in tests
srv = ThreadingHTTPServer(("127.0.0.1", 0), server.H)
threading.Thread(target=srv.serve_forever, daemon=True).start()
P = pair.pairing(Path(tempfile.mkdtemp()) / "pair.json")

phone = pair.Phone(R, P)
try:
    phone.request("POST", "/dial", "{}", timeout=5)
    raise AssertionError("laptop is not connected yet: the relay must say so")
except ConnectionError:
    pass

server.LINK = pair.Laptop(R, P, f"http://127.0.0.1:{srv.server_port}", "test", server.ringing)
server.new_call("dering saat laptop belum tersambung")  # pushed again once the laptop connects
threading.Thread(target=server.LINK.run_forever, daemon=True).start()
assert phone.ring(10)["text"] == "dering saat laptop belum tersambung"

st, body = phone.request("POST", "/dial", "{}", timeout=10)
c = json.loads(body)
assert st == 200 and c["state"] == "live"
t = time.time()
st, body = phone.request("POST", "/say", json.dumps({"id": c["id"], "text": "kirim semua"}), timeout=10)
assert (st, json.loads(body)) == (200, {"heard": "kirim semua", "say": "Siap.", "forwarded": ["kirim"], "streamed": True}), body
assert time.time() - t < 2, "a turn through the relay should add little delay"
# each sentence is pushed as it is ready, tagged with the phone's turn number; FORWARD never is
phone.request("POST", "/say", json.dumps({"id": c["id"], "text": "ada apa", "turn": 7}), timeout=10)
said = [json.loads(pair.unseal(phone.key, "say", phone.wait("say", 5)["m"])) for _ in range(3)]
assert [(s["call"], s["turn"], s["text"]) for s in said] == [
    (c["id"], None, "Siap."), (c["id"], 7, "Ada laporan."), (c["id"], 7, "Mau saya kirim?")], said  # the first is from the turn above

# with a voice set up each sentence carries its audio; a long one (> 64 KB) crosses the relay intact
server.synth = lambda text: text.encode() * 9000
phone.request("POST", "/say", json.dumps({"id": c["id"], "text": "ada apa", "turn": 8}), timeout=10)
s = json.loads(pair.unseal(phone.key, "say", phone.wait("say", 5)["m"]))
assert s["turn"] == 8 and pair.b64d(s["audio"]) == s["text"].encode() * 9000, s["text"]
phone.wait("say", 5)
server.synth = lambda text: None
assert phone.request("POST", "/say", json.dumps({"id": "nope", "text": "x"}), timeout=10)[0] == 404

# /hear: the phone's 15 s recording crosses the relay, is turned into text, and answered like /say
pcm = bytes(range(256)) * 1875  # 480000 bytes = 15 s at 16 kHz
server.transcribe = lambda b: "kirim semua" if b == pcm else "?"
st, body = phone.request("POST", "/hear", json.dumps({"id": c["id"], "pcm": pair.b64e(pcm), "turn": 3}), timeout=20)
assert st == 200 and json.loads(body)["heard"] == "kirim semua" and json.loads(body)["forwarded"] == ["kirim"], body
phone.wait("say", 5)  # its pushed sentence
# heard while Claude talked and mostly Claude's own words: its echo, not answered; the same words at another time are
server.transcribe = lambda b: "ada laporan mau saya kirim"
assert json.loads(phone.request("POST", "/hear", json.dumps({"id": c["id"], "pcm": "AAAA", "over": True}), timeout=10)[1])["heard"] == ""
assert json.loads(phone.request("POST", "/hear", json.dumps({"id": c["id"], "pcm": "AAAA"}), timeout=10)[1])["heard"] != ""
phone.wait("say", 5)
server.transcribe = lambda b: ""  # silence: nothing to answer
assert json.loads(phone.request("POST", "/hear", json.dumps({"id": c["id"], "pcm": "AAAA"}), timeout=10)[1])["say"] == ""

# a new call is pushed to the phone at once
t = time.time()
server.new_call("server mati")
assert phone.ring(5)["text"] == "server mati" and time.time() - t < 1

# without the key: nothing served; a replayed request runs once
wrong = pair.Phone(R, {"room": P["room"], "key": k2})
try:
    wrong.request("POST", "/dial", "{}", timeout=2)
    raise AssertionError("request with the wrong key was served")
except TimeoutError:
    pass
except OSError as e:  # socket timeout
    assert "timed out" in str(e)
frame = json.dumps({"reply": "replay1", "m": pair.seal(P["key"], "laptop", json.dumps(
    {"rid": "replay1", "ts": time.time(), "method": "POST", "path": "/dial", "body": "{}"}).encode())})
before = len(server.CALLS)
ws.send(phone.sock, frame)
ws.send(phone.sock, frame)
time.sleep(1)
assert len(server.CALLS) == before + 1, "replay must run once"

link = pair.setup_link("https://relay.example", P)
assert link.startswith("https://relay.example/setup#") and P["key"] in link.split("#", 1)[1]
assert pair.ws_url("https://relay.example/", "abc", "phone") == "wss://relay.example/r/abc?as=phone"
print("ok")

# the pairing QR page: only for a browser on this laptop, never through another Host name
import http.client
server.RELAY, server.PAIR, server.PORT = R, P, srv.server_port


def get_pair(host):
    con = http.client.HTTPConnection("127.0.0.1", srv.server_port, timeout=5)
    con.request("GET", "/pair", headers={"Host": host})
    r = con.getresponse()
    return r.status, r.read().decode()


st, page = get_pair(f"127.0.0.1:{srv.server_port}")
assert st == 200 and "<svg" in page and "Sambungkan" in page, st
assert get_pair(f"evil.example:{srv.server_port}")[0] == 404
print("pair page ok")

# first-run setup: only from this laptop, only with the form's nonce, keys go to .env
server.ENV_FILE = Path(tempfile.mkdtemp()) / ".env"
server.gemini_key_works = lambda k: k == "good-key"
server.LINK = None
started = []
server.start_link = lambda: started.append(server.RELAY)


def post_setup(host, fields):
    con = http.client.HTTPConnection("127.0.0.1", srv.server_port, timeout=5)
    con.request("POST", "/setup", urllib.parse.urlencode(fields),
                {"Host": host, "Content-Type": "application/x-www-form-urlencoded"})
    r = con.getresponse()
    return r.status, r.getheader("Location"), r.read().decode()


me = f"127.0.0.1:{srv.server_port}"
assert post_setup(f"evil.example:{srv.server_port}", {"nonce": server.SETUP_NONCE})[0] == 401  # not local: token needed
assert post_setup(me, {"nonce": "wrong", "relay": "https://x.workers.dev"})[0] == 403
st, _, page = post_setup(me, {"nonce": server.SETUP_NONCE, "key": "bad-key"})
assert st == 200 and "ditolak" in page and not server.ENV_FILE.exists()
st, _, page = post_setup(me, {"nonce": server.SETUP_NONCE, "relay": "http://plain.example"})
assert st == 200 and "https://" in page and not server.ENV_FILE.exists()
os.environ.pop("GEMINI_API_KEY", None)
# the test ring button on /pair: rings a test call, only with the page's nonce
n = len(server.CALLS)
con = http.client.HTTPConnection("127.0.0.1", srv.server_port, timeout=5)
con.request("POST", "/pair/test", "nonce=wrong", {"Host": me, "Content-Type": "application/x-www-form-urlencoded"})
assert con.getresponse().status == 303 and len(server.CALLS) == n
con = http.client.HTTPConnection("127.0.0.1", srv.server_port, timeout=5)
con.request("POST", "/pair/test", urllib.parse.urlencode({"nonce": server.SETUP_NONCE}), {"Host": me, "Content-Type": "application/x-www-form-urlencoded"})
assert con.getresponse().status == 303 and len(server.CALLS) == n + 1 and list(server.CALLS.values())[-1]["test"]
st, where, _ = post_setup(me, {"nonce": server.SETUP_NONCE, "key": "good-key", "relay": "https://dering-relay.x.workers.dev/"})
assert st == 303 and where == "/pair", (st, where)
env = server.ENV_FILE.read_text()
assert "GEMINI_API_KEY=good-key" in env and "DERING_RELAY=https://dering-relay.x.workers.dev\n" in env, env
assert started == ["https://dering-relay.x.workers.dev"] and server.RELAY == started[0]
print("setup ok")
