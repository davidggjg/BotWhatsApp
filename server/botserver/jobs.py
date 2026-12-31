"""A small queue, because the work takes minutes and HTTP requests should not.

A phone on a mobile network cannot hold a connection open while a video is
fetched and merged, so a request starts a job and returns at once; the phone
asks how it is going and collects the file when it is done.
"""

from __future__ import annotations

import asyncio
import shutil
import threading
import time
import uuid
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any, Callable, Optional


@dataclass
class Job:
    id: str
    kind: str
    state: str = "queued"  # queued | running | done | failed
    progress: str = ""
    error: str = ""
    result: Optional[str] = None  # path to the finished file
    meta: dict = field(default_factory=dict)
    created: float = field(default_factory=time.time)
    finished: float = 0.0

    def public(self) -> dict[str, Any]:
        """What the phone is told. Never the path: that is this machine's business."""
        out = {
            "id": self.id,
            "kind": self.kind,
            "state": self.state,
            "progress": self.progress,
            "error": self.error,
            "meta": self.meta,
        }
        if self.result:
            path = Path(self.result)
            out["file"] = {
                "name": path.name,
                "bytes": path.stat().st_size if path.is_file() else 0,
            }
        return out


class JobStore:
    """Runs one heavy job at a time and remembers how each one went.

    One at a time on purpose: this is a home machine that is also doing other
    things, and three simultaneous video merges would make all three slow and
    the machine unpleasant to use.
    """

    def __init__(self, keep_hours: int = 48) -> None:
        self._jobs: dict[str, Job] = {}
        self._lock = threading.Lock()
        self._queue: asyncio.Queue[tuple[Job, Callable[[Job], None]]] = asyncio.Queue()
        self._keep_hours = keep_hours
        self._worker: asyncio.Task | None = None

    def start(self) -> None:
        if self._worker is None or self._worker.done():
            self._worker = asyncio.create_task(self._run())

    def submit(self, kind: str, work: Callable[[Job], None], meta: dict | None = None) -> Job:
        job = Job(id=uuid.uuid4().hex[:16], kind=kind, meta=meta or {})
        with self._lock:
            self._jobs[job.id] = job
        self._queue.put_nowait((job, work))
        return job

    def get(self, job_id: str) -> Job | None:
        with self._lock:
            return self._jobs.get(job_id)

    def queued(self) -> int:
        return self._queue.qsize()

    async def _run(self) -> None:
        while True:
            job, work = await self._queue.get()
            job.state = "running"
            try:
                # Off the event loop: yt-dlp and ffmpeg block for minutes, and
                # the health check has to keep answering while they do.
                await asyncio.to_thread(work, job)
                if job.state == "running":
                    job.state = "done"
            except Exception as exc:  # noqa: BLE001 - the message is the product
                job.state = "failed"
                job.error = str(exc)
            finally:
                job.finished = time.time()
                self._queue.task_done()
                self.sweep()

    def sweep(self) -> None:
        """Drops old jobs and the files they produced.

        A download the phone already collected has no reason to sit on the
        disk, and one it never collected has no reason to sit there forever.
        """
        cutoff = time.time() - self._keep_hours * 3600
        with self._lock:
            stale = [j for j in self._jobs.values() if j.finished and j.finished < cutoff]
            for job in stale:
                self._jobs.pop(job.id, None)
        for job in stale:
            if not job.result:
                continue
            path = Path(job.result)
            parent = path.parent
            path.unlink(missing_ok=True)
            # Each job gets its own directory, so the directory goes too.
            if parent.is_dir() and parent.name == job.id:
                shutil.rmtree(parent, ignore_errors=True)
