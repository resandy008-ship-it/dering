# Security

## Reporting a problem

Please do not open a public issue for a security problem. Use **Security > Report a vulnerability** on this
repository (GitHub's private reporting). If that button is not there, open an issue that says only "security report,
please contact me", with no details.

This is a one-person project: expect an answer within a week.

## What Dering protects

- What passes between the phone and the laptop is sealed end to end; the relay sees random bytes.
- `/setup` and `/pair` answer only to a browser on the laptop itself.
- The HTTP API needs the token from `.token`.

## What it does not

- Your voice goes to Google (Gemini) to become text, and the conversation goes to Gemini or to Anthropic.
- Connector (MCP) messages pass through the relay unsealed, and the connector address is a secret link, not a login:
  whoever has it can ring your phone.
- Whoever knows a phone's Firebase token can make it ring (an empty ring, no content).
- The seal is built from HMAC-SHA256 because Python's standard library has no AES. It has not been audited.

Details: [docs/how-it-works.md](docs/how-it-works.md#who-sees-what).

## Supported versions

Only the latest release.
