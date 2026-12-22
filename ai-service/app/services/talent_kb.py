"""人才知识向量编排（AI-KNB-01/02/03）。

- ``embed_kb_items``：本地 ONNX ``embed_texts`` 批量编码（512 维 CLS+L2）→ ``talent_kb_vec`` 幂等 upsert；
  Milvus 不可用抛 503 ``MILVUS_UNAVAILABLE``（不谎报已同步）；
- ``remove_kb_items``：按 ``itemIds`` 或 ``packageId`` 删除，返回 ``removedCount``；Milvus 异常 503；
- ``search_kb``：先本地 ONNX 编码查询文本（ONNX 未配置抛 503 ``EMBEDDING_NOT_CONFIGURED``），
  再查 Milvus；**Milvus 连接/查询异常返回 HTTP 200 ``{items: [], retrievalMode: "DB_FALLBACK_NEEDED"}``**，不抛 500。
"""

from __future__ import annotations

import asyncio
import logging
import time
from typing import Any, Sequence

from app.schemas.talent_kb import TalentKbEmbedRequest, TalentKbRemoveRequest, TalentKbSearchRequest
from app.services import embedding, talent_milvus
from app.core.errors import AIError

logger = logging.getLogger("ai_service.talent_kb")

REQUIREMENT_EMBED = "AI-KNB-01"
REQUIREMENT_REMOVE = "AI-KNB-02"
REQUIREMENT_SEARCH = "AI-KNB-03"

MAX_MODEL_TEXT_CHARS = 2000
EMBED_BATCH_SIZE = 32


def _fit_varchar(text: str, max_bytes: int) -> str:
    """按 Milvus VARCHAR ``max_length``（UTF-8 字节上限）安全截断，避免超长触发写库失败。"""
    value = text or ""
    raw = value.encode("utf-8")
    if len(raw) <= max_bytes:
        return value
    return raw[:max_bytes].decode("utf-8", errors="ignore")


def _milvus_unavailable(requirement: str, trace_id: str | None) -> AIError:
    return AIError(
        code="MILVUS_UNAVAILABLE",
        message="向量检索服务暂不可用",
        requirement=requirement,
        status_code=503,
        trace_id=trace_id,
    )


async def _encode_texts(texts: Sequence[str], *, trace_id: str | None, requirement: str) -> list[list[float]]:
    """分批调用本地 ONNX ``embedding.embed_texts``（线程池执行，避免阻塞事件循环）。"""
    if not texts:
        return []
    vectors: list[list[float]] = []
    for start in range(0, len(texts), EMBED_BATCH_SIZE):
        batch = list(texts[start : start + EMBED_BATCH_SIZE])
        part = await asyncio.to_thread(
            embedding.embed_texts,
            batch,
            trace_id=trace_id,
            requirement=requirement,
        )
        vectors.extend(part)
    return vectors


