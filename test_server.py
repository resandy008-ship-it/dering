"""python test_server.py: the whole call flow with a fake Claude (no tokens) and a fake webhook."""
import json, os, threading, urllib.request
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

os.environ["DERING_TOKEN"] = "test"
os.environ["DERING_BRAIN"] = "claude"  # the fake brain below; the Gemini order check is tested on its own
got = []


class Hook(BaseHTTPRequestHandler):
    def do_POST(self):
        assert self.headers["X-Token"] == "test"
        got.append(json.loads(self.rfile.read(int(self.headers["Content-Length"]))))
        self.send_response(200); self.end_headers()

    def log_message(self, *a):
        pass


hook = ThreadingHTTPServer(("127.0.0.1", 0), Hook)
threading.Thread(target=hook.serve_forever, daemon=True).start()
os.environ["DERING_WEBHOOK"] = f"http://127.0.0.1:{hook.server_port}/"

import server  # noqa: E402  (env must be set first)
import tempfile as _tmp, pathlib as _pl  # noqa: E402
_sandbox = _pl.Path(_tmp.mkdtemp())  # never the real phone: its Firebase token in .fcm would ring it
server.BELL_FILE = _sandbox / ".bell"
server.CALLS_LOG = _sandbox / "calls.log"
server.FCM_FILE, server.PUSH_FILE, server.NTFY_FILE, server.ANSWERS = (_sandbox / ".fcm", _sandbox / ".push",
                                                                     _sandbox / ".ntfy-topic", _sandbox / "answers")
server.PAUSE = 0  # no pause after the many declined test calls; tested on its own
server.GATE = False  # the urgency gate is tested on its own

server.brain = lambda call, said, on_sentence=None: "Siap, saya teruskan.\nFORWARD: kirim semua draf" if "kirim" in said else "Ada 2 draf menunggu."
server.warm = lambda c: c["ready"].set()  # no real Claude in tests

# sentences are spoken as soon as they are finished; a FORWARD line is never spoken
spoken = []
pos, muted = server.speak_ready("Halo Bos. Ada dua dra", 0, spoken.append)
assert spoken == ["Halo Bos."] and not muted, spoken
pos, muted = server.speak_ready("Halo Bos. Ada dua draf?! Siap.\nFORWARD: kirim\n", pos, spoken.append)
assert spoken == ["Halo Bos.", "Ada dua draf?!", "Siap."] and muted, spoken
srv = ThreadingHTTPServer(("127.0.0.1", 0), server.H)
threading.Thread(target=srv.serve_forever, daemon=True).start()
base = f"http://127.0.0.1:{srv.server_port}"


def api(path, body=None, tok="test"):
    req = urllib.request.Request(base + path, body and json.dumps(body).encode(), {"X-Token": tok})
    try:
        with urllib.request.urlopen(req) as r:
            return r.status, json.load(r)
    except urllib.error.HTTPError as e:
        return e.code, json.load(e)


assert api("/calls", tok="wrong")[0] == 401
assert api("/call", {"text": " "})[0] == 400
st, c = api("/call", {"text": "2 draf email menunggu", "ref": 42})
assert st == 200 and c["state"] == "ringing"
assert [x["id"] for x in api("/calls")[1]] == [c["id"]]
assert api("/say", {"id": c["id"], "text": "halo"})[0] == 409  # not answered yet
assert api("/answer", {"id": c["id"]})[1]["state"] == "live"
assert api("/say", {"id": c["id"], "text": "Halo?"})[1] == {"heard": "Halo?", "say": "Ada 2 draf menunggu.", "forwarded": [], "streamed": False}
assert api("/say", {"id": c["id"], "text": "kirim semua"})[1] == {"heard": "kirim semua", "say": "Siap, saya teruskan.", "forwarded": ["kirim semua draf"], "streamed": False}
assert got == [{"call": c["id"], "ref": 42, "text": "kirim semua draf"}]
assert api("/hangup", {"id": c["id"]})[1]["state"] == "ended" and api("/calls")[1] == []

# a test call shows what it would forward but never calls the webhook
st, tc = api("/call", {"text": "laporan fiktif", "test": True})
api("/answer", {"id": tc["id"]})
assert api("/say", {"id": tc["id"], "text": "kirim semua"})[1]["forwarded"] == ["kirim semua draf"]
assert len(got) == 1, got  # still only the real call's forward
api("/hangup", {"id": tc["id"]})

# unanswered for longer than RING_SECONDS -> missed
st, m = api("/call", {"text": "server mati"})
server.CALLS[m["id"]]["at"] -= server.RING_SECONDS + 1
assert api("/calls")[1] == [] and api(f"/call/{m['id']}")[1]["state"] == "missed"

