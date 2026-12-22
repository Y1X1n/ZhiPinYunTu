"""统一错误响应构造与异常定义（DEV_STANDARDS §5.2 / 错误体约定）。

错误响应体统一为 ``{"code": "...", "message": "...", "requirement": "..."}``（调用方传了 traceId 时附回 ``traceId``）：

- HTTP 501 ``NOT_IMPLEMENTED``：M2/M3 待实现占位；
- HTTP 504 ``AI_TIMEOUT``：模型调用超时（已有限重试，对应 docs/error-codes.md 50001）；
- HTTP 502 ``AI_UPSTREAM_ERROR``：模型上游调用失败（连接失败 / 5xx / 限流 / 鉴权失败等）；
- HTTP 502 ``AI_INVALID_OUTPUT``：模型结构化输出校验失败（已重试一次仍不合法）；
- HTTP 503 ``AI_NOT_CONFIGURED``：未配置 DEEPSEEK_API_KEY；
- HTTP 503 ``KG_UNAVAILABLE``：知识图谱服务暂不可用（Neo4j 连接 / 认证失败，AI-KG-01/02）；
- HTTP 503 ``ASR_NOT_CONFIGURED``：语音识别未配置（缺少 DEEPSEEK_API_KEY），请改用文字作答（AI-VOC-01）；
- HTTP 502 / 504 ``ASR_FAILED``：语音识别上游失败 / 超时，可改用文字作答（AI-VOC-01）；
- HTTP 503 ``TTS_NOT_CONFIGURED``：语音合成未配置（缺少 DEEPSEEK_API_KEY）（AI-VOC-02）；
- HTTP 422 ``TTS_TEXT_REJECTED``：文本无法朗读（不可读或未通过内容审核）（AI-VOC-02）；
- HTTP 502 / 504 ``TTS_FAILED``：语音合成上游失败 / 超时 / 音频截断（AI-VOC-02）；
- HTTP 503 ``EMBEDDING_NOT_CONFIGURED``：本地向量模型未安装（AI-MTC-01/03，M8）；
- HTTP 503 ``MILVUS_UNAVAILABLE``：向量检索服务暂不可用（Milvus 连接 / 查询失败，AI-MTC-01/03，M8）；
- HTTP 422 ``RESUME_PARSE_FAILED``：简历附件解析失败（旧版 .doc / 损坏 / 无文本 / 非简历内容，对应 41004）；
- HTTP 422 ``VALIDATION_ERROR``：请求参数校验失败；
- HTTP 500 ``INTERNAL_ERROR``：未预期的服务内部错误（堆栈只进日志不进响应）。
"""

from __future__ import annotations

import logging
from typing import Any

from fastapi import Request, status
from fastapi.exceptions import RequestValidationError
from fastapi.responses import JSONResponse

from app.schemas.common import NotImplementedResponse

logger = logging.getLogger("ai_service.errors")

# Starlette 新版将 HTTP_422_UNPROCESSABLE_ENTITY 更名为 HTTP_422_UNPROCESSABLE_CONTENT（兼容两种命名）
HTTP_422 = getattr(status, "HTTP_422_UNPROCESSABLE_CONTENT", 422)


# ---------------------------------------------------------------------------
# LLM 客户端异常（app/services/llm.py 抛出，路由 / 服务层统一映射为 AIError）
# ---------------------------------------------------------------------------
class LLMError(RuntimeError):
    """DeepSeek 调用相关异常基类。异常消息中绝不包含 API Key 与用户正文。"""


class LLMNotConfiguredError(LLMError):
    """未配置 DEEPSEEK_API_KEY 时调用 LLM 抛出（映射为 HTTP 503 AI_NOT_CONFIGURED）。"""


class LLMTimeoutError(LLMError):
    """LLM 调用超时（含有限重试后仍超时，映射为 HTTP 504 AI_TIMEOUT）。"""


class LLMUpstreamError(LLMError):
    """LLM 上游调用失败（连接失败 / 5xx / 限流 / 鉴权失败等，映射为 HTTP 502 AI_UPSTREAM_ERROR）。"""


