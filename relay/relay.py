#!/usr/bin/env python3
"""Stateless, zero-knowledge blind WebSocket relay for Soul of Muse.

Design guarantees:
- Forwards opaque binary/text frames strictly between one `phone` peer and one
  `agent` peer sharing the same ephemeral `mailbox_id`.
- Never stores messages on disk, never inspects frame payloads, and never logs
  message bytes or pairing secrets.
- Uses ONLY the Python 3 standard library (no third-party packages).
- Terminates TLS directly when `--cert` and `--key` are provided, or sits
  behind a maintainer TLS terminator (e.g., Cloud Run / Caddy / Fly.io).

Run:
    python3 relay/relay.py --host 127.0.0.1 --port 8787
    python3 relay/relay.py --host 0.0.0.0 --port 8443 --cert fullchain.pem --key privkey.pem
"""

from __future__ import annotations

import argparse
import asyncio
import base64
import hashlib
import json
import re
import ssl
import struct
from dataclasses import dataclass, field
from typing import Dict, Optional, Tuple

WS_GUID = "258EAFA5-E914-47DA-95AA-C5AB0D11DA85"
PATH_RE = re.compile(r"^/v1/ws/([A-Za-z0-9_-]{8,128})/(phone|agent)$")
MAX_FRAME_BYTES = 1 * 1024 * 1024  # 1 MiB hard cap
MAX_MAILBOXES = 10_000


@dataclass
class Peer:
    role: str
    writer: asyncio.StreamWriter
    closed: bool = False

    async def send_frame(self, opcode: int, payload: bytes) -> None:
        if self.closed:
            return
        frame = encode_server_frame(opcode, payload)
        try:
            self.writer.write(frame)
            await self.writer.drain()
        except (ConnectionError, OSError):
            self.closed = True

    async def close(self, code: int = 1000) -> None:
        if self.closed:
            return
        self.closed = True
        try:
            payload = struct.pack("!H", code)
            self.writer.write(encode_server_frame(0x8, payload))
            await self.writer.drain()
        except (ConnectionError, OSError):
            pass
        try:
            self.writer.close()
            await self.writer.wait_closed()
        except (ConnectionError, OSError):
            pass


@dataclass
class Mailbox:
    peers: Dict[str, Peer] = field(default_factory=dict)


def encode_server_frame(opcode: int, payload: bytes) -> bytes:
    header = bytearray()
    header.append(0x80 | (opcode & 0x0F))
    length = len(payload)
    if length < 126:
        header.append(length)
    elif length <= 0xFFFF:
        header.append(126)
        header.extend(struct.pack("!H", length))
    else:
        header.append(127)
        header.extend(struct.pack("!Q", length))
    return bytes(header) + payload


async def read_client_frame(
    reader: asyncio.StreamReader,
    max_bytes: int = MAX_FRAME_BYTES,
) -> Optional[Tuple[int, bytes]]:
    try:
        first2 = await reader.readexactly(2)
    except (asyncio.IncompleteReadError, ConnectionError, OSError):
        return None

    b1, b2 = first2[0], first2[1]
    fin = (b1 & 0x80) != 0
    opcode = b1 & 0x0F
    masked = (b2 & 0x80) != 0
    length = b2 & 0x7F

    # Clients MUST mask frames per RFC 6455; single-frame messages only.
    if not masked or not fin:
        return (0x8, struct.pack("!H", 1002))

    if length == 126:
        try:
            length = struct.unpack("!H", await reader.readexactly(2))[0]
        except asyncio.IncompleteReadError:
            return None
    elif length == 127:
        try:
            length = struct.unpack("!Q", await reader.readexactly(8))[0]
        except asyncio.IncompleteReadError:
            return None

    if length > max_bytes:
        return (0x8, struct.pack("!H", 1009))

    try:
        mask = await reader.readexactly(4)
        masked_payload = await reader.readexactly(length)
    except asyncio.IncompleteReadError:
        return None

    if length == 0:
        return (opcode, b"")

    payload = bytes(b ^ mask[i & 3] for i, b in enumerate(masked_payload))
    return (opcode, payload)


