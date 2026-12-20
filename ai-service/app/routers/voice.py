"""语音能力路由（AI-VOC）：ASR 语音识别（M2 适配层）与 TTS 语音合成（P1 占位 501）。"""

from fastapi import APIRouter, File, Form, UploadFile, status
from fastapi.responses import JSONResponse

from app.core.errors import not_implemented
from app.schemas.common import DEFAULT_ERROR_RESPONSES, ErrorResponse, NotImplementedResponse
from app.schemas.voice import VoiceAsrResponse, VoiceTtsRequest
from app.services import asr as asr_service

router = APIRouter(prefix="/api/ai/voice", tags=["语音能力 AI-VOC"])

# ASR 专属错误说明（503 为「未配置」而非「缺少模型密钥」）
_ASR_ERROR_RESPONSES = {
    **DEFAULT_ERROR_RESPONSES,
    503: {
        "model": ErrorResponse,
        "description": "语音识别未配置（ASR_NOT_CONFIGURED），请改用文字作答",
    },
}


@router.post(
    "/asr",
    response_model=VoiceAsrResponse,
    responses=_ASR_ERROR_RESPONSES,
    summary="语音识别 ASR（AI-VOC-01）",
)
async def transcribe_audio(
    file: UploadFile = File(description="音频文件（multipart 字段名 file；wav / webm / mp3）"),
    traceId: str | None = Form(default=None, description="链路追踪 ID（可选）"),
) -> VoiceAsrResponse:
    """AI-VOC-01 语音识别 ASR（可配置的 OpenAI 兼容 ASR 适配层，PRD D20）。

    输入：multipart ``file``（wav / webm / mp3；可选表单字段 ``traceId``）。

    处理：未配置 ``DEEPSEEK_ASR_BASE_URL`` / ``DEEPSEEK_ASR_MODEL`` → HTTP 503
    ``{"code":"ASR_NOT_CONFIGURED","message":"语音识别未配置，请改用文字作答","requirement":"AI-VOC-01"}``；
    已配置 → POST ``{DEEPSEEK_ASR_BASE_URL}/audio/transcriptions``（multipart：file、model，
    Bearer 鉴权，超时 connect 10s / read 60s）→ 解析响应 ``text`` 返回 ``{"text": ...}``。

    失败：上游非 2xx / 连接异常 / 响应非法 → HTTP 502 ``ASR_FAILED``；超时 → HTTP 504 ``ASR_FAILED``；
    调用方映射为 50002 并提示候选人改用文字作答（不中断面试）。
    """
    data = await file.read()
    return await asr_service.transcribe(
        filename=file.filename,
        content_type=file.content_type,
        data=data,
        trace_id=traceId,
    )


@router.post(
    "/tts",
    status_code=status.HTTP_501_NOT_IMPLEMENTED,
    response_model=NotImplementedResponse,
    summary="语音合成 TTS（AI-VOC-02）",
    response_description="M2 占位：P1 延后实现（HTTP 501）",
)
async def synthesize_speech(payload: VoiceTtsRequest | None = None) -> JSONResponse:
    """AI-VOC-02 语音合成 TTS（DeepSeek 全家桶工具 API，PRD D1；P1 延后）。

    输入（见 VoiceTtsRequest）：AI 面试题目 / 追问文本。
    输出（P1 实现）：语音播报（开关式）所需的音频引用与格式信息。
    当前保持 HTTP 501 占位（不返回编造的音频）。
    """
    return not_implemented(requirement="AI-VOC-02", message="M2 待实现（P1）")
