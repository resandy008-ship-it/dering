"""Dering: a phone line between your AI agent and you.

Your system rings you:   POST /call {"text": "<report>", "ref": "<anything>"}   (header X-Token)
You talk, Claude answers. Clear instructions you give are POSTed to DERING_WEBHOOK
as {"call": id, "ref": ref, "text": instruction}. You can also call Claude from the page.
Your voice is turned into text here through Gemini (POST /hear); the phone speaks the replies.

Env: DERING_TOKEN (else a .token file is made), DERING_PORT (8790),
DERING_WEBHOOK, DERING_CONTEXT_URL (GET, plain text given to Claude at call start),
DERING_PROMPT (extra instructions), DERING_MODEL (haiku),
DERING_RELAY (relay URL: the phone reaches this laptop from anywhere, sealed end to end; see pair.py).
"""
import base64, collections, concurrent.futures, html, json, os, re, secrets, shutil, socket, subprocess, tempfile, threading, time, urllib.parse, urllib.request, uuid, webbrowser
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

import pair
import qr

HERE = Path(__file__).parent
ENV_FILE = HERE / ".env"
if ENV_FILE.exists():  # KEY=value lines; variables already set win
    for _line in ENV_FILE.read_text(encoding="utf-8").splitlines():
        _k, _eq, _v = _line.strip().partition("=")
        if _eq and not _k.startswith("#") and not os.environ.get(_k.strip()):
            os.environ[_k.strip()] = _v.strip().strip('"')
PORT = int(os.environ.get("DERING_PORT", 8790))
HOST = os.environ.get("DERING_HOST", "127.0.0.1")  # 0.0.0.0 = reachable by the phone app on the same Wi-Fi
MODEL = os.environ.get("DERING_MODEL", "haiku")
# The call's brain: Claude Code (your Claude plan) or the Gemini API (one free key does speech-to-text too).
BRAIN = os.environ.get("DERING_BRAIN") or ("claude" if shutil.which("claude") else "gemini")
GEMINI_MODELS = os.environ.get("DERING_GEMINI_MODELS", "gemini-flash-lite-latest,gemini-3.5-flash-lite").split(",")
RING_SECONDS = 60
SYSTEM = """You are on a live voice phone call with your user; everything you write is read aloud.
Reply in the user's language, in 1 to 3 short spoken sentences: no markdown, emoji, lists, links or IDs.
Make the first sentence short (a few words), so it can be spoken while you write the rest.
If you are calling with a report, open with only its core in at most 2 short sentences (about 25 words): what happened
in a few words, then the one decision needed, as a question. No greeting, no background or details: give those only
when asked, from the report and the state below. A report with several items: one short sentence each, most urgent first.
You cannot do or check anything yourself: you only talk. The ONLY way anything happens is a FORWARD line.
So whenever the user tells you to do something (send, approve, post, cancel, check, make, change...), always confirm it
in one short sentence and end with a separate last line: FORWARD: <the instruction, complete, in the user's words,
with what it refers to from this call; never add a person, place or purpose the user did not say>.
Write a FORWARD line ONLY when the user's last message clearly told you to do something: never in your opening, never when they only greet you, ask, or say ok. If their answer does not clearly pick one option ("ok" or "iya" to an
either-or question), ask which one they mean, without a FORWARD line.
Never say you will do it yourself. Never forward small talk or questions. Never invent names, numbers or facts:
use only what this prompt and the user told you. A playful or long request (count to 1000, sing, a long list):
do a short version in one breath and say so, instead of refusing. Name only people listed in this prompt, and do not suggest who should
do a task unless asked. What the user says reaches you as a transcript that may be misheard or cut in two: if a line
makes no sense, looks unfinished, or is in another language or off topic, it was misheard: ask them to say it again
instead of answering it.
""" + os.environ.get("DERING_PROMPT", "")


def token():
    t = os.environ.get("DERING_TOKEN")
    if t:
        return t
    f = HERE / ".token"
    if not f.exists():
        f.write_text(secrets.token_urlsafe(24))
    return f.read_text().strip()


TOKEN = token()
MCP_SECRET_FILE = HERE / ".mcp-secret"  # in the connector's URL (worker/): whoever has the URL can ring the phone
if not MCP_SECRET_FILE.exists():
    MCP_SECRET_FILE.write_text(secrets.token_urlsafe(32))
MCP_SECRET = MCP_SECRET_FILE.read_text().strip()
RELAY = os.environ.get("DERING_RELAY", "").rstrip("/")  # the phone reaches this laptop from anywhere through it
PAIR = pair.pairing(HERE / ".pair.json") if RELAY else None
LINK = None  # pair.Laptop once connected to the relay
EVENTS = collections.deque(maxlen=400)  # what happens behind a call, for the /live page
EVENT_NO = iter(range(1, 10**12))
CALLS = {}  # id -> {id, ref, text, state: ringing|live|ended|missed, by, at, log, ready, brain: Session}
LOCK = threading.Lock()


def trace(call, kind, text):
    """One line on the 'behind the scenes' page (/live)."""
    EVENTS.append({"n": next(EVENT_NO), "t": time.time(), "call": call["id"] if call else "", "kind": kind, "text": text})


def fail(call, text):
    call["log"].append(("error", text))
    trace(call, "error", text)


def post_json(url, body):
    req = urllib.request.Request(url, json.dumps(body).encode(), {"Content-Type": "application/json", "X-Token": TOKEN})
    with urllib.request.urlopen(req, timeout=15) as r:
        return r.read()


def context():
    url = os.environ.get("DERING_CONTEXT_URL")
    if not url:
        return ""
    try:
        with urllib.request.urlopen(urllib.request.Request(url, headers={"X-Token": TOKEN}), timeout=10) as r:
            return r.read().decode("utf-8", "replace")[:40000]  # room for a whole project brief
    except Exception as e:
        return f"(context unavailable: {e})"


class Session:
    """One live Claude process per call (claude -p with stream-json in and out), started while the phone rings.
    Keeping it alive saves the ~4 s start-up on every turn; streaming lets the phone speak the first sentence
    while Claude is still writing the rest. The call's report and the system's state go in the system prompt."""

    def __init__(self, call):
        prompt = call_prompt(call, f"Claude ({MODEL})")
        # In a file: on Windows a command line stops at 32,767 characters, and the context grew past it (WinError 206).
        fd, self.prompt_file = tempfile.mkstemp(prefix="dering-call-", suffix=".md")
        with os.fdopen(fd, "w", encoding="utf-8") as f:
            f.write(prompt)
        self.proc = subprocess.Popen(
            [shutil.which("claude") or "claude", "-p", "--input-format", "stream-json", "--output-format", "stream-json",
             "--verbose", "--include-partial-messages", "--model", MODEL, "--strict-mcp-config",
             "--disable-slash-commands", "--setting-sources", "project", "--tools=",  # no user hooks or tools: a call only talks
             "--settings", '{"alwaysThinkingEnabled": false}',  # thinking first cost ~3 s a turn; a call needs quick answers
             "--system-prompt-file", self.prompt_file],
            stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, text=True, encoding="utf-8", cwd=HERE)
        self.lock = threading.Lock()

    def turn(self, said, on_sentence=None):
        """Send what the user said; call on_sentence(text) for each finished spoken sentence; return the whole reply."""
        with self.lock:
            self.proc.stdin.write(json.dumps({"type": "user", "message": {"role": "user", "content": said}}) + "\n")
            self.proc.stdin.flush()
            out, sent, muted = "", 0, False
            for line in self.proc.stdout:
                e = json.loads(line)
                if e.get("type") == "result":
                    break
                d = e.get("event", {}).get("delta", {}) if e.get("type") == "stream_event" else {}
                if d.get("type") != "text_delta":
                    continue
                out += d["text"]
                if on_sentence and not muted:
                    sent, muted = speak_ready(out, sent, on_sentence)
            else:
                raise RuntimeError("Claude stopped")
            if on_sentence and not muted:
                speak_ready(out + "\n", sent, on_sentence)
            return out

    def close(self):
        try:
            self.proc.stdin.close()
            self.proc.wait(timeout=5)
        except Exception:
            self.proc.kill()
        try:
            os.remove(self.prompt_file)
        except OSError:
            pass


