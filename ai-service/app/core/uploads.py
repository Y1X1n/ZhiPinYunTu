"""上传文件限长读取：先按声明大小拦截，再分块读取并在超限时立即中止（防超大附件占满内存）。"""

from __future__ import annotations

from fastapi import UploadFile

# 分块读取大小（1 MiB）：内存峰值 ≈ 允许上限 + 1 个分块
UPLOAD_READ_CHUNK_BYTES = 1024 * 1024


class UploadTooLargeError(Exception):
    """上传内容超过允许上限；由各路由映射为各自的业务错误码 / 文案。"""

    def __init__(self, max_bytes: int) -> None:
        super().__init__(f"upload exceeds {max_bytes} bytes")
        self.max_bytes = max_bytes


async def read_upload_limited(file: UploadFile, max_bytes: int) -> bytes:
    """读取上传文件全部字节；声明大小已知超限则不读取，读取过程中累计超限立即中止。"""
    if file.size is not None and file.size > max_bytes:
        # multipart 解析阶段已知实际字节数：超限直接拒绝，不把内容读入内存
        raise UploadTooLargeError(max_bytes)
    chunks: list[bytes] = []
    total = 0
    while True:
        chunk = await file.read(UPLOAD_READ_CHUNK_BYTES)
        if not chunk:
            break
        total += len(chunk)
        if total > max_bytes:
            raise UploadTooLargeError(max_bytes)
        chunks.append(chunk)
    return b"".join(chunks)
