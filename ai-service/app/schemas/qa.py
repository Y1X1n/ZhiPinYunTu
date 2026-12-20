"""智能问答（AI-QA-01/02 求职助手）请求 / 响应模型与 LLM 结构化输出校验模型（M3_CONTRACTS §5）。

- 请求 ``{messages:[{role:"user"|"assistant", content}], context?: {page?, resume?, job?}}``：
  ``messages`` 非空（1-20 条）、单条 ``content`` 去空白后 1-2000 字、最后一条 ``role`` 必须为 ``user``、
  ``role`` 仅允许 ``user`` / ``assistant``，否则 422 ``VALIDATION_ERROR``（requirement=AI-QA-01）；
- 响应 ``{reply, suggestions?}``：``reply`` 非空；``suggestions`` 0-3 条、每条不超过 30 字
  （服务端归一：去空白、去重、超长截断、最多 3 条）；
- LLM 结构化输出 ``{reply, suggestions}`` 经 pydantic 校验，失败时由 ``llm.chat_json`` 带纠错提示
  重试一次；仍失败由服务层降级为纯文本回复（纯文本放入 ``reply``，``suggestions`` 为空）。
"""

from __future__ import annotations

import json
from typing import Annotated, Any, Literal

from pydantic import BaseModel, ConfigDict, Field, StringConstraints, field_validator, model_validator

from app.schemas.common import ApiRequest, NonEmptyStr

# 会话与内容约束（M3_CONTRACTS §5 AI-QA-01/02）
MAX_QA_MESSAGES = 20
MAX_QA_MESSAGE_CHARS = 2000
MAX_QA_SUGGESTIONS = 3
MAX_QA_SUGGESTION_CHARS = 30
# 上下文约束（控制送入模型的 token 体积）
MAX_QA_PAGE_CHARS = 100
MAX_QA_CONTEXT_OBJECT_CHARS = 6000

QaRole = Literal["user", "assistant"]

SuggestionStr = Annotated[str, StringConstraints(min_length=1, max_length=MAX_QA_SUGGESTION_CHARS)]


# ---------------------------------------------------------------------------
# 文本 / 对象清洗工具
# ---------------------------------------------------------------------------
def _clean_optional_text(value: Any) -> str | None:
    """可选文本：去首尾空白，空串 / None → None，数字转字符串。"""
    if value is None or isinstance(value, bool):
        return None
    if isinstance(value, str):
        return value.strip() or None
    if isinstance(value, (int, float)):
        return str(value).strip() or None
    return None


def _coerce_optional_object(value: Any) -> dict[str, Any] | None:
    """可选对象（resume / job）容错：dict 原样；JSON 字符串尝试解析；其余忽略为 None。"""
    if isinstance(value, dict):
        return value
    if isinstance(value, str):
        text = value.strip()
        if not text:
            return None
        try:
            parsed = json.loads(text)
        except ValueError:
            return None
        return parsed if isinstance(parsed, dict) else None
    return None


def _shrink_json_value(value: Any, *, depth: int = 0) -> Any:
    """递归截断过长字符串 / 列表 / 对象（超长上下文保护，保留结构不补造内容）。"""
    if isinstance(value, str):
        limit = 200 if depth >= 2 else 800
        return value if len(value) <= limit else value[:limit] + "…"
    if isinstance(value, list):
        return [_shrink_json_value(item, depth=depth + 1) for item in value[:15]]
    if isinstance(value, dict):
        return {str(key): _shrink_json_value(item, depth=depth + 1) for key, item in list(value.items())[:40]}
    return value


def truncate_context_object(value: dict[str, Any]) -> dict[str, Any]:
    """上下文对象超长时按 JSON 长度上限裁剪（优先截断长文本 / 长列表，仍超长退化为预览片段）。"""
    serialized = json.dumps(value, ensure_ascii=False, default=str)
    if len(serialized) <= MAX_QA_CONTEXT_OBJECT_CHARS:
        return value
    shrunk = _shrink_json_value(value)
    if isinstance(shrunk, dict):
        shrunk_serialized = json.dumps(shrunk, ensure_ascii=False, default=str)
        if len(shrunk_serialized) <= MAX_QA_CONTEXT_OBJECT_CHARS:
            return shrunk
        return {"truncated": True, "preview": shrunk_serialized[:MAX_QA_CONTEXT_OBJECT_CHARS]}
    return {"truncated": True, "preview": serialized[:MAX_QA_CONTEXT_OBJECT_CHARS]}