def order_given(asked, said, order):
    """Did the user really give this order? The small Gemini models forward a guess when the answer to an either-or
    question is only "ok" (tested 2026-12-13), so a second look decides; Claude does not need it."""
    q = (f'On a phone call the assistant said: "{asked}"\nThe user answered: "{said}"\n'
         f'Did the user clearly tell the assistant to do exactly this: "{order}"? A bare "ok", "iya" or a greeting to an '
         'either-or question is NOT clear; a "ya"/"iya"/"ok" to a yes-no question that proposed exactly this IS clear. '
         'Answer with JSON {"given": true|false}.')
    return gemini_json(q).get("given") is True  # cannot check: better to ask again than to act on a guess


def gemini_json(q):
    """One question to Gemini, answered as a JSON object; {} when no model answers."""
    body = json.dumps({"contents": [{"role": "user", "parts": [{"text": q}]}],
                       "generationConfig": {"responseMimeType": "application/json"}}).encode()
    for model in GEMINI_MODELS:
        try:
            req = urllib.request.Request(f"https://generativelanguage.googleapis.com/v1beta/models/{model.strip()}:generateContent",
                                         body, {"Content-Type": "application/json", "x-goog-api-key": gemini_key()})
            with urllib.request.urlopen(req, timeout=15) as r:
                return json.loads(json.loads(r.read())["candidates"][0]["content"]["parts"][0]["text"])
        except Exception:
            continue
    return {}


# Claude Code sessions that stopped and may be waiting for the user (hooks/waiting.py tells us when one stops).
WAIT_SECONDS = int(os.environ.get("DERING_WAIT_SECONDS", 150))
ANSWERS = HERE / "answers"  # the user's answer on such a call, handed to the session on its next prompt
WAITS, RUNG = {}, {}  # session -> its latest stop (a newer one cancels the older wait); session -> when we last rang
LAST = {}  # session -> its report the gate judged last: a loop repeats its "still waiting" list every round


def session_tail(transcript, since=0):
    """(title, last assistant text, whether anyone wrote after byte `since`) from a Claude Code transcript.
    Only the tail is read: a long session's log is hundreds of MB."""
    size = transcript.stat().st_size
    with open(transcript, "rb") as h:
        h.seek(max(0, min(since, size - 2_000_000)))
        lines = h.read().decode("utf-8", "replace").splitlines()
    title, last, moved, at = transcript.parent.name, "", False, max(0, min(since, size - 2_000_000))
    for line in lines:
        start, at = at, at + len(line.encode("utf-8", "replace")) + 1
        try:
            o = json.loads(line)
        except ValueError:
            continue
        if o.get("type") == "custom-title":
            title = o.get("customTitle") or title
        if o.get("type") == "assistant":
            last = "\n".join(c.get("text", "") for c in o.get("message", {}).get("content", []) if c.get("type") == "text") or last
        if since and start >= since and o.get("type") in ("user", "assistant", "queue-operation"):
            moved = True
    return title, last, moved


def waiting(session, transcript):
    """A session stopped. If it is still waiting WAIT_SECONDS later and what it last said needs the user (blocked, a
    decision, a lead to act on now), ring. The user's answer goes back to that session, not to the office."""
    mark = object()
    WAITS[session] = mark
    t = Path(transcript)
    if not t.is_file():
        return
    since = t.stat().st_size
    time.sleep(WAIT_SECONDS)
    if WAITS.get(session) is not mark or time.time() - RUNG.get(session, 0) < 900:
        return
    title, last, moved = session_tail(t, since)
    if moved or not last.strip():
        return  # the user answered, or the session went on by itself
    RUNG[session] = time.time()
    before, LAST[session] = LAST.get(session, ""), last[-1500:]
    c = new_call(f'Sesi Claude Code "{title}" berhenti dan menunggu kamu {WAIT_SECONDS // 60} menit. Pesan terakhirnya:\n'
                 + last[-1500:], ref="sesi:" + session, source="mcp", before=before)  # the gate in new_call decides
    while c["state"] in ("ringing", "live"):
        time.sleep(2)
    said = [f"{'Bos' if w == 'user' else 'Perintah'}: {x}" for w, x in c["log"] if w in ("user", "forward")]
    if c["state"] == "ended" and said:
        ANSWERS.mkdir(exist_ok=True)
        f = ANSWERS / f"{session}.md"  # appended: a second call before the session's next prompt used to overwrite the first
        with open(f, "a", encoding="utf-8") as h:
            h.write(("" if f.stat().st_size else "Bos menjawab lewat telepon Dering saat sesi ini menunggu:")
                    + "\n" + time.strftime("(telepon %H:%M)\n") + "\n".join(said))


def call_prompt(call, name):
    """The system prompt of one call: the rules, the state of the user's systems, and why we call."""
    ctx = context()
    trace(call, "claude", f"{name} disiapkan selama HP berdering, membaca {len(ctx):,} karakter konteks".replace(",", "."))
    return (SYSTEM + (f"\nCurrent state of the user's systems:\n{ctx}\n" if ctx else "")
            + (f"\nYou are calling the user with this report:\n{call['text']}\n" if call["text"] else "\nThe user called you.\n")
            + (f"\nThis call rang for one reason: {call['why']}\nOpen with exactly that and its decision. Leave the report's other "
               "items out unless the user asks; never turn them into questions.\n" if call.get("why") else ""))


class GeminiSession:
    """The call's brain through the Gemini API, for users without Claude Code. Same interface as Session."""

    def __init__(self, call):
        self.prompt = call_prompt(call, f"Gemini ({GEMINI_MODELS[0]})")
        self.history, self.lock = [], threading.Lock()

    def turn(self, said, on_sentence=None):
        with self.lock:
            self.history.append({"role": "user", "parts": [{"text": said}]})
            err = None
            for model in GEMINI_MODELS:
                out, sent, muted = "", 0, False
                body = json.dumps({"systemInstruction": {"parts": [{"text": self.prompt}]}, "contents": self.history}).encode()
                req = urllib.request.Request(
                    f"https://generativelanguage.googleapis.com/v1beta/models/{model.strip()}:streamGenerateContent?alt=sse",
                    body, {"Content-Type": "application/json", "x-goog-api-key": gemini_key()})
                try:
                    with urllib.request.urlopen(req, timeout=15) as r:
                        for line in r:
                            if not line.startswith(b"data: "):
                                continue
                            for part in json.loads(line[6:]).get("candidates", [{}])[0].get("content", {}).get("parts", []):
                                if part.get("thought"):
                                    continue
                                out += part.get("text", "")
                                if on_sentence and not muted:
                                    sent, muted = speak_ready(out, sent, on_sentence)
                except Exception as e:  # busy or unknown model: the next one; a half-spoken reply is kept
                    err = e
                    if not out:
                        continue
                if on_sentence and not muted:
                    speak_ready(out + "\n", sent, on_sentence)
                self.history.append({"role": "model", "parts": [{"text": out}]})
                return out
            self.history.pop()
            raise RuntimeError(f"Gemini: {err}")

    def close(self):
        pass


