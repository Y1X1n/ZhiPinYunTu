"""Milvus 向量存储封装（AI-MTC-01/03；M8，PRD D19 更新）。

约定（M8_CONTRACTS §11.1）：
- 连接：``settings.milvus_uri``（默认 ``http://127.0.0.1:19530``）；``settings.milvus_token`` 仅非空时传入；
- 集合：
  - ``zpy_jobs_vec``：``id VARCHAR(64)`` 主键、``vector FLOAT_VECTOR(512)``、``city VARCHAR(100)``、
    ``category VARCHAR(100)``、``status VARCHAR(30)``；
  - ``zpy_resumes_vec``：``id VARCHAR(64)`` 主键、``vector FLOAT_VECTOR(512)``、``city VARCHAR(100)``、
    ``category VARCHAR(100)``、``visibility VARCHAR(30)``；
  - 向量索引 COSINE（``AUTOINDEX``，Milvus 2.4.15 实测兼容），集合创建后 ``load_collection``；
  - 首次使用自动创建（幂等，并发创建容错），一致性级别 ``Strong``（写入/删除后立即可检索）；
- 过滤表达式：
  - jobs：``status == "PUBLISHED"`` + 可选 ``city == "..."`` / ``category == "..."``；
  - resumes：``visibility == "OPEN_TO_RECOMMEND"`` + 可选 ``city == "..."`` / ``category == "..."``；
  - 过滤值含引号 / 反斜杠 / 控制字符时拒绝（422 ``VALIDATION_ERROR``），避免表达式注入；
- 输出：``{id, score, city, category}``，Milvus COSINE 的 distance 即相似度，直接作 score（保留 4 位小数）；
- 错误：Milvus 不可达 / 调用异常统一映射为 :class:`AIError` ``MILVUS_UNAVAILABLE``（HTTP 503）；
  requirement 归属按操作区分：写 / 删（upsert_jobs / upsert_resumes / delete）为 AI-MTC-01，
  读 / 检索（get_vector / search_jobs / search_resumes）为 AI-MTC-03。

实现使用 ``pymilvus==2.5.18``（实测与 Milvus 2.4.15 兼容；pymilvus 3.x 在 2.4.15 上写入后不可见，故锁定 2.5.x）。
"""

from __future__ import annotations

import logging
import threading
from typing import Any, Callable, Sequence, TypeVar

from app.core.config import get_settings
from app.core.errors import AIError

logger = logging.getLogger("ai_service.milvus_store")

REQUIREMENT = "AI-MTC-03"
REQUIREMENT_EMBED = "AI-MTC-01"
T = TypeVar("T")

DIMENSION = 512
TYPE_JOB = "JOB"
TYPE_RESUME = "RESUME"

JOBS_COLLECTION = "zpy_jobs_vec"
RESUMES_COLLECTION = "zpy_resumes_vec"

JOBS_STATUS_FIELD = "status"
JOBS_PUBLISHED_STATUS = "PUBLISHED"
RESUMES_STATUS_FIELD = "visibility"
RESUMES_OPEN_VISIBILITY = "OPEN_TO_RECOMMEND"

ID_MAX_LENGTH = 64
CITY_MAX_LENGTH = 100
CATEGORY_MAX_LENGTH = 100
STATUS_MAX_LENGTH = 30

SEARCH_OUTPUT_FIELDS = ["id", "city", "category"]

DEFAULT_TIMEOUT_SECONDS = 5.0
WRITE_TIMEOUT_SECONDS = 10.0
CREATE_TIMEOUT_SECONDS = 20.0

# 过滤值中禁止出现的字符（引号 / 反斜杠 / 换行等），防止 Milvus 表达式注入
_FORBIDDEN_FILTER_CHARS = ('"', "\\", "\n", "\r", "\x00")

# 可重入锁：_get_client 在锁内调用 _discard_client 关闭旧连接（RLock 避免自锁死锁）
_client_lock = threading.RLock()
_client: Any | None = None
_client_key: tuple[str, str] | None = None