import time  # noqa: E402
t = time.time()
assert api("/calls?wait=1")[1] == [] and 0.9 < time.time() - t < 3  # long-poll holds, then returns empty
st, r = api("/call", {"text": "x"})
t = time.time()
assert api("/calls?wait=20")[1][0]["id"] == r["id"] and time.time() - t < 1  # a ringing call returns at once

assert server.split_forward("A\nforward: x\nB") == ("A\nB", ["x"])
assert server.speakable("Kirim DM ke @toko lewat WA, ya") == "Kirim di em ke toko lewat we a, ya"  # ucapan.json
assert server.speakable("swap kawan") == "swap kawan"  # whole words only
assert server.speakable("Reel 2026-12-14 LULUS QC, UMKM") == "ril 14 Desember lulus kiu si, u em ka em"
assert any(e["kind"] == "ring" for e in server.EVENTS)  # calls show on the /live page

# the connector for AI apps (worker /mcp door)
rpc = lambda m, **p: server.mcp(server.MCP_SECRET, json.dumps({"jsonrpc": "2.0", "id": 1, "method": m, "params": p}))
assert server.mcp("wrong", "{}")[0] == 401
assert json.loads(rpc("initialize", protocolVersion="2025-06-18")[1])["result"]["serverInfo"]["name"] == "dering"
assert [t["name"] for t in json.loads(rpc("tools/list")[1])["result"]["tools"]] == ["call_owner", "get_call_result"]
assert server.mcp(server.MCP_SECRET, '{"jsonrpc": "2.0", "method": "notifications/initialized"}') == (202, "")
out = json.loads(rpc("tools/call", name="call_owner", arguments={"message": "Tes konektor"})[1])["result"]
cid = out["content"][0]["text"].split("call_id: ")[1].split(".")[0]
assert not out["isError"] and server.CALLS[cid]["source"] == "mcp"
server.forward(server.CALLS[cid], "pesan ke asisten")  # goes back to the AI app, never to the webhook
server.hang(server.CALLS[cid], "ended")
res = json.loads(rpc("tools/call", name="get_call_result", arguments={"call_id": cid})[1])["result"]["content"][0]["text"]
assert "Call ended" in res and "pesan ke asisten" in res, res

# the phone's ntfy address: https only; then every ring also sends a wake-up push
import tempfile, pathlib, time as _t
server.PUSH_FILE = pathlib.Path(tempfile.mkdtemp()) / ".push"
woken = []
server.wake_phone = woken.append
assert api("/push", {"url": "http://ntfy.sh/x"})[0] == 400
assert api("/push", {"url": "https://ntfy.sh/upAbC?up=1"})[0] == 200
assert server.PUSH_FILE.read_text() == "https://ntfy.sh/upAbC?up=1"
c = server.new_call("tes bangun", by="agent")
_t.sleep(0.2)
assert woken and woken[0]["id"] == c["id"], woken
c["state"] = "ended"

# the Firebase ring: the phone's token is stored, and every ring asks the bell to send it
st, _ = api("/fcm-token", {"token": "bad token"})
assert st in (400, 401)  # 401 when the test server is not on DERING_PORT (local only)
server.FCM_FILE = pathlib.Path(tempfile.mkdtemp()) / ".fcm"
st, _ = api("/fcm-token", {"token": "fAkE-token:" + "x" * 40, "bell": "http://evil.example/x"})
assert not server.BELL_FILE.exists()  # https and /bell only
st, _ = api("/fcm-token", {"token": "fAkE-token:" + "x" * 40, "bell": "https://bell.example.dev/bell"})
assert server.BELL_FILE.read_text() == "https://bell.example.dev/bell"
assert st == 200 and server.FCM_FILE.read_text().startswith("fAkE"), st
rung = []
real_open = server.urllib.request.urlopen
server.urllib.request.urlopen = lambda req, timeout=None: rung.append(req) or __import__("io").BytesIO() \
    if not isinstance(req, str) and req.full_url.endswith("/bell") else real_open(req, timeout=timeout)
os.environ["DERING_BELL"] = "https://bell.test/bell"
server.ring_bell({"id": "abc123", "log": []})
assert json.loads(rung[-1].data) == {"token": "fAkE-token:" + "x" * 40, "id": "abc123"}, rung
server.urllib.request.urlopen = real_open
del os.environ["DERING_BELL"]