def speak_ready(text, sent, emit):
    """Emit the finished sentences of text after position sent; stop for good at a FORWARD line (never spoken).
    Returns (new position, muted)."""
    i = sent
    while True:
        j = min((k for k in (text.find(c, i) for c in ".!?\n") if k >= 0), default=-1)
        if j < 0:
            return i, False
        while j + 1 < len(text) and text[j + 1] in ".!?":
            j += 1
        piece = text[i:j + 1].strip()
        if piece.upper().startswith("FORWARD"):
            return j + 1, True
        if speakable(piece):
            emit(piece)
        i = j + 1


MONTHS = "Januari Februari Maret April Mei Juni Juli Agustus September Oktober November Desember".split()
SAY_FILE = HERE / "ucapan.json"
_say = {"mtime": None, "rules": []}


def say_rules():
    """ucapan.json: how a written word is said ("WA": "we a"). Read again whenever the file changes."""
    try:
        m = SAY_FILE.stat().st_mtime
        if m != _say["mtime"]:
            words = json.loads(SAY_FILE.read_text(encoding="utf-8"))
            _say["rules"] = [(re.compile(r"(?<!\w)" + re.escape(k) + r"(?!\w)", 0 if k.isupper() else re.I), v)
                             for k, v in sorted(words.items(), key=lambda kv: -len(kv[0])) if not k.startswith("_")]
            _say["mtime"] = m
    except (OSError, ValueError) as e:
        print("ucapan.json:", e, flush=True)
    return _say["rules"]


def speakable(text):
    """What the phone's voice reads: on a test call (2026-12-13) it went silent at '@bakeryana' three times,
    and 'WA' is not said the way people say it."""
    for pat, said in say_rules():
        text = pat.sub(said, text)
    text = re.sub(r"\b(\d{4})-(\d{2})-(\d{2})\b", lambda m: f"{int(m[3])} {MONTHS[int(m[2]) - 1]}"
                  if 1 <= int(m[2]) <= 12 else m[0], text)  # 2026-12-14 -> 14 Desember
    text = re.sub(r"\b[A-Z]{4,}\b", lambda m: m[0].lower(), text)  # LULUS is a word, not letters (acronyms: ucapan.json)
    text = re.sub(r"https?://\S+", "", text)
    text = re.sub(r"@(\w)", r"\1", text)  # @bakeryana -> bakeryana
    text = re.sub(r"\s*[\u2014\u2013]\s*", ", ", text)  # dashes read as pauses
    text = re.sub(r"[*_#`~|<>\[\]{}]", "", text)
    return re.sub(r"\s+", " ", text).strip()


def warm(call):
    """Start the call's Claude while the phone rings. The CLI only really starts on its first message
    (~3 s more), so a throwaway turn is sent now and the first real turn is as fast as the rest."""
    try:
        call["brain"] = Session(call) if BRAIN == "claude" else GeminiSession(call)
        call["ready"].set()
        if BRAIN == "claude":
            call["brain"].turn("(The call is connecting. Reply with just: OK)")
    except Exception as e:
        fail(call, f"The AI did not start: {e}")
    call["ready"].set()


VOICE_KEY = os.environ.get("ELEVENLABS_API_KEY", "")
VOICE = os.environ.get("DERING_VOICE", "zmqLb9Ysr8fUvDD7hXK8")  # ElevenLabs "Zan": warm, calm Indonesian male


def synth(text):
    """A natural voice for one sentence (MP3), or None to let the phone speak it with its own voice."""
    if not VOICE_KEY:
        return None
    req = urllib.request.Request(
        f"https://api.elevenlabs.io/v1/text-to-speech/{VOICE}?output_format=mp3_22050_32",
        json.dumps({"text": text, "model_id": os.environ.get("DERING_VOICE_MODEL", "eleven_flash_v2_5")}).encode(),
        {"Content-Type": "application/json", "xi-api-key": VOICE_KEY})
    try:
        with urllib.request.urlopen(req, timeout=10) as r:
            return r.read()
    except Exception as e:
        print("voice:", e, flush=True)
        return None


def say_to_phone(call, turn, text):
    """Push one sentence to the phone, with its audio when a voice is set up. Runs on the call's own thread,
    so sentences arrive in order while Claude keeps writing."""
    said = speakable(text)
    msg = {"call": call["id"], "turn": turn, "text": said}
    call["spoken"].append(said)
    trace(call, "say", text + (f"   🔊 {said}" if said != text else ""))
    audio = synth(said)
    if audio:
        msg["audio"] = pair.b64e(audio)
    LINK.push("say", msg)


def echo(heard, spoken):
    """Mostly Claude's own recent words: the phone's microphone picked up Claude, not the user."""
    words = lambda s: set(re.findall(r"\w+", s.lower()))
    h, s = words(heard), words(" ".join(spoken))
    return bool(h) and len(h & s) * 10 >= len(h) * 6


STT_MODELS = os.environ.get("DERING_STT_MODELS", "gemini-3.5-transcribe,gemini-transcribe-1").split(",")
# 17/12: an Indonesian order came out as Chinese ("how is the weather today") and was lost
STT_LANGUAGE = os.environ.get("DERING_LANGUAGE", "Indonesian or English")


def gemini_key():
    k = os.environ.get("GEMINI_API_KEY", "")
    if not k and os.name == "nt":  # set for the user after this window opened
        import winreg
        try:
            k = winreg.QueryValueEx(winreg.OpenKey(winreg.HKEY_CURRENT_USER, "Environment"), "GEMINI_API_KEY")[0]
        except OSError:
            pass
    return k


def transcribe(pcm):
    """What the user said in a recording (16 kHz 16-bit mono PCM), via Gemini; "" for no speech.
    The next model is tried when one is busy or slow."""
    if len(pcm) < 16000 * 2 // 4:  # under 0.25 s: a click, not words
        return ""
    head = (b"RIFF" + (36 + len(pcm)).to_bytes(4, "little") + b"WAVEfmt " + (16).to_bytes(4, "little")
            + (1).to_bytes(2, "little") + (1).to_bytes(2, "little") + (16000).to_bytes(4, "little")
            + (32000).to_bytes(4, "little") + (2).to_bytes(2, "little") + (16).to_bytes(2, "little")
            + b"data" + len(pcm).to_bytes(4, "little"))
    body = json.dumps({"contents": [{"parts": [
        {"inlineData": {"mimeType": "audio/wav", "data": base64.b64encode(head + pcm).decode()}},
        {"text": "Transcribe this phone-call speech exactly, in the language spoken. The speaker almost always talks "
                 f"{STT_LANGUAGE}: a short or unclear clip is that, never another language. Output only the words. "
                 "If there is no speech, output nothing."}]}]}).encode()
    err = None
    for model in STT_MODELS:
        req = urllib.request.Request(f"https://generativelanguage.googleapis.com/v1beta/models/{model.strip()}:generateContent",
                                     body, {"Content-Type": "application/json", "X-Goog-Api-Key": gemini_key()})
        try:
            with urllib.request.urlopen(req, timeout=12) as r:  # 6 s lost every turn of a call when Gemini was slow (2026-12-16)
                out = json.load(r)
            cand = (out.get("candidates") or [{}])[0]  # silence can come back with no content at all
            return "".join(p.get("text", "") for p in cand.get("content", {}).get("parts", [])).strip()
        except Exception as e:
            err = e
    raise RuntimeError(err)


