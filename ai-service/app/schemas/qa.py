"""智能问答（AI-QA）请求模型占位。"""

from typing import Any

from pydantic import Field

from app.schemas.common import ApiRequest


class QaChatRequest(ApiRequest):
    """AI-QA-01 智能问答输入占位（M3 定稿）。

    输入（预期）：会话 id + 多轮对话消息（role / content）；可附带上下文
    （AI-QA-02：当前简历 / 目标职位等，作为回答依据）。
    输出（M3 实现）：流式输出（SSE）或一次性回答；仅限求职辅助场景，
    遵守内容安全边界（不输出违法 / 歧视内容）。
    """

    sessionId: str | None = Field(default=None, description="会话 id（多轮上下文管理）")
    messages: list[dict[str, str]] | None = Field(default=None, description="多轮对话消息列表（role / content）")
    context: dict[str, Any] | None = Field(default=None, description="可选上下文：当前简历 / 目标职位等（AI-QA-02）")