class LLMOutputInvalidError(LLMError):
    """LLM 结构化输出校验失败（校验重试一次后仍失败，映射为 HTTP 502 AI_INVALID_OUTPUT）。"""


# ---------------------------------------------------------------------------
# 业务异常（统一错误响应）
# ---------------------------------------------------------------------------
class AIError(Exception):
    """携带错误码 / HTTP 状态 / 需求编号的业务异常，由 ``ai_error_handler`` 统一转为 JSON 响应。"""

    def __init__(
        self,
        *,
        code: str,
        message: str,
        requirement: str,
        status_code: int = status.HTTP_500_INTERNAL_SERVER_ERROR,
        trace_id: str | None = None,
    ) -> None:
        super().__init__(message)
        self.code = code
        self.message = message
        self.requirement = requirement
        self.status_code = status_code
        self.trace_id = trace_id


def build_error_body(
    code: str,
    message: str,
    requirement: str,
    trace_id: str | None = None,
) -> dict[str, Any]:
    """构造统一错误响应体 ``{code, message, requirement[, traceId]}``。"""
    body: dict[str, Any] = {"code": code, "message": message, "requirement": requirement}
    if trace_id:
        body["traceId"] = trace_id
    return body


def to_ai_error(exc: LLMError, *, requirement: str, trace_id: str | None = None) -> AIError:
    """把 LLM 客户端异常映射为统一业务错误（错误码与后端 50xxx / 41xxx 对齐）。"""
    if isinstance(exc, LLMNotConfiguredError):
        return AIError(
            code="AI_NOT_CONFIGURED",
            message="AI 服务未配置模型密钥（DEEPSEEK_API_KEY），请联系管理员",
            requirement=requirement,
            status_code=status.HTTP_503_SERVICE_UNAVAILABLE,
            trace_id=trace_id,
        )
    if isinstance(exc, LLMTimeoutError):
        return AIError(
            code="AI_TIMEOUT",
            message="模型调用超时，请稍后重试",
            requirement=requirement,
            status_code=status.HTTP_504_GATEWAY_TIMEOUT,
            trace_id=trace_id,
        )
    if isinstance(exc, LLMOutputInvalidError):
        return AIError(
            code="AI_INVALID_OUTPUT",
            message="模型返回结果格式异常，请稍后重试",
            requirement=requirement,
            status_code=status.HTTP_502_BAD_GATEWAY,
            trace_id=trace_id,
        )
    return AIError(
        code="AI_UPSTREAM_ERROR",
        message="模型服务调用失败，请稍后重试",
        requirement=requirement,
        status_code=status.HTTP_502_BAD_GATEWAY,
        trace_id=trace_id,
    )


# ---------------------------------------------------------------------------
# 路径 → PRD 7.5 需求编号（用于校验类 / 未预期异常的错误体 requirement 字段）
# ---------------------------------------------------------------------------
_PATH_REQUIREMENTS: dict[str, str] = {
    "/api/ai/resume/parse": "AI-PRS-01",
    "/api/ai/resume/diagnose": "AI-PRS-02",
    "/api/ai/matching/embed": "AI-MTC-01",
    "/api/ai/matching/embed/remove": "AI-MTC-01",
    "/api/ai/matching/evaluate": "AI-MTC-02",
    "/api/ai/matching/recommend": "AI-MTC-03",
    "/api/ai/kg/build": "AI-KG-01",
    "/api/ai/kg/recall": "AI-KG-02",
    "/api/ai/interview/questions": "AI-INT-01",
    "/api/ai/interview/followup": "AI-INT-02",
    "/api/ai/interview/score": "AI-INT-03",
    "/api/ai/interview/report": "AI-INT-04",
    "/api/ai/voice/asr": "AI-VOC-01",
    "/api/ai/voice/tts": "AI-VOC-02",
    "/api/ai/qa/chat": "AI-QA-01",
    "/api/ai/qa/chat/stream": "AI-QA-01",
    "/api/ai/analysis/insight": "AI-ANL-01",
    "/api/ai/analysis/forecast": "AI-ANL-02",
    "/api/ai/compliance/check": "AI-CRC-01",
    "/api/ai/job/generate": "AI-JOB-01",
    "/api/ai/coach/turn": "AI-CCH-01",
    "/api/ai/coach/evaluate": "AI-CCH-02",
    "/api/ai/talent-kb/embed": "AI-KNB-01",
    "/api/ai/talent-kb/remove": "AI-KNB-02",
    "/api/ai/talent-kb/search": "AI-KNB-03",
    "/api/ai/talent-insight/inventory": "AI-INV-01",
    "/api/ai/talent-insight/development": "AI-DVP-01",
}