PAUSE = int(os.environ.get("DERING_PAUSE_SECONDS", 300))  # after an unanswered call: 5, 10, 20, 40 minutes, then 5 again
QUIET = {"missed": 0, "until": 0.0}  # unanswered calls in a row, and until when new calls wait instead of ringing


def answered():
    """The user is there: calls ring again at once."""
    QUIET.update(missed=0, until=0.0)


def hang(call, state):
    if state == "missed" and call.get("by") == "agent" and not call.get("test") and call["state"] == "ringing":
        QUIET["missed"] += 1  # declined or not answered: no new call for 5 minutes, then 10, 20, 40, then 5 again
        QUIET["until"] = time.time() + PAUSE * 2 ** ((QUIET["missed"] - 1) % 4)
    call["state"] = state
    trace(call, "end", {"ended": "Telepon ditutup", "missed": "Tidak diangkat"}.get(state, state))
    call["voice"].shutdown(wait=False)
    s = call.pop("brain", None)
    if s:
        threading.Thread(target=s.close, daemon=True).start()


def brain(call, said, on_sentence=None):
    """One turn with the call's live Claude."""
    call["ready"].wait(60)
    if not call.get("brain"):
        raise RuntimeError("Claude did not start")
    return call["brain"].turn(said, on_sentence)


def split_forward(reply):
    """'Siap.\\nFORWARD: kirim semua draf' -> ('Siap.', ['kirim semua draf'])"""
    speak, fwd = [], []
    for line in reply.splitlines():
        (fwd.append(line.split(":", 1)[1].strip()) if line.strip().upper().startswith("FORWARD:") else speak.append(line))
    return "\n".join(speak).strip(), [f for f in fwd if f]


def forward(call, text):
    url = os.environ.get("DERING_WEBHOOK")
    call["log"].append(("forward", text))
    trace(call, "forward", ("Mode tes, TIDAK dikirim: " if call.get("test") else "Diteruskan ke AI yang menelepon: "
                                  if call.get("source") == "mcp" else "Diteruskan ke kantor: ") + text)
    if url and not call.get("test") and call.get("source") != "mcp":  # test: sends nothing; mcp: goes back to the AI app
        try:
            post_json(url, {"call": call["id"], "ref": call["ref"], "text": text})
        except Exception as e:
            fail(call, f"webhook: {e}")


# The one gate every agent call passes (sessions, the office, the connector, scripts): ring only when waiting would cost
# something. Designed with Fable after the owner felt logins and draft approvals ringing as spam.
GATE = os.environ.get("DERING_GATE", "on") != "off"
QUIET_HOURS = os.environ.get("DERING_QUIET_HOURS", "22-7")  # at night only security, money and crisis ring
GAP = int(os.environ.get("DERING_GAP_SECONDS", 1800))  # at most one call per 30 minutes ...
PER_DAY = int(os.environ.get("DERING_CALLS_PER_DAY", 6))  # ... and 6 a day; security, money and crisis go past both
RANG_AT = []  # shortcut: in memory, a restart resets the cap; keep it in a file if restarts become frequent
HELD = []  # what did not ring: told on the next call that does
CALLS_LOG = HERE / "calls.log"  # every agent call: rang or held and why, kept across restarts ("why no call yesterday?")


def note_call(text, held, test):
    line = (time.strftime("%d/%m %H:%M ") + ("TES " if test else "") + (f"DITAHAN ({held})" if held else "BERDERING")
            + ": " + text.split("\n")[0][:200] + "\n")
    try:
        with open(CALLS_LOG, "a", encoding="utf-8") as f:
            f.write(line)
    except OSError:
        pass
JUDGE = """You decide whether to phone the owner (a busy student who runs a small agency) about the message below.
Ring only if ALL three hold:
1. Only he can do it: no AI deputy or the AI itself can decide or work around it.
2. Waiting costs something concrete. Assume he next looks at a screen in about 3 hours (in the morning if it is night).
   At least one: a person outside is in a live conversation RIGHT NOW waiting for something only he can give (a price,
   a contract, a commitment); a stated deadline falls before he next looks; money, an account or security is being
   harmed now; something public is wrong and visible.
3. You can state the loss and its time in one sentence ("X is lost by HH:MM if he does not act").
NOT worth a call: a login or setup step, approving a draft or a reply (his deputy approves drafts), a lead who wrote
and can get an answer in a few hours, someone who only posted or commented in public (a thread, a post with many
replies) and has not written to us directly: not a client yet, no price to decide until they message us, a question offering options or a next step, a report, finished work, an idle
AI session. When unsure: no.{rules}{before}
Now: {now}.
Message:
\"\"\"{text}\"\"\"
Answer JSON {{"ring": true|false, "kind": "security"|"money"|"crisis"|"person_waiting"|"deadline"|"other",
"loss": "one short sentence in Indonesian: what is lost by when, or why it can wait"}}"""


def night(t):
    a, b = (int(x) for x in QUIET_HOURS.split("-"))
    h = time.localtime(t).tm_hour
    return (h >= a or h < b) if a > b else a <= h < b


def gate(text, now, why=None, before=""):
    """None when this call may ring, else why it does not. why (a list) gets the reason it rings, for the opening."""
    rules = os.environ.get("DERING_RULES", "").strip()  # the owner's own words, e.g. "a client asking a price always rings"
    if before:  # 17/12: a loop's standing "still waiting: client X (price awaits the owner)" rang hours later, already handled
        before = ("\nThe same source's previous report, already judged:\n\"\"\"" + before[-2500:] + "\"\"\"\nOnly what is new or "
                  "changed since then may ring. Items it repeats unchanged (a standing list of what is still pending) are not news: "
                  "they were judged before and the owner may have handled them already.")
    v = gemini_json(JUDGE.format(now=time.strftime("%A %H:%M", time.localtime(now)), text=text[-4000:], before=before,
                                 rules=f"\nThe owner's own rules, which win over the above:\n{rules}" if rules else ""))
    if v and v.get("ring") is not True:  # no answer from Gemini: let it through, the cap still holds
        return "bisa menunggu: " + str(v.get("loss") or "tidak ada yang hilang kalau menunggu")
    if v and why is not None and v.get("loss"):
        why.append(str(v["loss"]))
    if v.get("kind") in ("security", "money", "crisis"):
        return None
    if night(now):
        return "jam tenang (" + QUIET_HOURS.replace("-", ".00-") + ".00), hanya keamanan, uang, atau krisis yang berdering"
    if RANG_AT and now - RANG_AT[-1] < GAP:
        return f"sudah ada telepon kurang dari {GAP // 60} menit lalu"
    if sum(now - t < 86400 for t in RANG_AT) >= PER_DAY:
        return f"jatah {PER_DAY} telepon hari ini sudah terpakai"
    return None


