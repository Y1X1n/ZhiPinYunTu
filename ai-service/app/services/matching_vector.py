"""向量召回编排（AI-MTC-01 / AI-MTC-03；M8，PRD D19 更新）。

- ``embed_items``：本地 embedding（bge-small-zh-v1.5 ONNX，512 维）→ upsert 对应 Milvus 集合；
- ``remove_vectors``：按业务类型 + id 列表删除向量；
- ``recommend``：优先用 ``queryId`` 从 sourceType 集合取向量（``queryMode=ID``）；取不到且给了
  ``queryText`` 时用文本实时向量化（``queryMode=TEXT``）；都取不到返回 ``queryMode=NONE`` 空列表；
  然后检索 targetType 集合（jobs 过滤 ``status == "PUBLISHED"``；resumes 过滤
  ``visibility == "OPEN_TO_RECOMMEND"``；city / category 可选过滤），按 score 降序返回 topK。

CPU 推理与 Milvus RPC 均为同步阻塞调用，统一通过 ``asyncio.to_thread`` 放入线程池执行，
避免阻塞 FastAPI 事件循环。错误统一为 :class:`app.core.errors.AIError`
（模型缺失 503 ``EMBEDDING_NOT_CONFIGURED``、Milvus 不可用 503 ``MILVUS_UNAVAILABLE``、推理异常 502 ``AI_UPSTREAM_ERROR``）。
"""

from __future__ import annotations

import asyncio
import logging
import time
from typing import Any

from app.schemas.matching import (
    MatchingEmbedItem,
    MatchingEmbedRemoveRequest,
    MatchingEmbedRemoveResponse,
    MatchingEmbedRequest,
    MatchingEmbedResponse,
    MatchingRecommendItem,
    MatchingRecommendRequest,
    MatchingRecommendResponse,
)
from app.services import embedding, milvus_store

logger = logging.getLogger("ai_service.matching_vector")

REQUIREMENT_EMBED = "AI-MTC-01"
REQUIREMENT_RECOMMEND = "AI-MTC-03"

# 送入 embedding 模型的文本上限（字符；请求侧允许 ≤4000，超长截断至 2000）
MAX_MODEL_TEXT_CHARS = 2000
DEFAULT_RESUME_VISIBILITY = "PRIVATE"


def _truncate_for_model(text: str) -> str:
    """去首尾空白并截断到 2000 字符再送模型。"""
    cleaned = (text or "").strip()
    return cleaned[:MAX_MODEL_TEXT_CHARS]


async def embed_items(payload: MatchingEmbedRequest) -> MatchingEmbedResponse:
    """AI-MTC-01：向量化职位 / 简历文本并写入 Milvus 对应集合。"""
    trace_id = payload.traceId
    started = time.perf_counter()
    items: list[MatchingEmbedItem] = list(payload.items)
    texts = [_truncate_for_model(item.text) for item in items]

    vectors = await asyncio.to_thread(
        embedding.embed_texts,
        texts,
        trace_id=trace_id,
        requirement=REQUIREMENT_EMBED,
    )

    job_records: list[dict[str, Any]] = []
    resume_records: list[dict[str, Any]] = []
    for item, vector in zip(items, vectors):
        if item.type == "JOB":
            job_records.append(
                {
                    "id": item.id,
                    "vector": vector,
                    "city": item.city,
                    "category": item.category,
                    "status": item.status or milvus_store.JOBS_PUBLISHED_STATUS,
                }
            )
        else:
            resume_records.append(
                {
                    "id": item.id,
                    "vector": vector,
                    "city": item.city,
                    "category": item.category,
                    "visibility": item.visibility or DEFAULT_RESUME_VISIBILITY,
                }
            )

    if job_records:
        await asyncio.to_thread(milvus_store.upsert_jobs, job_records, trace_id=trace_id)
    if resume_records:
        await asyncio.to_thread(milvus_store.upsert_resumes, resume_records, trace_id=trace_id)

    ids = [item.id for item in items]
    logger.info(
        "matching_embed requirement=%s traceId=%s provider=%s model=%s dimension=%d count=%d jobs=%d resumes=%d latencyMs=%d",
        REQUIREMENT_EMBED,
        trace_id or "-",
        embedding.PROVIDER,
        embedding.MODEL_NAME,
        embedding.DIMENSION,
        len(items),
        len(job_records),
        len(resume_records),
        int((time.perf_counter() - started) * 1000),
    )
    return MatchingEmbedResponse(
        provider=embedding.PROVIDER,
        model=embedding.MODEL_NAME,
        dimension=embedding.DIMENSION,
        count=len(items),
        ids=ids,
    )


