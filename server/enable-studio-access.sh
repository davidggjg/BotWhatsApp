#!/usr/bin/env bash
# פותח את Local AI Studio לגישה מהלינוקס.
#
# הבעיה: main.py קורא ל-uvicorn עם host="127.0.0.1" מקודד קשיח, כלומר
# הסטודיו מאזין רק לווינדוס עצמו ו-WSL לא יכול להגיע אליו.
#
# מה זה עושה: הופך את השורה הזו לקרוא כתובת ממשתנה סביבה, עם 127.0.0.1
# כברירת מחדל. כלומר בלי להגדיר את המשתנה — שום דבר לא משתנה.
#
# בטוח להרצה חוזרת: אם זה כבר הוחל, הוא לא נוגע בכלום.
# הקובץ המקורי מגובה לפני השינוי.

set -euo pipefail

STUDIO="${1:-/mnt/d/LocalAIStudio}"
MAIN="$STUDIO/backend/main.py"
START="$STUDIO/START.bat"

[ -f "$MAIN" ] || { echo "לא מצאתי את $MAIN — תן את הנתיב כארגומנט"; exit 1; }

if grep -q 'STUDIO_HOST' "$MAIN"; then
  echo "כבר הוחל. אין מה לעשות."
else
  cp -n "$MAIN" "$MAIN.before-botwhatsapp" && echo "גיבוי: $MAIN.before-botwhatsapp"
  # רק השורה הזו, ורק אם היא בדיוק כפי שציפינו.
  if ! grep -q 'uvicorn.run(app, host="127.0.0.1"' "$MAIN"; then
    echo "השורה לא נראית כצפוי. לא נגעתי בכלום. תראה לי:"
    grep -n 'uvicorn.run' "$MAIN"
    exit 1
  fi
  sed -i 's|uvicorn.run(app, host="127.0.0.1"|uvicorn.run(app, host=os.environ.get("STUDIO_HOST", "127.0.0.1")|' "$MAIN"
  echo "שונה: main.py קורא עכשיו STUDIO_HOST, עם 127.0.0.1 כברירת מחדל."
fi

if [ -f "$START" ] && ! grep -q 'STUDIO_HOST' "$START"; then
  cp -n "$START" "$START.before-botwhatsapp"
  # מוסיפים את השורה ליד ההגדרה של הפורט, שכבר שם. הקובץ הוא .bat של
  # ווינדוס, אז השורה החדשה מסתיימת ב-CRLF כמו כל השאר ולא ב-LF לבד.
  CR=$(printf '\r')
  sed -i "s|^set \"STUDIO_PORT=%PORT%\"|set \"STUDIO_HOST=0.0.0.0\"${CR}\nset \"STUDIO_PORT=%PORT%\"|" "$START"
  grep -q 'STUDIO_HOST' "$START" && echo "START.bat: נוספה השורה STUDIO_HOST=0.0.0.0" \
    || echo "START.bat: לא הצלחתי להוסיף — תוסיף ידנית: set \"STUDIO_HOST=0.0.0.0\""
fi

cat <<DONE

════════════════════════════════════════════
  מוכן. עכשיו:
    1. תפעיל מחדש את הסטודיו (STOP.bat ואז START.bat)
    2. תבדוק מהלינוקס:
       curl -s http://\$(ip route show default | awk '{print \$3}'):7860/healthz

  שים לב: הסטודיו יהיה פתוח עכשיו לכל מכשיר ברשת הביתית שלך,
  ואין לו אימות. ברשת פרטית זה בדרך כלל בסדר. לביטול:
    cp "$MAIN.before-botwhatsapp" "$MAIN"
    cp "$START.before-botwhatsapp" "$START"

  אם UPDATE.bat ידרוס את זה יום אחד — תריץ את הסקריפט הזה שוב.
════════════════════════════════════════════
DONE