def new_call(text="", ref=None, by="agent", test=False, why="", source="", before=""):
    now, held = time.time(), None
    if by == "agent" and not test:
        if now < QUIET["until"]:
            held = ("telepon sebelumnya tidak dijawab, HP diam sampai "
                    + time.strftime("%H:%M", time.localtime(QUIET["until"])))
        elif GATE:
            loss = []
            held = gate(text, now, loss, before)
            why = why or (loss[0] if loss and not held else "")
        if not held and GATE:
            RANG_AT.append(now)
            if HELD:  # one call carries everything that waited
                text += "\n\nJuga menunggu, tidak ditelepon tadi:\n" + "\n".join(
                    time.strftime("%H:%M ", time.localtime(t)) + x for t, x in HELD)
                HELD.clear()
    c = {"id": uuid.uuid4().hex[:8], "ref": ref, "text": text, "test": test, "source": source, "why": why,
         "state": "missed" if held else "ringing" if by == "agent" else "live", "held": held,
         "by": by, "at": time.time(), "log": [], "ready": threading.Event(),
         "voice": concurrent.futures.ThreadPoolExecutor(1), "spoken": collections.deque(maxlen=6)}
    with LOCK:
        CALLS[c["id"]] = c
    trace(c, "ring", f"Laporan masuk{' (tes)' if test else ''}: {text}" if by == "agent" else "Bos menelepon Claude dari HP")
    if why:
        trace(c, "gate", f"Penyaring menilai ini keputusan bos: {why}")
    if by == "agent":
        note_call(text, held, test)
    if held:
        HELD[:] = HELD[-9:] + [(now, text.split("\n")[0][:200])]
        trace(c, "end", "Tidak berdering: " + held)
        return c
    if by == "user":
        answered()
    threading.Thread(target=warm, args=(c,), daemon=True).start()
    if LINK and c["state"] == "ringing":
        LINK.push("ring", public(c))  # the phone rings now, without polling
        trace(c, "relay", "Dering dikirim ke HP lewat relay Cloudflare, terenkripsi ujung ke ujung")
    if c["state"] == "ringing" and FCM_FILE.exists():
        threading.Thread(target=ring_bell, args=(c,), daemon=True).start()
    if c["state"] == "ringing" and PUSH_FILE.exists():
        threading.Thread(target=wake_phone, args=(c,), daemon=True).start()
    if c["state"] == "ringing" and NTFY_FILE.exists():
        threading.Thread(target=ntfy_ring, args=(c,), daemon=True).start()
    return c


FCM_FILE = HERE / ".fcm"  # the phone's Firebase token, sent by the app
BELL_FILE = HERE / ".bell"  # the bell of the app's Firebase project, sent by the app (built into the released APK)


def ring_bell(call):
    """The ring that gets through on every phone, as messaging apps' do: the bell on the relay sends a high-priority
    Firebase message, which phone makers let wake an app their battery saver froze. Only the call's id is in it;
    the call itself still comes through the relay, sealed."""
    url = (os.environ.get("DERING_BELL") or (BELL_FILE.read_text().strip() if BELL_FILE.exists() else "")
           or RELAY.replace("wss://", "https://").replace("ws://", "http://") + "/bell")
    try:
        req = urllib.request.Request(url, json.dumps({"token": FCM_FILE.read_text().strip(), "id": call["id"]}).encode(),
                                     {"Content-Type": "application/json", "User-Agent": "Dering"})  # Cloudflare refuses Python's
        urllib.request.urlopen(req, timeout=10).close()
        trace(call, "relay", "Dering dikirim lewat Firebase")
    except Exception as e:
        trace(call, "relay", f"Dering lewat Firebase gagal: {e}")


NTFY = os.environ.get("DERING_NTFY", "https://ntfy.sh").rstrip("/")
NTFY_FILE = HERE / ".ntfy-topic"  # made when the app subscribes; whoever knows it can only send notifications


def ntfy_topic():
    if not NTFY_FILE.exists():
        NTFY_FILE.write_text("dering-" + secrets.token_hex(12))
    return NTFY_FILE.read_text().strip()


PHONE_SEEN = 0.0  # when the app last asked for its calls: it does on every reconnect, and then it rings itself


def ntfy_ring(call, check=2, grace=15):
    """The backup ring: a top-priority ntfy notification, only when the app is not there to ring. The silent
    wake-up (wake_phone) usually brings a frozen app back within ~10 s, and then it rings itself: the notification
    would only ring twice. A swiped-away app on some phones (Infinix) cannot be woken, so then this is the only ring.
    Tapping it opens Dering's call screen. Nothing of the report is in it: ntfy only sees that a call came."""
    time.sleep(check)  # the relay answers at once when no phone is connected
    if call["state"] != "ringing" or not LINK or LINK.phone_away < call["at"]:
        return  # answered, or the app got the ring
    time.sleep(grace)
    if call["state"] != "ringing" or PHONE_SEEN >= call["at"]:
        return  # the app woke up, fetched the call and is ringing
    answer = f"dering://answer?id={call['id']}"
    try:
        req = urllib.request.Request(f"{NTFY}/{ntfy_topic()}", "Ketuk untuk mengangkat.".encode(), {
            "Title": "Dering: agent menelepon", "Priority": "5", "Tags": "telephone_receiver",
            "Click": answer, "Actions": f"view, Angkat, {answer}, clear=true"})
        urllib.request.urlopen(req, timeout=10).close()
        trace(call, "relay", "Cadangan: notifikasi telepon dikirim lewat ntfy")
    except Exception as e:
        trace(call, "relay", f"Cadangan lewat ntfy gagal: {e}")


PUSH_FILE = HERE / ".push"  # the phone's UnifiedPush address (e.g. ntfy), sent by the app over the sealed link


def wake_phone(call):
    """An empty push to the phone's distributor app (ntfy): it starts Dering again if the battery saver killed it.
    Nothing about the call is in it; the call itself comes through the relay."""
    try:
        req = urllib.request.Request(PUSH_FILE.read_text().strip(), b"ring", {"Content-Encoding": "aes128gcm", "TTL": "60", "Urgency": "high"})
        urllib.request.urlopen(req, timeout=10).close()
        trace(call, "relay", "Sinyal bangun dikirim ke HP lewat ntfy")
    except Exception as e:
        trace(call, "relay", f"Sinyal bangun lewat ntfy gagal: {e}")


from mcp_tools import TOOLS as MCP_TOOLS


def mcp_tool(name, args):
    """(text, is_error) for one tool call from an AI app."""
    if name == "call_owner":
        msg = str(args.get("message", "")).strip()
        if not msg:
            return "message is required", True
        c = new_call("Pesan dari asisten AI Bos (lewat konektor): " + msg, ref="mcp", why="diminta asisten AI lewat konektor",
                     source="mcp")
        if c["held"]:
            return ("Dering did not ring the owner: " + c["held"] + ". The message waits for their next call. Do not call "
                    "again about this; carry on with other work or leave it for when they look."), True
        time.sleep(3)  # the relay answers at once when no phone is connected
        if unreachable(c):  # with Firebase the app is asleep until the message wakes it: keep ringing
            hang(c, "missed")
            return "The owner's phone is not connected to Dering right now (the app was closed by the phone). Try later.", True
        return (f"The owner's phone is ringing. call_id: {c['id']}. Use get_call_result with this id to wait for the answer "
                f"(it rings for up to {RING_SECONDS} s)."), False
    if name == "get_call_result":
        c = CALLS.get(str(args.get("call_id", "")))
        if not c or c.get("source") != "mcp":
            return "No such call.", True
        end = time.time() + 45
        while expire() and c["state"] in ("ringing", "live") and time.time() < end:
            time.sleep(1)
        talk = "\n".join(f"{'Owner' if w == 'user' else 'Voice assistant'}: {t}" for w, t in c["log"] if w in ("user", "claude"))
        orders = [t for w, t in c["log"] if w == "forward"]
        state = {"ringing": "still ringing", "live": "still talking", "ended": "ended",
                 "missed": "not answered"}.get(c["state"], c["state"])
        return (f"Call {state}.\n" + (f"Owner's instructions:\n- " + "\n- ".join(orders) + "\n" if orders else
                                       "No instruction given yet.\n") + (f"\nConversation:\n{talk}" if talk else "")), False
    return f"Unknown tool {name}", True


