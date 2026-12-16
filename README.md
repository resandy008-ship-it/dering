# Dering

**Your AI agent calls your phone when it's stuck. You answer, talk, and it gets back to work.**

Notifications get ignored; a ringing phone doesn't. When a Claude Code session, an n8n flow or any script needs a
decision only you can make, your Android phone rings full screen like a real call. An AI that has the agent's report
tells you what happened, you answer by voice, and your instruction goes back to the agent. It only rings when waiting
would actually cost something.

[Bahasa Indonesia](README.id.md) · [Set up](#set-up) · [Connect it](docs/integrations.md) ·
[How it works and privacy](docs/how-it-works.md) · [Not ringing?](docs/masalah.md)

[![Dering MCP server on Glama](https://glama.ai/mcp/servers/resandy008-ship-it/dering/badges/score.svg)](https://glama.ai/mcp/servers/resandy008-ship-it/dering)

[![Demo: an agent waits, the phone rings, the owner answers by voice, the agent goes on](docs/demo.gif)](docs/demo.mp4)

[▶ Watch it with sound (43 s)](docs/demo.mp4) · an illustration of a real call

[▶ The 3-minute story: why I built it and how it works (YouTube)](https://youtu.be/327wtfEbgqU)

Updates from GitHub, straight to the phone: [<img src="docs/badge_obtainium.png" alt="Get it on Obtainium" height="48">](https://apps.obtainium.imranr.dev/redirect?r=obtainium://app/%7B%22id%22%3A%22app.dering%22%2C%22url%22%3A%22https%3A%2F%2Fgithub.com%2Fresandy008-ship-it%2Fdering%22%2C%22author%22%3A%22resandy008-ship-it%22%2C%22name%22%3A%22Dering%22%2C%22additionalSettings%22%3A%22%7B%5C%22includePrereleases%5C%22%3A%20false%2C%20%5C%22apkFilterRegEx%5C%22%3A%20%5C%22Dering-.%2A%5C%5C%5C%5C.apk%5C%22%7D%22%7D)

Version 1.10 · Android 8.1+ · Apache-2.0

| Honest requirements | |
|---|---|
| Phone | Android 8.1+ with Google Play services. No iPhone yet. |
| Computer | Windows, macOS or Linux that **stays on and online**: Dering lives there. |
| Accounts | A free Gemini key and a free Cloudflare account (for your own relay). |
| Time | About 15 minutes, or one sentence to Claude Code. |

- **A real phone call, not a chat.** Rings over the lock screen, earpiece audio, screen off at your ear, talk over
  the agent to interrupt it.
- **Free, and yours.** No carrier, no Twilio, no account with us: a small server on your laptop, the Android app, and
  a relay on your own free Cloudflare account. The call between phone and laptop is encrypted end to end.
- **Plugs into anything.** One HTTP call to ring yourself, an MCP connector for Claude and other AI apps, and hooks
  for Claude Code sessions that are stuck waiting for you.

![How Dering works: AI agent, laptop, relay, phone](docs/diagram.svg)

## Easiest: let Claude set it up

With Claude Code (or another AI assistant that can run commands on your computer), paste:

```text
Set up Dering for me from https://github.com/resandy008-ship-it/dering. Follow docs/claude-setup.md in that repo.
```

It gets the code, deploys the relay, starts the server, and walks you through the parts only you can do (signing in
to Cloudflare, typing the Gemini key, installing the app on the phone).

## Set up

1. **Laptop:** download `Source code (zip)` from [Releases](../../releases/latest), unzip, and run `start.bat`
   (Windows; installs Python with winget if needed) or `./start.sh` (macOS, Linux; needs Python 3).
2. **Setup page** (opens in your browser): paste a free Gemini key from
   [aistudio.google.com/apikey](https://aistudio.google.com/apikey), then deploy your own relay and paste its
   `https://….workers.dev` address:

   [![Deploy to Cloudflare](https://deploy.workers.cloudflare.com/button)](https://deploy.workers.cloudflare.com/?url=https://github.com/resandy008-ship-it/dering/tree/main/worker)

3. **Phone:** install `Dering-1.10.apk` from [Releases](../../releases/latest), tap **Scan QR dari laptop** and scan
   the code on the laptop (`Sambungkan HP.bat`, or `http://127.0.0.1:8790/pair`). Allow the microphone,
   notifications, full-screen calls and "no battery optimisation".
4. **Done.** The phone now rings full screen when an agent calls, also with the screen off and Dering closed.
5. **Try it:** tap **Telepon agent** in the app to talk to the AI, then
   press **Telepon tes ke HP** on `http://127.0.0.1:8790/pair` to make the phone ring.

> **About the wake-up.** Many phones freeze background apps; a Firebase message, the way messaging apps ring, still
> gets through. The released APK carries the address of a small "bell" run by the maintainer that sends it. The bell
> sees only your phone's Firebase token and a random call id, never the call. To be fully independent, build the APK
> with [your own Firebase project](docs/how-it-works.md#your-own-firebase).

## When the phone rings

Every AI call is judged first: it rings only when waiting a few hours would cost
something (someone waiting for you right now, a deadline, money or an account at risk, a public problem). Defaults:
at most one call per 30 minutes and 6 a day, and 22:00-07:00 only security, money and crises. Change them in `.env`
(`DERING_GAP_SECONDS`, `DERING_CALLS_PER_DAY`, `DERING_QUIET_HOURS`, `DERING_RULES` for your own rules in plain words,
`DERING_GATE=off`), or just ask Claude to.

More: [connect it to your systems](docs/integrations.md) (HTTP, webhook, n8n, the connector, Claude Code hooks, all
settings) and [how it works, privacy and limits](docs/how-it-works.md).

## Who talks on the call

- **Gemini** (default): one free key turns your voice into text and answers. Every instruction it would pass on is
  checked once more, and an unclear answer ("ok" to an A-or-B question) makes it ask again rather than act.
- **Claude** (through [Claude Code](https://claude.com/claude-code), on your Claude plan): used automatically when the
  `claude` command is installed and signed in.

The AI on the call only talks; it cannot do anything itself. Your instruction is passed back to whatever called.

## Limits

- The computer must be on, awake and online. There is no server of ours to stand in for it.
- Android only, one owner with one phone. The app speaks English or Indonesian (it follows the phone, or pick one in Settings); the AI answers in your language.
- A call rings for 60 seconds, then counts as missed. Not for emergencies.
- Your voice goes to Google (Gemini) for speech to text. Who sees what: [how it works](docs/how-it-works.md).

## License

Apache-2.0. See [LICENSE](LICENSE).
