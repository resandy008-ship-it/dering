@echo off
rem Opens the pairing QR. Starts Dering first if it is not running, so this always works.
cd /d "%~dp0"
curl -s -m 3 -o nul http://127.0.0.1:8790/ || (
  start "Dering" /min cmd /c "%~dp0start.bat"
  echo Menyalakan Dering...
  for /l %%i in (1,1,30) do (
    timeout /t 1 /nobreak >nul
    curl -s -m 2 -o nul http://127.0.0.1:8790/ && goto open
  )
)
:open
start "" http://127.0.0.1:8790/pair
