#!/bin/sh
# Dering on macOS / Linux: start the server and keep it running (restarts 15 s after a stop). Output goes to phone.log.
cd "$(dirname "$0")" || exit 1
command -v python3 >/dev/null || { echo "Pasang Python 3 dulu: https://www.python.org/downloads/"; exit 1; }
curl -s -m 3 -o /dev/null http://127.0.0.1:8790/ && { echo "Dering sudah jalan."; exit 0; }
echo "Dering jalan. Biarkan terminal ini terbuka."
export PYTHONIOENCODING=utf-8 PYTHONUNBUFFERED=1
while true; do
  echo "[$(date)] mulai" >> phone.log
  python3 server.py >> phone.log 2>&1
  echo "[$(date)] berhenti, kode $?" >> phone.log
  export DERING_RESTARTED=1
  sleep 15
done
