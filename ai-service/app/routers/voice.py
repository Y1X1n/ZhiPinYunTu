"""语音能力路由（AI-VOC）：ASR 语音识别与 TTS 语音合成，均走 DeepSeek 工具 API（PRD D21）。"""

from fastapi import APIRouter, File, Form, UploadFile
from fastapi.responses import Response

from app.core.errors import AIError
from app.core.uploads import UploadTooLargeError, read_upload_limited
from app.schemas.common import DEFAULT_ERROR_RESPONSES, ErrorResponse
from app.schemas.voice import VoiceAsrResponse, VoiceTtsRequest
from app.services import asr as asr_service
from app.services import tts as tts_service

router = APIRouter(prefix="/api/ai/voice", tags=["语音能力 AI-VOC"])

# ASR 专属错误说明（503 为「未配置」而非「缺少模型密钥」）
_ASR_ERROR_RESPONSES = {
    **DEFAULT_ERROR_RESPONSES,
    503: {
        "model": ErrorResponse,
        "description": "语音识别未配置（ASR_NOT_CONFIGURED），请改用文字作答",
    },
}

_TTS_ERROR_RESPONSES = {
    422: {
        "model": ErrorResponse,
        "description": "请求参数校验失败 / 文本为空、过长或无法朗读（TTS_TEXT_REJECTED）",
    },
    502: {"model": ErrorResponse, "description": "语音合成上游失败（TTS_FAILED）"},
    503: {"model": ErrorResponse, "description": "语音合成未配置（TTS_NOT_CONFIGURED）"},
    504: {"model": ErrorResponse, "description": "语音合成超时（TTS_FAILED）"},
}


@router.post(
    "/asr",
    response_model=VoiceAsrResponse,
    responses=_ASR_ERROR_RESPONSES,
    summary="语音识别 ASR（AI-VOC-01）",
)
async def transcribe_audio(
    file: UploadFile = File(
        description="音频文件（multipart 字段名 file；16-bit PCM WAV 或 Ogg Opus，≤8MiB、≤120 秒）"
    ),
    traceId: str | None = Form(default=None, description="链路追踪 ID（可选）"),
) -> VoiceAsrResponse:
    """AI-VOC-01 语音识别 ASR（DeepSeek 工具 API ``POST /v1/tools/asr``，PRD D21）。

    输入：multipart ``file``（16-bit PCM WAV 或 Ogg Opus，≤8MiB、≤120 秒；可选表单字段 ``traceId``）。

    处理：``POST {DEEPSEEK_BASE_URL}/v1/tools/asr``（multipart：file，Bearer 鉴权，
    超时 connect 10s / read 60s）→ 解析响应 ``text`` / ``duration_ms`` 返回 ``{text, durationMs}``。

    失败：缺少 ``DEEPSEEK_API_KEY`` → HTTP 503 ``ASR_NOT_CONFIGURED``；
    空文件 / 超过 8MiB → HTTP 422 ``VALIDATION_ERROR``；
    上游非 2xx / 连接异常 / 响应非法 → HTTP 502 ``ASR_FAILED``；超时 → HTTP 504 ``ASR_FAILED``；
    调用方映射为 50002 并提示候选人改用文字作答（不中断面试）。
    """
    # 先按声明大小拦截，再分块读取并在超限时立即中止（避免超大音频一次性读入内存）；
    # 错误码 / 文案与 asr_service 内的兜底大小校验保持一致
    try:
        data = await read_upload_limited(file, asr_service.MAX_ASR_AUDIO_BYTES)
    except UploadTooLargeError as exc:
        raise AIError(
            code="VALIDATION_ERROR",
            message="音频文件过大，请缩短录音后重试",
            requirement=asr_service.REQUIREMENT,
            status_code=422,
            trace_id=traceId,
        ) from exc
    return await asr_service.transcribe(
        filename=file.filename,
        content_type=file.content_type,
        data=data,
        trace_id=traceId,
    )


@router.post(
    "/tts",
    response_class=Response,
    responses={
        200: {
            "description": "合成语音音频（默认 audio/wav；format=pcm 时为 24kHz 16-bit 有符号单声道裸流 audio/pcm）",
            "content": {"audio/wav": {}, "audio/pcm": {}},
        },
        **_TTS_ERROR_RESPONSES,
    },
    summary="语音合成 TTS（AI-VOC-02）",
)
async def synthesize_speech(payload: VoiceTtsRequest) -> Response:
    """AI-VOC-02 语音合成 TTS（DeepSeek 工具 API ``POST /v1/tools/tts``，PRD D21）。

    输入：JSON ``{text, voiceId?, format?, filterMarkdown?}``（音色 ``stella`` 女声默认 / ``tide`` 男声；
    格式 ``wav`` 默认 / ``pcm``；文本 ≤10000 计费字符、请求体 ≤64KiB）。

    输出：音频流（默认 ``audio/wav``，否则 ``audio/pcm``；附 ``X-TTS-Voice`` / ``X-TTS-Format`` 响应头）。

    失败：缺少 ``DEEPSEEK_API_KEY`` → HTTP 503 ``TTS_NOT_CONFIGURED``；
    文本为空 / 超长 / 请求体超限 → HTTP 422 ``VALIDATION_ERROR``；上游 400（不可读 / 内容审核）→ HTTP 422 ``TTS_TEXT_REJECTED``；
    上游 429/503/5xx、连接异常、响应非音频 / 非法 / 截断 → HTTP 502 ``TTS_FAILED``；超时 → HTTP 504 ``TTS_FAILED``。
    """
    result = await tts_service.synthesize(
        text=payload.text,
        voice_id=payload.voiceId,
        audio_format=payload.format,
        filter_markdown=payload.filterMarkdown,
        trace_id=payload.traceId,
    )
    return Response(
        content=result.audio,
        media_type=result.media_type,
        headers={
            "Cache-Control": "no-store",
            "X-TTS-Voice": result.voice_id,
            "X-TTS-Format": result.audio_format,
        },
    )
