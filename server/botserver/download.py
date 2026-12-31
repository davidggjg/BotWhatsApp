"""Downloads, done properly.

The phone's downloader lives inside an embedded Python with a wrapper that
quietly ignores most yt-dlp options, and it has no ffmpeg binary it is allowed
to execute, so it cannot merge a video and audio stream into one file. Here
there is a real yt-dlp, a real ffmpeg, and no such limits: one pass, one file,
the best quality the site offers.
"""

from __future__ import annotations

import importlib.util
import re
import shutil
import subprocess
import sys
from pathlib import Path

from .config import Config
from .jobs import Job

#: Best video plus best audio, merged. The phone has to settle for a stream
#: that is already muxed, which on YouTube means nothing above 720p and often
#: nothing at all.
VIDEO_FORMAT = "bv*+ba/b"

AUDIO_FORMAT = "ba[ext=m4a]/ba[acodec^=mp4a]/ba/b"

#: Prefer codecs a phone plays without transcoding: H.264 video, AAC audio,
#: mp4 container. AV1 and VP9 are smaller but a mid-range phone stutters on
#: them, and WhatsApp re-encodes anything it does not like anyway.
SORT = "vcodec:h264,acodec:aac,ext:mp4:m4a"


#: How to run yt-dlp: as a module of the very Python running this process.
#:
#: Looking for a "yt-dlp" command on PATH failed under systemd, which does not
#: inherit a shell's PATH and so never saw the virtual environment's bin
#: directory - the server reported it could not download at all, on a machine
#: where yt-dlp was installed and working. Running it as a module asks the
#: interpreter that certainly has it.
YTDLP = [sys.executable, "-m", "yt_dlp"]


def have(tool: str) -> bool:
    """Whether a tool this server needs is actually usable here."""
    if tool == "yt-dlp":
        return importlib.util.find_spec("yt_dlp") is not None
    return shutil.which(tool) is not None


def _classify(stderr: str) -> str:
    """Turns yt-dlp's output into something worth reading on a phone."""
    text = stderr.lower()
    if "requested format is not available" in text:
        return "האתר לא מציע פורמט מתאים להורדה"
    if "unsupported url" in text:
        return "הקישור הזה לא נתמך"
    if "private" in text and "video" in text:
        return "הסרטון פרטי"
    if "sign in" in text or "login required" in text or "cookies" in text:
        return "האתר דורש התחברות — צריך קובץ עוגיות"
    if "not available in your country" in text or "geo" in text:
        return "האתר חוסם את ההורדה מהמדינה הזו"
    if "429" in text or "too many requests" in text:
        return "האתר חוסם זמנית בגלל יותר מדי בקשות — נסה בעוד כמה דקות"
    if "video unavailable" in text or "removed" in text:
        return "הסרטון לא זמין יותר"
    if "urlopen error" in text or "timed out" in text or "connection" in text:
        return "תקלת רשת בדרך לאתר"
    # The last line of yt-dlp's complaint is usually the useful one.
    lines = [ln for ln in stderr.strip().splitlines() if ln.strip()]
    return lines[-1][:300] if lines else "ההורדה נכשלה בלי הסבר"


_PROGRESS = re.compile(r"\[download\]\s+([\d.]+)%")


def run(job: Job, cfg: Config, url: str, mode: str, max_mb: int = 0) -> None:
    """Fetches one link into the job's own directory.

    Raises with a readable message rather than a stack trace: whatever comes
    out of here is what lands in the user's WhatsApp.
    """
    if not have("yt-dlp"):
        raise RuntimeError("yt-dlp לא מותקן על השרת")

    out_dir = cfg.work_path / job.id
    out_dir.mkdir(parents=True, exist_ok=True)

    ceiling = min(max_mb or cfg.max_download_mb, cfg.max_download_mb)

    cmd = [
        *YTDLP,
        "--no-playlist",
        "--no-warnings",
        "--newline",
        "--restrict-filenames",
        # Stop before filling the disk rather than after.
        "--max-filesize", f"{ceiling}m",
        "-o", str(out_dir / "%(title).150B.%(ext)s"),
    ]

    if mode == "audio":
        cmd += ["-f", AUDIO_FORMAT, "-x", "--audio-format", "mp3", "--audio-quality", "0"]
    else:
        cmd += ["-f", VIDEO_FORMAT, "-S", SORT, "--merge-output-format", "mp4"]
        if not have("ffmpeg"):
            # Without ffmpeg there is nothing to merge with, so ask for a
            # stream that needs no merging and say so rather than failing
            # halfway through.
            cmd[cmd.index("-f") + 1] = "b[ext=mp4]/b"
            job.progress = "אין ffmpeg — מוריד באיכות מוגבלת"

    cookies = _cookies_for(url, cfg)
    if cookies:
        cmd += ["--cookies", str(cookies)]

    cmd.append(url)

    proc = subprocess.Popen(
        cmd, stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True, bufsize=1,
    )
    errors: list[str] = []
    assert proc.stdout is not None
    for line in proc.stdout:
        found = _PROGRESS.search(line)
        if found:
            job.progress = f"מוריד {found.group(1)}%"
        elif "[Merger]" in line:
            job.progress = "ממזג וידאו ואודיו"
        elif "[ExtractAudio]" in line:
            job.progress = "מחלץ אודיו"
    assert proc.stderr is not None
    errors = proc.stderr.read().splitlines()
    proc.wait()

    files = sorted(
        (p for p in out_dir.iterdir() if p.is_file() and not p.name.endswith(".part")),
        key=lambda p: p.stat().st_size,
        reverse=True,
    )
    if proc.returncode != 0 and not files:
        raise RuntimeError(_classify("\n".join(errors)))
    if not files:
        raise RuntimeError("ההורדה הסתיימה בלי קובץ")

    job.result = str(files[0])
    job.progress = "מוכן"


def _cookies_for(url: str, cfg: Config) -> Path | None:
    """A cookies file for this site, if one was put on the server.

    Named after the site so there is no doubt which file goes where: a cookies
    file is a logged-in session, and sending YouTube's to Instagram would hand
    one site a credential for the other.
    """
    host = re.sub(r"^https?://", "", url).split("/")[0].lower()
    jar = cfg.storage_path / "cookies"
    if not jar.is_dir():
        return None
    for path in jar.glob("*.txt"):
        if path.stem.lower() in host:
            return path
    return None


def probe(url: str) -> dict:
    """What the link is, without fetching it."""
    if not have("yt-dlp"):
        raise RuntimeError("yt-dlp לא מותקן על השרת")
    done = subprocess.run(
        [*YTDLP, "--no-playlist", "--simulate", "--print",
         "%(title)s\n%(duration)s\n%(extractor)s", url],
        capture_output=True, text=True, timeout=90,
    )
    if done.returncode != 0:
        raise RuntimeError(_classify(done.stderr))
    parts = (done.stdout.strip().splitlines() + ["", "", ""])[:3]
    return {"title": parts[0], "duration": parts[1], "site": parts[2]}
