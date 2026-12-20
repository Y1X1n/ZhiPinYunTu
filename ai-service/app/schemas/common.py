"""通用请求 / 响应模型与共享字段校验器（DEV_STANDARDS §5.2 / §5.3）。"""

from __future__ import annotations

import math
from typing import Annotated, Any, Literal

from pydantic import BaseModel, BeforeValidator, ConfigDict, Field, StringConstraints


class ApiRequest(BaseModel):
    """AI 服务请求基类。

    - 允许透传额外字段（``extra="allow"``），兼容调用方（职位 / 简历 / 中枢服务）在契约字段之外
      附带的上下文字段；
    - 所有接口统一接受并回传 ``traceId``（DEV_STANDARDS §5.2），用于跨服务链路追踪与调用观测。
    """

    model_config = ConfigDict(extra="allow")

    traceId: str | None = Field(
        default=None,
        description="链路追踪 ID，由调用方（中枢 / 业务服务）生成并透传",
    )


class NotImplementedResponse(BaseModel):
    """未实现接口的统一响应体（HTTP 501，DEV_STANDARDS §5.2）。

    骨架阶段绝不返回编造的解析 / 评分 / 推荐结果。
    """

    code: Literal["NOT_IMPLEMENTED"] = Field(
        default="NOT_IMPLEMENTED",
        description="固定错误码 NOT_IMPLEMENTED",
    )
    message: str = Field(description="未实现说明与目标里程碑，如「M1 待实现」")
    requirement: str = Field(description="PRD 7.5 需求编号，如「AI-MTC-02」")


class ErrorResponse(BaseModel):
    """统一错误响应体（非 2xx）：``{code, message, requirement[, traceId]}``。

    错误类别与后端 50xxx / 41xxx 错误码对齐（由中枢 / 业务服务映射，见 docs/error-codes.md）：
    - ``AI_TIMEOUT`` → HTTP 504（对应 50001 模型调用超时）
    - ``AI_UPSTREAM_ERROR`` / ``AI_INVALID_OUTPUT`` → HTTP 502（模型上游失败 / 结构化输出校验失败）
    - ``AI_NOT_CONFIGURED`` → HTTP 503（未配置 DEEPSEEK_API_KEY）
    - ``KG_UNAVAILABLE`` → HTTP 503（Neo4j 连接 / 认证失败，知识图谱服务暂不可用，AI-KG-01/02）
    - ``RESUME_PARSE_FAILED`` → HTTP 422（对应 41004 简历解析失败）
    - ``VALIDATION_ERROR`` → HTTP 422（请求参数校验失败）
    """

    code: str = Field(description="错误码，如 AI_TIMEOUT / AI_UPSTREAM_ERROR / RESUME_PARSE_FAILED")
    message: str = Field(description="面向调用方的错误说明（不含密钥与内部细节）")
    requirement: str = Field(description="PRD 7.5 需求编号，如 AI-MTC-02")
    traceId: str | None = Field(default=None, description="链路追踪 ID（调用方传入时回传）")


# 已实现接口在 OpenAPI 文档中声明的通用错误响应
DEFAULT_ERROR_RESPONSES: dict[int | str, dict[str, Any]] = {
    422: {"model": ErrorResponse, "description": "请求参数校验失败 / 附件解析失败 / 非简历内容"},
    502: {"model": ErrorResponse, "description": "模型上游失败或结构化输出校验失败"},
    503: {"model": ErrorResponse, "description": "AI 服务未配置模型密钥 / 知识图谱服务暂不可用（KG_UNAVAILABLE）"},
    504: {"model": ErrorResponse, "description": "模型调用超时（已有限重试）"},
}


# 去首尾空白且非空的字符串（必填文本字段）
NonEmptyStr = Annotated[str, StringConstraints(strip_whitespace=True, min_length=1)]


def clamp_score_0_100(value: Any) -> int:
    """把任意数值型分数归整为 0-100 的整数（四舍五入并钳制到边界）。"""
    if isinstance(value, bool):
        raise ValueError("分数不能为布尔值")
    if isinstance(value, (int, float)):
        num = float(value)
    elif isinstance(value, str):
        raw = value.strip().rstrip("分").strip()
        try:
            num = float(raw)
        except ValueError as exc:
            raise ValueError(f"无法解析为分数：{value!r}") from exc
    else:
        raise ValueError("分数必须为数字")
    if math.isnan(num) or math.isinf(num):
        raise ValueError("分数必须为有限数字")
    return max(0, min(100, int(math.floor(num + 0.5))))


Score0To100 = Annotated[
    int,
    BeforeValidator(clamp_score_0_100),
    Field(ge=0, le=100, description="0-100 的整数分（四舍五入并钳制）"),
]