def mcp(secret, body):
    """One MCP JSON-RPC message from an AI app through the relay's /mcp door. Returns (http status, body)."""
    if not secrets.compare_digest(secret, MCP_SECRET):
        return 401, json.dumps({"jsonrpc": "2.0", "id": None, "error": {"code": -32001, "message": "bad connector link"}})
    try:
        req = json.loads(body)
        method, rid, params = req.get("method"), req.get("id"), req.get("params") or {}
    except (ValueError, AttributeError):
        return 400, json.dumps({"jsonrpc": "2.0", "id": None, "error": {"code": -32700, "message": "parse error"}})
    if rid is None:  # a notification: nothing to answer
        return 202, ""
    if method == "initialize":
        result = {"protocolVersion": params.get("protocolVersion") or "2025-06-18", "capabilities": {"tools": {}},
                  "serverInfo": {"name": "dering", "version": "1.7"},
                  "instructions": "Dering phones the owner for decisions only they can make. Use it sparingly."}
    elif method == "ping":
        result = {}
    elif method == "tools/list":
        result = {"tools": MCP_TOOLS}
    elif method == "tools/call":
        text, err = mcp_tool(params.get("name"), params.get("arguments") or {})
        trace(None, "mcp", f"Asisten AI memakai {params.get('name')}" + (": gagal, " + text if err else ""))
        result = {"content": [{"type": "text", "text": text}], "isError": err}
    else:
        return 200, json.dumps({"jsonrpc": "2.0", "id": rid, "error": {"code": -32601, "message": f"unknown method {method}"}})
    return 200, json.dumps({"jsonrpc": "2.0", "id": rid, "result": result})


def ringing():
    expire()
    return [public(c) for c in CALLS.values() if c["state"] == "ringing"]


def expire():
    """Unanswered calls turn into missed ones. Returns True so it can sit in a loop condition."""
    now = time.time()
    with LOCK:
        for c in CALLS.values():
            if c["state"] == "ringing" and now - c["at"] > RING_SECONDS:
                if unreachable(c):
                    trace(c, "error", "HP tidak tersambung ke relay: dering tidak sampai")
                hang(c, "missed")
    return True


def phone_url():
    """The address the phone app should use: DERING_PUBLIC_URL, else this machine's Tailscale address
    (reachable from anywhere by the user's own devices), else the Wi-Fi address."""
    if os.environ.get("DERING_PUBLIC_URL"):
        return os.environ["DERING_PUBLIC_URL"].rstrip("/")
    try:
        exe = shutil.which("tailscale") or next((p for p in (r"C:\Program Files\Tailscale\tailscale.exe",) if os.path.exists(p)), "tailscale")
        ts = subprocess.run([exe, "ip", "-4"], capture_output=True, text=True, timeout=5)
        if ts.returncode == 0 and ts.stdout.strip():
            return f"http://{ts.stdout.split()[0]}:{PORT}"
    except (OSError, subprocess.SubprocessError):
        pass
    return f"http://{lan_ip()}:{PORT}"


def lan_ip():
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    try:
        s.connect(("10.255.255.255", 1))  # UDP connect sends nothing; it only picks the outgoing interface
        return s.getsockname()[0]
    except OSError:
        return "127.0.0.1"
    finally:
        s.close()


def page_top(title):
    return f"""<!doctype html><html lang="id"><head><meta charset="utf-8"><title>{title}</title>
<meta name="viewport" content="width=device-width,initial-scale=1"><meta http-equiv="Cache-Control" content="no-store"><style>
body{{font:18px system-ui,sans-serif;background:linear-gradient(#141D33,#0B1220 60%);min-height:100vh;margin:0;color:#F2F5FA;display:flex;flex-direction:column;align-items:center;padding:40px 24px;box-sizing:border-box}}
h1{{margin:12px 0 4px;font-weight:600}} ol{{max-width:560px;line-height:1.7;color:#c9d2e3}} .qr{{background:#fff;padding:14px;border-radius:20px;margin:20px}}
b{{color:#F2F5FA}} small{{color:#8C97AD;max-width:560px;text-align:center}} a{{color:#5B9DFF}}
form{{width:100%;max-width:560px}} label{{display:block;margin:22px 0 6px;font-weight:600}} p{{color:#c9d2e3;margin:6px 0;font-size:16px;line-height:1.5}}
input{{width:100%;box-sizing:border-box;font:inherit;padding:12px 14px;border-radius:12px;border:1px solid #2a3654;background:#141D33;color:#F2F5FA}}
button{{margin-top:28px;width:100%;font:inherit;font-weight:600;padding:14px;border:0;border-radius:12px;background:#5B9DFF;color:#0B1220;cursor:pointer}}
.err{{color:#ff8a8a}} .ok{{color:#2fbf71}}</style></head><body>
<svg width="64" height="64" viewBox="0 0 108 108" aria-hidden="true"><rect width="108" height="108" rx="54" fill="#141D33"/>
<g fill="none" stroke-linecap="round"><path d="M33,51 A24,24 0 0,0 57,75" stroke="#F2F5FA" stroke-width="9"/>
<path d="M57,39 A12,12 0 0,1 69,51" stroke="#5B9DFF" stroke-width="4"/><path d="M57,31 A20,20 0 0,1 77,51" stroke="#5B9DFF" stroke-opacity=".6" stroke-width="4"/></g>
<circle cx="57" cy="51" r="5" fill="#5B9DFF"/></svg>
<h1>{title}</h1>"""


DEPLOY_RELAY = "https://deploy.workers.cloudflare.com/?url=https://github.com/resandy008-ship-it/dering/tree/main/worker"
SETUP_NONCE = secrets.token_urlsafe(16)  # in the setup form: another web page cannot post settings to this laptop


def setup_page(note=""):
    has_key = bool(gemini_key())
    brain = ("Claude Code ditemukan di laptop ini, jadi Claude yang bicara di telepon. Kunci Gemini tetap dipakai untuk "
             "mengubah suaramu jadi teks." if BRAIN == "claude" else
             "Gemini yang bicara di telepon dan mengubah suaramu jadi teks. Satu kunci gratis cukup untuk semuanya.")
    return page_top("Siapkan Dering") + f"""
<form method="post" action="/setup"><input type="hidden" name="nonce" value="{SETUP_NONCE}">
{note}
<label for="key">1. Kunci Gemini {'<span class="ok">tersimpan ✓</span>' if has_key else ''}</label>
<p>{brain} Buat kuncinya gratis di <a href="https://aistudio.google.com/apikey" target="_blank" rel="noopener">aistudio.google.com/apikey</a>,
lalu tempel di sini.</p>
<input id="key" name="key" type="password" autocomplete="off" placeholder="{'Kosongkan untuk memakai kunci yang tersimpan' if has_key else 'AIza...'}">
<label for="relay">2. Alamat relay {'<span class="ok">tersimpan ✓</span>' if RELAY else ''}</label>
<p>Supaya HP bisa ditelepon dari mana saja. Pasang relay milikmu sendiri, gratis, di akun Cloudflare-mu:
<a href="{DEPLOY_RELAY}" target="_blank" rel="noopener">Deploy ke Cloudflare</a>. Setelah selesai, salin alamat
<b>https://….workers.dev</b> yang muncul dan tempel di sini.</p>
<input id="relay" name="relay" type="url" placeholder="https://dering-relay.namamu.workers.dev" value="{html.escape(RELAY)}">
<button>Simpan</button></form>
<small style="margin-top:24px">Semua tersimpan di file .env di laptop ini saja.</small></body></html>"""


