@echo off
rem Dering: start the server and keep it running (restarts 15 s after a stop). Output goes to phone.log.
cd /d "%~dp0"
title Dering
set PYTHONIOENCODING=utf-8
set PYTHONUNBUFFERED=1
curl -s -m 3 -o nul http://127.0.0.1:8790/ && (
  echo Dering sudah jalan.
  exit /b
)
:loop
echo [%date% %time%] mulai>> phone.log
python server.py >> phone.log 2>&1
echo [%date% %time%] berhenti, kode %errorlevel%>> phone.log
timeout /t 15 /nobreak >nul
goto loop
