"""智能问答路由（AI-QA）：求职助手多轮对话与上下文接入（M3 真实调用 DeepSeek；M8 新增流式问答）。"""

from fastapi import APIRouter
from fastapi.responses import StreamingResponse

from app.schemas.common import DEFAULT_ERROR_RESPONSES
from app.schemas.qa import QaChatRequest, QaChatResponse
from app.services import qa as qa_service

router = APIRouter(prefix="/api/ai/qa", tags=["智能问答 AI-QA"])


@router.post(
    "/chat",
    response_model=QaChatResponse,
    response_model_exclude_none=True,
    responses=DEFAULT_ERROR_RESPONSES,
    summary="求职助手多轮问答（AI-QA-01/02）",
)
async def chat(payload: QaChatRequest) -> QaChatResponse:
    """AI-QA-01/02 求职助手多轮对话（真实调用 DeepSeek）。

    输入：``{messages:[{role:"user"|"assistant", content}], context?: {page?, resume?, job?}}``；
    校验：``messages`` 非空、总条数 ≤ 20、单条 ``content`` 去空白后 1-2000 字、最后一条 ``role=user``、
    ``role`` 仅允许 user / assistant，否则 HTTP 422 ``VALIDATION_ERROR``（requirement ``AI-QA-01``）。

    输出：``{reply, suggestions}``；``reply`` 为简体中文回答（简洁分点），``suggestions`` 为 0-3 条
    快捷追问建议（每条 ≤ 30 字）。结合 context 中的简历 / 职位摘要作答但不编造其中不存在的事实；
    遵守安全边界：不输出违法 / 歧视内容，不承诺录用 / 薪资结果，不索要密码 / 验证码 / 身份证号等敏感凭证，
    不提供法律 / 医疗 / 投资等专业结论，与求职无关的问题礼貌拒绝并引导回求职话题。
    模型 JSON 输出经 pydantic 校验，失败带纠错提示重试一次，仍失败降级为纯文本回复。
    提示词版本 ``AI-QA-01:v1``。
    """
    return await qa_service.chat(payload)


@router.post(
    "/chat/stream",
    responses={
        **DEFAULT_ERROR_RESPONSES,
        200: {
            "description": (
                "SSE 流（text/event-stream）：增量帧 data: {\"delta\": \"...\"}；"
                "正常结束 data: {\"done\": true} 后跟 data: [DONE]；"
                "流中错误 data: {\"error\": {\"code\": \"AI_TIMEOUT|AI_UPSTREAM_ERROR|AI_INVALID_OUTPUT|AI_NOT_CONFIGURED\", \"message\": \"...\"}} "
                "后跟 data: [DONE]"
            ),
            "content": {"text/event-stream": {"schema": {"type": "string"}}},
        },
    },
    summary="求职助手流式问答（AI-QA-01 流式）",
)
async def chat_stream(payload: QaChatRequest) -> StreamingResponse:
    """AI-QA-01 流式求职助手（真实调用 DeepSeek，SSE 增量返回）。

    请求体同 ``/api/ai/qa/chat``（``QaChatRequest``，校验失败沿用 FastAPI 422 ``VALIDATION_ERROR``）。
    ``DEEPSEEK_API_KEY`` 未配置时在开始流之前返回 HTTP 503 统一错误体（``AI_NOT_CONFIGURED``）；
    正常返回 ``StreamingResponse(media_type="text/event-stream")``，响应头 ``Cache-Control: no-cache``、
    ``X-Accel-Buffering: no``。

    帧格式：
    - 文本增量：``data: {"delta": "..."}\\n\\n``（逐块 yield 模型 ``delta.content``，跳过空块）；
    - 正常结束：``data: {"done": true}\\n\\n`` 然后 ``data: [DONE]\\n\\n``；
    - 流中错误：``data: {"error": {"code": "AI_TIMEOUT|AI_UPSTREAM_ERROR|AI_INVALID_OUTPUT|AI_NOT_CONFIGURED", "message": "..."}}\\n\\n``
      然后 ``data: [DONE]\\n\\n``（已输出部分不重试）。
    提示词版本 ``AI-QA-01:stream-v1``（纯文本中文回答，沿用安全边界与 ``<data>`` 防注入数据块）。
    """
    qa_service.ensure_stream_configured(payload.traceId)
    return StreamingResponse(
        qa_service.stream_chat_frames(payload),
        media_type="text/event-stream",
        headers={"Cache-Control": "no-cache", "X-Accel-Buffering": "no"},
    )
