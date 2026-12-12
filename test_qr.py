"""qr.py against segno (pip install segno; skipped without it). segno writes one extra 0x00 codeword after the
terminator, which the standard does not ask for; the test pads the same way so everything else must match exactly."""
import random
import string

import qr

try:
    import segno
except ImportError:
    print("skipped: segno not installed")
    raise SystemExit

real_pad = qr.pad


def segno_pad(data, ver):
    w = real_pad(data, ver)
    n = 1 + (2 if ver > 9 else 1) + len(data)  # mode+count+data+terminator bytes before padding
    return w[:n] + [0] + w[n:-1] if len(w) > n else w


qr.pad = segno_pad
random.seed(1)
cases = ["hi", "https://dering-relay.example.workers.dev/setup#relay=x&room=y&key=" + "k" * 43]
cases += ["".join(random.choice(string.ascii_letters + "/:#&=%") for _ in range(n)) for n in (10, 40, 90, 150, 230, 300, 500, 900)]
for text in cases:
    for mask in range(8):
        mine = qr.encode(text, mask)
        ver = (len(mine) - 17) // 4
        ref = segno.make(text, error="m", mode="byte", mask=mask, version=ver, boost_error=False, micro=False)
        assert [list(map(int, r)) for r in ref.matrix] == mine, (len(text), ver, mask)
qr.pad = real_pad
assert qr.svg("hello").startswith("<svg") and len(qr.encode("x" * 100)) == len(qr.encode("x" * 100, 3))
print("ok")
