"""简历附件纯文本抽取（AI-PRS-01）：PDF（pypdf）与 DOCX（python-docx）。

仅做文本抽取，不做任何编造；空文件 / 旧版 .doc / 损坏 / 无有效文本（如扫描件）统一抛出
:class:`ResumeTextExtractionError`，由路由层映射为 HTTP 422 ``RESUME_PARSE_FAILED``。
"""

from __future__ import annotations

import io
import re
from pathlib import Path

from docx import Document
from pypdf import PdfReader

# 提取文本少于该长度视为无有效文本（扫描件 / 图片型 PDF / 空文档）
MIN_TEXT_CHARS = 20
# 附件大小上限 10MB（与 resume-service 上传限制一致，AI 侧二次兜底）
MAX_UPLOAD_BYTES = 10 * 1024 * 1024
# 提取文本上限，超出截断（LLM 侧会再按 MAX_RESUME_TEXT_CHARS 截断）
MAX_EXTRACTED_CHARS = 60000


class ResumeTextExtractionError(ValueError):
    """简历附件文本抽取失败（路由层映射为 HTTP 422 RESUME_PARSE_FAILED）。"""


def extract_resume_text(filename: str | None, data: bytes) -> str:
    """按扩展名抽取 PDF / DOCX 简历附件中的纯文本。

    支持 ``.pdf`` 与 ``.docx``；``.doc`` 旧格式不支持（返回明确错误，由调用方提示另存为 docx/PDF）。
    """
    if not data:
        raise ResumeTextExtractionError("简历附件为空文件，请重新上传")
    ext = Path(filename or "").suffix.lower()
    if ext == ".pdf":
        text = _extract_pdf(data)
    elif ext == ".docx":
        text = _extract_docx(data)
    elif ext == ".doc":
        raise ResumeTextExtractionError("暂不支持旧版 .doc 格式，请另存为 .docx 或 PDF 后重新上传")
    else:
        raise ResumeTextExtractionError("仅支持 PDF / DOCX 格式的简历附件")

    normalized = _normalize_text(text)
    if len(normalized) < MIN_TEXT_CHARS:
        raise ResumeTextExtractionError(
            "未能从附件中提取到有效文本（可能是扫描件或图片型 PDF），请上传可复制文本的简历文件"
        )
    return normalized[:MAX_EXTRACTED_CHARS]


def _extract_pdf(data: bytes) -> str:
    if not data.lstrip()[:5].startswith(b"%PDF"):
        raise ResumeTextExtractionError("文件内容不是有效的 PDF，请检查文件后重新上传")
    try:
        reader = PdfReader(io.BytesIO(data))
        if reader.is_encrypted:
            try:
                decrypted = reader.decrypt("")
            except Exception:  # noqa: BLE001 - 加密 PDF 解密失败统一按不可解析处理
                decrypted = 0
            if not decrypted:
                raise ResumeTextExtractionError("PDF 已加密，无法解析，请上传未加密的简历文件")
        pages = [(page.extract_text() or "") for page in reader.pages]
    except ResumeTextExtractionError:
        raise
    except Exception as exc:  # noqa: BLE001 - 损坏 PDF 统一转为解析失败
        raise ResumeTextExtractionError("PDF 解析失败，请确认文件未损坏后重新上传") from exc
    return "\n".join(pages)


def _extract_docx(data: bytes) -> str:
    if not data.startswith(b"PK"):
        raise ResumeTextExtractionError("文件内容不是有效的 DOCX，请检查文件后重新上传")
    try:
        document = Document(io.BytesIO(data))
    except Exception as exc:  # noqa: BLE001 - 损坏 DOCX 统一转为解析失败
        raise ResumeTextExtractionError("DOCX 解析失败，请确认文件未损坏后重新上传") from exc

    parts: list[str] = [p.text for p in document.paragraphs if p.text and p.text.strip()]
    # 中文简历模板常用表格排版：逐行拼接单元格（合并单元格会产生重复文本，去重连续相同值）
    for table in document.tables:
        for row in table.rows:
            cells: list[str] = []
            for cell in row.cells:
                text = cell.text.strip()
                if text and (not cells or cells[-1] != text):
                    cells.append(text)
            if cells:
                parts.append(" | ".join(cells))
    return "\n".join(parts)


def _normalize_text(text: str) -> str:
    text = text.replace("\r\n", "\n").replace("\r", "\n").replace("\u00a0", " ").replace("\ufeff", "")
    lines = [re.sub(r"[ \t]+", " ", line).strip() for line in text.split("\n")]
    cleaned = "\n".join(lines)
    cleaned = re.sub(r"\n{3,}", "\n\n", cleaned)
    return cleaned.strip()
