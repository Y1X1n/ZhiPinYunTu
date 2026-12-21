# -*- coding: utf-8 -*-
"""智聘云图 M8 本地通道接收端（无计费模拟接收端，M8_CONTRACTS §13）。

仅使用 Python 标准库（asyncio + 手写最小 SMTP 协议 + http.server），不引入新依赖：

1. SMTP 服务 127.0.0.1:1025（asyncio）：
   - 连接 → 220 问候；EHLO → 250 多行（以 250 OK 结束）/ HELO → 250；
   - MAIL FROM → 250；RCPT TO → 250；DATA → 354，读取直到 <CRLF>.<CRLF> → 250；QUIT → 221；
   - 每封邮件追加 {"type":"EMAIL","to":...,"from":...,"raw":...,"receivedAt":...} 到 JSONL。
2. HTTP 服务 127.0.0.1:18081（http.server.ThreadingHTTPServer）：
   - POST /sms      → 记录 {"type":"SMS","body":<json 或原始字符串>,"auth":Authorization,"receivedAt":...}，返回 200 {"ok":true}；
   - POST /channel  → 记录 {"type":"CHANNEL","headers":{x-zpy-event,x-zpy-signature,x-zpy-delivery},
                             "body":<原始字符串>,"receivedAt":...}，返回 200 {"ok":true}；
   - GET  /messages?type=EMAIL|SMS|CHANNEL → JSONL 过滤后的数组；
   - GET  /health   → {"ok":true}。
3. JSONL 路径固定为 os.path.join(tempfile.gettempdir(), "zpy_m8_sink.jsonl")（即 %TEMP%/zpy_m8_sink.jsonl）。
   启动时默认清空（--fresh 显式指定；--no-fresh 可保留历史）；追加写 + flush，线程 / 协程安全（threading.Lock）。
4. 启动就绪后打印：SINK_READY smtp=1025 http=18081

运行：ai-service/.venv/Scripts/python.exe scripts/e2e/m8_channel_sink.py [--smtp-port 1025] [--http-port 18081] [--fresh]
"""
import argparse
import asyncio
import base64
import datetime
import json
import os
import re
import sys
import tempfile
import threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, urlparse

SINK_PATH = os.path.join(tempfile.gettempdir(), "zpy_m8_sink.jsonl")
HOST = "127.0.0.1"


def now_iso():
    """本地时区 ISO-8601（带毫秒）。"""
    return datetime.datetime.now().astimezone().isoformat(timespec="milliseconds")


class SinkStore(object):
    """JSONL 存储：追加写 + flush，线程安全（SMTP 协程与 HTTP 线程共用）。"""

    def __init__(self, path, clear_on_start=True):
        self.path = path
        self._lock = threading.Lock()
        if clear_on_start:
            self.clear()

    def clear(self):
        with self._lock:
            with open(self.path, "w", encoding="utf-8"):
                pass

    def append(self, record):
        line = json.dumps(record, ensure_ascii=False) + "\n"
        with self._lock:
            with open(self.path, "a", encoding="utf-8") as f:
                f.write(line)
                f.flush()

    def messages(self, kind=None):
        with self._lock:
            if not os.path.exists(self.path):
                return []
            out = []
            with open(self.path, "r", encoding="utf-8") as f:
                for line in f:
                    line = line.strip()
                    if not line:
                        continue
                    try:
                        item = json.loads(line)
                    except ValueError:
                        continue
                    if kind and item.get("type") != kind:
                        continue
                    out.append(item)
            return out


# ---------------------------------------------------------------------------
# SMTP（asyncio，最小实现）
# ---------------------------------------------------------------------------

def _addr(raw):
    """从 "MAIL FROM:<a@b>" 片段里取出地址（去尖括号）。"""
    m = re.search(r"<([^>]*)>", raw or "")
    return (m.group(1) if m else (raw or "").strip()).strip()


async def handle_smtp(reader, writer, store):
    mail_from = ""
    rcpts = []

    async def send(text):
        writer.write(text.encode("utf-8"))
        await writer.drain()

    try:
        await send("220 zpy-m8-sink ESMTP\r\n")
        while True:
            line = await reader.readline()
            if not line:
                break
            text = line.decode("utf-8", "replace").rstrip("\r\n")
            upper = text.upper()
            if upper.startswith("EHLO"):
                # 多行 250 响应，最后一行以 "250 " 结束
                await send("250-zpy-m8-sink\r\n250-SIZE 10485760\r\n250-8BITMIME\r\n250 OK\r\n")
            elif upper.startswith("HELO"):
                await send("250 zpy-m8-sink\r\n")
            elif upper.startswith("MAIL FROM"):
                mail_from = _addr(text[len("MAIL FROM"):])
                rcpts = []
                await send("250 OK\r\n")
            elif upper.startswith("RCPT TO"):
                rcpts.append(_addr(text[len("RCPT TO"):]))
                await send("250 OK\r\n")
            elif upper == "DATA":
                await send("354 End data with <CR><LF>.<CR><LF>\r\n")
                chunks = []
                while True:
                    dline = await reader.readline()
                    if not dline:
                        break
                    if dline in (b".\r\n", b".\n", b"."):
                        break
                    # 透明传输（dot-stuffing）：行首多余的一个点去掉
                    if dline.startswith(b".."):
                        dline = dline[1:]
                    chunks.append(dline)
                raw = b"".join(chunks).decode("utf-8", "replace")
                store.append({
                    "type": "EMAIL",
                    "to": ", ".join(rcpts),
                    "from": mail_from,
                    "raw": raw,
                    "receivedAt": now_iso(),
                })
                mail_from, rcpts = "", []
                await send("250 OK: queued\r\n")
            elif upper == "RSET":
                mail_from, rcpts = "", []
                await send("250 OK\r\n")
            elif upper == "NOOP":
                await send("250 OK\r\n")
            elif upper == "QUIT":
                await send("221 Bye\r\n")
                break
            elif upper.startswith("STARTTLS") or upper.startswith("AUTH "):
                await send("502 Command not implemented\r\n")
            else:
                # 未知命令宽容处理，避免第三方客户端因非关键命令中断
                await send("250 OK\r\n")
    except (ConnectionError, asyncio.IncompleteReadError, OSError):
        pass
    finally:
        try:
            writer.close()
            await writer.wait_closed()
        except Exception:
            pass


