"""下载本地 Embedding 模型（Xenova/bge-small-zh-v1.5 ONNX，512 维）到 ``ai-service/models/bge-small-zh-v1.5/``。

用途：AI-MTC-01 / AI-MTC-03 本地向量召回（M8，PRD D19 更新）依赖本地 ONNX 模型，不调用外部 embedding API。

用法（在 ``ai-service/`` 目录下）::

    .venv/Scripts/python scripts/download_embedding_model.py
    .venv/Scripts/python scripts/download_embedding_model.py --force
    HF_ENDPOINT=https://hf-mirror.com .venv/Scripts/python scripts/download_embedding_model.py

行为：
- 下载源：``{HF_ENDPOINT}/Xenova/bge-small-zh-v1.5/resolve/main/...``（HF_ENDPOINT 默认 ``https://hf-mirror.com``）；
- 目标目录：``settings.embedding_model_path``（默认 ``ai-service/models/bge-small-zh-v1.5``，可用 --dest 覆盖）；
- 文件：``onnx/model.onnx``（约 95MB）→ ``model.onnx``；``tokenizer.json``、``tokenizer_config.json``、
  ``special_tokens_map.json``、``vocab.txt``、``config.json``（tokenizer 配置与模型元信息）；
- 已存在且非空的文件跳过（``--force`` 强制重新下载）；
- 支持断点续传（``.part`` 临时文件 + HTTP Range）、失败自动重试（指数退避）、打印下载进度；
  HTTP 416 时先校验本地 ``.part`` 大小是否等于远端文件总大小，仅一致时判定完成，否则删除后从头下载；
- 全部完成后校验关键文件存在，输出模型目录与关键文件大小。
"""

from __future__ import annotations

import argparse
import os
import re
import sys
import time
from pathlib import Path

# 允许直接 `python scripts/download_embedding_model.py` 运行时导入 app.core.config
_AI_SERVICE_DIR = Path(__file__).resolve().parents[1]
if str(_AI_SERVICE_DIR) not in sys.path:
    sys.path.insert(0, str(_AI_SERVICE_DIR))

import httpx  # noqa: E402

DEFAULT_HF_ENDPOINT = "https://hf-mirror.com"
REPO_ID = "Xenova/bge-small-zh-v1.5"
DEFAULT_REVISION = "main"

# (仓库内远端路径, 本地目标文件名, 是否必需)
MODEL_FILES: tuple[tuple[str, str, bool], ...] = (
    ("onnx/model.onnx", "model.onnx", True),
    ("tokenizer.json", "tokenizer.json", True),
    ("tokenizer_config.json", "tokenizer_config.json", True),
    ("special_tokens_map.json", "special_tokens_map.json", False),
    ("vocab.txt", "vocab.txt", False),
    ("config.json", "config.json", False),
)

CHUNK_SIZE = 1024 * 256
MAX_RETRIES = 5
CONNECT_TIMEOUT_SECONDS = 15.0
READ_TIMEOUT_SECONDS = 120.0
PROGRESS_EVERY_SECONDS = 1.0


def _default_dest() -> Path:
    """默认模型目录：优先 settings.embedding_model_path，导入失败回退到 ai-service/models/bge-small-zh-v1.5。"""
    try:
        from app.core.config import get_settings

        return get_settings().embedding_model_path
    except Exception:  # pragma: no cover - 配置导入失败时回退纯路径计算
        return _AI_SERVICE_DIR / "models" / "bge-small-zh-v1.5"


def _build_url(endpoint: str, remote_path: str, revision: str) -> str:
    base = endpoint.strip().rstrip("/")
    return f"{base}/{REPO_ID}/resolve/{revision}/{remote_path}"


def _format_size(num_bytes: float) -> str:
    if num_bytes >= 1024 * 1024:
        return f"{num_bytes / (1024 * 1024):.1f}MB"
    if num_bytes >= 1024:
        return f"{num_bytes / 1024:.1f}KB"
    return f"{int(num_bytes)}B"


def _format_seconds(seconds: float) -> str:
    seconds = max(0, int(seconds))
    minutes, sec = divmod(seconds, 60)
    if minutes:
        return f"{minutes}m{sec:02d}s"
    return f"{sec}s"


def _parse_content_range_total(value: str | None) -> int | None:
    """解析 ``Content-Range`` 中的总大小（``bytes 0-0/<total>`` 或 ``bytes */<total>``）。"""
    if not value:
        return None
    match = re.search(r"bytes\s+(?:\d+-\d+|\*)/(\d+)", value.strip())
    if not match:
        return None
    try:
        total = int(match.group(1))
    except ValueError:
        return None
    return total if total > 0 else None


