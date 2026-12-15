# Changelog

## Unreleased

- `calls.log`: every agent call, rung or held with the reason, kept across restarts.

## 1.10

- The app speaks English too: it follows the phone's language, or pick Bahasa Indonesia or English in Settings.
  The phone's own voice on a call follows it.

## 1.9

- One urgency gate for every AI call: it rings only when waiting would cost something (a person waiting right now,
  a deadline, money, security, a public problem), at most once per 30 minutes and 6 times a day, and at night only
  for security, money and crises. What did not ring is told on the next call. Designed with Fable.
- `DERING_RULES`: your own rules for the gate, in plain words. The setup guide for Claude asks you about the limits.

## 1.8

- `docs/claude-setup.md`: give the repo to Claude and it sets Dering up for you.
- The released APK rings full screen for everyone: it tells the laptop which bell sends its Firebase messages, and
  that bell is public (contentless pings, one per phone every 10 seconds). ntfy is optional again.
- One ring, then quiet: after a declined or unanswered call new calls wait 5 minutes, then 10, 20, 40, then 5 again.
- A "Telepon tes ke HP" button on the pairing page.
- The connector keeps ringing while Firebase wakes the app (it hung up after 3 seconds).

## 1.7

- Claude Code hooks (`hooks/waiting.py`): the phone rings when a session has waited for you and needs a human; your
  answer goes back to that session.
- New README, docs, issue template.

## 1.6

- No standby notification: with Firebase, the app runs only when a call wakes it.

## 1.5

- Rings through Firebase (high-priority message), the way messaging apps do, for phones that freeze background apps.
- A second hangup no longer turns an ended call into a missed one.

## 1.4

- Backup ring: a top-priority ntfy notification when the app is not there to ring.
- The phone keeps a connection log and sends it to the laptop.

## 1.3

- Settings on their own screen behind a gear. Pairing in two steps. `Sambungkan HP.bat` always opens the QR.

## 1.2

- First public release: setup page on first run, Gemini as the call's voice, your own relay on Cloudflare,
  connector (MCP) for AI apps, optional wake-up through ntfy, Apache-2.0.
