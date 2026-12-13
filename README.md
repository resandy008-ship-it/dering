# Dering

**Your AI agents call you.** When an agent working for you needs a decision, your phone rings like a real call:
a full-screen incoming-call screen, swipe up to answer, and the agent tells you what happened. You answer by voice,
and your instruction goes back to your system. You can also call your agent whenever you want.

- **A real phone call, not a chat.** Full-screen ringing over the lock screen, swipe to answer or decline, earpiece
  audio, screen off at your ear, talk over the agent to interrupt it.
- **Free, and yours.** No carrier, no Twilio, no account with us: a small server on your laptop, the Android app, and
  a relay on your own free Cloudflare account. Everything between the phone and your laptop is encrypted end to end.
- **Plugs into anything.** Ring yourself with one HTTP call and get your spoken instructions back on a webhook, or let
  Claude ring you through the Dering connector.

## Pasang dalam 10 menit (Bahasa Indonesia)

Yang dibutuhkan: HP Android, laptop (Windows, macOS atau Linux), kunci Gemini gratis, akun Cloudflare gratis.

1. **Laptop:** unduh Dering dari halaman [Releases](../../releases) (file `Source code (zip)`), ekstrak, lalu klik dua
   kali `start.bat` (Windows) atau jalankan `./start.sh` (macOS/Linux). Kalau Python belum ada, `start.bat`
   memasangnya sendiri.
