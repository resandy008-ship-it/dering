@echo off
rem Puts the Firebase key (downloaded from the Firebase console) into the relay as a secret; its content never leaves this PC except to Cloudflare.
cd /d "%~dp0"
if not exist .fcm-key.json for %%f in ("%USERPROFILE%\Downloads\*firebase-adminsdk*.json") do move "%%f" .fcm-key.json >nul
if not exist .fcm-key.json (
  echo Kunci Firebase tidak ditemukan di folder Download. Unduh dulu: Setelan project ^> Akun layanan ^> Buat kunci pribadi baru.
  pause
  exit /b 1
)
cd worker
type ..\.fcm-key.json | npx.cmd wrangler@4 secret put FCM_SERVICE_ACCOUNT
echo.
echo Selesai. Kuncinya sudah tersimpan di relay. Jendela ini boleh ditutup.
pause
