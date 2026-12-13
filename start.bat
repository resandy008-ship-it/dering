@echo off
rem Dering: start the server and keep it running (restarts 15 s after a stop). Output goes to phone.log.
rem First run: installs Python if it is missing, then opens the setup page in your browser.
cd /d "%~dp0"
title Dering
set PYTHONIOENCODING=utf-8
set PYTHONUNBUFFERED=1
curl -s -m 3 -o nul http://127.0.0.1:8790/ && (
  echo Dering sudah jalan.
  exit /b
)
python -c "1" >nul 2>&1 || (
  echo Memasang Python, tunggu sebentar...
  winget install -e --id Python.Python.3.12 --scope user --accept-source-agreements --accept-package-agreements
)
python -c "1" >nul 2>&1 || set "PATH=%LOCALAPPDATA%\Programs\Python\Python312;%PATH%"
python -c "1" >nul 2>&1 || (
  echo Python belum terpasang. Pasang dari https://www.python.org/downloads/ lalu buka file ini lagi.
  pause
  exit /b
)
echo Dering jalan. Biarkan jendela ini terbuka ^(boleh diperkecil^).
:loop
echo [%date% %time%] mulai>> phone.log
python server.py >> phone.log 2>&1
echo [%date% %time%] berhenti, kode %errorlevel%>> phone.log
set DERING_RESTARTED=1
timeout /t 15 /nobreak >nul
goto loop