2. **Halaman setup** terbuka di browser:
   - tempel **kunci Gemini** gratis dari [aistudio.google.com/apikey](https://aistudio.google.com/apikey);
   - klik **Deploy ke Cloudflare** untuk memasang relay milikmu sendiri, lalu tempel alamat `https://….workers.dev`-nya.
3. **HP:** pasang `Dering-x.y.apk` dari [Releases](../../releases), buka, ketuk **Scan QR dari laptop**, lalu arahkan ke
   kode QR di laptop (klik dua kali `Sambungkan HP.bat` kalau halamannya belum terbuka; Dering ikut dinyalakan).
   Izinkan semua yang diminta. Pengaturan lain ada di ikon gerigi.
4. **Cadangan dering lewat ntfy** (disarankan untuk Infinix, Xiaomi, Oppo, Vivo: di HP ini menutup aplikasi sama
   dengan mematikannya): pasang [ntfy](https://play.google.com/store/apps/details?id=io.heckel.ntfy), lalu di Dering
   buka gerigi > **Cadangan dering lewat ntfy** dan tekan Subscribe. Kalau Dering sedang tertutup, telepon datang sebagai
   notifikasi ntfy prioritas tertinggi; ketuk untuk mengangkat. Di ntfy, atur bunyi prioritas Max ke nada dering.

Coba: buka `http://127.0.0.1:8790/live` di laptop untuk melihat proses di balik layar, lalu kirim telepon tes
(lihat **Ring yourself** di bawah).

## Set up (English)

You need an Android phone, a laptop (Windows, macOS or Linux), a free Gemini key and a free Cloudflare account.

1. **Laptop:** download the source zip from [Releases](../../releases), unzip it, and run `start.bat` (Windows; it
   installs Python with winget if needed) or `./start.sh` (macOS/Linux, needs Python 3).
2. **The setup page** opens in your browser: paste a free Gemini key from
   [aistudio.google.com/apikey](https://aistudio.google.com/apikey), then deploy your own relay:

   [![Deploy to Cloudflare](https://deploy.workers.cloudflare.com/button)](https://deploy.workers.cloudflare.com/?url=https://github.com/resandy008-ship-it/dering/tree/main/worker)

   and paste its `https://….workers.dev` address.
3. **Phone:** install the APK from [Releases](../../releases), tap **Scan QR dari laptop** and scan the code on the
   laptop's screen (`Sambungkan HP.bat` opens it, starting Dering if needed). Allow the microphone, notifications, full-screen calls and "no battery optimisation".
4. **Backup ring through ntfy** (recommended where closing an app force-stops it): install
   [ntfy](https://ntfy.sh), then in Dering open the gear > **Cadangan dering lewat ntfy** and subscribe. When Dering
   is not running, the laptop sends a top-priority ntfy notification instead (no report text in it); tapping it
   opens Dering's call screen and answers.

## Who talks on the call

- **Gemini** (default): one free key does speech to text and the replies, about 1.5 to 3 seconds a turn. Small models
  sometimes guess, so every instruction they want to pass on gets a second check, and an unclear answer ("ok" to an
  either-or question) makes the agent ask again instead of acting.
- **Claude** ([Claude Code](https://claude.com/claude-code), on your Claude plan): used automatically when the `claude`
  CLI is installed and logged in. Gemini still turns your voice into text.

Replies are spoken by the phone's own voice, or by an ElevenLabs voice if you set `ELEVENLABS_API_KEY`.

## Ring yourself

From any script or system on the laptop:

```
curl -X POST http://127.0.0.1:8790/call -H "X-Token: <token from .token>" -H "Content-Type: application/json" \
     -d '{"text": "Deploy failed on main. Retry or roll back?", "ref": "deploy-42"}'
```

`examples/ring.py` does the same in Python and waits for the result. If nobody answers within 60 seconds, the call
is marked missed (`GET /call/<id>`). `"test": true` rings without passing instructions on.

**n8n, Make, Zapier:** an HTTP Request node, POST to `http://127.0.0.1:8790/call`, header `X-Token`, JSON body
`{"text": "...", "ref": "..."}`. For the answer, point `DERING_WEBHOOK` at a Webhook node.

## Get your instructions back

When you tell the agent to do something, it confirms it, and the server POSTs to `DERING_WEBHOOK`:

```json
{"call": "<call id>", "ref": "deploy-42", "text": "roll back and tell the team"}
```

with the same `X-Token` header, so your webhook can check it.

## Let Claude call you

The pairing page (`http://127.0.0.1:8790/pair`) also shows a **connector** address. In Claude, add it as a custom
connector; then ask Claude, for example, "call me on Dering and ask what I want for lunch". It gets two tools,
`call_owner` and `get_call_result`, and the answer goes back to Claude. Anyone with that address can ring your phone:
keep it private.

## How the phone reaches the laptop

A laptop at home has no public address. Both keep a WebSocket open to **your relay** (`worker/`, a Cloudflare Worker
on your own account), which passes messages between them; each laptop–phone pair has its own room. Requests and
answers are sealed end to end with a key that only the laptop and the phone hold: the relay sees random bytes. The key
travels in the pairing QR's `#fragment`, which never reaches the relay. Replayed messages are refused.

- Deploy without the button: `cd worker && npx wrangler login && npx wrangler deploy`. Idle sockets hibernate, so
  quiet pairs cost nothing against the free plan's limits.
- No relay: with `DERING_HOST=0.0.0.0` the app can talk to the laptop directly on the same Wi-Fi (or your own VPN;
  set `DERING_PUBLIC_URL`).

The seal is HMAC-SHA256 in counter mode plus HMAC-SHA256 (encrypt-then-MAC), because Python's standard library has no
AES. `Seal.java` in the app is checked against `pair.py` on every build.

## Settings (env vars, or the `.env` file next to server.py)

| Variable | Meaning |
|---|---|
| `GEMINI_API_KEY` | Speech to text, and the replies when Gemini talks. Set on the setup page. |
| `DERING_RELAY` | Your relay's address. Set on the setup page. |
| `DERING_BRAIN` | `gemini` or `claude`. Default: `claude` when Claude Code is installed, else `gemini`. |
| `DERING_GEMINI_MODELS` | Gemini models for the replies, tried in order. Default `gemini-flash-lite-latest,gemini-3.5-flash-lite`. |
| `DERING_MODEL` | Claude model when Claude talks. Default `haiku`, for speed. |
| `DERING_PROMPT` | Extra instructions: language, how to address you, who is who in your system. |
| `DERING_CONTEXT_URL` | GET, plain text: your system's state, given to the agent when a call starts. |
| `DERING_WEBHOOK` | Where your instructions are POSTed. |
| `DERING_TOKEN` | Shared secret for `/call`. If unset, one is generated in `.token`. |
| `DERING_PORT` | Port. Default 8790. |
| `DERING_STT_MODELS` | Gemini speech-to-text models, tried in order. |
| `ELEVENLABS_API_KEY`, `DERING_VOICE`, `DERING_VOICE_MODEL` | Optional ElevenLabs voice. |

`ucapan.json` says how words are pronounced (for example `WA` is spoken "we a"); the transcript keeps the written form.

## Privacy and limits

- Your words go to Google (Gemini) for speech to text, and to Gemini or Anthropic for the replies. Nothing goes to us:
  there is no "us" server.
- With ntfy, ntfy.sh (or your own ntfy server) sees when a call rings, not what it is about.
- The pairing QR holds the key: anyone with it can talk to your agents. The /pair and /setup pages only open on the
  laptop itself; don't photograph the QR.
- A phone that was force-stopped (Settings > Force stop) does not ring until Dering is opened again: Android rule.

## Build and test

GitHub Actions builds the APK on every push and attaches it to a release for every `v*` tag. With the
`KEYSTORE_B64` and `KEYSTORE_PASS` repository secrets set, every build is signed with the same key and installs over
the old app; without them (a fork) each build has a new debug key: uninstall first.

```
python test_server.py
python test_relay.py
```

They run the whole call flow, directly and through a relay, with a fake agent, so they use no tokens.

## License

Apache-2.0. See `LICENSE`.
