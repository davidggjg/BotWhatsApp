"""Talks to Local AI Studio, the image studio on the Windows side.

The studio is somebody else's program - the user's own - so nothing here
assumes more about it than has been seen. Where its answers could reasonably
be shaped in more than one way, this reads all of them rather than guessing
one and failing on the others.
"""

from __future__ import annotations

import re
import subprocess
import time
from pathlib import Path
from typing import Any, Callable

import httpx

from .config import Config
from .jobs import Job

#: How the studio's own job states map onto ours.
_DONE = {"done", "finished", "complete", "completed", "ok", "success"}
_FAILED = {"failed", "error", "cancelled", "canceled"}


def windows_host() -> str:
    """The Windows side of this machine, as seen from inside WSL.

    WSL's default route points at it, and that address changes between
    restarts, so it is read per call rather than remembered.

    Read straight from the kernel's routing table instead of by running "ip",
    which is in /usr/sbin and so missing from some service environments. A
    download already failed once for exactly that reason, and here the failure
    would have been worse: a silent fall back to loopback, reported to the
    user as "the studio is not running".
    """
    try:
        # Columns: Iface Destination Gateway ... Destination 00000000 is the
        # default route, and the gateway is a little-endian hex address.
        for line in Path("/proc/net/route").read_text().splitlines()[1:]:
            parts = line.split()
            if len(parts) > 2 and parts[1] == "00000000":
                raw = int(parts[2], 16)
                return ".".join(str((raw >> shift) & 0xFF) for shift in (0, 8, 16, 24))
    except (OSError, ValueError):
        pass

    # Only if the routing table could not be read at all.
    for ip_binary in ("/usr/sbin/ip", "/sbin/ip", "/usr/bin/ip"):
        if not Path(ip_binary).exists():
            continue
        try:
            out = subprocess.run(
                [ip_binary, "route", "show", "default"],
                capture_output=True, text=True, timeout=5,
            ).stdout
            found = re.search(r"default via (\d+\.\d+\.\d+\.\d+)", out)
            if found:
                return found.group(1)
        except (OSError, subprocess.SubprocessError):
            continue
    return "127.0.0.1"


#: Set by the server when a reverse tunnel is available: returns the address
#: to use instead of dialling the Windows host directly, or None.
#:
#: A hook rather than an import, so this module does not need to know the
#: tunnel exists - it only needs somewhere better to send the traffic when
#: there is one.
tunnel_url: Callable[[], str | None] = lambda: None


def base_url(cfg: Config) -> str:
    """Where the studio is reachable right now.

    The tunnel comes first when it is up: it exists precisely because the
    direct address is blocked, so if both look available the tunnel is the one
    that actually works.
    """
    through = tunnel_url()
    if through:
        return through.rstrip("/")
    if cfg.image_api:
        return cfg.image_api.rstrip("/")
    return f"http://{windows_host()}:{cfg.image_port}"


#: The last answer about the studio, with when it was given.
_status_cache: tuple[float, dict] = (0.0, {})

#: How long that answer is reused. The studio is started by hand and does not
#: come and go second by second.
STATUS_CACHE_S = 10.0


def route(cfg: Config) -> str:
    """How we are reaching the studio, in words, for an error worth reading.

    "The studio is not running" sends someone to the machine to start a
    program that is already running. Which road we took narrows it down
    before they walk over there.
    """
    return "דרך המנהרה" if tunnel_url() else "ישירות"


def status(cfg: Config, force: bool = False) -> dict:
    """Whether the studio is up and has its models loaded.

    Cached briefly, because the health endpoint the phone polls calls this,
    and a firewall that drops a packet rather than refusing it makes the ask
    cost the full timeout. Without the cache every reachability check on the
    phone would stall for seconds whenever the studio was off.
    """
    now = time.time()
    if not force and now - _status_cache[0] < STATUS_CACHE_S and _status_cache[1]:
        return _status_cache[1]
    answer = _ask(cfg)
    globals()["_status_cache"] = (now, answer)
    return answer


def _ask(cfg: Config) -> dict:
    try:
        with httpx.Client(timeout=3.0) as client:
            answer = client.get(f"{base_url(cfg)}/healthz")
            answer.raise_for_status()
            body = answer.json()
        return {
            "up": True,
            "ready": bool(body.get("ready", True)),
            "url": base_url(cfg),
        }
    except Exception as exc:  # noqa: BLE001
        return {"up": False, "ready": False, "url": base_url(cfg), "why": str(exc)}


def _job_id(payload: Any) -> str:
    """Finds the job's identifier whatever the studio chose to call it."""
    if isinstance(payload, str):
        return payload
    if not isinstance(payload, dict):
        return ""
    for key in ("job_id", "jobId", "id", "job"):
        value = payload.get(key)
        if isinstance(value, str) and value:
            return value
        if isinstance(value, dict):
            nested = _job_id(value)
            if nested:
                return nested
    return ""


def _image_names(result: Any) -> list[str]:
    """Pulls the produced image names out of a finished job.

    The studio saves PNGs and serves them by name from /api/image/<name>, so
    anything that looks like a file name is a candidate; dictionaries are
    searched a level down because a result often wraps each image in one.
    """
    found: list[str] = []

    def walk(node: Any) -> None:
        if isinstance(node, str):
            if node.lower().endswith((".png", ".jpg", ".jpeg", ".webp")):
                found.append(node)
        elif isinstance(node, list):
            for item in node:
                walk(item)
        elif isinstance(node, dict):
            for key in ("images", "files", "outputs", "names", "image", "name", "file"):
                if key in node:
                    walk(node[key])
            if not found:
                for value in node.values():
                    walk(value)

    walk(result)
    # Keep the order the studio gave while dropping repeats.
    return list(dict.fromkeys(found))