def _unavailable(trace_id: str | None, requirement: str = REQUIREMENT) -> AIError:
    return AIError(
        code="MILVUS_UNAVAILABLE",
        message="向量检索服务暂不可用",
        requirement=requirement,
        status_code=503,
        trace_id=trace_id,
    )


def _validation_error(message: str, trace_id: str | None, requirement: str = REQUIREMENT) -> AIError:
    return AIError(
        code="VALIDATION_ERROR",
        message=message,
        requirement=requirement,
        status_code=422,
        trace_id=trace_id,
    )


def _collection_for(entity_type: str) -> str:
    if entity_type == TYPE_JOB:
        return JOBS_COLLECTION
    if entity_type == TYPE_RESUME:
        return RESUMES_COLLECTION
    raise ValueError(f"unsupported entity type: {entity_type!r}")


def _status_field_for(entity_type: str) -> str:
    return JOBS_STATUS_FIELD if entity_type == TYPE_JOB else RESUMES_STATUS_FIELD


def _discard_client() -> None:
    """丢弃缓存的连接（失败后下次调用重新连接，避免坏连接持续失败）。

    在锁内清空缓存并关闭旧连接（``_client_lock`` 为 RLock，允许在 ``_get_client`` 的锁内重入调用）。
    """
    global _client, _client_key
    with _client_lock:
        client = _client
        _client = None
        _client_key = None
        if client is not None:
            try:
                client.close()
            except Exception:  # noqa: BLE001 - 关闭失败不影响主流程
                pass


def _get_client(trace_id: str | None, requirement: str = REQUIREMENT) -> Any:
    """返回（必要时创建）进程级缓存的 MilvusClient；token 仅非空时传入。

    整个「检查缓存 → 关闭旧连接 → 建连 → 写回缓存」在锁内完成，避免多线程（``asyncio.to_thread``）
    并发重复建连 / 连接泄漏 / 互相覆盖；建连失败统一映射 503 ``MILVUS_UNAVAILABLE``。
    """
    global _client, _client_key
    settings = get_settings()
    key = (settings.milvus_uri.strip(), settings.milvus_token.strip())
    with _client_lock:
        if _client is not None and _client_key == key:
            return _client

        # 配置变化或连接失效：锁内关闭旧连接后重建（RLock 可重入）
        _discard_client()
        try:
            from pymilvus import MilvusClient

            kwargs: dict[str, Any] = {"uri": key[0] or "http://127.0.0.1:19530"}
            if key[1]:
                kwargs["token"] = key[1]
            client = MilvusClient(timeout=DEFAULT_TIMEOUT_SECONDS, **kwargs)
        except Exception as exc:  # noqa: BLE001 - 连接失败统一映射 503
            logger.warning(
                "milvus_connect_failed requirement=%s traceId=%s uri=%s errorType=%s",
                requirement,
                trace_id or "-",
                key[0] or "-",
                type(exc).__name__,
            )
            raise _unavailable(trace_id, requirement) from None

        _client = client
        _client_key = key
        return client


def _invoke(
    op: str,
    trace_id: str | None,
    callback: Callable[[Any], T],
    requirement: str = REQUIREMENT,
) -> T:
    """执行 Milvus 调用并统一异常映射：业务 AIError 透传，其余一律 MILVUS_UNAVAILABLE（归属 requirement）。"""
    client = _get_client(trace_id, requirement)
    try:
        return callback(client)
    except AIError:
        raise
    except Exception as exc:  # noqa: BLE001 - Milvus / gRPC / 网络异常统一映射 503
        logger.warning(
            "milvus_call_failed requirement=%s traceId=%s op=%s errorType=%s detail=%s",
            requirement,
            trace_id or "-",
            op,
            type(exc).__name__,
            str(exc).replace("\n", " ")[:200],
        )
        _discard_client()
        raise _unavailable(trace_id, requirement) from None


