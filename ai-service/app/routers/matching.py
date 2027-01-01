"""职位匹配路由：向量化入库 / 删除（AI-MTC-01）、匹配评估（AI-MTC-02）、向量召回推荐（AI-MTC-03）。

- ``POST /api/ai/matching/embed``：本地 embedding（bge-small-zh-v1.5 ONNX，512 维）→ Milvus upsert；
- ``POST /api/ai/matching/embed/remove``：按业务类型 + id 列表删除向量；
- ``POST /api/ai/matching/evaluate``：DeepSeek 匹配评估（M1，保持既有实现不变）；
- ``POST /api/ai/matching/recommend``：Milvus 向量召回（queryId / queryText / city / category 过滤）。

内部鉴权（M8 安全加固 → 本次收口）：embed / embed/remove / recommend 读写共享 Milvus，evaluate 为 Hub 内部调用，
网关仅校验「任意有效 JWT」，故这四个路由均要求请求头 ``X-Internal-Token`` 与服务端配置 ``INTERNAL_TOKEN`` 一致
（不一致 / 缺失返回 403 ``FORBIDDEN``）；鉴权通过装饰器 ``dependencies=[internal_guard(...)]`` 执行，
FastAPI 保证其先于请求体 Pydantic 校验（空 body 无 token 返回 403 而非 422），端点内保留一次内联校验作为双保险。
"""

from __future__ import annotations

import hmac
from typing import Any

from fastapi import APIRouter, Body, Header
from pydantic import ValidationError

from app.core.config import get_settings
from app.core.errors import AIError
from app.core.internal_auth import internal_guard
from app.schemas.common import DEFAULT_ERROR_RESPONSES
from app.schemas.matching import (
    MatchingEmbedRemoveRequest,
    MatchingEmbedRemoveResponse,
    MatchingEmbedRequest,
    MatchingEmbedResponse,
    MatchingEvaluateRequest,
    MatchingEvaluateResponse,
    MatchingRecommendRequest,
    MatchingRecommendResponse,
)
from app.services import capabilities, matching_vector

router = APIRouter(prefix="/api/ai/matching", tags=["职位匹配 AI-MTC"])

# 服务间内部鉴权请求头（与后端服务 zpy.internal-token / INTERNAL_TOKEN 保持一致）
INTERNAL_TOKEN_HEADER = "X-Internal-Token"


def _require_internal_token(token: str | None, requirement: str) -> None:
    """校验请求头 ``X-Internal-Token`` 与服务端配置一致；缺失 / 不符 → 403 ``FORBIDDEN``。

    使用 ``hmac.compare_digest`` 做常量时间比较（按 UTF-8 字节比较，兼容非 ASCII Token）。
    """
    expected = get_settings().internal_token
    if not token or not hmac.compare_digest(token.encode("utf-8"), expected.encode("utf-8")):
        raise AIError(
            code="FORBIDDEN",
            message="无权限访问该功能",
            requirement=requirement,
            status_code=403,
        )


def _remove_validation_error(exc: ValidationError, raw: Any) -> AIError:
    """``/embed/remove`` 请求校验失败 → 422 VALIDATION_ERROR（requirement 固定 AI-MTC-01）。"""
    errors = exc.errors()
    first = errors[0] if errors else {}
    location = ".".join(str(part) for part in first.get("loc", ()))
    detail = str(first.get("msg", "参数不合法"))
    message = f"请求参数校验失败：{location + ' ' if location else ''}{detail}"[:300]
    trace_id = raw.get("traceId") if isinstance(raw, dict) and isinstance(raw.get("traceId"), str) else None
    return AIError(
        code="VALIDATION_ERROR",
        message=message,
        requirement="AI-MTC-01",
        status_code=422,
        trace_id=trace_id,
    )


@router.post(
    "/embed",
    response_model=MatchingEmbedResponse,
    responses=DEFAULT_ERROR_RESPONSES,
    summary="简历 / 岗位画像 Embedding 写入 Milvus（AI-MTC-01）",
    dependencies=[internal_guard("AI-MTC-01")],
)
async def embed_matching_vectors(
    payload: MatchingEmbedRequest,
    x_internal_token: str | None = Header(default=None, alias=INTERNAL_TOKEN_HEADER),
) -> MatchingEmbedResponse:
    """AI-MTC-01 向量化入库：本地 ONNX embedding（CLS pooling + L2 归一化，512 维）→ Milvus upsert。

    请求体：``{items:[{id, type:"JOB"|"RESUME", text, city?, category?, status?, visibility?}], traceId?}``
    （items 1-100 条；id 1-64；text 去空白非空 ≤4000，超长截断 2000 字符再送模型；
    JOB 默认 ``status="PUBLISHED"``、RESUME 默认 ``visibility="PRIVATE"``）。

    鉴权：请求头 ``X-Internal-Token`` 须与服务端配置一致，否则 403 ``FORBIDDEN``（AI-MTC-01）。
    响应：``{provider:"local", model:"bge-small-zh-v1.5", dimension:512, count, ids}``。
    错误：模型缺失 503 ``EMBEDDING_NOT_CONFIGURED``；推理异常 502 ``AI_UPSTREAM_ERROR``；
    Milvus 不可用 503 ``MILVUS_UNAVAILABLE``。
    """
    _require_internal_token(x_internal_token, "AI-MTC-01")
    return await matching_vector.embed_items(payload)