def generate(
    job: Job,
    cfg: Config,
    prompt: str,
    aspect: str = "1:1",
    quality: str = "fast",
    count: int = 1,
) -> None:
    """Asks the studio for a picture and brings the file back.

    The prompt is passed through as written: the studio translates Hebrew to
    English itself with a model on that same machine, so nothing is sent
    anywhere to be translated.
    """
    url = _ready_or_explain(cfg)
    out_dir = cfg.work_path / job.id
    out_dir.mkdir(parents=True, exist_ok=True)

    job.progress = "שולח לסטודיו"
    # Twenty minutes, because this is the request that waits for a card to
    # load a model. Measured on the real thing: a cold start took four and a
    # half minutes from the request to "quality mode ready", and that was one
    # model on one machine - another could be slower.
    #
    # Every ceiling guessed below the real figure so far has read, from the
    # outside, as a studio that was broken. The queue runs one job at a time,
    # so a studio that really has hung holds up nothing but itself, and the
    # phone is told what stage it is at throughout.
    with httpx.Client(timeout=1200.0) as client:
        started = client.post(
            f"{url}/api/generate",
            # The studio reads these as form fields, not JSON.
            data={
                "prompt": prompt,
                "aspect": aspect,
                "quality": quality,
                "count": str(max(1, min(count, 4))),
            },
        )
        if started.status_code >= 400:
            raise RuntimeError(_explain(started))
        job_id = _job_id(started.json())
        if not job_id:
            raise RuntimeError("הסטודיו לא החזיר מזהה עבודה")

        _collect(client, url, job_id, job, out_dir)


def _ready_or_explain(cfg: Config) -> str:
    """The studio's address, or a refusal that says what to do about it."""
    health = status(cfg, force=True)
    if not health["up"]:
        raise RuntimeError(
            "סטודיו התמונות לא עונה ("
            + route(cfg)
            + "). אם הוא פועל במחשב, כנראה הסוכן נפל - "
            + "תפעיל מחדש את run-agent.bat.",
        )
    if not health["ready"]:
        raise RuntimeError("סטודיו התמונות עוד טוען מודלים. נסה בעוד דקה.")
    return base_url(cfg)


def _collect(
    client: httpx.Client, url: str, job_id: str, job: Job, out_dir: Path,
) -> None:
    """Waits for the studio's job and brings its picture back."""
    result = _await(client, url, job_id, job)
    names = _image_names(result)
    if not names:
        raise RuntimeError("העבודה הסתיימה אך לא הוחזרה תמונה")

    job.progress = "מוריד את התמונה"
    first = names[0]
    picture = client.get(f"{url}/api/image/{first}", timeout=300.0)
    if picture.status_code >= 400:
        raise RuntimeError(_explain(picture))
    target = out_dir / Path(first).name
    target.write_bytes(picture.content)
    if target.stat().st_size == 0:
        raise RuntimeError("התמונה שהגיעה מהסטודיו ריקה")

    job.result = str(target)
    job.meta["images"] = names
    job.progress = "מוכן"


def edit(job: Job, cfg: Config, prompt: str, source: Path, quality: str = "balanced") -> None:
    """Changes a picture the user sent, by describing the change in words.

    The studio takes the picture itself rather than a path: it runs on the
    other machine and cannot see our disk.
    """
    url = _ready_or_explain(cfg)
    out_dir = cfg.work_path / job.id
    out_dir.mkdir(parents=True, exist_ok=True)

    job.progress = "שולח את התמונה לסטודיו"
    with httpx.Client(timeout=1200.0) as client:
        started = client.post(
            f"{url}/api/edit",
            data={"prompt": prompt, "quality": quality},
            files={"image": (source.name, source.read_bytes(), "image/jpeg")},
        )
        if started.status_code >= 400:
            raise RuntimeError(_explain(started))
        job_id = _job_id(started.json())
        if not job_id:
            raise RuntimeError("הסטודיו לא החזיר מזהה עבודה")
        _collect(client, url, job_id, job, out_dir)


def _await(client: httpx.Client, url: str, job_id: str, job: Job) -> Any:
    """Follows the studio's job until it ends, reporting its own words.

    The studio names each stage in Hebrew already ("מתרגם את ההוראה..."), so
    those are passed straight through rather than replaced with a spinner.
    """
    deadline = time.time() + MAX_WAIT_S
    while time.time() < deadline:
        time.sleep(POLL_S)
        answer = client.get(f"{url}/api/job/{job_id}")
        if answer.status_code == 404:
            raise RuntimeError("העבודה נעלמה מהסטודיו")
        answer.raise_for_status()
        body = answer.json()

        stage = str(body.get("stage") or "").strip()
        percent = body.get("percent")
        if stage:
            job.progress = f"{stage} {percent}%" if percent else stage

        state = str(body.get("state") or "").lower()
        if state in _DONE:
            return body.get("result")
        if state in _FAILED:
            raise RuntimeError(str(body.get("error") or "הסטודיו נכשל ביצירה"))
    raise RuntimeError("הסטודיו לא סיים בזמן")


def _explain(response: httpx.Response) -> str:
    """The studio's own complaint, which is already in Hebrew."""
    try:
        detail = response.json().get("detail")
        if detail:
            return str(detail)
    except Exception:  # noqa: BLE001
        pass
    return f"הסטודיו החזיר שגיאה {response.status_code}"


POLL_S = 2.0

#: Fifteen minutes. A batch of four on a large model can genuinely take that.
MAX_WAIT_S = 900
