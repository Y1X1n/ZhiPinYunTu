"""语音能力（AI-VOC）请求模型占位：ASR 语音识别与 TTS 语音合成。

两者均调用 DeepSeek 全家桶工具 API 的工具能力，不自建语音模型（PRD D1）。
对外部工具调用的统一封装（密钥配置、超时重试、限流与用量统计、失败降级）属 AI-VOC-03，
M2 在 ``app/services/tools.py`` 接入，不单独暴露 HTTP 接口。
"""

from pydantic import Field

from app.schemas.common import ApiRequest


class VoiceAsrRequest(ApiRequest):
    """AI-VOC-01 语音识别（ASR）输入占位（M2 定稿）。

    输入（预期）：候选人语音作答音频引用（对象存储 key / 签名 URL）与面试会话、题目 id。
    输出（M2 实现）：转写文本、置信度、耗时；超时或失败重试后仍失败时提示改用文字作答，
    不中断面试（NFR-09）。
    """

    interviewId: str | None = Field(default=None, description="面试会话 id")
    questionId: str | None = Field(default=None, description="题目 id")
    audioKey: str | None = Field(default=None, description="对象存储中的音频 key")
    audioUrl: str | None = Field(default=None, description="音频访问地址（签名 URL）")


class VoiceTtsRequest(ApiRequest):
    """AI-VOC-02 语音合成（TTS）输入占位（M2 定稿，P1）。

    输入（预期）：AI 面试题目 / 追问文本。
    输出（M2 实现）：语音音频引用（URL 或音频数据）与格式信息；开关式播报由调用方控制。
    """

    interviewId: str | None = Field(default=None, description="面试会话 id")
    text: str | None = Field(default=None, description="待合成语音的文本（题目 / 追问）")
