"""招聘分析（AI-ANL）请求模型占位。"""

from typing import Any

from pydantic import Field

from app.schemas.common import ApiRequest


class AnalysisInsightRequest(ApiRequest):
    """AI-ANL-01 分析洞察输入占位（M3 定稿，P1）。

    输入（预期）：分析范围（平台 / 企业）+ 平台或企业统计数据（指标、趋势、漏斗数据）。
    输出（M3 实现）：趋势解读、漏斗瓶颈与优化建议（结构化要点）。
    """

    scope: str | None = Field(default=None, description="分析范围：PLATFORM（平台）/ COMPANY（企业）")
    metrics: dict[str, Any] | None = Field(default=None, description="平台 / 企业统计数据：指标、趋势、漏斗数据")