def requirement_for_path(path: str) -> str:
    """根据请求路径推断 PRD 7.5 需求编号（未知路径返回 ``AI-SERVICE``）。"""
    normalized = path.rstrip("/") or "/"
    return _PATH_REQUIREMENTS.get(normalized, "AI-SERVICE")


# ---------------------------------------------------------------------------
# 响应构造
# ---------------------------------------------------------------------------
def not_implemented(requirement: str, message: str) -> JSONResponse:
    """构造 HTTP 501 未实现响应体 ``{"code":"NOT_IMPLEMENTED","message":"...","requirement":"..."}``。

    未实现的骨架接口一律返回本响应，绝不返回编造的解析 / 评分 / 推荐结果。
    """
    body = NotImplementedResponse(message=message, requirement=requirement)
    return JSONResponse(
        status_code=status.HTTP_501_NOT_IMPLEMENTED,
        content=body.model_dump(),
    )


# ---------------------------------------------------------------------------
# FastAPI 异常处理器（在 app/main.py 注册）
# ---------------------------------------------------------------------------
async def ai_error_handler(request: Request, exc: AIError) -> JSONResponse:
    """业务错误（AIError）→ 统一错误体 + 对应 HTTP 状态。"""
    return JSONResponse(
        status_code=exc.status_code,
        content=build_error_body(exc.code, exc.message, exc.requirement, exc.trace_id),
    )


async def llm_error_handler(request: Request, exc: LLMError) -> JSONResponse:
    """兜底：未被服务层映射的 LLM 异常 → 统一错误体。"""
    mapped = to_ai_error(exc, requirement=requirement_for_path(request.url.path))
    return JSONResponse(
        status_code=mapped.status_code,
        content=build_error_body(mapped.code, mapped.message, mapped.requirement, mapped.trace_id),
    )


async def validation_error_handler(request: Request, exc: RequestValidationError) -> JSONResponse:
    """请求参数校验失败（FastAPI / pydantic）→ HTTP 422 统一错误体 ``VALIDATION_ERROR``。"""
    errors = exc.errors()
    first = errors[0] if errors else {}
    body_keys = sorted(exc.body.keys()) if isinstance(exc.body, dict) else type(exc.body).__name__
    logger.info("validation_failed path=%s locs=%s body_keys=%s", request.url.path,
                [(list(e.get("loc", ())), e.get("type")) for e in errors[:5]], body_keys)
    loc_parts = [str(part) for part in first.get("loc", ()) if part not in ("body", "query", "path", "header")]
    location = ".".join(loc_parts)
    detail = str(first.get("msg", "参数不合法"))
    message = f"请求参数校验失败：{location + ' ' if location else ''}{detail}"[:300]
    return JSONResponse(
        status_code=HTTP_422,
        content=build_error_body("VALIDATION_ERROR", message, requirement_for_path(request.url.path)),
    )


async def unhandled_error_handler(request: Request, exc: Exception) -> JSONResponse:
    """未预期异常 → HTTP 500 统一错误体（堆栈只进日志，不进响应）。"""
    logger.exception(
        "unhandled_error path=%s method=%s errorType=%s",
        request.url.path,
        request.method,
        type(exc).__name__,
    )
    return JSONResponse(
        status_code=status.HTTP_500_INTERNAL_SERVER_ERROR,
        content=build_error_body("INTERNAL_ERROR", "AI 服务内部错误，请稍后重试", requirement_for_path(request.url.path)),
    )
