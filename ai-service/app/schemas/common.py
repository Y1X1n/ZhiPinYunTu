"""通用请求 / 响应模型：骨架阶段共享的链路追踪基类与未实现响应体。"""

from typing import Literal

from pydantic import BaseModel, ConfigDict, Field


class ApiRequest(BaseModel):
    """AI 服务请求占位基类。

    - 骨架阶段所有字段可选、且允许透传额外字段（``extra="allow"``），正式请求字段在对应里程碑
      按 PRD 需求补齐并收紧校验（DEV_STANDARDS §5.3：结构化输入用 pydantic 校验）；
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
