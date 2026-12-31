"""A way in for a machine that will not accept connections.

Windows Firewall blocks inbound connections to the image studio, and changing
that needs an administrator standing at the machine. Outbound connections are
not blocked, so the direction is reversed: a small agent on the Windows side
dials out to this server and holds the line open, and traffic for the studio
rides back down that same connection.

This is a workaround for a locked door, not an improvement on having the key.
It adds a process that has to keep running. When the firewall rule can be
added, it is the better answer.
"""

from __future__ import annotations

import asyncio
import secrets
from typing import Callable

from .config import Config

#: How many spare connections the agent is asked to keep waiting. One is
#: enough for a single request, but a browserless client still opens more than
#: one at a time, and an idle socket costs nothing.
POOL = 4

#: How long a local client waits for a free agent connection before giving up.
WAIT_S = 10.0


class Tunnel:
    """Pairs a local connection with one the Windows agent opened."""

    def __init__(self, cfg: Config, token: Callable[[], str]) -> None:
        self._cfg = cfg
        self._token = token
        self._idle: asyncio.Queue[tuple[asyncio.StreamReader, asyncio.StreamWriter]] = (
            asyncio.Queue()
        )
        self._agent_server: asyncio.AbstractServer | None = None
        self._local_server: asyncio.AbstractServer | None = None

    @property
    def connected(self) -> bool:
        """Whether the agent is holding at least one line open."""
        return self._idle.qsize() > 0

    @property
    def local_url(self) -> str:
        return f"http://127.0.0.1:{self._cfg.tunnel_local_port}"

    async def start(self) -> None:
        # The agent side has to be reachable from Windows, which arrives over
        # the WSL network, so it cannot be bound to loopback. It is guarded by
        # the same token as the rest of the server.
        self._agent_server = await asyncio.start_server(
            self._serve_agent, "0.0.0.0", self._cfg.tunnel_agent_port,
        )
        # The local side is only ever used by this process, so loopback only -
        # nothing outside this machine can reach the studio through it.
        self._local_server = await asyncio.start_server(
            self._serve_local, "127.0.0.1", self._cfg.tunnel_local_port,
        )

    async def stop(self) -> None:
        for server in (self._agent_server, self._local_server):
            if server is not None:
                server.close()

    async def _serve_agent(
        self, reader: asyncio.StreamReader, writer: asyncio.StreamWriter,
    ) -> None:
        """Takes a line the agent opened and parks it until something needs it."""
        try:
            line = await asyncio.wait_for(reader.readline(), timeout=10)
        except (TimeoutError, asyncio.TimeoutError):
            writer.close()
            return
        offered = line.decode("utf-8", "replace").strip()
        if not offered or not secrets.compare_digest(offered, self._token()):
            writer.close()
            return
        await self._idle.put((reader, writer))

    async def _take(self) -> tuple[asyncio.StreamReader, asyncio.StreamWriter] | None:
        """A line that is still alive, discarding ones the agent has dropped.

        A parked connection can die without anyone noticing - the machine
        sleeps, the agent is restarted - so each one is checked before use
        rather than discovered to be dead halfway through a request.
        """
        deadline = asyncio.get_running_loop().time() + WAIT_S
        while True:
            remaining = deadline - asyncio.get_running_loop().time()
            if remaining <= 0:
                return None
            try:
                reader, writer = await asyncio.wait_for(self._idle.get(), timeout=remaining)
            except (TimeoutError, asyncio.TimeoutError):
                return None
            if writer.is_closing() or reader.at_eof():
                continue
            return reader, writer

    async def _serve_local(
        self, reader: asyncio.StreamReader, writer: asyncio.StreamWriter,
    ) -> None:
        line = await self._take()
        if line is None:
            writer.close()
            return
        agent_reader, agent_writer = line
        try:
            agent_writer.write(b"GO\n")
            await agent_writer.drain()
        except OSError:
            writer.close()
            return
        await asyncio.gather(
            _pipe(reader, agent_writer),
            _pipe(agent_reader, writer),
            return_exceptions=True,
        )


async def _pipe(reader: asyncio.StreamReader, writer: asyncio.StreamWriter) -> None:
    try:
        while True:
            chunk = await reader.read(65536)
            if not chunk:
                break
            writer.write(chunk)
            await writer.drain()
    except (OSError, asyncio.IncompleteReadError):
        pass
    finally:
        if not writer.is_closing():
            try:
                writer.write_eof()
            except (OSError, RuntimeError):
                pass
            writer.close()