def _ensure_collection(
    client: Any,
    entity_type: str,
    trace_id: str | None,
    requirement: str = REQUIREMENT,
) -> str:
    """首次使用自动创建集合并加载（幂等）；已存在直接返回集合名。"""
    from pymilvus import DataType

    name = _collection_for(entity_type)
    if client.has_collection(collection_name=name, timeout=DEFAULT_TIMEOUT_SECONDS):
        return name

    schema = client.create_schema(auto_id=False, enable_dynamic_field=False)
    schema.add_field(field_name="id", datatype=DataType.VARCHAR, is_primary=True, max_length=ID_MAX_LENGTH)
    schema.add_field(field_name="vector", datatype=DataType.FLOAT_VECTOR, dim=DIMENSION)
    schema.add_field(field_name="city", datatype=DataType.VARCHAR, max_length=CITY_MAX_LENGTH)
    schema.add_field(field_name="category", datatype=DataType.VARCHAR, max_length=CATEGORY_MAX_LENGTH)
    schema.add_field(
        field_name=_status_field_for(entity_type),
        datatype=DataType.VARCHAR,
        max_length=STATUS_MAX_LENGTH,
    )
    index_params = client.prepare_index_params()
    index_params.add_index(field_name="vector", index_type="AUTOINDEX", metric_type="COSINE")

    try:
        client.create_collection(
            collection_name=name,
            schema=schema,
            index_params=index_params,
            consistency_level="Strong",
            timeout=CREATE_TIMEOUT_SECONDS,
        )
        created = True
    except Exception:  # noqa: BLE001 - 并发创建幂等：若已被其他请求创建则视为成功
        if not client.has_collection(collection_name=name, timeout=DEFAULT_TIMEOUT_SECONDS):
            raise
        created = False

    if created:
        try:
            client.load_collection(collection_name=name, timeout=CREATE_TIMEOUT_SECONDS)
        except Exception:  # noqa: BLE001 - 已被加载时可忽略
            if not client.has_collection(collection_name=name, timeout=DEFAULT_TIMEOUT_SECONDS):
                raise
        logger.info(
            "milvus_collection_created requirement=%s traceId=%s collection=%s dimension=%d index=COSINE/AUTOINDEX",
            requirement,
            trace_id or "-",
            name,
            DIMENSION,
        )
    return name


def _is_not_loaded_error(exc: Exception) -> bool:
    text = str(exc).lower()
    return "not loaded" in text or "not load" in text or "unloaded" in text


def _load_collection(client: Any, name: str) -> None:
    client.load_collection(collection_name=name, timeout=CREATE_TIMEOUT_SECONDS)


def _ensure_loaded(client: Any, name: str) -> None:
    """兜底：集合存在但未加载（如 Milvus 重启）时尝试加载。"""
    try:
        state = client.get_load_state(collection_name=name, timeout=DEFAULT_TIMEOUT_SECONDS)
        state_name = str(state.get("state") if isinstance(state, dict) else state)
    except Exception:  # noqa: BLE001 - 状态查询失败忽略，交给实际操作报错映射
        return
    if "Loaded" in state_name:
        return
    try:
        _load_collection(client, name)
    except Exception:  # noqa: BLE001
        pass


# ---------------------------------------------------------------------------
# 记录与向量归一
# ---------------------------------------------------------------------------
def _normalize_vector(vector: Any, trace_id: str | None, requirement: str = REQUIREMENT) -> list[float]:
    try:
        values = [float(x) for x in vector]
    except (TypeError, ValueError):
        raise _validation_error("向量必须为数值列表", trace_id, requirement) from None
    if len(values) != DIMENSION:
        raise _validation_error(f"向量维度必须为 {DIMENSION}", trace_id, requirement)
    return values


