"""语音能力（AI-VOC）请求 / 响应模型：ASR 语音识别与 TTS 语音合成。

- AI-VOC-01 语音识别（ASR）：multipart ``file`` → ``{text}``（真实实现见 ``app/services/asr.py``）；
  上游为可配置的 OpenAI 兼容 ``/audio/transcriptions`` 接口（PRD D20：DeepSeek 官方暂无 ASR，
  未配置时返回 HTTP 503 ``ASR_NOT_CONFIGURED``，由调用方降级为文字作答）。
- AI-VOC-02 语音合成（TTS）：P1 延后，保持 HTTP 501 占位。
"""

from pydantic import BaseModel, Field

from app.schemas.common import ApiRequest


class VoiceAsrResponse(BaseModel):
    """AI-VOC-01 语音识别响应：``{text}``（转写文本）。"""

    text: str = Field(description="转写文本（ASR 上游返回的 text 字段）")


class VoiceTtsRequest(ApiRequest):
    """AI-VOC-02 语音合成（TTS）输入占位（P1 延后，返回 501）。

    输入（预期）：AI 面试题目 / 追问文本。
    输出（M2 实现，P1）：语音音频引用（URL 或音频数据）与格式信息；开关式播报由调用方控制。
    """

    interviewId: str | None = Field(default=None, description="面试会话 id")
    text: str | None = Field(default=None, description="待合成语音的文本（题目 / 追问）")