# a Claude Code session that stopped: ring only if still waiting and Gemini says it needs the user; the answer goes back
import tempfile as _tf2, json as _j
d = pathlib.Path(_tf2.mkdtemp())
tr = d / "s.jsonl"
tr.write_text(_j.dumps({"type": "custom-title", "customTitle": "Cari klien"}) + "\n" + _j.dumps(
    {"type": "assistant", "message": {"content": [{"type": "text", "text": "Klien Dressmate minta harga, perlu jawabanmu."}]}}) + "\n")
server.WAIT_SECONDS, server.ANSWERS = 0, d / "answers"
real_gj, real_nc = server.gemini_json, server.new_call
calls = []
def fake_call(text, ref=None, why="", source="", before="", **k):
    c = {"id": "w1", "state": "missed" if "sess2" in ref else "ended", "text": text, "source": source, "before": before,
         "log": [("user", "Bilang besok saya kabari"), ("claude", "Baik")]}
    calls.append(c)
    return c
server.new_call = fake_call
server.waiting("sess1", str(tr))
assert calls and calls[0]["source"] == "mcp" and "Cari klien" in calls[0]["text"], calls
assert "besok saya kabari" in (d / "answers" / "sess1.md").read_text(encoding="utf-8")
server.RUNG.clear()
server.waiting("sess1", str(tr))  # a second call before the session's next prompt adds to the first
assert (d / "answers" / "sess1.md").read_text(encoding="utf-8").count("besok saya kabari") == 2
assert (d / "answers" / "sess1.md").read_text(encoding="utf-8").count("Bos menjawab") == 1
import subprocess as _sp, shutil as _sh, sys as _sys  # the hook hands any language to the session, even on cp1252
(d / "hooks").mkdir()
_sh.copy(pathlib.Path(server.__file__).parent / "hooks" / "waiting.py", d / "hooks")  # its answers/ is then d / "answers"
(d / "answers" / "sess1.md").write_text("Bos: 现今天", encoding="utf-8")
_hk = _sp.run([_sys.executable, str(d / "hooks" / "waiting.py")], capture_output=True,
              input=_j.dumps({"hook_event_name": "UserPromptSubmit", "session_id": "sess1"}).encode(),
              env={**os.environ, "PYTHONIOENCODING": "cp1252"})
assert _hk.returncode == 0 and "现今天".encode() in _hk.stdout and not (d / "answers" / "sess1.md").exists(), _hk.stderr
calls.pop()  # the checks below count from the first call
server.waiting("sess1", str(tr))
assert len(calls) == 1  # not twice within 15 minutes
server.waiting("sess2", str(tr))
assert len(calls) == 2 and not (d / "answers" / "sess2.md").exists()  # the gate held it: nothing goes back
server.RUNG.clear()
server.waiting("sess1", str(tr))  # the same report again: the gate gets the previous one, so a standing list is not news
assert calls[-1].get("before") and "Dressmate" in calls[-1]["before"], calls[-1]
st, _ = api("/waiting", {"session": ""})
assert st in (400, 401)  # 401 when the test server is not on DERING_PORT (local only)
server.gemini_json, server.new_call = real_gj, real_nc

# the gate: only what costs something by waiting rings; 30 minutes between calls; quiet nights; held ones come along
server.answered()
server.GATE = True
verdict = {}
server.gemini_json = lambda q: verdict
real_night = server.night
server.night = lambda t: False
seen = []
server.gemini_json = lambda q: seen.append(q) or verdict
os.environ["DERING_RULES"] = "Klien yang menanyakan harga selalu ditelepon."
verdict.update(ring=False, loss="Login bisa nanti.")
g1 = server.new_call("Sesi menunggu login Google", by="agent")
assert g1["state"] == "missed" and "Login bisa nanti" in g1["held"] and server.HELD, g1["held"]
assert "own rules" in seen[-1] and "selalu ditelepon" in seen[-1]
server.gate("Menunggu: harga Eveline", _t.time(), None, "Menunggu: harga Eveline")
assert "previous report" in seen[-1] and "not news" in seen[-1]
del os.environ["DERING_RULES"]
verdict.update(ring=True, kind="person_waiting", loss="Klien pergi kalau harga tidak dijawab sekarang.")
g2 = server.new_call("Klien di chat minta harga sekarang", by="agent")
assert g2["state"] == "ringing" and "login Google" in g2["text"] and not server.HELD
assert "rang for one reason: Klien pergi" in server.call_prompt(g2, "Claude")  # the opening is why it rang, not the whole report
g3 = server.new_call("Lead lain menunggu", by="agent")
assert g3["state"] == "missed" and "30 menit" in g3["held"]
verdict.update(kind="security")
assert server.new_call("Ada yang login ke akun Instagram dari Rusia", by="agent")["state"] == "ringing"  # past the cap
server.night = lambda t: True
verdict.update(kind="deadline")
assert "jam tenang" in server.new_call("Tenggat jam 9 pagi", by="agent")["held"]
log = server.CALLS_LOG.read_text(encoding="utf-8")  # every decision is kept on disk, held ones with the reason
assert "Login bisa nanti.): Sesi menunggu login Google" in log and "BERDERING: Klien di chat minta harga" in log
assert "jam tenang" in log.splitlines()[-1], log
verdict.clear()
server.RANG_AT.clear()
server.night = real_night
assert server.night(_t.mktime((2026, 12, 13, 23, 0, 0, 0, 0, -1))) and not server.night(_t.mktime((2026, 12, 13, 12, 0, 0, 0, 0, -1)))
server.GATE, server.gemini_json = False, real_gj
for k in list(server.CALLS):
    if server.CALLS[k]["state"] == "ringing":
        server.CALLS[k]["state"] = "ended"