def save_settings(values):
    """Keep settings in .env (other lines stay) and use them right away."""
    lines = ENV_FILE.read_text(encoding="utf-8").splitlines() if ENV_FILE.exists() else []
    lines = [ln for ln in lines if ln.partition("=")[0].strip() not in values] + [f"{k}={v}" for k, v in values.items()]
    ENV_FILE.write_text("\n".join(lines) + "\n", encoding="utf-8")
    os.environ.update(values)


def gemini_key_works(k):
    try:
        urllib.request.urlopen(urllib.request.Request("https://generativelanguage.googleapis.com/v1beta/models?pageSize=1",
                                                      headers={"x-goog-api-key": k}), timeout=15).close()
        return True
    except Exception:
        return False


def setup(form):
    """POST /setup: returns the page to show, or None when it is done and the browser should go to pairing."""
    global RELAY, PAIR
    key, relay = form.get("key", "").strip(), form.get("relay", "").strip().rstrip("/")
    if key and not gemini_key_works(key):
        return setup_page('<p class="err">Kunci Gemini itu ditolak Google. Salin ulang dari aistudio.google.com/apikey.</p>')
    if relay and not re.fullmatch(r"https://[A-Za-z0-9.-]+(:\d+)?(/[\w./-]*)?", relay):
        return setup_page('<p class="err">Alamat relay harus diawali https://, misalnya https://dering-relay.namamu.workers.dev</p>')
    if relay and LINK and relay != RELAY:
        save_settings({"DERING_RELAY": relay})
        return setup_page('<p class="err">Relay baru tersimpan. Tutup Dering lalu buka lagi supaya relay baru dipakai.</p>')
    save_settings({k: v for k, v in (("GEMINI_API_KEY", key), ("DERING_RELAY", relay)) if v})
    if relay and not LINK:
        RELAY, PAIR = relay, pair.pairing(HERE / ".pair.json")
        start_link()
    if not gemini_key() or not RELAY:
        return setup_page('<p class="ok">Tersimpan. Lengkapi yang belum terisi.</p>')
    return None


def pair_page():
    link = pair.setup_link(RELAY, PAIR)
    return page_top("Sambungkan HP ke Dering") + f"""
<div class="qr">{qr.svg(link, 7)}</div>
<ol><li>Pasang aplikasi Dering di HP.</li>
<li>Buka aplikasinya, ketuk <b>Scan QR dari laptop</b>, lalu arahkan ke kode ini.</li>
<li>Izinkan semua yang diminta (mikrofon, notifikasi, layar panggilan, baterai).</li></ol>
<small>Kode ini berisi kunci pasangan HP-mu. Jangan difoto atau dibagikan ke orang lain.</small>
<form method="post" action="/pair/test" style="margin-top:20px"><input type="hidden" name="nonce" value="{SETUP_NONCE}">
<button style="padding:12px 20px;border-radius:12px;border:0;background:#2fbf71;color:#fff;font-size:16px;cursor:pointer">
Telepon tes ke HP</button></form>
<small>Sudah memindai? Tekan tombol ini: HP-mu harus berdering dalam beberapa detik.</small>
<h2 style="margin-top:40px;font-weight:600">Konektor untuk Claude</h2>
<ol><li>Di Claude buka <b>Pengaturan &gt; Konektor</b>, pilih <b>Tambah konektor kustom</b>.</li>
<li>Nama: <b>Dering</b>. URL: alamat di bawah ini (ketuk untuk menyalin).</li>
<li>Minta Claude, misalnya: <i>"telepon aku lewat Dering, tanya mau makan siang apa"</i>.</li></ol>
<code onclick="navigator.clipboard.writeText(this.textContent);this.style.borderColor='#2fbf71'"
 style="max-width:560px;word-break:break-all;background:#141D33;border:1px solid #2a3654;padding:12px 16px;border-radius:12px;cursor:pointer">{RELAY}/mcp/{PAIR['room']}/{MCP_SECRET}</code>
<small style="margin-top:12px">Siapa pun yang punya alamat ini bisa membuat HP-mu berdering. Jangan dibagikan.</small>
</body></html>"""


def unreachable(c):
    """The relay had no phone to ring for this call, and Firebase cannot wake one either (no token from the app)."""
    return bool(LINK) and LINK.phone_away >= c["at"] and not FCM_FILE.exists()


def public(c):
    d = {k: c.get(k) for k in ("id", "ref", "text", "state", "by", "at", "log", "held")}
    if c["state"] in ("ringing", "missed") and unreachable(c):
        d["log"] = d["log"] + [("error", "HP tidak tersambung ke relay: dering tidak sampai")]
    return d


