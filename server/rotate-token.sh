#!/usr/bin/env bash
# מחליף את הטוקן של השרת. הישן מת ברגע שהשירות עולה מחדש.
#
# מתי להריץ: אם הטוקן נראה במקום שהוא לא אמור להיות — צ'אט, צילום מסך,
# פלט שהעתקת למישהו, או סתם אחת לכמה חודשים.
#
# אחרי ההרצה צריך להדביק את הטוקן החדש באפליקציה, אחרת הטלפון יקבל 401.

set -euo pipefail
cd "$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

[ -f config.json ] || { echo "אין config.json — תריץ קודם את install.sh"; exit 1; }

PY=./.venv/bin/python
[ -x "$PY" ] || PY=python3

NEW=$("$PY" - <<'PYEOF'
import json, pathlib, secrets
path = pathlib.Path("config.json")
data = json.loads(path.read_text(encoding="utf-8"))
data["token"] = secrets.token_urlsafe(32)
path.write_text(json.dumps(data, indent=2), encoding="utf-8")
path.chmod(0o600)
print(data["token"])
PYEOF
)

if [ -d /run/systemd/system ] && systemctl list-unit-files 2>/dev/null | grep -q botwhatsapp-server; then
  systemctl restart botwhatsapp-server
  sleep 2
  systemctl is-active --quiet botwhatsapp-server && echo "השירות עלה מחדש עם הטוקן החדש." \
    || { echo "השירות לא עלה:"; journalctl -u botwhatsapp-server -n 15 --no-pager; exit 1; }
else
  echo "אין שירות רץ — תפעיל את השרת מחדש בעצמך."
fi

cat <<DONE

════════════════════════════════════════════
  הטוקן החדש:

  $NEW

  תדביק אותו באפליקציה: הגדרות ← שרת ביתי ← טוקן.
  הטוקן הישן כבר לא עובד.

  אל תעתיק את הפלט הזה לצ'אט, לא למפתח ולא לאף אחד.
  אם צריך להראות למישהו שהשרת עובד, תראה את השורה
  של בדיקת החיבור באפליקציה, לא את הטוקן.
════════════════════════════════════════════
DONE