def _remote_total_size(client: httpx.Client, url: str) -> int | None:
    """查询远端文件总大小：优先 ``Range: bytes=0-0`` 的 ``Content-Range``，回退 HEAD 的 ``Content-Length``。

    无法确认时返回 ``None``（调用方不得在无法确认大小时判定本地 ``.part`` 完整）。
    """
    try:
        with client.stream("GET", url, headers={"Range": "bytes=0-0"}, follow_redirects=True) as response:
            if response.status_code in (200, 206):
                total = _parse_content_range_total(response.headers.get("content-range"))
                if total is not None:
                    return total
                # 服务端忽略 Range 返回 200 时，Content-Length 即完整文件大小（不读取响应体）
                if response.status_code == 200:
                    content_length = response.headers.get("content-length")
                    if content_length and content_length.isdigit():
                        return int(content_length) or None
            elif response.status_code == 416:
                total = _parse_content_range_total(response.headers.get("content-range"))
                if total is not None:
                    return total
    except Exception:  # noqa: BLE001 - 探测失败时回退 HEAD
        pass
    try:
        response = client.head(url, follow_redirects=True)
        if response.status_code in (200, 206):
            content_length = response.headers.get("content-length")
            if content_length and content_length.isdigit():
                return int(content_length) or None
    except Exception:  # noqa: BLE001 - 无法确认远端大小
        pass
    return None


def _download_once(
    client: httpx.Client,
    *,
    url: str,
    target: Path,
    label: str,
) -> None:
    """单次尝试下载（流式写入 target.part，支持 Range 断点续传；416 时校验远端大小后再判定完成）。

    最多两轮：若带 Range 请求收到 416 且本地 ``.part`` 与远端总大小不一致（或无法确认），
    删除 ``.part`` 后第二轮从头下载；第二轮仍 416 则抛错交由外层有限重试，避免死循环。
    """
    part = target.with_name(target.name + ".part")

    for _ in range(2):
        existing = part.stat().st_size if part.exists() else 0
        headers: dict[str, str] = {}
        if existing > 0:
            headers["Range"] = f"bytes={existing}-"

        with client.stream("GET", url, headers=headers, follow_redirects=True) as response:
            if response.status_code == 416:
                remote_total = _remote_total_size(client, url)
                if existing > 0 and remote_total is not None and existing == remote_total:
                    part.replace(target)
                    print(f"[{label}] 本地临时文件已完整（{_format_size(existing)}），跳过下载")
                    return
                if part.exists():
                    part.unlink()
                if remote_total is not None:
                    print(
                        f"[{label}] HTTP 416：本地临时文件大小（{_format_size(existing)}）"
                        f"与远端（{_format_size(remote_total)}）不一致，已删除并从头重新下载",
                        flush=True,
                    )
                    continue
                raise RuntimeError("HTTP 416 且无法确认远端文件大小，已删除本地临时文件并交由重试")
            response.raise_for_status()
            resume = response.status_code == 206 and existing > 0
            if not resume:
                existing = 0
            content_length = response.headers.get("content-length")
            total = existing + int(content_length) if content_length and content_length.isdigit() else None

            mode = "ab" if resume else "wb"
            downloaded = existing
            started = time.perf_counter()
            last_report = started
            with part.open(mode) as fh:
                if resume:
                    print(f"[{label}] 断点续传：从 {_format_size(existing)} 继续")
                for chunk in response.iter_bytes(CHUNK_SIZE):
                    if not chunk:
                        continue
                    fh.write(chunk)
                    downloaded += len(chunk)
                    now = time.perf_counter()
                    if now - last_report >= PROGRESS_EVERY_SECONDS:
                        elapsed = max(now - started, 1e-6)
                        speed = (downloaded - existing) / elapsed
                        if total:
                            pct = downloaded / total * 100
                            eta = (total - downloaded) / speed if speed > 0 else 0
                            print(
                                f"[{label}] {pct:5.1f}% {_format_size(downloaded)}/{_format_size(total)} "
                                f"{_format_size(speed)}/s ETA {_format_seconds(eta)}",
                                flush=True,
                            )
                        else:
                            print(
                                f"[{label}] {_format_size(downloaded)} {_format_size(speed)}/s",
                                flush=True,
                            )
                        last_report = now

        size = part.stat().st_size
        if total is not None and size < total:
            raise RuntimeError(f"下载不完整：{size}/{total} 字节")
        if size <= 0:
            raise RuntimeError("下载结果为空文件")
        part.replace(target)
        elapsed = max(time.perf_counter() - started, 1e-6)
        speed = (size - existing) / elapsed if size > existing else 0
        print(f"[{label}] 完成 {_format_size(size)}（{_format_size(speed)}/s）→ {target}", flush=True)
        return

    raise RuntimeError("HTTP 416：删除本地临时文件后重新下载仍失败")


