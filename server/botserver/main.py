"""The server's front door.

Everything behind it needs the token. There is no "just this one endpoint is
open" — this process can write to the disk and run programs, so an unauthorised
request is never answered with anything but 401.
"""

from __future__ import annotations

import asyncio
import json
import secrets
import shutil
from pathlib import Path

from fastapi import Depends, FastAPI, Header, HTTPException, Form, File, UploadFile
from fastapi.responses import FileResponse
from pydantic import BaseModel, Field

from . import download, images
from .tunnel import Tunnel
from .config import CONFIG_PATH, Config, load
from .jobs import JobStore

VERSION = "1.0.0"

#: The largest picture the phone may send up for editing.
MAX_UPLOAD = 32 * 1024 * 1024

cfg: Config = load()
jobs = JobStore(keep_hours=cfg.keep_hours)
# A lambda so the token is read when a line is offered, not now:
# current_token is defined further down, and the token can change.
tunnel = Tunnel(cfg, lambda: current_token())
app = FastAPI(title="BotWhatsApp server", version=VERSION, docs_url=None, redoc_url=None)


@app.on_event("startup")
async def _startup() -> None:
    jobs.start()
    await tunnel.start()
    images.tunnel_url = lambda: tunnel.local_url if tunnel.connected else None


#: The token as it was last read, with the file's timestamp it came from.
_token_cache: tuple[float, str] = (0.0, "")


def current_token() -> str:
    """The token the config file holds right now.

    Read from disk rather than from the copy made at start-up, so replacing a
    token takes effect without a restart. The first version kept the value in
    memory, which meant a rotated token was rejected until someone thought to
    restart the service - a confusing failure that looked like a wrong token.

    The file is only re-read when its timestamp changes, so the usual case
    costs one stat() rather than an open().
    """
    global _token_cache
    try:
        stamp = CONFIG_PATH.stat().st_mtime
    except OSError:
        return cfg.token
    if stamp != _token_cache[0]:
        try:
            fresh = json.loads(CONFIG_PATH.read_text(encoding="utf-8")).get("token", "")
        except (OSError, ValueError):
            return cfg.token
        _token_cache = (stamp, fresh)
    return _token_cache[1] or cfg.token


async def auth(authorization: str = Header(default="")) -> None:
    """Checks the token in constant time.

    compare_digest rather than ==, because a plain comparison returns faster
    on a wrong first character than on a wrong last one, and that difference
    is enough to guess a token one character at a time.
    """
    prefix = "bearer "
    given = authorization[len(prefix):] if authorization.lower().startswith(prefix) else ""
    if not given or not secrets.compare_digest(given, current_token()):
        raise HTTPException(status_code=401, detail="unauthorized")


class DownloadRequest(BaseModel):
    url: str = Field(min_length=4, max_length=2048)
    mode: str = Field(default="video", pattern="^(video|audio)$")
    max_mb: int = Field(default=0, ge=0, le=16384)


class ProbeRequest(BaseModel):
    url: str = Field(min_length=4, max_length=2048)


@app.get("/health", dependencies=[Depends(auth)])
async def health() -> dict:
    """What this server can actually do right now.

    The phone asks this before sending work, and falls back to doing the job
    itself when the answer does not come. So it stays cheap: the studio's
    answer is cached, and asked for in a thread.

    In a thread because the ask is synchronous and the reverse tunnel runs in
    this event loop: blocking the loop to wait for a reply that the loop has
    to deliver is a deadlock, and it showed up as "the studio is not running"
    while generating pictures worked perfectly.
    """
    studio_health = await asyncio.to_thread(images.status, cfg)
    usage = shutil.disk_usage(cfg.storage_path)
    return {
        "version": VERSION,
        "ok": True,
        "can": {
            "download": download.have("yt-dlp"),
            "merge": download.have("ffmpeg"),
            # Asked for real rather than taken from the config: the studio is
            # started by hand on the Windows side and is off most of the time.
            "image": studio_health["ready"],
            # Whether the Windows agent is holding a line open for us.
            "tunnel": tunnel.connected,
        },
        "queue": jobs.queued(),
        "disk": {
            "free_gb": round(usage.free / 1024**3, 1),
            "total_gb": round(usage.total / 1024**3, 1),
        },
    }


