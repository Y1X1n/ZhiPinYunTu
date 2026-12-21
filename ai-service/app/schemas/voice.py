"""语音能力（AI-VOC）请求 / 响应模型：ASR 语音识别与 TTS 语音合成（PRD D21）。

- AI-VOC-01 语音识别（ASR）：multipart ``file`` → ``{text, durationMs}``（真实实现见 ``app/services/asr.py``，
  上游为 DeepSeek 工具 API ``POST {DEEPSEEK_BASE_URL}/v1/tools/asr``）；
- AI-VOC-02 语音合成（TTS）：JSON ``{text, voiceId?, format?, filterMarkdown?}`` → 音频流
  （默认 ``audio/wav``；真实实现见 ``app/services/tts.py``，上游为 ``POST {DEEPSEEK_BASE_URL}/v1/tools/tts``）。
"""

from typing import Literal

from pydantic import BaseModel, Field

from app.schemas.common import ApiRequest


class VoiceAsrResponse(BaseModel):
    """AI-VOC-01 语音识别响应：``{text, durationMs}``。"""

    text: str = Field(description="转写文本（ASR 上游返回的 text 字段）")
    durationMs: int | None = Field(default=None, description="音频时长（毫秒，上游返回时携带）")


class VoiceTtsRequest(ApiRequest):
    """AI-VOC-02 语音合成（TTS）请求：AI 面试题目 / 追问文本 → 语音音频。"""

    text: str = Field(
        min_length=1,
        description="待合成文本（必填；≤10000 计费字符，中文字符按 2 计；请求体 ≤64KiB）",
    )
    voiceId: Literal["stella", "tide"] | None = Field(
        default=None,
        description="音色：stella（女声，默认）/ tide（男声）",
    )
    format: Literal["wav", "pcm"] | None = Field(
        default=None,
        description="输出格式：wav（默认，audio/wav）/ pcm（24kHz 16-bit 有符号单声道裸流，audio/pcm）",
    )
    filterMarkdown: bool | None = Field(
        default=None,
        description="是否去除 Markdown 标记后再朗读（默认 true）",
    )
    interviewId: str | None = Field(default=None, description="面试会话 id（可选，仅作调用方上下文）")
