# How Dering works, and who sees what

![Agent, laptop, relay, phone](diagram.svg)

## The pieces

| Piece | Where it runs | What it does |
|---|---|---|
| `server.py` | Your laptop, port 8790 | Takes calls from your systems, runs the AI that talks, turns your voice into text (Gemini), forwards your instructions. Python standard library only. |
| `worker/` | Your Cloudflare account | The relay. Passes sealed messages between laptop and phone. One room per laptop and phone pair. |
| `android/` | Your phone | The app: rings, records your voice, plays the replies. |
| `pair.py`, `Seal.java` | Laptop, phone | The end-to-end seal. |
| `hooks/waiting.py` | Your laptop | Claude Code hooks: ring when a session is stuck waiting for you. |

## One call, step by step

1. Your system POSTs a report to the laptop (`/call`). The AI for this call starts warming up at once.
2. The laptop pushes a sealed "ring" through the relay, and asks the bell to wake the phone.
3. The phone rings. You answer.
4. The app records while you speak and sends each utterance, sealed, to the laptop. Gemini turns it into text.
5. The AI answers sentence by sentence; the phone speaks each one as it arrives. Talk over it and it stops.
6. When you clearly tell it to do something, it confirms, and the instruction goes to your webhook (or back to the AI
   app that called through the connector).
7. Nobody answers for 60 seconds: the call is marked missed.

## The relay and the seal

A laptop at home has no public address. Laptop and phone each keep a WebSocket open to **your** relay, which passes
frames between them. Requests and answers are sealed with a key only the laptop and the phone hold: the relay sees
random bytes and a message id.

- The key travels in the pairing QR's `#fragment`, which browsers never send to a server.
- Requests older than two minutes, or seen before, are refused (no replays).
- The seal is HMAC-SHA256 in counter mode plus HMAC-SHA256 (encrypt-then-MAC), because Python's standard library has
  no AES. This is a pragmatic choice, not an audited one. `Seal.java` is checked against `pair.py` on every build.
- Idle sockets hibernate, so a quiet pair costs nothing against Cloudflare's free plan.

Deploy without the button: `cd worker && npx wrangler login && npx wrangler deploy`.

No relay at all: with `DERING_HOST=0.0.0.0` the app talks to the laptop directly on the same Wi-Fi, or over your own
VPN (`DERING_PUBLIC_URL`). That path is plain HTTP with the token; use it only on a network you trust.

## The bell

Many phone makers (Infinix, Xiaomi, Oppo, Vivo) freeze apps in the background, so a WebSocket alone does not ring a
sleeping phone. What gets through is a high-priority Firebase (FCM) message, which is how messaging apps ring.

- When a call starts, the laptop POSTs `{"token": <the phone's Firebase token>, "id": <call id>}` to the bell. Which
  bell: `DERING_BELL` if set, else the one the app reported (a build's bell is compiled in from the `DERING_BELL`
  secret, and the app sends it with its token), else `/bell` on your relay.
- The bell sends an FCM data message with only the call id. The report is never in it.
- The app wakes, rings, and fetches the call through the sealed relay.

A bell can only ring an app built for the same Firebase project. `/bell` works when the relay holds that project's
service-account key in the secret `FCM_SERVICE_ACCOUNT`; otherwise it answers `501`.

**With the APK from Releases** the app reports the maintainer's public bell, so your calls ring full screen with
nothing to set up. That bell holds no rooms, sees no call content, and allows one ring per phone every 10 seconds.
To depend on nobody, use your own Firebase:

### Your own Firebase

1. Fork the repository.
2. In the [Firebase console](https://console.firebase.google.com) create a project and add an Android app with the
   package name `app.dering`. Download `google-services.json`.
3. In your fork: Settings > Secrets and variables > Actions, add the secret `GOOGLE_SERVICES_JSON` with the content
   of that file. Optionally add `KEYSTORE_B64` and `KEYSTORE_PASS` so every build is signed with the same key and
   installs over the previous one.
4. In Firebase: Project settings > Service accounts > Generate new private key. Put it into your relay:
   `cd worker && npx wrangler secret put FCM_SERVICE_ACCOUNT` and paste the file's content (on Windows,
   `Pasang kunci Firebase.bat` does this with the key file from your Downloads folder).
5. Add the secret `DERING_BELL` with your relay's bell, `https://<your relay>/bell`, so the app tells your laptop
   to use it.
6. Push a `v*` tag. GitHub Actions builds the APK and attaches it to a release in your fork. Install that APK.

### No Firebase at all

A build without `google-services.json` (a fork with no `GOOGLE_SERVICES_JSON` secret) keeps a standby connection to
the relay behind a small notification, and rings through it. This works on phones that leave background apps alone,
and gets lost on phones that freeze them.

## The ntfy backup

Optional in general, needed with the released APK today. When no phone is connected to the relay and the app has
not fetched the call 15 seconds later, the laptop sends a top-priority notification to a secret ntfy topic. The
notification says only that an agent is calling; tapping it opens Dering and answers.

## Who sees what

| Party | Sees |
|---|---|
| Google (Gemini) | Every recording of your voice on a call. With Gemini as the voice: also the report, your context and the conversation. |
| Anthropic | With Claude as the voice: the report, your context and the conversation, through your own Claude Code. |
| Cloudflare (your relay) | Sealed bytes, and when they pass. Connector (MCP) messages in plain JSON. |
| Whoever runs the bell, and Google (Firebase) | The phone's Firebase token, a random call id, and when a call rings. No content. |
| ntfy.sh (or your ntfy server) | That a call rang, and when. No content. |
| ElevenLabs | Only if you set its key: each sentence the AI speaks. |
| The maintainer | Nothing. There is no server of ours in a default install. |

## Things to keep secret

- **The pairing QR** holds the key. Anyone who has it can listen in and answer as you. `/pair` and `/setup` open only
  from the laptop itself. Do not photograph the QR.
- **The connector address** rings your phone for whoever has it.
- **`.token`, `.env`, `.pair.json`, `.mcp-secret`** in the Dering folder. They are git-ignored; keep them out of
  backups you share.

## Limits

- The laptop must be on, awake and online. Nothing stands in for it.
- Android only, with Google Play services for the Firebase ring.
- One owner, one phone per laptop.
- A force-stopped app (Settings > Force stop) does not ring until it is opened again: an Android rule.
- Small Gemini models can mishear or guess. Instructions are double-checked before they are passed on, but treat
  Dering as a fast way to decide, not as a guarantee. Do not use it for emergencies.
- Calls and their logs live in memory: restarting the server forgets them.

## Build and test

GitHub Actions builds the APK on every push that touches the app, the relay or the Python files, and attaches it to
a release for every `v*` tag.

```
python test_server.py
python test_relay.py
python test_qr.py
```

The tests run the whole call flow, directly and through a local relay, with a fake AI: no keys, no tokens used.
`test_qr.py` compares against `segno` (`pip install segno`) and is skipped without it.