def _normalize_record(
    entity_type: str,
    record: dict[str, Any],
    trace_id: str | None,
    requirement: str = REQUIREMENT,
) -> dict[str, Any]:
    """把业务记录整理为 Milvus 行（字符串字段非空、长度钳制到 schema 上限）。"""
    raw_id = record.get("id")
    record_id = str(raw_id).strip() if raw_id is not None else ""
    if not record_id or len(record_id) > ID_MAX_LENGTH:
        raise _validation_error("向量记录 id 不合法（长度需为 1-64）", trace_id, requirement)

    vector = _normalize_vector(record.get("vector"), trace_id, requirement)
    city = str(record.get("city") or "").strip()[:CITY_MAX_LENGTH]
    category = str(record.get("category") or "").strip()[:CATEGORY_MAX_LENGTH]

    row: dict[str, Any] = {
        "id": record_id,
        "vector": vector,
        "city": city,
        "category": category,
    }
    if entity_type == TYPE_JOB:
        status = str(record.get("status") or JOBS_PUBLISHED_STATUS).strip() or JOBS_PUBLISHED_STATUS
        row[JOBS_STATUS_FIELD] = status[:STATUS_MAX_LENGTH]
    else:
        visibility = str(record.get("visibility") or "PRIVATE").strip() or "PRIVATE"
        row[RESUMES_STATUS_FIELD] = visibility[:STATUS_MAX_LENGTH]
    return row


def _literal(value: str, field: str, trace_id: str | None, requirement: str = REQUIREMENT) -> str:
    """校验并返回过滤表达式中的字符串字面量值（拒绝引号 / 反斜杠 / 控制字符）。"""
    text = str(value).strip()
    if any(ch in text for ch in _FORBIDDEN_FILTER_CHARS):
        raise _validation_error(f"筛选条件 {field} 包含非法字符", trace_id, requirement)
    if len(text) > max(CITY_MAX_LENGTH, CATEGORY_MAX_LENGTH):
        raise _validation_error(f"筛选条件 {field} 过长", trace_id, requirement)
    return text


def _build_filter(
    entity_type: str,
    city: str | None,
    category: str | None,
    trace_id: str | None,
    requirement: str = REQUIREMENT,
) -> str:
    base = JOBS_PUBLISHED_STATUS if entity_type == TYPE_JOB else RESUMES_OPEN_VISIBILITY
    clauses = [f'{_status_field_for(entity_type)} == "{base}"']
    if city is not None and str(city).strip():
        clauses.append(f'city == "{_literal(city, "city", trace_id, requirement)}"')
    if category is not None and str(category).strip():
        clauses.append(f'category == "{_literal(category, "category", trace_id, requirement)}"')
    return " and ".join(clauses)


# ---------------------------------------------------------------------------
# 公共 API
# ---------------------------------------------------------------------------
def upsert_jobs(records: Sequence[dict[str, Any]], *, trace_id: str | None = None) -> int:
    """写入 / 覆盖职位向量（``zpy_jobs_vec``，AI-MTC-01），返回写入条数。"""
    if not records:
        return 0
    rows = [_normalize_record(TYPE_JOB, record, trace_id, REQUIREMENT_EMBED) for record in records]
    return _invoke(
        "upsert_jobs",
        trace_id,
        lambda client: _upsert(client, TYPE_JOB, rows, trace_id, REQUIREMENT_EMBED),
        requirement=REQUIREMENT_EMBED,
    )


def upsert_resumes(records: Sequence[dict[str, Any]], *, trace_id: str | None = None) -> int:
    """写入 / 覆盖简历向量（``zpy_resumes_vec``，AI-MTC-01），返回写入条数。"""
    if not records:
        return 0
    rows = [_normalize_record(TYPE_RESUME, record, trace_id, REQUIREMENT_EMBED) for record in records]
    return _invoke(
        "upsert_resumes",
        trace_id,
        lambda client: _upsert(client, TYPE_RESUME, rows, trace_id, REQUIREMENT_EMBED),
        requirement=REQUIREMENT_EMBED,
    )


