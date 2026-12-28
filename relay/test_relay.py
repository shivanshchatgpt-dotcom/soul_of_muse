"""Unit & loopback integration tests for the stateless blind WebSocket relay."""

import asyncio
import base64
import os
import struct
import unittest

from relay import BlindRelayServer, encode_server_frame


def _masked_client_frame(opcode: int, payload: bytes) -> bytes:
    mask = os.urandom(4)
    header = bytearray([0x80 | (opcode & 0x0F)])
    n = len(payload)
    if n < 126:
        header.append(0x80 | n)
    elif n <= 0xFFFF:
        header.append(0x80 | 126)
        header.extend(struct.pack("!H", n))
    else:
        header.append(0x80 | 127)
        header.extend(struct.pack("!Q", n))
    masked = bytes(b ^ mask[i & 3] for i, b in enumerate(payload))
    return bytes(header) + mask + masked


async def _read_server_frame(reader: asyncio.StreamReader):
    b1, b2 = await reader.readexactly(2)
    opcode = b1 & 0x0F
    length = b2 & 0x7F
    if length == 126:
        length = struct.unpack("!H", await reader.readexactly(2))[0]
    elif length == 127:
        length = struct.unpack("!Q", await reader.readexactly(8))[0]
    payload = await reader.readexactly(length)
    return opcode, payload


async def _ws_connect(port: int, path: str):
    reader, writer = await asyncio.open_connection("127.0.0.1", port)
    key = base64.b64encode(os.urandom(16)).decode("ascii")
    req = (
        f"GET {path} HTTP/1.1\r\n"
        f"Host: 127.0.0.1:{port}\r\n"
        "Upgrade: websocket\r\n"
        "Connection: Upgrade\r\n"
        f"Sec-WebSocket-Key: {key}\r\n"
        "Sec-WebSocket-Version: 13\r\n"
        "\r\n"
    )
    writer.write(req.encode("ascii"))
    await writer.drain()
    resp = await reader.readuntil(b"\r\n\r\n")
    assert b"101 Switching Protocols" in resp, resp
    return reader, writer


class BlindRelayTest(unittest.IsolatedAsyncioTestCase):
    async def test_health_endpoint_reports_zero_plaintext(self):
        relay = BlindRelayServer()
        server = await asyncio.start_server(relay.handle_client, "127.0.0.1", 0)
        port = server.sockets[0].getsockname()[1]
        async with server:
            r, w = await asyncio.open_connection("127.0.0.1", port)
            w.write(b"GET /health HTTP/1.1\r\nHost: localhost\r\n\r\n")
            await w.drain()
            data = await r.read()
            w.close()
            await w.wait_closed()
            self.assertIn(b"200 OK", data)
            self.assertIn(b'"stores_plaintext": false', data)

    async def test_forwards_opaque_ciphertext_and_isolates_mailboxes(self):
        captured = []
        relay = BlindRelayServer(
            max_frame_bytes=4096,
            capture_observer=lambda m, role, op, payload: captured.append((m, role, payload)),
        )
        server = await asyncio.start_server(relay.handle_client, "127.0.0.1", 0)
        port = server.sockets[0].getsockname()[1]
        async with server:
            phone_r, phone_w = await _ws_connect(port, "/v1/ws/mailbox_alpha_1234/phone")
            agent_r, agent_w = await _ws_connect(port, "/v1/ws/mailbox_alpha_1234/agent")
            other_r, other_w = await _ws_connect(port, "/v1/ws/mailbox_beta_56789/agent")

            opaque_ciphertext = os.urandom(96)
            phone_w.write(_masked_client_frame(0x2, opaque_ciphertext))
            await phone_w.drain()

            op, received = await asyncio.wait_for(_read_server_frame(agent_r), timeout=3.0)
            self.assertEqual(op, 0x2)
            self.assertEqual(received, opaque_ciphertext)

            # Separate mailbox must NOT receive mailbox_alpha frames.
            with self.assertRaises(asyncio.TimeoutError):
                await asyncio.wait_for(_read_server_frame(other_r), timeout=0.15)

            # Captured bytes equal raw opaque ciphertext; nothing stored after disconnect.
            self.assertEqual(captured, [("mailbox_alpha_1234", "phone", opaque_ciphertext)])

            # Ping/Pong works.
            phone_w.write(_masked_client_frame(0x9, b"hb1"))
            await phone_w.drain()
            pong_op, pong_data = await asyncio.wait_for(_read_server_frame(phone_r), timeout=2.0)
            self.assertEqual(pong_op, 0xA)
            self.assertEqual(pong_data, b"hb1")

            for w in (phone_w, agent_w, other_w):
                w.close()
                await w.wait_closed()
            await asyncio.sleep(0.05)
            self.assertEqual(len(relay.mailboxes), 0)

    async def test_oversized_frame_is_rejected(self):
        relay = BlindRelayServer(max_frame_bytes=64)
        server = await asyncio.start_server(relay.handle_client, "127.0.0.1", 0)
        port = server.sockets[0].getsockname()[1]
        async with server:
            phone_r, phone_w = await _ws_connect(port, "/v1/ws/mailbox_limit_1234/phone")
            phone_w.write(_masked_client_frame(0x2, b"x" * 128))
            await phone_w.drain()
            op, _ = await asyncio.wait_for(_read_server_frame(phone_r), timeout=2.0)
            self.assertEqual(op, 0x8)
            phone_w.close()
            await phone_w.wait_closed()


if __name__ == "__main__":
    unittest.main()
