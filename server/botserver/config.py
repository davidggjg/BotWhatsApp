"""Where everything lives and who is allowed in.

Read once at start-up from a small JSON file next to the code, so there is one
place to look when something is pointing at the wrong disk.
"""

from __future__ import annotations

import json
import os
import secrets
import shutil
from dataclasses import dataclass, field
from pathlib import Path

HERE = Path(__file__).resolve().parent.parent
CONFIG_PATH = Path(os.environ.get("BOTSERVER_CONFIG", HERE / "config.json"))


@dataclass
class Config:
    """The server's settings.

    `token` is the only thing standing between the tailnet and this machine's
    disk, so it is generated rather than chosen, and never logged.
    """

    token: str = ""
    host: str = "0.0.0.0"
    port: int = 8777

    #: Where finished work is kept. Should be on the big disk, not the system
    #: one.
    storage: str = ""

    #: Scratch space for a job in progress. Same disk as `storage`, so a
    #: finished file is moved rather than copied across disks.
    work: str = ""

    #: How long a finished job's file stays before it is swept away.
    keep_hours: int = 48

    #: The image studio's address. Empty means "work it out": the studio runs
    #: on the Windows side of this machine, whose address from inside WSL
    #: changes every time WSL restarts, so it is resolved per call rather than
    #: written down once and silently wrong after a reboot.
    image_api: str = ""
    image_port: int = 7860

    #: A way in for a studio behind a firewall that refuses inbound
    #: connections: an agent on that machine dials out to this port and holds
    #: the line open. Off unless the agent actually connects.
    tunnel_agent_port: int = 8778
    tunnel_local_port: int = 7861

    #: Hard ceiling on a single download, in megabytes. Stops one bad link
    #: from filling the disk.
    max_download_mb: int = 4096

    extra: dict = field(default_factory=dict)

    @property
    def storage_path(self) -> Path:
        return Path(self.storage)

    @property
    def work_path(self) -> Path:
        return Path(self.work)

    def save(self) -> None:
        payload = {
            k: v for k, v in self.__dict__.items() if k != "extra"
        }
        payload.update(self.extra)
        CONFIG_PATH.write_text(json.dumps(payload, indent=2), encoding="utf-8")
        # The token is in here, so nobody else on the machine gets to read it.
        CONFIG_PATH.chmod(0o600)


def _default_storage() -> str:
    """The roomiest sensible place, preferring a real disk over the system one.

    On this kind of setup the Windows C: drive is usually the full one and the
    Linux disk or D: has the space, so the choice is made by looking rather
    than by assuming.
    """
    candidates = [
        Path.home() / "botserver",
        Path("/mnt/d/botserver"),
        Path("/srv/botserver"),
    ]
    best, best_free = candidates[0], -1
    for path in candidates:
        anchor = path
        while not anchor.exists() and anchor != anchor.parent:
            anchor = anchor.parent
        if not anchor.exists():
            continue
        free = shutil.disk_usage(anchor).free
        if free > best_free:
            best, best_free = path, free
    return str(best)


def load() -> Config:
    """Reads the config, creating one with a fresh token on first run."""
    if CONFIG_PATH.is_file():
        raw = json.loads(CONFIG_PATH.read_text(encoding="utf-8"))
        known = {f for f in Config.__dataclass_fields__ if f != "extra"}
        cfg = Config(**{k: v for k, v in raw.items() if k in known})
        cfg.extra = {k: v for k, v in raw.items() if k not in known}
    else:
        cfg = Config()

    if not cfg.token:
        # 32 bytes of real randomness. Not a password anyone has to remember:
        # it is pasted into the phone once and never typed again.
        cfg.token = secrets.token_urlsafe(32)
    if not cfg.storage:
        cfg.storage = _default_storage()
    if not cfg.work:
        cfg.work = str(Path(cfg.storage) / "work")

    Path(cfg.storage).mkdir(parents=True, exist_ok=True)
    Path(cfg.work).mkdir(parents=True, exist_ok=True)
    cfg.save()
    return cfg
