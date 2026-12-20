"""AI 面试助手（AI-INT）请求模型占位：出题、追问、作答评分与评估报告。"""

from typing import Any

from pydantic import Field

from app.schemas.common import ApiRequest


class InterviewQuestionsRequest(ApiRequest):
    """AI-INT-01 面试出题输入占位（M2 定稿）。

    输入（预期）：岗位画像 + 简历 + 考察重点；题量默认 5 题、可配置。
    输出（M2 实现）：面试题序列（题干、考察维度、难度分布），结构化 JSON。
    """

    interviewId: str | None = Field(default=None, description="面试会话 id")
    jobProfile: dict[str, Any] | None = Field(default=None, description="岗位画像")
    resume: dict[str, Any] | None = Field(default=None, description="结构化简历")
    focus: list[str] | None = Field(default=None, description="考察重点")
    questionCount: int | None = Field(default=None, description="题量，默认 5 题可配置")


class InterviewFollowupRequest(ApiRequest):
    """AI-INT-02 面试追问输入占位（M2 定稿）。

    输入（预期）：当前题目 + 候选人作答 + 历史问答；每题追问次数上限可配置（默认 1–2 次）。
    输出（M2 实现）：是否追问及追问内容，或进入下一题的指令。
    """

    interviewId: str | None = Field(default=None, description="面试会话 id")
    question: dict[str, Any] | None = Field(default=None, description="当前题目")
    answer: str | None = Field(default=None, description="候选人本次作答")
    history: list[dict[str, Any]] | None = Field(default=None, description="历史问答记录")
    maxFollowups: int | None = Field(default=None, description="每题追问次数上限（默认 1–2 次）")


class InterviewScoreRequest(ApiRequest):
    """AI-INT-03 作答评分输入占位（M2 定稿）。

    输入（预期）：题目 + 候选人作答。
    输出（M2 实现）：维度分、要点覆盖情况、评语，结构化 JSON。
    """

    interviewId: str | None = Field(default=None, description="面试会话 id")
    question: dict[str, Any] | None = Field(default=None, description="题目（含考察维度）")
    answer: str | None = Field(default=None, description="候选人作答文本")


class InterviewReportRequest(ApiRequest):
    """AI-INT-04 评估报告输入占位（M2 定稿）。

    输入（预期）：面试会话 id、逐题评分与完整问答记录。
    输出（M2 实现）：综合评分、维度评分、优势 / 风险、录用建议与完整问答记录。
    """

    interviewId: str | None = Field(default=None, description="面试会话 id")
    records: list[dict[str, Any]] | None = Field(default=None, description="逐题评分与问答记录")
