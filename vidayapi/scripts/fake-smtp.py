#!/usr/bin/env python3
"""Минимальный SMTP-приёмник для локальной проверки 2FA без реальной почты.

Слушает 127.0.0.1:1025, не требует AUTH/TLS, складывает каждое письмо
в отдельный .eml-файл в /tmp/opencode/maildrop.

Запуск:  python3 vidayapi/scripts/fake-smtp.py
Останов: Ctrl+C
"""
import asyncio
import os
import time

DROP_DIR = "/tmp/opencode/maildrop"


async def handle(reader: asyncio.StreamReader, writer: asyncio.StreamWriter) -> None:
    writer.write(b"220 localhost ESMTP fake-smtp\r\n")
    await writer.drain()
    in_data = False
    data = bytearray()
    while True:
        try:
            line = await reader.readline()
        except (ConnectionResetError, BrokenPipeError):
            break
        if not line:
            break
        if in_data:
            if line == b".\r\n":
                os.makedirs(DROP_DIR, exist_ok=True)
                path = os.path.join(DROP_DIR, f"mail-{int(time.time() * 1000)}.eml")
                with open(path, "wb") as fh:
                    fh.write(bytes(data))
                data.clear()
                in_data = False
                writer.write(b"250 2.0.0 queued\r\n")
                await writer.drain()
                continue
            if line.startswith(b".."):
                line = line[1:]
            data.extend(line)
            continue

        cmd = line.decode("utf-8", errors="replace").strip().upper()
        if cmd.startswith(("EHLO", "HELO")):
            writer.write(b"250-localhost\r\n250-SIZE 10485760\r\n250-8BITMIME\r\n250 OK\r\n")
        elif cmd.startswith(("MAIL FROM", "RCPT TO")):
            writer.write(b"250 OK\r\n")
        elif cmd == "DATA":
            writer.write(b"354 End data with <CRLF>.<CRLF>\r\n")
            in_data = True
        elif cmd == "RSET":
            data.clear()
            in_data = False
            writer.write(b"250 OK\r\n")
        elif cmd == "NOOP":
            writer.write(b"250 OK\r\n")
        elif cmd == "QUIT":
            writer.write(b"221 Bye\r\n")
            await writer.drain()
            break
        else:
            writer.write(b"250 OK\r\n")
        await writer.drain()
    writer.close()
    try:
        await writer.wait_closed()
    except Exception:
        pass


async def main() -> None:
    server = await asyncio.start_server(handle, "127.0.0.1", 1025)
    print("fake SMTP listening on 127.0.0.1:1025", flush=True)
    async with server:
        await server.serve_forever()


if __name__ == "__main__":
    asyncio.run(main())