# ---------------------------------------------------------------------------
# 请求模型
# ---------------------------------------------------------------------------
class QaMessage(BaseModel):
    """单条对话消息：``{role:"user"|"assistant", content}``（content 去空白后 1-2000 字）。"""

    model_config = ConfigDict(extra="ignore")

    role: QaRole = Field(description="消息角色：user / assistant")
    content: str = Field(description="消息正文（去空白后 1-2000 字）")

    @field_validator("content", mode="before")
    @classmethod
    def _clean_content(cls, value: Any) -> str:
        if not isinstance(value, str):
            raise ValueError("content 必须为字符串")
        text = value.strip()
        if not text:
            raise ValueError("content 不能为空")
        if len(text) > MAX_QA_MESSAGE_CHARS:
            raise ValueError(f"单条 content 不能超过 {MAX_QA_MESSAGE_CHARS} 字")
        return text


class QaContext(BaseModel):
    """AI-QA-02 可选上下文：``{page?, resume?, job?}``（允许附带其他上下文键）。"""

    model_config = ConfigDict(extra="allow")

    page: str | None = Field(default=None, description="当前页面标识（如 assistant / job-detail）")
    resume: dict[str, Any] | None = Field(default=None, description="当前简历摘要（结构化对象）")
    job: dict[str, Any] | None = Field(default=None, description="当前职位摘要（结构化对象）")

    @field_validator("page", mode="before")
    @classmethod
    def _coerce_page(cls, value: Any) -> str | None:
        text = _clean_optional_text(value)
        if not text:
            return None
        return text[:MAX_QA_PAGE_CHARS]

    @field_validator("resume", "job", mode="before")
    @classmethod
    def _coerce_object(cls, value: Any) -> dict[str, Any] | None:
        return _coerce_optional_object(value)


class QaChatRequest(ApiRequest):
    """AI-QA-01/02 求职助手输入：``{messages:[{role, content}], context?: {page?, resume?, job?}}``。"""

    messages: list[QaMessage] = Field(
        min_length=1,
        max_length=MAX_QA_MESSAGES,
        description="多轮对话消息（1-20 条，最后一条 role 必须为 user）",
    )
    context: QaContext | None = Field(default=None, description="可选上下文：当前页面 / 简历 / 职位")

    @model_validator(mode="after")
    def _check_last_role(self) -> "QaChatRequest":
        if self.messages and self.messages[-1].role != "user":
            raise ValueError("最后一条消息的 role 必须为 user")
        return self


# ---------------------------------------------------------------------------
# LLM 结构化输出校验与响应模型
# ---------------------------------------------------------------------------
def normalize_suggestions(value: Any) -> list[str]:
    """把 LLM 输出的 suggestions 归一为去重、单行、每条 ≤30 字、最多 3 条的字符串列表。"""
    if value is None:
        return []
    if isinstance(value, str):
        value = [value]
    if not isinstance(value, list):
        return []
    result: list[str] = []
    seen: set[str] = set()
    for raw in value:
        text = ""
        if isinstance(raw, dict):
            # 容错：模型把条目写成 {"text": "..."} / {"question": "..."} 等对象
            for key in ("text", "suggestion", "question", "content", "value", "title", "desc", "description"):
                candidate = raw.get(key)
                if isinstance(candidate, str) and candidate.strip():
                    text = candidate.strip()
                    break
        else:
            text = _clean_optional_text(raw) or ""
        if not text:
            continue
        text = " ".join(text.split())
        if len(text) > MAX_QA_SUGGESTION_CHARS:
            text = text[:MAX_QA_SUGGESTION_CHARS].rstrip()
        if not text or text in seen:
            continue
        seen.add(text)
        result.append(text)
        if len(result) >= MAX_QA_SUGGESTIONS:
            break
    return result


class QaChatLLMOutput(BaseModel):
    """LLM 结构化输出校验：reply 必填非空；suggestions 归一至 0-3 条、每条 ≤30 字。"""

    model_config = ConfigDict(extra="ignore")

    reply: NonEmptyStr = Field(description="给用户的回答正文（简体中文）")
    suggestions: list[SuggestionStr] = Field(default_factory=list, description="快捷追问建议（0-3 条）")

    @field_validator("reply", mode="before")
    @classmethod
    def _strip_reply(cls, value: Any) -> Any:
        return value.strip() if isinstance(value, str) else value

    @field_validator("suggestions", mode="before")
    @classmethod
    def _normalize_suggestions(cls, value: Any) -> list[str]:
        return normalize_suggestions(value)


class QaChatResponse(BaseModel):
    """AI-QA-01/02 响应：``{reply, suggestions}``（suggestions 0-3 条、每条 ≤30 字）。"""

    reply: NonEmptyStr = Field(description="求职助手回答正文")
    suggestions: list[SuggestionStr] = Field(
        default_factory=list,
        max_length=MAX_QA_SUGGESTIONS,
        description="快捷追问建议（0-3 条，每条 ≤30 字）",
    )