async def remove_vectors(payload: MatchingEmbedRemoveRequest) -> MatchingEmbedRemoveResponse:
    """AI-MTC-01：按业务类型 + id 列表删除向量（集合或记录不存在视为 0）。"""
    trace_id = payload.traceId
    deleted = await asyncio.to_thread(
        milvus_store.delete,
        payload.type,
        list(payload.ids),
        trace_id=trace_id,
    )
    logger.info(
        "matching_embed_remove requirement=%s traceId=%s type=%s requested=%d deleted=%d",
        REQUIREMENT_EMBED,
        trace_id or "-",
        payload.type,
        len(payload.ids),
        deleted,
    )
    return MatchingEmbedRemoveResponse(deleted=deleted)


async def recommend(payload: MatchingRecommendRequest) -> MatchingRecommendResponse:
    """AI-MTC-03：向量召回推荐（源 → 目标），返回按相似度降序的 topK 命中。"""
    trace_id = payload.traceId
    started = time.perf_counter()
    vector: list[float] | None = None
    query_mode = "NONE"

    # 1) 优先按 queryId 取已入库向量
    if payload.queryId:
        vector = await asyncio.to_thread(
            milvus_store.get_vector,
            payload.sourceType,
            payload.queryId,
            trace_id=trace_id,
        )
        if vector is not None:
            query_mode = "ID"

    # 2) queryId 缺失或未命中，且提供了 queryText → 实时向量化
    if vector is None and payload.queryText:
        vectors = await asyncio.to_thread(
            embedding.embed_texts,
            [_truncate_for_model(payload.queryText)],
            trace_id=trace_id,
            requirement=REQUIREMENT_RECOMMEND,
        )
        vector = vectors[0]
        query_mode = "TEXT"

    # 3) 无可用查询向量 → NONE 空列表
    if vector is None:
        logger.info(
            "matching_recommend requirement=%s traceId=%s sourceType=%s targetType=%s queryId=%s queryMode=NONE latencyMs=%d",
            REQUIREMENT_RECOMMEND,
            trace_id or "-",
            payload.sourceType,
            payload.targetType,
            payload.queryId or "-",
            int((time.perf_counter() - started) * 1000),
        )
        return MatchingRecommendResponse(targetType=payload.targetType, queryMode="NONE", items=[])

    # 4) 检索目标集合（jobs: status == PUBLISHED；resumes: visibility == OPEN_TO_RECOMMEND）
    search_fn = milvus_store.search_jobs if payload.targetType == "JOB" else milvus_store.search_resumes
    hits = await asyncio.to_thread(
        search_fn,
        vector,
        payload.topK,
        city=payload.city,
        category=payload.category,
        trace_id=trace_id,
    )
    items = [
        MatchingRecommendItem(
            id=str(hit["id"]),
            score=float(hit["score"]),
            city=hit.get("city"),
            category=hit.get("category"),
        )
        for hit in hits
    ]
    logger.info(
        "matching_recommend requirement=%s traceId=%s sourceType=%s targetType=%s queryId=%s queryMode=%s topK=%d hits=%d city=%s category=%s latencyMs=%d",
        REQUIREMENT_RECOMMEND,
        trace_id or "-",
        payload.sourceType,
        payload.targetType,
        payload.queryId or "-",
        query_mode,
        payload.topK,
        len(items),
        payload.city or "-",
        payload.category or "-",
        int((time.perf_counter() - started) * 1000),
    )
    return MatchingRecommendResponse(targetType=payload.targetType, queryMode=query_mode, items=items)