# ---------------------------------------------------------------------------
# HTTP（http.server，线程）
# ---------------------------------------------------------------------------

def make_handler(store):
    class Handler(BaseHTTPRequestHandler):
        server_version = "ZpyM8Sink/1.0"
        protocol_version = "HTTP/1.1"

        def log_message(self, fmt, *args):  # 静默访问日志
            return

        def _send_json(self, status, obj):
            body = json.dumps(obj, ensure_ascii=False).encode("utf-8")
            self.send_response(status)
            self.send_header("Content-Type", "application/json; charset=utf-8")
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            try:
                self.wfile.write(body)
            except (ConnectionError, OSError):
                pass

        def _read_body(self):
            """读取请求体：兼容 Content-Length 与 Transfer-Encoding: chunked。"""
            te = (self.headers.get("Transfer-Encoding") or "").lower()
            if "chunked" in te:
                chunks = []
                while True:
                    size_line = self.rfile.readline().strip()
                    if not size_line:
                        break
                    try:
                        size = int(size_line.split(b";")[0], 16)
                    except ValueError:
                        break
                    if size == 0:
                        self.rfile.readline()
                        break
                    chunks.append(self.rfile.read(size))
                    self.rfile.read(2)  # 尾部 CRLF
                return b"".join(chunks)
            try:
                length = int(self.headers.get("Content-Length") or 0)
            except ValueError:
                length = 0
            return self.rfile.read(length) if length > 0 else b""

        def do_GET(self):
            parsed = urlparse(self.path)
            if parsed.path == "/health":
                return self._send_json(200, {"ok": True})
            if parsed.path == "/messages":
                kind = (parse_qs(parsed.query).get("type") or [None])[0]
                if kind:
                    kind = kind.strip().upper()
                return self._send_json(200, store.messages(kind))
            return self._send_json(404, {"ok": False, "error": "not found"})

        def do_POST(self):
            parsed = urlparse(self.path)
            raw = self._read_body()
            if parsed.path == "/sms":
                text = raw.decode("utf-8", "replace")
                try:
                    body = json.loads(text) if text.strip() else None
                except ValueError:
                    body = text
                store.append({
                    "type": "SMS",
                    "body": body,
                    "auth": self.headers.get("Authorization"),
                    "receivedAt": now_iso(),
                })
                return self._send_json(200, {"ok": True})
            if parsed.path == "/channel":
                # 原始字符串必须原样保留（E2E 用它对 X-Zpy-Signature 做 HMAC-SHA256 校验）
                text = raw.decode("utf-8", "replace")
                headers = {
                    "x-zpy-event": self.headers.get("X-Zpy-Event"),
                    "x-zpy-signature": self.headers.get("X-Zpy-Signature"),
                    "x-zpy-delivery": self.headers.get("X-Zpy-Delivery"),
                }
                store.append({
                    "type": "CHANNEL",
                    "headers": headers,
                    "body": text,
                    "receivedAt": now_iso(),
                })
                return self._send_json(200, {"ok": True})
            return self._send_json(404, {"ok": False, "error": "not found"})

    return Handler


async def run(args):
    store = SinkStore(SINK_PATH, clear_on_start=args.fresh)
    try:
        httpd = ThreadingHTTPServer((HOST, args.http_port), make_handler(store))
    except OSError as ex:
        print("SINK_ERROR 无法监听 HTTP %s:%s: %s" % (HOST, args.http_port, ex), flush=True)
        raise
    httpd.daemon_threads = True
    t = threading.Thread(target=httpd.serve_forever, name="m8-sink-http", daemon=True)
    t.start()
    try:
        server = await asyncio.start_server(
            lambda r, w: handle_smtp(r, w, store), HOST, args.smtp_port, limit=4 * 1024 * 1024)
    except OSError as ex:
        httpd.shutdown()
        httpd.server_close()
        print("SINK_ERROR 无法监听 SMTP %s:%s: %s" % (HOST, args.smtp_port, ex), flush=True)
        raise
    print("SINK_READY smtp=%d http=%d" % (args.smtp_port, args.http_port), flush=True)
    print("SINK_FILE=%s" % SINK_PATH, flush=True)
    try:
        async with server:
            await server.serve_forever()
    finally:
        httpd.shutdown()
        httpd.server_close()


def main(argv=None):
    parser = argparse.ArgumentParser(
        description="智聘云图 M8 本地通道接收端（SMTP 1025 + HTTP 18081，仅标准库）")
    parser.add_argument("--smtp-port", type=int, default=1025, help="SMTP 监听端口（默认 1025）")
    parser.add_argument("--http-port", type=int, default=18081, help="HTTP 监听端口（默认 18081）")
    parser.add_argument("--fresh", dest="fresh", action="store_true", default=True,
                        help="启动时清空 JSONL（默认即清空）")
    parser.add_argument("--no-fresh", dest="fresh", action="store_false",
                        help="启动时保留已有 JSONL（不清空）")
    args = parser.parse_args(argv)
    try:
        asyncio.run(run(args))
    except KeyboardInterrupt:
        pass
    except OSError:
        sys.exit(1)


if __name__ == "__main__":
    main()
