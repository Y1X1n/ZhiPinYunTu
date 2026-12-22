"""内部服务接口 Token 校验（国金人才域 AI 内部接口共用，GJ-SEC-05）。

与 ``app/routers/matching.py`` 的向量写/召回鉴权口径一致：常量时间比较 ``X-Internal-Token``，
缺失或不匹配抛 HTTP 403 ``FORBIDDEN``（requirement 由调用方按接口传入）。
"""

from __future__ import annotations

import hmac

from fastapi import Depends, Header

from app.core.config import get_settings
from app.core.errors import AIError

INTERNAL_TOKEN_HEADER = "X-Internal-Token"


def internal_guard(requirement: str):
    """路由装饰器 dependencies 用鉴权依赖：FastAPI 保证依赖先于请求体 Pydantic 校验执行。"""

    async def _dep(x_internal_token: str | None = Header(default=None, alias=INTERNAL_TOKEN_HEADER)) -> None:
        verify_internal_token(x_internal_token, requirement)

    return Depends(_dep)


def verify_internal_token(token: str | None, requirement: str) -> None:
    """校验内部 Token；失败抛 ``AIError``(403, ``FORBIDDEN``)。"""
    expected = get_settings().internal_token
    if not token or not hmac.compare_digest(token.encode("utf-8"), expected.encode("utf-8")):
        raise AIError(
            code="FORBIDDEN",
            message="无权限访问该功能",
            requirement=requirement,
            status_code=403,
        )


async def internal_token_header(
    x_internal_token: str | None = Header(default=None, alias=INTERNAL_TOKEN_HEADER),
) -> str | None:
    """FastAPI 依赖：取出请求头中的 X-Internal-Token（校验在端点内调用 verify_internal_token）。"""
    return x_internal_token
