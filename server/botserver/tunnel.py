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
import contextlib
import secrets
import socket
from typing import Callable

from .config import Config

#: How many spare connections the agent is asked to keep waiting. One is
#: enough for a single request, but a browserless client still opens more than
#: one at a time, and an idle socket costs nothing.
POOL = 4

#: How long a local client waits for a free agent connection before giving up.
WAIT_S = 10.0


class Line:
    """One connection the agent opened, waiting to be used.

    A parked connection whose far end vanished without closing looks open
    from here: nothing has been sent, so nothing has failed. Handing one of
    those to a request produces "server disconnected" against a studio that
    is simply not there any more.

    So each parked line is watched while it waits. The agent sends nothing
    until asked, which makes anything arriving - end of stream, an error,
    even stray bytes - a sign that the line is no longer good for anything.
    """

    def __init__(self, reader: asyncio.StreamReader, writer: asyncio.StreamWriter) -> None:
        self.reader = reader
        self.writer = writer
        self.dead = False
        self._watch: asyncio.Task | None = asyncio.create_task(self._wait_for_trouble())

    async def _wait_for_trouble(self) -> None:
        try:
            await self.reader.read(1)
        except asyncio.CancelledError:
            raise
        except OSError:
            pass
        self.dead = True

    async def claim(self) -> bool:
        """Stops watching and says whether the line is still worth using."""
        if self._watch is not None:
            self._watch.cancel()
            with contextlib.suppress(asyncio.CancelledError):
                await self._watch
            self._watch = None
        return not (self.dead or self.writer.is_closing() or self.reader.at_eof())

    def drop(self) -> None:
        if not self.writer.is_closing():
            self.writer.close()


class Tunnel:
    """Pairs a local connection with one the Windows agent opened."""

    def __init__(self, cfg: Config, token: Callable[[], str]) -> None:
        self._cfg = cfg
        self._token = token
        self._idle: asyncio.Queue[Line] = asyncio.Queue()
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
        # Ask the kernel to notice a peer that stops answering. The watcher
        # above only learns of a clean disappearance; this catches a machine
        # that was switched off or lost its network mid-connection.
        sock = writer.get_extra_info("socket")
        if sock is not None:
            with contextlib.suppress(OSError):
                sock.setsockopt(socket.SOL_SOCKET, socket.SO_KEEPALIVE, 1)
        await self._idle.put(Line(reader, writer))

    async def _take(self) -> Line | None:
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
                line = await asyncio.wait_for(self._idle.get(), timeout=remaining)
            except (TimeoutError, asyncio.TimeoutError):
                return None
            if not await line.claim():
                # A ghost: drop it and look at the next one. The agent opens
                # a replacement as soon as it notices, so clearing these out
                # is how the tunnel heals itself after the far end restarts.
                line.drop()
                continue
            return line

    async def _serve_local(
        self, reader: asyncio.StreamReader, writer: asyncio.StreamWriter,
    ) -> None:
        line = await self._take()
        if line is None:
            writer.close()
            return
        agent_reader, agent_writer = line.reader, line.writer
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
