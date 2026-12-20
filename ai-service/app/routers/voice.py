"""语音能力路由（AI-VOC）：ASR 语音识别与 TTS 语音合成（DeepSeek 全家桶工具 API）。"""

from fastapi import APIRouter, status
from fastapi.responses import JSONResponse

from app.core.errors import not_implemented
from app.schemas.common import NotImplementedResponse
from app.schemas.voice import VoiceAsrRequest, VoiceTtsRequest

router = APIRouter(prefix="/api/ai/voice", tags=["语音能力 AI-VOC"])


@router.post(
    "/asr",
    status_code=status.HTTP_501_NOT_IMPLEMENTED,
    response_model=NotImplementedResponse,
    summary="语音识别 ASR（AI-VOC-01）",
    response_description="M0 骨架占位：能力待实现（HTTP 501）",
)
async def transcribe_audio(payload: VoiceAsrRequest | None = None) -> JSONResponse:
    """AI-VOC-01 语音识别 ASR（外部 · DeepSeek 全家桶 API，不自建模型，PRD D1）。

    输入（见 VoiceAsrRequest）：候选人语音作答音频引用（对象存储 key / 签名 URL）与面试会话、题目 id。
    输出（M2 实现）：转写文本（记录置信度 / 耗时）；超时或失败重试后仍失败时提示改用文字作答，
    不中断面试（NFR-09）。
    当前 M0 骨架未实现，固定返回 HTTP 501（不返回编造的转写文本）。
    """
    return not_implemented(requirement="AI-VOC-01", message="M2 待实现")


@router.post(
    "/tts",
    status_code=status.HTTP_501_NOT_IMPLEMENTED,
    response_model=NotImplementedResponse,
    summary="语音合成 TTS（AI-VOC-02）",
    response_description="M0 骨架占位：能力待实现（HTTP 501）",
)
async def synthesize_speech(payload: VoiceTtsRequest | None = None) -> JSONResponse:
    """AI-VOC-02 语音合成 TTS（外部 · DeepSeek 全家桶 API，PRD D1；P1）。

    输入（见 VoiceTtsRequest）：AI 面试题目 / 追问文本。
    输出（M2 实现，P1）：语音播报（开关式）所需的音频引用与格式信息。
    当前 M0 骨架未实现，固定返回 HTTP 501（不返回编造的音频）。
    """
    return not_implemented(requirement="AI-VOC-02", message="M2 待实现（P1）")
