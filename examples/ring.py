"""Ring yourself from Python and print what you said: python examples/ring.py "Deploy failed. Retry or roll back?"
Run it next to server.py's folder (it reads the token from ../.token) while Dering is running."""
import json, pathlib, sys, time, urllib.request

URL = "http://127.0.0.1:8790"
TOKEN = (pathlib.Path(__file__).parent.parent / ".token").read_text().strip()


def api(path, body=None):
    req = urllib.request.Request(URL + path, body and json.dumps(body).encode(),
                                 {"X-Token": TOKEN, "Content-Type": "application/json"})
    with urllib.request.urlopen(req, timeout=30) as r:
        return json.load(r)


call = api("/call", {"text": sys.argv[1] if len(sys.argv) > 1 else "Tes dari Python. Dengar?", "ref": "example"})
print("ringing", call["id"])
while call["state"] in ("ringing", "live"):
    time.sleep(2)
    call = api(f"/call/{call['id']}")
print(call["state"])
for who, text in call["log"]:
    print(f"{who}: {text}")
