# Dering

**Your AI agents call you.** When an agent working for you needs a decision, your phone rings like a real call:
a full-screen incoming-call screen, swipe up to answer, and the agent tells you what happened. You answer by voice,
and your instruction goes back to the agents. You can also call your agent whenever you want.

- **A real phone call, not a chat.** Full-screen ringing over the lock screen, swipe to answer or decline, earpiece
  audio, screen off at your ear, talk over the agent to interrupt it.
- **No carrier, no Twilio, no app store account.** A small server on your machine, an Android app, and a relay you can
  run free on Cloudflare. Everything between the phone and your machine is encrypted end to end.
- **Plugs into any agent system.** Ring the user with one HTTP call; get their spoken instructions back on a webhook.

Version 1.0. The agent on the line is [Claude Code](https://claude.com/claude-code) (`claude -p`); the phone's
microphone stays open for the whole call, and what you say is turned into text on your machine (Gemini,
`GEMINI_API_KEY`). Replies are spoken by the phone's own voice, or by an ElevenLabs voice if you set one.

## Run

```
python server.py
```

It prints `http://127.0.0.1:8790/?t=<token>`. Open it in Chrome, tap **Aktifkan suara**, and keep the tab open.
You need the [Claude Code](https://claude.com/claude-code) CLI, logged in.

## Android app

The `android/` folder holds the app: plain Java, no Google services. A foreground service keeps a long-poll open
(`GET /calls?wait=25`), rings like an incoming call (full-screen, over the lock screen), keeps the microphone open during a call
(in-call capture with echo cancelling; `Vad.java` cuts it into utterances), and speaks with the phone's voice.
GitHub Actions builds the APK on every push to `android/`: download it from the run's artifacts.

1. Set `DERING_RELAY` in `.env` (see below) and restart the server.
2. On the laptop, open http://127.0.0.1:8790/pair; in the app, tap **Scan QR dari laptop** and point it at the code.
   (The phone's camera app works too, as does pasting the setup link into the app's address field.)
3. Allow the microphone, notifications, full-screen calls and "no battery optimisation". Under **Pengaturan**, allow
   "display over other apps" so the call screen also pops up while you are using the phone, and hide the
   "Dering aktif" notification if you like: the app stays ready without it. **Jangan ganggu** silences calls for an hour,
   until 07.00 or until you turn it off: they show as missed, and the server treats them as unanswered. On Xiaomi, Oppo and Vivo phones, also allow Autostart.

The wake lock keeps the phone from sleeping, so expect extra battery use.

## Reaching the laptop from anywhere: the relay

A laptop at home has no public address, so the phone cannot reach it directly. Both keep a WebSocket open to a
**relay** (`worker/`, a Cloudflare Worker), which passes messages between them. Each laptop–phone pair has its own room.
Requests and answers are sealed end to end with a key that only the laptop and the phone hold: the relay sees random
bytes, never your reports or what you say. The key travels in the setup link's `#fragment`, which browsers never send
to the relay. Replayed messages are refused. New calls are pushed to the phone, so nothing polls.

- **Run your own, free:** `cd worker && npx wrangler login && npx wrangler deploy`, on a free Cloudflare account,
  no card. Then set `DERING_RELAY=https://dering-relay.<you>.workers.dev`. Idle sockets hibernate, so
  quiet pairs cost nothing against the free plan's daily limits.
- **No relay:** with `DERING_HOST=0.0.0.0` the app can talk to the laptop directly on the same network
  (or over your own VPN; set `DERING_PUBLIC_URL`).

The seal is HMAC-SHA256 in counter mode plus HMAC-SHA256 (encrypt-then-MAC), because Python's standard library has no
AES. `Seal.java` in the app is checked against `pair.py` on every build.

## Ring the user from your system

```
curl -X POST http://127.0.0.1:8790/call -H "X-Token: <token>" -H "Content-Type: application/json" \
     -d '{"text": "Deploy failed on main. Retry or roll back?", "ref": "deploy-42"}'
```

If nobody answers within 60 seconds, the call is marked missed (`GET /call/<id>`).

## Get the user's instructions back

When the user gives an instruction, Claude confirms it, and the server POSTs to `DERING_WEBHOOK`:

```json
{"call": "<call id>", "ref": "deploy-42", "text": "roll back and tell the team"}
```

It sends the same `X-Token` header, so your webhook can check it.

## Settings (env vars, or a `.env` file next to server.py)

| Variable | Meaning |
|---|---|
| `DERING_TOKEN` | Shared secret. If unset, one is generated in `.token`. |
| `DERING_PORT` | Port. Default 8790. |
| `DERING_WEBHOOK` | Where instructions are POSTed. |
| `DERING_CONTEXT_URL` | GET, plain text: your system's state, given to Claude when a call starts. |
| `DERING_PROMPT` | Extra instructions: language, how to address the user, and so on. |
| `DERING_MODEL` | Default `haiku`, for speed. |
| `GEMINI_API_KEY` | Speech to text for the Android app (free key from Google AI Studio). |
| `DERING_STT_MODELS` | Gemini models tried in order. Default `gemini-3.5-transcribe,gemini-transcribe-1`. |
| `ELEVENLABS_API_KEY` | Optional. A natural voice for Claude (ElevenLabs, paid by you). Without it the phone speaks with its own voice. |
| `DERING_VOICE` | ElevenLabs voice id. Default `zmqLb9Ysr8fUvDD7hXK8` (Zan, Indonesian male). |
| `DERING_VOICE_MODEL` | Default `eleven_flash_v2_5`, ElevenLabs' fastest. |

## Limits today

- The agent starts talking about 1 to 2 seconds after you stop: ~1.3 s speech to text, then its first sentence.
- The app's speech-to-text is Gemini's (free tier, `gemini-3.5-transcribe`): it needs `GEMINI_API_KEY` on the laptop,
  and your words go to Google. The browser page needs Chrome, whose recognizer also sends speech to Google.
- In the browser, the page has to stay open to ring. The Android app rings even when it is closed.
- Signing: with the `KEYSTORE_B64` and `KEYSTORE_PASS` repository secrets set, every build is signed with the same key
  and installs over the old app, keeping its pairing. Without them (a fork) each build has a new debug key: uninstall first.
- The server listens on 127.0.0.1 only; the phone gets in through the relay.
- The pairing QR and link hold the key: anyone with them can talk to your agents. The /pair page only opens on the
  laptop itself; don't photograph it, and delete the link from chats once the app is paired.

## Test

```
python test_server.py
python test_relay.py
```

They run the whole call flow, directly and through a relay, with a fake Claude, so they use no tokens.