def download_file(
    client: httpx.Client,
    *,
    url: str,
    target: Path,
    label: str,
    force: bool = False,
) -> bool:
    """下载单个文件（已存在跳过；失败重试 MAX_RETRIES 次）。返回是否实际下载。"""
    if target.exists() and target.stat().st_size > 0 and not force:
        print(f"[{label}] 已存在，跳过（{_format_size(target.stat().st_size)}）")
        return False

    target.parent.mkdir(parents=True, exist_ok=True)
    part = target.with_name(target.name + ".part")
    if force and part.exists():
        part.unlink()
    if force and target.exists():
        target.unlink()

    last_error: Exception | None = None
    for attempt in range(1, MAX_RETRIES + 1):
        try:
            _download_once(client, url=url, target=target, label=label)
            return True
        except Exception as exc:  # noqa: BLE001 - 网络错误统一重试
            last_error = exc
            wait = min(2 ** attempt, 30)
            print(
                f"[{label}] 第 {attempt}/{MAX_RETRIES} 次失败：{type(exc).__name__}: {exc}；{wait}s 后重试",
                flush=True,
            )
            if attempt < MAX_RETRIES:
                time.sleep(wait)
    raise RuntimeError(f"[{label}] 下载失败（已重试 {MAX_RETRIES} 次）：{last_error}")


def download_model(
    *,
    dest: Path,
    endpoint: str = DEFAULT_HF_ENDPOINT,
    revision: str = DEFAULT_REVISION,
    force: bool = False,
) -> Path:
    """下载全部模型文件到 dest 目录，返回 dest。"""
    dest = dest.resolve()
    dest.mkdir(parents=True, exist_ok=True)
    print(f"模型仓库：{REPO_ID}（revision={revision}）")
    print(f"下载源：{endpoint}")
    print(f"目标目录：{dest}")

    timeout = httpx.Timeout(READ_TIMEOUT_SECONDS, connect=CONNECT_TIMEOUT_SECONDS)
    with httpx.Client(timeout=timeout, http2=False, headers={"User-Agent": "zpy-download-embedding-model/1.0"}) as client:
        for remote_path, filename, required in MODEL_FILES:
            url = _build_url(endpoint, remote_path, revision)
            target = dest / filename
            try:
                download_file(client, url=url, target=target, label=filename, force=force)
            except Exception as exc:  # noqa: BLE001
                if required:
                    raise
                print(f"[{filename}] 可选文件下载失败，忽略：{exc}")

    missing = [filename for _, filename, required in MODEL_FILES if required and not (dest / filename).exists()]
    if missing:
        raise RuntimeError(f"关键文件缺失：{missing}")

    print("\n下载完成，模型目录内容：")
    for path in sorted(dest.iterdir()):
        if path.is_file():
            print(f"  - {path.name}: {_format_size(path.stat().st_size)}")
    return dest


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="下载 Xenova/bge-small-zh-v1.5 ONNX 模型（本地 embedding，512 维）")
    parser.add_argument(
        "--dest",
        default=None,
        help="目标目录（默认 settings.embedding_model_path → ai-service/models/bge-small-zh-v1.5）",
    )
    parser.add_argument(
        "--endpoint",
        default=os.environ.get("HF_ENDPOINT", DEFAULT_HF_ENDPOINT),
        help="模型源地址（默认取 HF_ENDPOINT 环境变量，缺省 https://hf-mirror.com）",
    )
    parser.add_argument("--revision", default=DEFAULT_REVISION, help="仓库 revision（默认 main）")
    parser.add_argument("--force", action="store_true", help="忽略已存在文件，强制重新下载")
    args = parser.parse_args(argv)

    dest = Path(args.dest).expanduser() if args.dest else _default_dest()
    try:
        download_model(dest=dest, endpoint=args.endpoint, revision=args.revision, force=args.force)
    except Exception as exc:  # noqa: BLE001
        print(f"\n下载失败：{exc}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