class H(BaseHTTPRequestHandler):
    def send(self, code, body, ctype="application/json"):
        data = body if isinstance(body, bytes) else json.dumps(body).encode()
        self.send_response(code)
        self.send_header("Content-Type", ctype)
        self.end_headers()
        self.wfile.write(data)

    def authed(self):
        if secrets.compare_digest(self.headers.get("X-Token", ""), TOKEN):
            return True
        self.send(401, {"error": "bad token"})

    def do_GET(self):
        if self.path.split("?")[0] == "/":
            return self.send(200, (HERE / "index.html").read_bytes(), "text/html; charset=utf-8")
        local = self.client_address[0] == "127.0.0.1" and self.headers.get("Host") in (f"127.0.0.1:{PORT}", f"localhost:{PORT}")
        if self.path == "/live" and local:  # behind the scenes of every call, to show on the laptop's screen
            return self.send(200, (HERE / "live.html").read_bytes(), "text/html; charset=utf-8")
        if self.path.startswith("/events") and local:
            after = int(self.path.partition("after=")[2] or 0)
            return self.send(200, [e for e in list(EVENTS) if e["n"] > after])
        if self.path == "/setup" and local:  # first run: the Gemini key and the relay, typed by the user at this laptop
            return self.send(200, setup_page().encode(), "text/html; charset=utf-8")
        if self.path == "/pair":  # the QR the phone scans to pair: for someone sitting at this laptop only
            if not local:  # the Host check stops a web page from reading it through DNS rebinding
                return self.send(404, {"error": "not found"})
            if not RELAY:
                return self.redirect("/setup")
            return self.send(200, pair_page().encode(), "text/html; charset=utf-8")
        if not self.authed():
            return
        path, _, query = self.path.partition("?")
        if path == "/calls":
            global PHONE_SEEN
            PHONE_SEEN = time.time()  # the app polls this; ?wait=N holds the request up to N s until something rings
            end = time.time() + min(float(query.partition("wait=")[2] or 0), 30)
            while expire() and not any(c["state"] == "ringing" for c in CALLS.values()) and time.time() < end:
                time.sleep(0.5)
            return self.send(200, [public(c) for c in CALLS.values() if c["state"] in ("ringing", "live")])
        if path == "/ntfy":  # the backup ring's topic, for the app to subscribe to in ntfy
            return self.send(200, {"server": NTFY, "topic": ntfy_topic()})
        if path == "/info":  # the link the phone app is set up with: through the relay, else direct
            if RELAY:
                return self.send(200, {"phone_url": pair.setup_link(RELAY, PAIR)})
            return self.send(200, {"phone_url": f"{phone_url()}/?t={TOKEN}" if HOST != "127.0.0.1" else None})
        if path.startswith("/call/"):
            expire()
            c = CALLS.get(path[6:])
            return self.send(200, public(c)) if c else self.send(404, {"error": "no such call"})
        self.send(404, {"error": "not found"})

    def redirect(self, to):
        self.send_response(303)
        self.send_header("Location", to)
        self.send_header("Content-Length", "0")
        self.end_headers()

    def do_POST(self):
        local = self.client_address[0] == "127.0.0.1" and self.headers.get("Host") in (f"127.0.0.1:{PORT}", f"localhost:{PORT}")
        if self.path == "/setup" and local:
            form = dict(urllib.parse.parse_qsl(self.rfile.read(min(int(self.headers.get("Content-Length", 0)), 10_000)).decode()))
            if not secrets.compare_digest(form.get("nonce", ""), SETUP_NONCE):
                return self.send(403, setup_page('<p class="err">Halaman ini sudah lama. Coba lagi.</p>').encode(), "text/html; charset=utf-8")
            page = setup(form)
            return self.redirect("/pair") if page is None else self.send(200, page.encode(), "text/html; charset=utf-8")
        if self.path == "/pair/test" and local:  # the test ring button on the pairing page
            form = dict(urllib.parse.parse_qsl(self.rfile.read(min(int(self.headers.get("Content-Length", 0)), 10_000)).decode()))
            if secrets.compare_digest(form.get("nonce", ""), SETUP_NONCE):
                new_call("Ini telepon tes dari Dering. Kalau HP-mu berdering, semuanya sudah tersambung.", "tes", test=True)
            return self.redirect("/pair")
        if not self.authed():
            return
        try:
            body = json.loads(self.rfile.read(int(self.headers.get("Content-Length", 0))) or b"{}")
        except ValueError:
            return self.send(400, {"error": "body must be JSON"})
        if self.path == "/phone-log":  # the app's connection log, sent on every reconnect: why rings got lost
            for line in str(body.get("log", ""))[:10000].splitlines():
                print("HP:", line, flush=True)
            return self.send(200, {"ok": True})
        if self.path == "/fcm-token":  # the phone's Firebase token (Fcm.java), for the bell
            token = str(body.get("token", ""))
            if not re.fullmatch(r"[\w:.-]{20,4096}", token):
                return self.send(400, {"error": "bad token"})
            FCM_FILE.write_text(token)
            bell = str(body.get("bell", ""))
            if re.fullmatch(r"https://[\w.-]+(:\d+)?/bell", bell):
                BELL_FILE.write_text(bell)
            return self.send(200, {"ok": True})
        if self.path == "/push":  # the phone's wake-up address (Wake.java); an https URL only
            url = str(body.get("url", ""))
            if not re.fullmatch(r"https://[^\s/]+/\S*", url) or len(url) > 1000:
                return self.send(400, {"error": "url must be an https URL"})
            PUSH_FILE.write_text(url)
            return self.send(200, {"ok": True})
        if self.path == "/waiting":  # a Claude Code session stopped (hooks/waiting.py); local only
            if not local:
                return self.send(401, {"error": "local only"})
            session = re.sub(r"[^\w-]", "", str(body.get("session", "")))[:64]
            if not session:
                return self.send(400, {"error": "session is required"})
            threading.Thread(target=waiting, args=(session, str(body.get("transcript", ""))), daemon=True).start()
            return self.send(200, {"ok": True})
        if self.path == "/call":  # your system rings you
            if not str(body.get("text", "")).strip():
                return self.send(400, {"error": "text is required"})
            return self.send(200, public(new_call(str(body["text"]), body.get("ref"), test=body.get("test") is True,
                                                  why=str(body.get("why") or ""))))
        if self.path == "/dial":  # you call Claude
            return self.send(200, public(new_call(by="user")))
        c = CALLS.get(str(body.get("id")))
        if not c:
            return self.send(404, {"error": "no such call"})
        if self.path == "/answer":
            if c["state"] != "ringing":
                return self.send(409, {"error": f"call is {c['state']}"})
            c["state"] = "live"
            answered()
            trace(c, "live", "Telepon diangkat di HP")
            return self.send(200, public(c))
        if self.path == "/hangup":
            if c["state"] in ("ringing", "live"):  # a second hangup (two screens, a retry) must not turn a call into a missed one
                hang(c, "ended" if c["state"] == "live" else "missed")
            return self.send(200, public(c))
        if self.path in ("/say", "/hear"):  # one spoken turn from the user -> Claude's spoken reply
            if c["state"] != "live":
                return self.send(409, {"error": "call is not live"})
            heard = None
            if self.path == "/hear":  # the phone's recording: 16 kHz 16-bit mono PCM, base64
                try:
                    pcm, t0 = pair.b64d(str(body.get("pcm", ""))), time.time()
                    heard = transcribe(pcm)
                    trace(c, "stt", f"Rekaman {len(pcm) / 32000:.1f} detik diubah jadi teks oleh Gemini "
                                    f"({(time.time() - t0) * 1000:.0f} ms): " + (f"“{heard}”" if heard else "tidak ada ucapan"))
                except Exception as e:
                    fail(c, f"speech to text: {e}")
                    return self.send(502, {"error": "suaramu tidak tertangkap"})
                if not heard or (body.get("over") and echo(heard, c["spoken"])):  # silence, noise or Claude's echo
                    if heard:
                        trace(c, "stt", "Itu gema suara Claude sendiri, diabaikan")
                    return self.send(200, {"heard": "", "say": "", "forwarded": [], "streamed": False})
            said = heard if heard is not None else str(body.get("text", "")).strip()
            if not said:
                return self.send(409, {"error": "call is not live or nothing was said"})
            c["log"].append(("user", said))
            turn = body.get("turn")  # the phone drops sentences of a turn it has talked over
            push = (lambda s: c["voice"].submit(say_to_phone, c, turn, s)) if LINK else None
            t0 = time.time()
            trace(c, "claude", "AI menyusun jawaban…")
            try:
                speak, fwd = split_forward(brain(c, said, push))
                trace(c, "claude", f"Jawaban selesai dalam {(time.time() - t0) * 1000:.0f} ms")
            except Exception as e:
                fail(c, str(e))
                return self.send(502, {"error": f"Claude did not answer: {e}"})
            asked = next((t for w, t in reversed(c["log"]) if w == "claude"), "")
            c["log"].append(("claude", speak))
            if not push:
                c["spoken"].append(speak)
            if BRAIN == "gemini" and fwd and not all(order_given(asked, said, f) for f in fwd):
                trace(c, "forward", "Ditahan: jawaban Bos belum jelas memilih, AI bertanya ulang")
                fwd, again = [], "Maaf, maksudnya pilih yang mana?"
                speak += " " + again
                c["log"][-1] = ("claude", speak)
                if push:
                    c["voice"].submit(say_to_phone, c, turn, again)
            for f in fwd:
                forward(c, f)
            return self.send(200, {"heard": said, "say": speak, "forwarded": fwd, "streamed": bool(push)})
        self.send(404, {"error": "not found"})

    def log_message(self, *a):
        pass


def start_link():
    global LINK
    LINK = pair.Laptop(RELAY, PAIR, f"http://127.0.0.1:{PORT}", TOKEN, ringing, mcp)
    threading.Thread(target=LINK.run_forever, daemon=True).start()
    print(f"through relay {RELAY}", flush=True)


if __name__ == "__main__":
    print(f"Dering on http://127.0.0.1:{PORT}/?t={TOKEN}", flush=True)
    srv = ThreadingHTTPServer((HOST, PORT), H)
    if RELAY:
        start_link()
    if not gemini_key() or not RELAY:  # first run: the browser opens the setup page (once, not on every restart)
        print(f"Setup: http://127.0.0.1:{PORT}/setup", flush=True)
        if not os.environ.get("DERING_RESTARTED"):
            webbrowser.open(f"http://127.0.0.1:{PORT}/setup")
    srv.serve_forever()
