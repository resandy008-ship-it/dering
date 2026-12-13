# Setting up Dering: instructions for an AI assistant

The user gave you this repository and asked you to set Dering up for them. Do the work yourself; ask the user only
for the steps a human must do (signing in, typing a key, the phone). Talk to the user in their language, in plain
words. Report what you did at the end.

## Rules

- **Secrets stay with the user.** The Gemini key is typed by the user into the setup page, never into the chat. The
  pairing QR (`/pair`), the connector URL and the files `.token`, `.pair.json`, `.env`, `.mcp-secret`, `.fcm` are
  secrets: use them, never print them in the chat.
- Run one Dering server per computer (port 8790). If `http://127.0.0.1:8790/` already answers, Dering is running.
- The laptop must stay on for calls to arrive. Tell the user so.

## 1. Get the code

Clone into a folder the user keeps, for example their home folder:

```
git clone https://github.com/resandy008-ship-it/dering
```

No git? Download `Source code (zip)` from the latest release and unzip it.

## 2. Python

Python 3.10 or newer (`python --version`, or `python3` on macOS and Linux). On Windows `start.bat` installs it with
winget when it is missing. Dering uses only the standard library: no `pip install`.

## 3. The relay (Cloudflare, free)

The phone reaches the laptop through a small Cloudflare Worker that the user owns. Two ways:

- **With Node.js available** (`node --version`): in `worker/` run `npx wrangler login` (the user signs in to
  Cloudflare in the browser that opens; a new free account is fine), then `npx wrangler deploy`. On Windows
  PowerShell may block `npx`: use `npx.cmd`. The output shows the relay URL, `https://dering-relay.<name>.workers.dev`.
- **Without Node.js:** the setup page in step 4 has a **Deploy ke Cloudflare** button. Ask the user to click it and
  finish the steps, then to give you the `https://….workers.dev` address it shows (that address is not a secret).

## 4. Start the server and fill in the setup page

- Windows: start `start.bat` in its own window so it keeps running after you finish (it restarts the server if it
  stops). macOS and Linux: `./start.sh` in a terminal that stays open (or with `nohup`).
- The browser opens `http://127.0.0.1:8790/setup` (open it yourself if not). Ask the user to:
  1. create a free Gemini key at https://aistudio.google.com/apikey and paste it into the page;
  2. paste the relay URL (or you add `DERING_RELAY=<url>` to `.env` and restart the server);
  3. press Save. The page then shows the pairing QR.

## 5. The phone (Android 8.1 or newer)

Ask the user to:

1. download `Dering-<version>.apk` from the latest release
   (https://github.com/resandy008-ship-it/dering/releases/latest) on the phone and install it (allow "unknown
   sources" once);
2. open Dering, tap **Scan QR dari laptop** and scan the code on `http://127.0.0.1:8790/pair`;
3. allow everything it asks for: microphone, notifications, full-screen calls, battery.

## 6. Test

Ask the user to press **Telepon tes ke HP** on the pairing page. The phone should ring within a few seconds. `http://127.0.0.1:8790/live` shows each step of the call;
"Dering dikirim lewat Firebase" means the wake-up went out. If it does not ring, follow `docs/masalah.md`.

## 7. Optional: connect AI tools

Ask the user which they want:

- **Claude Code sessions that wait for the user ring the phone.** Merge this into `~/.claude/settings.json` (keep
  what is there; use the absolute path of this folder):

  ```json
  "hooks": {
    "Stop": [{"hooks": [{"type": "command", "command": "python \"<dering folder>/hooks/waiting.py\"", "timeout": 10}]}],
    "UserPromptSubmit": [{"hooks": [{"type": "command", "command": "python \"<dering folder>/hooks/waiting.py\"", "timeout": 10}]}]
  }
  ```

- **Any AI app can phone the user (connector).** The URL is on `/pair` under "Konektor untuk Claude". For Claude Code:
  `claude mcp add --transport http dering "<url>"`. For the Claude app: Settings > Connectors > add a custom
  connector named Dering with that URL. Do not print the URL in the chat.
- **Their own scripts or n8n:** point them to `docs/integrations.md` (`POST /call`, and `DERING_WEBHOOK` for the
  answers).

## 8. Ask when they want to be called

Dering rings only when waiting would cost something, with limits. Tell the user the defaults in one short message and
ask whether any should change; if they are fine, write nothing:

- at most one call per 30 minutes (`DERING_GAP_SECONDS=1800`) and 6 a day (`DERING_CALLS_PER_DAY=6`);
- quiet hours 22:00-07:00, when only security, money and crises ring (`DERING_QUIET_HOURS=22-7`, their own sleep hours);
- anything that must always ring, or never ring, in their own words (`DERING_RULES=...`, one line, for example "A
  client asking for a price always rings. Nothing about social media rings.").

Write the changed lines into `.env` in the Dering folder (keep the lines already there) and restart Dering. Later,
when the user says the phone rings too often or not enough, change the same lines.

## 9. Start with the computer

So calls keep working after a restart: on Windows put a shortcut to `start.bat` in the Startup folder
(`shell:startup`); on macOS or Linux suggest a login item or a systemd user service that runs `start.sh`.

## 10. Tell the user

What runs where, that the laptop must stay on, how to test again (`/pair`), and where help is (`docs/masalah.md`).
