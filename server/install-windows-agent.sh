#!/usr/bin/env bash
# מתקין את הסוכן בצד ווינדוס, כדי לעקוף את חומת האש בלי הרשאות מנהל.
#
# מתי צריך את זה: כשהלינוקס לא מצליח להגיע לסטודיו כי חומת האש של
# ווינדוס בולעת את הבקשות, ואין לך גישה פיזית למחשב כדי להוסיף חוק.
#
# מה זה עושה:
#   1. מעתיק את הסוכן לכונן D
#   2. יוצר קובץ הפעלה שמוצא לבד את כתובת הלינוקס ואת הטוקן
#   3. מפעיל אותו עכשיו
#   4. שם אותו בתיקיית ההפעלה של ווינדוס כדי שיעלה עם המחשב
#
# לא דורש הרשאות מנהל: חיבור יוצא מותר גם כשחיבור נכנס חסום.

set -uo pipefail
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$HERE"

CMD=/mnt/c/Windows/System32/cmd.exe
[ -x "$CMD" ] || { echo "אין גישה ל-cmd.exe — WSL interop כבוי"; exit 1; }

# cmd.exe לא יודע לעבוד מתוך תיקיית לינוקס ונכשל ב-"Invalid argument",
# אז כל קריאה אליו נעשית מתוך תיקייה שווינדוס מכיר.
win() { ( cd /mnt/c && "$CMD" "$@" ); }

say() { printf '\n\033[1m%s\033[0m\n' "$*"; }

STUDIO="${1:-/mnt/d/LocalAIStudio}"
[ -d "$STUDIO" ] || { echo "לא מצאתי את $STUDIO — תן את הנתיב כארגומנט"; exit 1; }

# הפייתון של הסטודיו, שבוודאות קיים ועובד על הווינדוס.
WINPY_WSL="$STUDIO/venv/Scripts/python.exe"
[ -f "$WINPY_WSL" ] || { echo "לא מצאתי פייתון של ווינדוס ב-$WINPY_WSL"; exit 1; }

say "1/4 — מעתיק את הסוכן"
DEST="$STUDIO/botwhatsapp-agent"
mkdir -p "$DEST"
cp windows-agent.py "$DEST/"
echo "הועתק אל $DEST"

# נתיבים כפי שווינדוס רואה אותם.
WIN_DEST='D:\LocalAIStudio\botwhatsapp-agent'
WIN_PY='D:\LocalAIStudio\venv\Scripts\python.exe'
CONFIG_PATH="$HERE/config.json"

# איזו הפצה ואיזה משתמש, כדי שווינדוס ידע להיכנס לכאן בחזרה. בלי זה
# wsl.exe נכנס כמשתמש ברירת המחדל, שאולי אינו זה שמריץ את השרת ואינו
# רשאי לקרוא את קובץ הטוקן.
WHOAMI=$(id -un)
DISTRO="${WSL_DISTRO_NAME:-}"
[ -n "$DISTRO" ] || DISTRO=$(win /c "wsl.exe -l -q" 2>/dev/null | tr -d '\r\000' | head -1)
[ -n "$DISTRO" ] || { echo "לא זיהיתי את שם ההפצה של WSL"; exit 1; }
echo "הפצה: $DISTRO · משתמש: $WHOAMI"

say "2/4 — יוצר קובץ הפעלה"
# הקובץ מוצא בכל הפעלה את כתובת הלינוקס ואת הטוקן, כי שתיהן משתנות:
# הכתובת אחרי כל אתחול של WSL, והטוקן בכל החלפה. ככה אין מה לעדכן ידנית,
# והטוקן לא נשמר בקובץ טקסט על הדיסק.
BAT="$DEST/run-agent.bat"
{
  printf '@echo off\r\n'
  printf 'title BotWhatsApp agent\r\n'
  printf 'for /f "tokens=1" %%%%i in (\x27wsl.exe -d %s -u %s hostname -I\x27) do set WSLIP=%%%%i\r\n' "$DISTRO" "$WHOAMI"
  printf 'for /f "delims=" %%%%t in (\x27wsl.exe -d %s -u %s -e %s\x27) do set TOKEN=%%%%t\r\n' "$DISTRO" "$WHOAMI" "$HERE/print-token.sh"
  printf 'if "%%WSLIP%%"=="" echo [שגיאה] לא נמצאה כתובת של WSL & pause & exit /b 1\r\n'
  printf 'if "%%TOKEN%%"=="" echo [שגיאה] לא נמצא טוקן & pause & exit /b 1\r\n'
  printf '"%s" "%s\\windows-agent.py" %%WSLIP%% %%TOKEN%%\r\n' "$WIN_PY" "$WIN_DEST"
} > "$BAT"
echo "נוצר $BAT"

say "3/4 — מפעיל עכשיו"
win /c start "" /min "$WIN_DEST\\run-agent.bat" || {
  echo "ההפעלה נכשלה. אפשר להפעיל ידנית בלחיצה כפולה על:"
  echo "  $DEST/run-agent.bat"
}
sleep 4

say "4/4 — מוסיף להפעלה אוטומטית"
WINUSER=$(win /c "echo %USERNAME%" 2>/dev/null | tr -d '\r\n')
STARTUP="/mnt/c/Users/$WINUSER/AppData/Roaming/Microsoft/Windows/Start Menu/Programs/Startup"
if [ -d "$STARTUP" ]; then
  {
    printf '@echo off\r\n'
    printf 'start "" /min "%s\\run-agent.bat"\r\n' "$WIN_DEST"
  } > "$STARTUP/BotWhatsApp agent.bat"
  echo "יעלה לבד עם המחשב."
else
  echo "לא מצאתי את תיקיית ההפעלה של $WINUSER — תוסיף ידנית אם תרצה."
fi

cat <<DONE

════════════════════════════════════════════
  לבדיקה:

  TOKEN=\$(python3 -c "import json;print(json.load(open('$CONFIG_PATH'))['token'])")
  curl -s -H "Authorization: Bearer \$TOKEN" http://127.0.0.1:8777/studio

  מצופה:  "tunnel":true  ו-  "ready":true

  נפתח חלון קטן ממוזער על המחשב. סגירה שלו עוצרת
  את יצירת התמונות מהטלפון.

  זה פתרון עוקף. כשתהיה ליד המחשב, חוק בחומת האש
  עדיף — אז אפשר למחוק את הקובץ מתיקיית ההפעלה.
════════════════════════════════════════════
DONE
