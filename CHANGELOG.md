# Changelog

## Unreleased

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