@app.post("/probe", dependencies=[Depends(auth)])
async def probe(req: ProbeRequest) -> dict:
    try:
        return download.probe(req.url)
    except Exception as exc:  # noqa: BLE001
        raise HTTPException(status_code=422, detail=str(exc)) from exc


@app.post("/download", dependencies=[Depends(auth)])
async def start_download(req: DownloadRequest) -> dict:
    if not download.have("yt-dlp"):
        raise HTTPException(status_code=503, detail="yt-dlp לא מותקן על השרת")
    job = jobs.submit(
        "download",
        lambda j: download.run(j, cfg, req.url, req.mode, req.max_mb),
        {"url": req.url, "mode": req.mode},
    )
    return job.public()


class ImageRequest(BaseModel):
    prompt: str = Field(min_length=1, max_length=2000)
    aspect: str = Field(default="1:1", max_length=10)
    quality: str = Field(default="fast", pattern="^(fast|balanced|high)$")
    count: int = Field(default=1, ge=1, le=4)


@app.post("/image", dependencies=[Depends(auth)])
async def start_image(req: ImageRequest) -> dict:
    job = jobs.submit(
        "image",
        lambda j: images.generate(j, cfg, req.prompt, req.aspect, req.quality, req.count),
        {"prompt": req.prompt},
    )
    return job.public()


@app.post("/edit", dependencies=[Depends(auth)])
async def start_edit(
    prompt: str = Form(...),
    quality: str = Form("balanced"),
    image: UploadFile = File(...),
) -> dict:
    """Changes a picture the phone sends up, by describing the change."""
    if not prompt.strip():
        raise HTTPException(status_code=400, detail="צריך לכתוב מה לשנות")
    raw = await image.read()
    if not raw:
        raise HTTPException(status_code=400, detail="קובץ התמונה ריק")
    if len(raw) > MAX_UPLOAD:
        raise HTTPException(status_code=413, detail="התמונה גדולה מדי")

    # Kept beside the job so it is swept with it: the job's own directory is
    # deleted by age along with everything in it, and a picture someone sent
    # should not outlive the work it was sent for.
    holding = cfg.work_path / "incoming"
    holding.mkdir(parents=True, exist_ok=True)
    source = holding / f"{secrets.token_hex(8)}-{Path(image.filename or 'image').name}"
    source.write_bytes(raw)

    job = jobs.submit(
        "edit",
        lambda j: images.edit(j, cfg, prompt, source, quality),
        {"prompt": prompt},
    )
    return job.public()


@app.get("/studio", dependencies=[Depends(auth)])
async def studio() -> dict:
    """Whether the image studio is up, for a clear answer in the app."""
    answer = await asyncio.to_thread(images.status, cfg, True)
    answer["tunnel"] = tunnel.connected
    return answer


@app.get("/job/{job_id}", dependencies=[Depends(auth)])
async def job_status(job_id: str) -> dict:
    job = jobs.get(job_id)
    if job is None:
        raise HTTPException(status_code=404, detail="job not found")
    return job.public()


@app.get("/job/{job_id}/file", dependencies=[Depends(auth)])
async def job_file(job_id: str) -> FileResponse:
    job = jobs.get(job_id)
    if job is None:
        raise HTTPException(status_code=404, detail="job not found")
    if job.state != "done" or not job.result:
        raise HTTPException(status_code=409, detail=f"job is {job.state}")
    path = Path(job.result)
    # The path came from this process, but a check costs nothing and a bug
    # that lets a job id reach outside the work directory would cost plenty.
    if not path.is_file() or cfg.work_path not in path.parents:
        raise HTTPException(status_code=410, detail="file is gone")
    return FileResponse(path, filename=path.name)
