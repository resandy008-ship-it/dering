# Contributing

Thanks for wanting to help. Dering is small on purpose; these few rules keep it that way.

## Ground rules

- **The laptop server uses the Python standard library only.** No `pip install` to run Dering.
- **Small changes.** One fix or one feature per pull request, with the reason in the description.
- **No server of ours.** Nothing that makes users depend on a service the maintainer runs, unless it is optional
  and says so.
- **Secrets stay out.** Never commit `.token`, `.env`, `.pair.json`, `.mcp-secret`, keystores, Firebase keys or
  `google-services.json`. Do not paste them in issues either.

## Run the tests

```
python test_server.py
python test_relay.py
python test_qr.py
node --check worker/src/index.js
```

They use a fake AI and a local stand-in relay: no keys, no tokens, no phone. `test_qr.py` is skipped without
`segno`. If you change `pair.py` or `Seal.java`, change both: the build checks that they agree.

## Build the app

`gradle -p android assembleDebug` with JDK 17, or push to your fork and take the APK from the Actions run. A fork
builds without Firebase and with a throwaway signing key, so uninstall the released app before installing yours.
See [docs/how-it-works.md](docs/how-it-works.md#your-own-firebase).

## Reporting bugs

Open an issue with the phone's brand, Android version, Dering version, and the last lines of
`http://127.0.0.1:8790/live`. Phones differ a lot in how they treat background apps, so the brand matters.

Bahasa Indonesia atau English, dua-duanya boleh.
