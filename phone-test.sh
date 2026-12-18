#!/bin/sh
# Builds Skip for a real phone and runs its server on this Mac, on the same Wi-Fi.
# The Mac's address is built into the app, so run this again when that changes.
# Needs a local Postgres with a database called skip. Ctrl-C stops everything.
set -e
cd "$(dirname "$0")"
ip=$(ipconfig getifaddr "$(route -n get default | awk '/interface:/ {print $2}')")
: "${JAVA_HOME:=/Applications/Android Studio.app/Contents/jbr/Contents/Home}"
export JAVA_HOME

./gradlew -q assembleDebug -PskipApiUrl="http://$ip:8000/" -PskipLocalBackend=true -PskipAbi=arm64-v8a
mkdir -p build/phone
cp app/build/outputs/apk/debug/app-debug.apk build/phone/skip.apk

cd backend
if [ ! -d .venv ]; then
  python3.12 -m venv .venv
  .venv/bin/pip install -q -r requirements.txt
fi
export DATABASE_URL="${PHONE_DATABASE_URL:-postgresql://localhost/skip}"
export PUBLIC_URL="http://$ip:8000" PHOTO_DIR=photos LOG_EMAILS=true

.venv/bin/python -m http.server 8001 --directory ../build/phone >/dev/null 2>&1 &
trap 'kill $!' EXIT
echo
echo "On your phone, on the same Wi-Fi, open:  http://$ip:8001/skip.apk"
echo "Emails, such as password reset links, are printed below."
echo
.venv/bin/python -m uvicorn app.main:app --host 0.0.0.0 --port 8000 --no-access-log
