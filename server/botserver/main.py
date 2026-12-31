"""The server's front door.

Everything behind it needs the token. There is no "just this one endpoint is
open" — this process can write to the disk and run programs, so an unauthorised
request is never answered with anything but 401.
"""

from __future__ import annotations

import secrets
import shutil
from pathlib import Path

from fastapi import Depends, FastAPI, Header, HTTPException
from fastapi.responses import FileResponse
from pydantic import BaseModel, Field

from . import download
from .config import Config, load
from .jobs import JobStore

VERSION = "1.0.0"

cfg: Config = load()
jobs = JobStore(keep_hours=cfg.keep_hours)
app = FastAPI(title="BotWhatsApp server", version=VERSION, docs_url=None, redoc_url=None)


@app.on_event("startup")
async def _startup() -> None:
    jobs.start()


async def auth(authorization: str = Header(default="")) -> None:
    """Checks the token in constant time.

    compare_digest rather than ==, because a plain comparison returns faster
    on a wrong first character than on a wrong last one, and that difference
    is enough to guess a token one character at a time.
    """
    prefix = "bearer "
    given = authorization[len(prefix):] if authorization.lower().startswith(prefix) else ""
    if not given or not secrets.compare_digest(given, cfg.token):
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
    itself when the answer does not come. So it stays cheap: no disk scan, no
    network call, nothing that can hang.
    """
    usage = shutil.disk_usage(cfg.storage_path)
    return {
        "version": VERSION,
        "ok": True,
        "can": {
            "download": download.have("yt-dlp"),
            "merge": download.have("ffmpeg"),
            "image": bool(cfg.image_api),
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