def _upsert(
    client: Any,
    entity_type: str,
    rows: list[dict[str, Any]],
    trace_id: str | None,
    requirement: str = REQUIREMENT,
) -> int:
    name = _ensure_collection(client, entity_type, trace_id, requirement)
    # 集合已存在但未加载（如 Milvus 重启 / 集合被卸载）时先加载，与 delete / get / search 一致
    _ensure_loaded(client, name)
    result = client.upsert(collection_name=name, data=rows, timeout=WRITE_TIMEOUT_SECONDS)
    if isinstance(result, dict):
        upserted = result.get("upsert_count")
        if isinstance(upserted, int) and upserted >= 0:
            return upserted
    return len(rows)


def delete(entity_type: str, ids: Sequence[str], *, trace_id: str | None = None) -> int:
    """按主键删除向量（AI-MTC-01）；集合不存在或 id 不存在视为 0，返回实际删除条数。"""
    clean_ids = list(dict.fromkeys(str(item).strip() for item in ids if str(item).strip()))
    if not clean_ids:
        return 0
    return _invoke(
        "delete",
        trace_id,
        lambda client: _delete(client, entity_type, clean_ids, trace_id, REQUIREMENT_EMBED),
        requirement=REQUIREMENT_EMBED,
    )


def _delete(
    client: Any,
    entity_type: str,
    ids: list[str],
    trace_id: str | None,
    requirement: str = REQUIREMENT,
) -> int:
    name = _collection_for(entity_type)
    if not client.has_collection(collection_name=name, timeout=DEFAULT_TIMEOUT_SECONDS):
        return 0
    _ensure_loaded(client, name)
    existing_rows = client.get(
        collection_name=name,
        ids=ids,
        output_fields=["id"],
        timeout=DEFAULT_TIMEOUT_SECONDS,
    )
    existing_ids = [str(row.get("id")) for row in existing_rows if row.get("id") is not None]
    if not existing_ids:
        return 0
    result = client.delete(collection_name=name, ids=existing_ids, timeout=WRITE_TIMEOUT_SECONDS)
    logger.info(
        "milvus_deleted requirement=%s traceId=%s collection=%s requested=%d existing=%d deleteCount=%s",
        requirement,
        trace_id or "-",
        name,
        len(ids),
        len(existing_ids),
        result.get("delete_count") if isinstance(result, dict) else "-",
    )
    return len(existing_ids)


def get_vector(entity_type: str, entity_id: str, *, trace_id: str | None = None) -> list[float] | None:
    """按主键取回向量；集合或记录不存在返回 None。"""
    clean_id = str(entity_id).strip()
    if not clean_id:
        return None
    return _invoke(
        "get_vector",
        trace_id,
        lambda client: _get_vector(client, entity_type, clean_id, trace_id),
        requirement=REQUIREMENT,
    )


def _get_vector(client: Any, entity_type: str, entity_id: str, trace_id: str | None) -> list[float] | None:
    name = _collection_for(entity_type)
    if not client.has_collection(collection_name=name, timeout=DEFAULT_TIMEOUT_SECONDS):
        return None
    _ensure_loaded(client, name)
    try:
        rows = client.get(
            collection_name=name,
            ids=[entity_id],
            output_fields=["vector"],
            timeout=DEFAULT_TIMEOUT_SECONDS,
        )
    except Exception as exc:
        if not _is_not_loaded_error(exc):
            raise
        _load_collection(client, name)
        rows = client.get(
            collection_name=name,
            ids=[entity_id],
            output_fields=["vector"],
            timeout=DEFAULT_TIMEOUT_SECONDS,
        )
    if not rows:
        return None
    raw = rows[0].get("vector")
    if raw is None:
        return None
    try:
        return [float(x) for x in raw]
    except (TypeError, ValueError):
        return None


