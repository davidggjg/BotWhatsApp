#!/usr/bin/env bash
# מדפיס את הטוקן של השרת, ותו לא.
#
# קיים כדי שקובץ ההפעלה בצד ווינדוס יוכל לקרוא את הטוקן בלי להכיל אותו,
# ובלי פקודת פייתון מלאת גרשים ש-cmd.exe מעוות.
cd "$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
python3 -c 'import json;print(json.load(open("config.json"))["token"])'
