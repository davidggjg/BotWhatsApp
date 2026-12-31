"""Holds a line open from Windows to the BotWhatsApp server.

Windows Firewall blocks connections coming in, so this makes them go out
instead: it dials the server, waits, and when the server says GO it connects
to the image studio on this machine and passes the traffic through.

Needs nothing but a stock Python. No administrator rights: an outbound
connection is allowed where an inbound one is not.

    python windows-agent.py <server-host> <token>
"""

from __future__ import annotations

import socket
import sys
import threading
import time

AGENT_PORT = 8778
STUDIO = ("127.0.0.1", 7860)

#: Spare lines kept waiting. One request can open more than one connection,
#: and an idle socket costs nothing.
POOL = 4

#: After a failure, wait this long before dialling again, so a server that is
#: down is not hammered.
RETRY_S = 5.0


def read_go(line: socket.socket) -> bool:
    """Reads the server's go-ahead and not one byte more.

    One byte at a time, because the request follows immediately on the same
    connection: a recv(16) swallows the start of it along with the signal, and
    those bytes are gone. That cost a request that hung until it timed out,
    with nothing in any log to say why.
    """
    signal = b""
    while not signal.endswith(b"\n"):
        byte = line.recv(1)
        if not byte:
            return False
        signal += byte
        if len(signal) > 8:
            return False
    return signal.strip() == b"GO"


def pump(source: socket.socket, target: socket.socket) -> None:
    try:
        while True:
            chunk = source.recv(65536)
            if not chunk:
                break
            target.sendall(chunk)
    except OSError:
        pass
    finally:
        for sock in (source, target):
            try:
                sock.shutdown(socket.SHUT_RDWR)
            except OSError:
                pass


def hold_one(host: str, token: str) -> None:
    """Keeps exactly one line open, forever, reconnecting when it is used."""
    while True:
        try:
            line = socket.create_connection((host, AGENT_PORT), timeout=20)
        except OSError:
            time.sleep(RETRY_S)
            continue
        try:
            line.sendall((token + "\n").encode("utf-8"))
            # No timeout while parked: this waits as long as it takes.
            line.settimeout(None)
            if not read_go(line):
                # The server closed it - wrong token, or it restarted.
                line.close()
                time.sleep(RETRY_S)
                continue

            studio = socket.create_connection(STUDIO, timeout=20)
            # The timeout above is for reaching the studio, not for waiting on
            # it. Left in place it applies to every read that follows, and the
            # studio takes far longer than twenty seconds to answer the first
            # request after it loads a model into the card - so the agent cut
            # it off mid-answer, every time, at the same twenty seconds, and
            # the server reported "server disconnected".
            #
            # A fake studio answering instantly never showed this. Only a real
            # one does.
            studio.settimeout(None)
        except OSError:
            line.close()
            time.sleep(RETRY_S)
            continue

        forward = threading.Thread(target=pump, args=(line, studio), daemon=True)
        forward.start()
        pump(studio, line)
        forward.join(timeout=5)
        line.close()
        studio.close()
        # Straight back to waiting: the next request should not have to wait
        # for a reconnection.


def main() -> int:
    if len(sys.argv) < 3:
        print(__doc__)
        return 2
    host, token = sys.argv[1], sys.argv[2]
    print(f"BotWhatsApp agent: holding {POOL} lines to {host}:{AGENT_PORT}")
    print("Keep this window open. Closing it stops image generation from the phone.")
    for _ in range(POOL):
        threading.Thread(target=hold_one, args=(host, token), daemon=True).start()
    try:
        while True:
            time.sleep(3600)
    except KeyboardInterrupt:
        return 0


if __name__ == "__main__":
    raise SystemExit(main())