def search_jobs(
    vector: Sequence[float],
    top_k: int,
    *,
    city: str | None = None,
    category: str | None = None,
    trace_id: str | None = None,
) -> list[dict[str, Any]]:
    """职位向量检索：过滤 ``status == "PUBLISHED"``（+ 可选 city / category），返回按 score 降序结果。"""
    return _invoke(
        "search_jobs",
        trace_id,
        lambda client: _search(client, TYPE_JOB, vector, top_k, city, category, trace_id, REQUIREMENT),
        requirement=REQUIREMENT,
    )


def search_resumes(
    vector: Sequence[float],
    top_k: int,
    *,
    city: str | None = None,
    category: str | None = None,
    trace_id: str | None = None,
) -> list[dict[str, Any]]:
    """简历向量检索：过滤 ``visibility == "OPEN_TO_RECOMMEND"``（+ 可选 city / category），按 score 降序。"""
    return _invoke(
        "search_resumes",
        trace_id,
        lambda client: _search(client, TYPE_RESUME, vector, top_k, city, category, trace_id, REQUIREMENT),
        requirement=REQUIREMENT,
    )


def _search(
    client: Any,
    entity_type: str,
    vector: Sequence[float],
    top_k: int,
    city: str | None,
    category: str | None,
    trace_id: str | None,
    requirement: str = REQUIREMENT,
) -> list[dict[str, Any]]:
    vec = _normalize_vector(vector, trace_id, requirement)
    limit = max(1, min(int(top_k), 50))
    expr = _build_filter(entity_type, city, category, trace_id, requirement)
    name = _ensure_collection(client, entity_type, trace_id, requirement)
    _ensure_loaded(client, name)
    search_params = {"metric_type": "COSINE"}
    try:
        results = client.search(
            collection_name=name,
            data=[vec],
            limit=limit,
            filter=expr,
            output_fields=SEARCH_OUTPUT_FIELDS,
            search_params=search_params,
            timeout=DEFAULT_TIMEOUT_SECONDS,
        )
    except Exception as exc:
        if not _is_not_loaded_error(exc):
            raise
        _load_collection(client, name)
        results = client.search(
            collection_name=name,
            data=[vec],
            limit=limit,
            filter=expr,
            output_fields=SEARCH_OUTPUT_FIELDS,
            search_params=search_params,
            timeout=DEFAULT_TIMEOUT_SECONDS,
        )

    hits = results[0] if results else []
    items: list[dict[str, Any]] = []
    for hit in hits or []:
        entity = hit.get("entity") or {}
        hit_id = hit.get("id")
        if hit_id is None:
            hit_id = entity.get("id")
        try:
            score = round(float(hit.get("distance")), 4)
        except (TypeError, ValueError):
            score = 0.0
        items.append(
            {
                "id": str(hit_id),
                "score": score,
                "city": entity.get("city") or None,
                "category": entity.get("category") or None,
            }
        )
    logger.info(
        "milvus_search requirement=%s traceId=%s collection=%s filter=%s topK=%d hits=%d",
        requirement,
        trace_id or "-",
        name,
        expr,
        limit,
        len(items),
    )
    return items


def count_rows(entity_type: str, *, trace_id: str | None = None) -> int:
    """统计集合当前行数（诊断 / 验收用）；集合不存在返回 0。"""
    return _invoke("count_rows", trace_id, lambda client: _count_rows(client, entity_type))


def _count_rows(client: Any, entity_type: str) -> int:
    name = _collection_for(entity_type)
    if not client.has_collection(collection_name=name, timeout=DEFAULT_TIMEOUT_SECONDS):
        return 0
    rows = client.query(
        collection_name=name,
        filter="",
        output_fields=["count(*)"],
        timeout=DEFAULT_TIMEOUT_SECONDS,
    )
    if not rows:
        return 0
    first = rows[0] if isinstance(rows[0], dict) else {}
    value = first.get("count(*)")
    try:
        return int(value)
    except (TypeError, ValueError):
        return 0