server.HELD.clear()

# declined or unanswered: the next calls wait 5 minutes, then 10; answering lets them ring again
server.PAUSE = 300
server.answered()
c = server.new_call("satu", by="agent")
api("/hangup", {"id": c["id"]})  # Tolak
assert c["state"] == "missed" and 290 < server.QUIET["until"] - _t.time() <= 300, server.QUIET
c2 = server.new_call("dua", by="agent")
assert c2["state"] == "missed" and server.QUIET["missed"] == 1  # held, not rung, and does not lengthen the pause
server.QUIET["until"] = 0
c3 = server.new_call("tiga", by="agent")
api("/hangup", {"id": c3["id"]})
assert 590 < server.QUIET["until"] - _t.time() <= 600, server.QUIET  # doubled
server.QUIET["missed"] = 4  # after 5, 10, 20, 40 minutes it starts again at 5
c5 = server.new_call("lima", by="agent", test=True); c5["test"] = False
api("/hangup", {"id": c5["id"]})
assert 290 < server.QUIET["until"] - _t.time() <= 300, server.QUIET
assert server.new_call("tes", by="agent", test=True)["state"] == "ringing"  # the test button always rings
server.answered()
assert server.new_call("empat", by="agent")["state"] == "ringing"
server.PAUSE = 0

# a second hangup keeps an ended call ended
c = server.new_call("tes tutup dua kali", by="agent")
c["state"] = "live"
api("/hangup", {"id": c["id"]}); api("/hangup", {"id": c["id"]})
assert c["state"] == "ended", c["state"]

# the backup ring through ntfy: the topic is made when the app asks for it; a ring the app did not get goes there
server.NTFY_FILE = pathlib.Path(tempfile.mkdtemp()) / ".ntfy-topic"
st, info = api("/ntfy")
assert st == 200 and info["topic"].startswith("dering-") and server.NTFY_FILE.exists(), info
sent = []
import io
server.urllib.request.urlopen = (lambda real: lambda req, timeout=None: sent.append(req) or io.BytesIO()  # no real ntfy
                                 if not isinstance(req, str) and "ntfy" in req.full_url else real(req, timeout=timeout))(server.urllib.request.urlopen)
class FakeLink:
    phone_away = 0.0
    def push(self, *a): pass
real_link, server.LINK = server.LINK, FakeLink()
c = server.new_call("tes cadangan", by="agent")
server.ntfy_ring(c, check=0, grace=0)
assert not sent  # the app got the ring: no notification
server.LINK.phone_away = time.time()
server.PHONE_SEEN = time.time()
server.ntfy_ring(c, check=0, grace=0)
assert not sent  # the app was away but woke up and fetched its calls
server.PHONE_SEEN = 0.0
server.ntfy_ring(c, check=0, grace=0)
assert sent and sent[-1].get_header("Click") == f"dering://answer?id={c['id']}" and sent[-1].get_header("Priority") == "5", sent
c["state"] = "ended"
n = len(sent)
server.ntfy_ring(c, check=0, grace=0)
assert len(sent) == n  # an answered or ended call sends nothing
server.LINK = real_link

# with Gemini as the brain, an order the user did not clearly give is held back and the AI asks again
server.BRAIN, real_check = "gemini", server.order_given
server.order_given = lambda asked, said, order: False
c = server.new_call(by="user")
r = api("/say", {"id": c["id"], "text": "kirim"})[1]
assert r["forwarded"] == [] and "Maaf" in r["say"], r
server.BRAIN, server.order_given = "claude", real_check
print("ok")
