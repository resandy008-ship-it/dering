# Connect Dering to your systems

Four ways in, from simplest to most automatic. All of them end the same way: your phone rings, you talk, and what
you told the AI to do comes back as text.

- [Ring yourself over HTTP](#ring-yourself-over-http)
- [Get your instructions back](#get-your-instructions-back)
- [Give the AI context](#give-the-ai-context)
- [The connector: let Claude and other AI apps call you](#the-connector)
- [Claude Code: ring when a session is stuck waiting for you](#claude-code-hooks)
- [Settings](#settings)

The server listens on `http://127.0.0.1:8790`, on the laptop only. Every request needs the header `X-Token`, whose
value is in the `.token` file next to `server.py` (or `DERING_TOKEN` if you set it).

## Ring yourself over HTTP

```
curl -X POST http://127.0.0.1:8790/call -H "X-Token: <token>" -H "Content-Type: application/json" \
     -d '{"text": "Deploy failed on main. Retry or roll back?", "ref": "deploy-42"}'
```

| Field | Meaning |
|---|---|
| `text` | Required. The report. The AI opens the call with its core and the one decision needed. |
| `ref` | Anything of yours (a job id, a workflow id). It comes back with your instructions. |
| `test` | `true` always rings and talks (no urgency gate), and passes nothing on to the webhook. |

The answer is the call: `{"id": "...", "state": "ringing", ...}`. Follow it with `GET /call/<id>`: `state` goes
`ringing` > `live` > `ended`, or `missed` when nobody answers within 60 seconds. `log` holds the conversation and
every instruction that was passed on (`forward`).

[`examples/ring.py`](../examples/ring.py) does all of this in 20 lines of Python and prints the result.

### Which calls ring

Every call from an AI (the HTTP API, the connector, the Claude Code hook) passes one gate, so the phone does not
become another notification feed. Gemini rings only when all three hold: only you can do it; waiting a few hours
(until morning at night) costs something concrete, such as a person in a live chat waiting for your price, a deadline,
money or an account being harmed, or something public going wrong; and the loss can be said in one sentence. A login,
a draft to approve, or a lead who can get an answer later does not ring.

On top of that: at most one call per 30 minutes and 6 a day, and from 22.00 to 07.00 only security, money and crises
ring (these three also go past the limits). What did not ring is read out at the start of the next call that does,
and `state` is `missed` with the reason in `held`. `/live` shows every decision. `DERING_GATE=off` turns the gate off.

**n8n, Make, Zapier (running on the same laptop):** an HTTP Request node, POST to `http://127.0.0.1:8790/call`,
header `X-Token`, JSON body `{"text": "...", "ref": "..."}`. For the answer, point `DERING_WEBHOOK` at a Webhook
node.

A ready workflow for n8n: [docs/n8n/ask-the-owner.json](n8n/ask-the-owner.json). Import it (Workflows → Import from
file), create a Header Auth credential named `Dering token` (name `X-Token`, value: the token in Dering's `.token`
file), and replace the question. It rings you, checks the call every 20 seconds until it ends, and gives the next node
`instructions` (what you told the AI to pass on), `answered`, and `not_rung_because` when the gate held the call.

## Get your instructions back

The AI on the call cannot do anything itself. When you tell it to do something, it confirms in one sentence and the
server POSTs to `DERING_WEBHOOK`:

```json
{"call": "<call id>", "ref": "deploy-42", "text": "roll back and tell the team"}
```

The request carries the same `X-Token` header, so your webhook can check where it came from. No webhook set? Poll
`GET /call/<id>` and read the `forward` lines in `log`.

With Gemini as the voice, every instruction gets a second check before it is passed on: a bare "ok" to an either-or
question makes the AI ask which one you meant.

## Give the AI context

- `DERING_CONTEXT_URL`: a URL that returns plain text (the state of your system: open tasks, who is who). It is
  fetched with the `X-Token` header when a call starts and given to the AI, up to 40,000 characters.
- `DERING_PROMPT`: extra standing instructions: language, how to address you, names it may use.
- `ucapan.json`: how written words are spoken (`"WA": "we a"`). Applied at once, no restart.

## The connector

The pairing page (`http://127.0.0.1:8790/pair`) shows a **connector** address of the form
`https://<your relay>/mcp/<room>/<secret>`. It is an MCP server with two tools:

| Tool | What it does |
|---|---|
| `call_owner(message)` | Rings your phone with the message. Returns a call id at once. |
| `get_call_result(call_id)` | Waits up to 45 seconds for the call to finish; returns your instructions and the conversation. |

In Claude: Settings > Connectors > Add custom connector, paste the address. Then ask, for example, "call me on
Dering and ask what I want for lunch". Any MCP client that speaks HTTP can use the same address.

For apps that only start local (stdio) MCP servers, such as Claude Desktop or Cursor, run `mcp_stdio.py` with the
same address in `DERING_MCP_URL`:

```json
{"mcpServers": {"dering": {"command": "python", "args": ["C:/path/to/dering/mcp_stdio.py"],
                           "env": {"DERING_MCP_URL": "https://<your relay>/mcp/<room>/<secret>"}}}}
```

Good to know:

- **Anyone with that address can ring your phone.** It is a secret link, not a login. Keep it private.
- Instructions from a connector call go back to the AI app that called, not to `DERING_WEBHOOK`.
- Connector messages are **not** end-to-end sealed: they pass through your relay as plain JSON, so Cloudflare can
  see what the AI app asked. The call itself (your voice, the conversation) stays sealed.
- If no phone is connected to the relay three seconds after ringing, `call_owner` gives up and says so.

## Claude Code hooks

A Claude Code session that stops and waits is easy to forget. With these hooks, when a session stops and nobody
answers for 2.5 minutes, a Gemini check reads its last message. Only if it truly needs a human (a login, an approval,
a blocking question, an error it cannot fix, a client waiting) does the phone ring. What you say on the call is
handed to that session on its next prompt.

Add to `~/.claude/settings.json` (use the real path of your Dering folder; `python3` on macOS and Linux):

```json
{
  "hooks": {
    "Stop": [
      {"hooks": [{"type": "command", "command": "python \"C:/Users/you/dering/hooks/waiting.py\""}]}
    ],
    "UserPromptSubmit": [
      {"hooks": [{"type": "command", "command": "python \"C:/Users/you/dering/hooks/waiting.py\""}]}
    ]
  }
}
```

- `--skip <folder>` after the file name leaves out sessions running in that folder.
- One session rings at most once every 15 minutes. A report, a summary or a question that can wait does not ring.
- `DERING_WAIT_SECONDS` changes the 2.5 minutes (default `150`).
- The hook never blocks a session: if Dering is not running, it does nothing.
- This is newer than release 1.6: `hooks/waiting.py` is on the `main` branch.

## Settings

Environment variables, or `KEY=value` lines in the `.env` file next to `server.py` (variables already set win).
The setup page writes the first two for you.

| Variable | Meaning |
|---|---|
| `GEMINI_API_KEY` | Speech to text, and the replies when Gemini talks. |
| `DERING_RELAY` | Your relay's address. |
| `DERING_BRAIN` | `gemini` or `claude`. Default: `claude` when Claude Code is installed, else `gemini`. |
| `DERING_GEMINI_MODELS` | Gemini models for the replies, tried in order. Default `gemini-flash-lite-latest,gemini-3.5-flash-lite`. |
| `DERING_STT_MODELS` | Gemini speech-to-text models, tried in order. Default `gemini-3.5-transcribe,gemini-transcribe-1`. |
| `DERING_MODEL` | Claude model when Claude talks. Default `haiku`, for speed. |
| `DERING_PROMPT` | Extra instructions for the AI on the call. |
| `DERING_CONTEXT_URL` | GET, plain text: your system's state, given to the AI when a call starts. |
| `DERING_WEBHOOK` | Where your instructions are POSTed. |
| `DERING_TOKEN` | Shared secret for the HTTP API. If unset, one is generated in `.token`. |
| `DERING_PORT` | Port. Default `8790`. |
| `DERING_WAIT_SECONDS` | How long a stopped Claude Code session waits before the urgency check. Default `150`. |
| `DERING_PAUSE_SECONDS` | After a declined or unanswered call, new calls stay quiet this long (default `300`, 5 minutes), then 10, 20, 40 minutes for each unanswered call in a row, then 5 again; answering resets it. |
| `DERING_GATE` | `off` rings for every call, without the urgency check and limits. Default `on`. |
| `DERING_QUIET_HOURS` | Night, when only security, money and crises ring. Default `22-7`. |
| `DERING_RULES` | Your own rules for the gate in plain words; they win over the built-in test. Example: `A client asking for a price always rings. Nothing about Instagram rings.` |
| `DERING_GAP_SECONDS`, `DERING_CALLS_PER_DAY` | At most one call per this many seconds (default `1800`) and this many a day (default `6`). |
| `DERING_BELL` | Address of the Firebase bell. Default: `/bell` on your relay. See [how it works](how-it-works.md#the-bell). |
| `DERING_NTFY` | ntfy server for the backup ring. Default `https://ntfy.sh`. |
| `DERING_HOST`, `DERING_PUBLIC_URL` | No relay: `DERING_HOST=0.0.0.0` lets the app reach the laptop directly on the same Wi-Fi or your own VPN. |
| `ELEVENLABS_API_KEY`, `DERING_VOICE`, `DERING_VOICE_MODEL` | Optional ElevenLabs voice. Without it the phone's own voice speaks. |
