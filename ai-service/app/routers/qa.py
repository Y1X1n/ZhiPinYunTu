"""智能问答路由（AI-QA）：多轮对话、上下文管理、流式输出。"""

from fastapi import APIRouter, status
from fastapi.responses import JSONResponse

from app.core.errors import not_implemented
from app.schemas.common import NotImplementedResponse
from app.schemas.qa import QaChatRequest

router = APIRouter(prefix="/api/ai/qa", tags=["智能问答 AI-QA"])


@router.post(
    "/chat",
    status_code=status.HTTP_501_NOT_IMPLEMENTED,
    response_model=NotImplementedResponse,
    summary="智能问答多轮对话（AI-QA-01）",
    response_description="M0 骨架占位：能力待实现（HTTP 501）",
)
async def chat(payload: QaChatRequest | None = None) -> JSONResponse:
    """AI-QA-01 智能问答（LLM · 多轮对话）。

    输入（见 QaChatRequest）：会话 id + 多轮对话消息；可选上下文（AI-QA-02：当前简历 / 目标职位等）。
    输出（M3 实现）：多轮对话与流式输出（SSE）或一次性回答；限求职辅助场景，
    遵守内容安全边界（不输出违法 / 歧视内容）。
    当前 M0 骨架未实现，固定返回 HTTP 501（不返回编造的问答内容）。
    """
    return not_implemented(requirement="AI-QA-01", message="M3 待实现")