class BlindRelayServer:
    def __init__(self, max_frame_bytes: int = MAX_FRAME_BYTES, capture_observer=None):
        self.mailboxes: Dict[str, Mailbox] = {}
        self.max_frame_bytes = max_frame_bytes
        # Optional hook strictly for unit tests proving ciphertext-only forwarding.
        self._capture_observer = capture_observer

    async def handle_client(
        self,
        reader: asyncio.StreamReader,
        writer: asyncio.StreamWriter,
    ) -> None:
        try:
            raw_headers = await asyncio.wait_for(reader.readuntil(b"\r\n\r\n"), timeout=10.0)
        except Exception:
            writer.close()
            return

        lines = raw_headers.decode("latin-1", errors="ignore").split("\r\n")
        if not lines:
            writer.close()
            return

        parts = lines[0].split(" ")
        if len(parts) < 2 or parts[0] != "GET":
            await self._send_http(writer, "400 Bad Request", b"bad request")
            return

        path = parts[1].split("?", 1)[0]
        if path == "/health":
            body = json.dumps(
                {"status": "ok", "role": "blind-relay", "stores_plaintext": False}
            ).encode("utf-8")
            await self._send_http(writer, "200 OK", body, "application/json")
            return

        match = PATH_RE.match(path)
        if not match:
            await self._send_http(writer, "404 Not Found", b"not found")
            return

        mailbox_id, role = match.group(1), match.group(2)
        headers: Dict[str, str] = {}
        for line in lines[1:]:
            if ":" in line:
                k, v = line.split(":", 1)
                headers[k.strip().lower()] = v.strip()

        ws_key = headers.get("sec-websocket-key")
        if headers.get("upgrade", "").lower() != "websocket" or not ws_key:
            await self._send_http(writer, "426 Upgrade Required", b"websocket required")
            return

        if mailbox_id not in self.mailboxes and len(self.mailboxes) >= MAX_MAILBOXES:
            await self._send_http(writer, "503 Service Unavailable", b"relay full")
            return

        accept = base64.b64encode(
            hashlib.sha1((ws_key + WS_GUID).encode("ascii")).digest()
        ).decode("ascii")
        response = (
            "HTTP/1.1 101 Switching Protocols\r\n"
            "Upgrade: websocket\r\n"
            "Connection: Upgrade\r\n"
            f"Sec-WebSocket-Accept: {accept}\r\n"
            "\r\n"
        )
        writer.write(response.encode("ascii"))
        await writer.drain()

        peer = Peer(role=role, writer=writer)
        mailbox = self.mailboxes.setdefault(mailbox_id, Mailbox())
        previous = mailbox.peers.get(role)
        mailbox.peers[role] = peer
        if previous is not None:
            await previous.close(1000)

        other_role = "agent" if role == "phone" else "phone"
        try:
            while not peer.closed:
                frame = await read_client_frame(reader, self.max_frame_bytes)
                if frame is None:
                    break
                opcode, payload = frame
                if opcode == 0x8:  # Close
                    break
                if opcode == 0x9:  # Ping
                    await peer.send_frame(0xA, payload)
                    continue
                if opcode == 0xA:  # Pong
                    continue
                if opcode not in (0x1, 0x2):
                    continue

                if self._capture_observer is not None:
                    self._capture_observer(mailbox_id, role, opcode, payload)

                other = mailbox.peers.get(other_role)
                if other is not None and not other.closed:
                    await other.send_frame(opcode, payload)
        finally:
            await peer.close(1000)
            current = self.mailboxes.get(mailbox_id)
            if current is not None and current.peers.get(role) is peer:
                current.peers.pop(role, None)
                if not current.peers:
                    self.mailboxes.pop(mailbox_id, None)

    @staticmethod
    async def _send_http(
        writer: asyncio.StreamWriter,
        status: str,
        body: bytes,
        content_type: str = "text/plain",
    ) -> None:
        resp = (
            f"HTTP/1.1 {status}\r\n"
            f"Content-Type: {content_type}\r\n"
            f"Content-Length: {len(body)}\r\n"
            "Connection: close\r\n"
            "\r\n"
        ).encode("ascii") + body
        try:
            writer.write(resp)
            await writer.drain()
            writer.close()
            await writer.wait_closed()
        except (ConnectionError, OSError):
            pass


async def serve(host: str, port: int, cert: Optional[str], key: Optional[str]) -> None:
    ssl_ctx = None
    if cert and key:
        ssl_ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        ssl_ctx.minimum_version = ssl.TLSVersion.TLSv1_2
        ssl_ctx.load_cert_chain(certfile=cert, keyfile=key)

    relay = BlindRelayServer()
    server = await asyncio.start_server(relay.handle_client, host=host, port=port, ssl=ssl_ctx)
    addrs = ", ".join(str(sock.getsockname()) for sock in (server.sockets or []))
    scheme = "wss" if ssl_ctx else "ws (put behind TLS proxy in production)"
    print(f"Soul of Muse blind relay listening on {scheme}://{addrs}", flush=True)
    async with server:
        await server.serve_forever()


def main() -> None:
    parser = argparse.ArgumentParser(description="Soul of Muse zero-knowledge blind relay")
    parser.add_argument("--host", default="127.0.0.1")
    parser.add_argument("--port", type=int, default=8787)
    parser.add_argument("--cert", default=None)
    parser.add_argument("--key", default=None)
    args = parser.parse_args()
    asyncio.run(serve(args.host, args.port, args.cert, args.key))


if __name__ == "__main__":
    main()