async def embed_kb_items(payload: TalentKbEmbedRequest) -> dict[str, Any]:
    """AI-KNB-01：本地向量化并幂等 upsert 到 ``talent_kb_vec``。"""
    started = time.perf_counter()
    items = list(payload.items)
    if not items:
        return {"upsertedCount": 0, "collection": talent_milvus.COLLECTION_NAME}

    model_texts = [(item.text or "").strip()[:MAX_MODEL_TEXT_CHARS] for item in items]
    vectors = await _encode_texts(model_texts, trace_id=payload.traceId, requirement=REQUIREMENT_EMBED)

    rows: list[dict[str, Any]] = []
    for item, vector in zip(items, vectors):
        snippet_text = (item.text or "")[: talent_milvus.SNIPPET_SOURCE_CHARS]
        rows.append(
            {
                "item_pk": int(item.itemId),
                "vector": vector,
                "company_id": int(item.companyId),
                "package_id": int(payload.packageId),
                "kb_type": _fit_varchar(item.kbType or "", talent_milvus.KB_TYPE_MAX_LENGTH),
                "item_code": _fit_varchar(item.itemCode or "", talent_milvus.ITEM_CODE_MAX_LENGTH),
                "job_family": _fit_varchar(item.jobFamily or "", talent_milvus.JOB_FAMILY_MAX_LENGTH),
                "title": _fit_varchar(item.title or "", talent_milvus.TITLE_MAX_LENGTH),
                "snippet": _fit_varchar(snippet_text, talent_milvus.SNIPPET_MAX_LENGTH),
            }
        )

    try:
        upserted = await asyncio.to_thread(
            talent_milvus.upsert_items,
            rows,
            trace_id=payload.traceId,
            requirement=REQUIREMENT_EMBED,
        )
    except AIError:
        raise
    except Exception as exc:  # noqa: BLE001 - 兜底保证 Milvus 写异常不裸抛 500
        logger.warning("talent_kb_embed_unexpected traceId=%s errorType=%s", payload.traceId or "-", type(exc).__name__)
        raise _milvus_unavailable(REQUIREMENT_EMBED, payload.traceId) from None

    logger.info(
        "talent_kb_embed requirement=%s traceId=%s packageId=%d count=%d upserted=%d latencyMs=%d",
        REQUIREMENT_EMBED,
        payload.traceId or "-",
        payload.packageId,
        len(items),
        upserted,
        int((time.perf_counter() - started) * 1000),
    )
    return {"upsertedCount": int(upserted), "collection": talent_milvus.COLLECTION_NAME}


async def remove_kb_items(payload: TalentKbRemoveRequest) -> dict[str, Any]:
    """AI-KNB-02：按 ``itemIds`` 或 ``packageId`` 删除向量。"""
    try:
        removed = await asyncio.to_thread(
            talent_milvus.remove_items,
            item_ids=payload.itemIds,
            package_id=payload.packageId,
            trace_id=payload.traceId,
            requirement=REQUIREMENT_REMOVE,
        )
    except AIError:
        raise
    except Exception as exc:  # noqa: BLE001
        logger.warning("talent_kb_remove_unexpected traceId=%s errorType=%s", payload.traceId or "-", type(exc).__name__)
        raise _milvus_unavailable(REQUIREMENT_REMOVE, payload.traceId) from None

    return {"removedCount": int(removed)}


async def search_kb(payload: TalentKbSearchRequest) -> dict[str, Any]:
    """AI-KNB-03：向量检索；Milvus 故障返回 200 ``DB_FALLBACK_NEEDED``（ONNX 异常除外）。"""
    # ONNX 编码放在 Milvus try/except 之外：模型未配置（503 EMBEDDING_NOT_CONFIGURED）等异常按原样抛出
    vectors = await asyncio.to_thread(
        embedding.embed_texts,
        [(payload.queryText or "").strip()[:MAX_MODEL_TEXT_CHARS]],
        trace_id=payload.traceId,
        requirement=REQUIREMENT_SEARCH,
    )
    query_vector = vectors[0]

    try:
        hits = await asyncio.to_thread(
            talent_milvus.search,
            query_vector,
            payload.topK or 5,
            company_id=payload.companyId,
            package_id=payload.packageId,
            kb_types=payload.kbTypes,
            job_family=payload.jobFamily,
            trace_id=payload.traceId,
            requirement=REQUIREMENT_SEARCH,
        )
        items: list[dict[str, Any]] = []
        for hit in hits or []:
            items.append(
                {
                    "itemId": int(hit["itemId"]),
                    "itemCode": str(hit.get("itemCode") or ""),
                    "kbType": str(hit.get("kbType") or ""),
                    "title": str(hit.get("title") or ""),
                    "snippet": str(hit.get("snippet") or ""),
                    "score": float(hit.get("score") or 0.0),
                }
            )
        return {"items": items, "retrievalMode": "VECTOR"}
    except Exception as exc:  # noqa: BLE001 - 任何 Milvus 查询/连接异常均交 Java 降级 PG 检索
        logger.warning(
            "talent_kb_search_fallback traceId=%s companyId=%d packageId=%d errorType=%s",
            payload.traceId or "-",
            payload.companyId,
            payload.packageId,
            type(exc).__name__,
        )
        return {"items": [], "retrievalMode": "DB_FALLBACK_NEEDED"}