@router.post(
    "/embed/remove",
    response_model=MatchingEmbedRemoveResponse,
    responses=DEFAULT_ERROR_RESPONSES,
    summary="删除简历 / 职位向量（AI-MTC-01）",
    dependencies=[internal_guard("AI-MTC-01")],
)
async def remove_matching_vectors(
    raw: dict[str, Any] = Body(...),
    x_internal_token: str | None = Header(default=None, alias=INTERNAL_TOKEN_HEADER),
) -> MatchingEmbedRemoveResponse:
    """AI-MTC-01 向量删除：``{type:"JOB"|"RESUME", ids:[...], traceId?}``（ids 1-200 条）→ ``{"deleted": n}``。

    鉴权：请求头 ``X-Internal-Token`` 须与服务端配置一致，否则 403 ``FORBIDDEN``（AI-MTC-01）。
    集合不存在或记录不存在视为 0；校验失败 422 ``VALIDATION_ERROR``（requirement AI-MTC-01）；
    Milvus 不可用 503 ``MILVUS_UNAVAILABLE``。

    说明：本路由手动校验请求体（而非依赖全局校验处理器），使 422 错误的 requirement 归属 AI-MTC-01。
    """
    _require_internal_token(x_internal_token, "AI-MTC-01")
    try:
        payload = MatchingEmbedRemoveRequest.model_validate(raw)
    except ValidationError as exc:
        raise _remove_validation_error(exc, raw) from None
    return await matching_vector.remove_vectors(payload)


@router.post(
    "/evaluate",
    response_model=MatchingEvaluateResponse,
    responses=DEFAULT_ERROR_RESPONSES,
    summary="匹配评估（AI-MTC-02）",
    dependencies=[internal_guard("AI-MTC-02")],
)
async def evaluate_matching(payload: MatchingEvaluateRequest) -> MatchingEvaluateResponse:
    """AI-MTC-02 职位匹配评估（真实调用 DeepSeek + 服务端加权总分）。

    鉴权：Hub 内部调用，请求头 ``X-Internal-Token`` 须与服务端配置一致，否则 403 ``FORBIDDEN``（先于请求体校验）。

    输入（见 MatchingEvaluateRequest）：``{applicationId?, job:{title, description?, profile?, city?,
    category?, workType?, experience?, education?, salaryMin?, salaryMax?}, resume: object}``。

    输出：``{score, dimensions:{skill, experience, education, salary, city}, reason}``；
    总分由服务端按契约权重（技能 40%、经验 25%、学历 10%、薪资 15%、城市 10%）加权四舍五入，
    LLM 只输出各维度分与理由；缺信息维度统一取中性 60 并在 reason 说明；评估不接收性别、年龄、
    婚育、民族等歧视性字段（NFR-10）。提示词版本 ``AI-MTC-02:v1``。
    """
    return await capabilities.evaluate_matching(payload)


@router.post(
    "/recommend",
    response_model=MatchingRecommendResponse,
    responses=DEFAULT_ERROR_RESPONSES,
    summary="职位 / 候选人向量召回推荐（AI-MTC-03）",
    dependencies=[internal_guard("AI-MTC-03")],
)
async def recommend_matching(
    payload: MatchingRecommendRequest,
    x_internal_token: str | None = Header(default=None, alias=INTERNAL_TOKEN_HEADER),
) -> MatchingRecommendResponse:
    """AI-MTC-03 向量召回：``{sourceType, queryId?, queryText?, targetType, topK?, city?, category?, traceId?}``。

    鉴权：请求头 ``X-Internal-Token`` 须与服务端配置一致，否则 403 ``FORBIDDEN``（AI-MTC-03）。
    校验：``sourceType != targetType``（否则 422）、``queryId``（1-64）或 ``queryText`` 至少一个（否则 422）。
    逻辑：优先 ``queryId`` 从 sourceType 集合取向量（``queryMode="ID"``）；取不到且有 ``queryText`` →
    用 ``queryText`` 实时向量化（``queryMode="TEXT"``）；都取不到 → ``queryMode="NONE", items:[]``。
    检索 targetType 集合（jobs 过滤 ``status == "PUBLISHED"``；resumes 过滤
    ``visibility == "OPEN_TO_RECOMMEND"``；city / category 可选过滤），按 score 降序返回 topK。

    响应：``{targetType, queryMode, items:[{id, score, city, category}]}``。
    错误：模型缺失 503 ``EMBEDDING_NOT_CONFIGURED``；推理异常 502 ``AI_UPSTREAM_ERROR``；
    Milvus 不可用 503 ``MILVUS_UNAVAILABLE``。
    """
    _require_internal_token(x_internal_token, "AI-MTC-03")
    return await matching_vector.recommend(payload)
