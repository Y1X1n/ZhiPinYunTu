"""统一错误响应构造（DEV_STANDARDS §5.2）。

骨架阶段仅提供未实现占位响应；后续里程碑按错误体约定
``{"code":"AI_TIMEOUT","message":"...","requirement":"...","traceId":"..."}`` 扩展，
错误类别与后端 50xxx 错误码对齐（由中枢 / 业务服务映射，见 docs/error-codes.md）。
"""

from fastapi import status
from fastapi.responses import JSONResponse

from app.schemas.common import NotImplementedResponse


def not_implemented(requirement: str, message: str) -> JSONResponse:
    """构造 HTTP 501 未实现响应体 ``{"code":"NOT_IMPLEMENTED","message":"...","requirement":"..."}``。

    说明：
    - ``requirement``：PRD 7.5 需求编号（如 ``AI-MTC-02``），便于调用方与验收追溯；
    - ``message``：目标里程碑说明（如 ``M1 待实现``），明确告知该能力尚未实现。

    未实现的骨架接口一律返回本响应，绝不返回编造的解析 / 评分 / 推荐结果。
    """
    body = NotImplementedResponse(message=message, requirement=requirement)
    return JSONResponse(
        status_code=status.HTTP_501_NOT_IMPLEMENTED,
        content=body.model_dump(),
    )
