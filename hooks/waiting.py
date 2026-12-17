"""Claude Code hooks that let Dering ring you when a session has waited for you and needs a human.

Stop: tells the Dering server on this computer that a session stopped. It waits 2.5 minutes; if nobody answered and
      what the session last said needs you (blocked, a decision, a client to answer), your phone rings.
UserPromptSubmit: hands the session what you said on that call, on its next prompt.

In ~/.claude/settings.json (see README): run this file for both events. --skip <folder> leaves out sessions that run
there (for example AI agents that have their own way to ask you).
"""
import json, os, re, sys, urllib.request
from pathlib import Path

HERE = Path(__file__).resolve().parent.parent
h = json.load(sys.stdin)
skip = sys.argv[sys.argv.index("--skip") + 1] if "--skip" in sys.argv else ""
if skip and os.path.normcase(h.get("cwd", "")).startswith(os.path.normcase(skip)):
    sys.exit(0)
session = re.sub(r"[^\w-]", "", h.get("session_id", ""))[:64]
if h.get("hook_event_name") == "UserPromptSubmit":
    answer = HERE / "answers" / f"{session}.md"
    if session and answer.exists():
        sys.stdout.reconfigure(encoding="utf-8")  # 17/12: a Chinese mishearing crashed cp1252 print, the answer was lost
        print(answer.read_text(encoding="utf-8"))  # added to the session's context
        answer.unlink()
    sys.exit(0)
if h.get("stop_hook_active") or not session:
    sys.exit(0)
try:
    req = urllib.request.Request(f"http://127.0.0.1:{os.environ.get('DERING_PORT', 8790)}/waiting",
                                 json.dumps({"session": session, "transcript": h.get("transcript_path", "")}).encode(),
                                 {"Content-Type": "application/json", "X-Token": (HERE / ".token").read_text().strip()})
    urllib.request.urlopen(req, timeout=3).close()
except Exception:
    pass  # Dering is not running: nothing to do, and never block the session
