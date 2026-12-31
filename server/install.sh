#!/usr/bin/env bash
# מתקין את שרת BotWhatsApp. מריצים פעם אחת.
#
# מה זה עושה, בדיוק:
#   1. מתקין ffmpeg ו-python3-venv דרך apt (צריך הרשאות מנהל)
#   2. יוצר סביבת פייתון מבודדת בתוך התיקייה הזו — לא נוגע בפייתון של המערכת
#   3. מתקין yt-dlp ואת ספריות השרת בתוכה
#   4. יוצר שירות systemd שעולה לבד עם המחשב
#   5. מדפיס את הכתובת והטוקן שצריך להדביק באפליקציה
#
# מה זה לא עושה: לא פותח פורטים לאינטרנט, לא נוגע בחומת אש,
# ולא שולח שום דבר לשום מקום.

set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$HERE"

say() { printf '\n\033[1m%s\033[0m\n' "$*"; }

# ברוב ההתקנות מריצים את זה כמשתמש רגיל וצריך sudo. ב-WSL נפוץ לעבוד
# כ-root, ושם sudo לפעמים בכלל לא מותקן — אז פשוט לא משתמשים בו.
if [ "$(id -u)" -eq 0 ]; then
  SUDO=""
elif command -v sudo >/dev/null; then
  SUDO="sudo"
else
  echo "צריך הרשאות מנהל להתקנת חבילות, ואין sudo. תריץ כ-root."
  exit 1
fi

say "1/5 — חבילות מערכת"
if command -v apt-get >/dev/null; then
  $SUDO apt-get update -qq
  $SUDO apt-get install -y -qq ffmpeg python3-venv python3-pip
else
  echo "אין apt — תתקין ffmpeg ו-python3-venv ידנית ותריץ שוב."
  exit 1
fi

say "2/5 — סביבת פייתון"
[ -d .venv ] || python3 -m venv .venv
./.venv/bin/pip install --quiet --upgrade pip
./.venv/bin/pip install --quiet -r requirements.txt

say "3/5 — בדיקת כלים"
./.venv/bin/yt-dlp --version >/dev/null && echo "yt-dlp: $(./.venv/bin/yt-dlp --version)"
ffmpeg -version | head -1

say "4/5 — הגדרות"
# מייצר את הטוקן ובוחר את הדיסק עם הכי הרבה מקום פנוי.
./.venv/bin/python -c "
import sys; sys.path.insert(0, '.')
from botserver import config
c = config.load()
print('אחסון:', c.storage)
print('פורט:', c.port)
"

say "5/5 — שירות"
UNIT=/etc/systemd/system/botwhatsapp-server.service
if [ -d /run/systemd/system ]; then
  $SUDO tee "$UNIT" >/dev/null <<UNITFILE
[Unit]
Description=BotWhatsApp server
After=network-online.target
Wants=network-online.target

[Service]
Type=simple
User=$(id -un)
WorkingDirectory=$HERE
ExecStart=$HERE/.venv/bin/python -m uvicorn botserver.main:app --timeout-keep-alive 120 --host 0.0.0.0 --port $(./.venv/bin/python -c "import json;print(json.load(open('config.json'))['port'])")
Restart=always
RestartSec=5
# הגבלות: השירות לא צריך גישה לכלום חוץ מהתיקייה שלו ומהאחסון.
NoNewPrivileges=true
PrivateTmp=true

[Install]
WantedBy=multi-user.target
UNITFILE
  $SUDO systemctl daemon-reload
  $SUDO systemctl enable --now botwhatsapp-server
  sleep 2
  systemctl is-active --quiet botwhatsapp-server && echo "השירות רץ." || {
    echo "השירות לא עלה. לוג:"; $SUDO journalctl -u botwhatsapp-server -n 20 --no-pager; exit 1; }
else
  echo "אין systemd. להרצה ידנית:"
  echo "  cd $HERE && ./.venv/bin/python -m uvicorn botserver.main:app --host 0.0.0.0 --port 8777"
fi

TOKEN=$(./.venv/bin/python -c "import json;print(json.load(open('config.json'))['token'])")
ADDR=$(tailscale ip -4 2>/dev/null | head -1 || true)
[ -n "$ADDR" ] || ADDR=$(hostname -I | awk '{print $1}')
PORT=$(./.venv/bin/python -c "import json;print(json.load(open('config.json'))['port'])")

cat <<DONE

════════════════════════════════════════════
  מוכן. תדביק את שני אלה באפליקציה, בהגדרות ← שרת:

  כתובת:  http://$ADDR:$PORT
  טוקן:   $TOKEN

  הטוקן הזה הוא המפתח לשרת. אל תשלח אותו בצ'אט,
  אל תצלם אותו למישהו, ואל תשמור אותו בענן.
  אם הוא דלף: מחק את config.json והרץ את הסקריפט שוב.
════════════════════════════════════════════
DONE
