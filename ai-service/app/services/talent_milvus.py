"""人才知识向量 Milvus 封装（AI-KNB-01/02/03，collection ``talent_kb_vec``）。

设计要点（参照 ``milvus_store.py`` 已加固模式，独立连接缓存，绝不触碰 ``zpy_jobs_vec`` 等旧集合）：
- 字段严格按契约 §6.3：
  ``item_pk`` INT64 主键（= ``itemId``）、``vector`` FLOAT_VECTOR(512)、``company_id`` INT64、
  ``package_id`` INT64、``kb_type`` VARCHAR(32)、``item_code`` VARCHAR(64)、``job_family`` VARCHAR(64)、
  ``title`` VARCHAR(256)、``snippet`` VARCHAR(1024)；向量索引 ``AUTOINDEX`` / ``COSINE``，
  一致性级别 ``Strong``，创建后 ``load_collection``；
- 模块级 ``threading.RLock`` 保护建连、集合创建/加载与读写删；读写前 ``_ensure_loaded`` 兜底；
- 过滤表达式：
  - 基础过滤 ``package_id == {packageId} && company_id == {companyId}``；
  - ``kb_type in [...]`` 字面量仅允许 ``[A-Z_]``（白名单二次校验，防注入）；
  - 非空 ``jobFamily`` 拼 ``(job_family == "" || job_family == "<escaped>")``（转义反斜杠与双引号、去控制字符）；
- 所有 Milvus / 连接 / gRPC 异常统一映射为 ``AIError`` 503 ``MILVUS_UNAVAILABLE``（``search`` 由上层捕获转 200 降级）。
"""

from __future__ import annotations

import logging
import re
import threading
from typing import Any, Callable, Sequence, TypeVar

from app.core.config import get_settings
from app.core.errors import AIError

logger = logging.getLogger("ai_service.talent_milvus")

COLLECTION_NAME = "talent_kb_vec"
DIMENSION = 512

KB_TYPE_MAX_LENGTH = 32
ITEM_CODE_MAX_LENGTH = 64
JOB_FAMILY_MAX_LENGTH = 64
TITLE_MAX_LENGTH = 256
SNIPPET_MAX_LENGTH = 1024
SNIPPET_SOURCE_CHARS = 900

REQUIRED_SEARCH_OUTPUT_FIELDS = ["item_code", "kb_type", "title", "snippet"]
OUTPUT_FIELDS = ["item_code", "kb_type", "title", "snippet", "item_pk"]

DEFAULT_TIMEOUT_SECONDS = 5.0
WRITE_TIMEOUT_SECONDS = 20.0
CREATE_TIMEOUT_SECONDS = 30.0
# 删除分页循环上限：若删除未生效导致每页始终满页，最多循环该次数后告警退出，避免死循环
MAX_REMOVE_PAGES = 20

# 模块级可重入锁：_get_client 内调用 _discard_client 需要重入
_lock = threading.RLock()
_client: Any | None = None
_client_key: tuple[str, str] | None = None

T = TypeVar("T")


def _unavailable(trace_id: str | None, requirement: str) -> AIError:
    return AIError(
        code="MILVUS_UNAVAILABLE",
        message="向量检索服务暂不可用",
        requirement=requirement,
        status_code=503,
        trace_id=trace_id,
    )


def _discard_client() -> None:
    """关闭并清空缓存的 Milvus 连接（调用方持有或可重入 ``_lock``）。"""
    global _client, _client_key
    with _lock:
        client = _client
        _client = None
        _client_key = None
        if client is not None:
            try:
                client.close()
            except Exception:  # noqa: BLE001 - 关闭旧连接失败忽略
                pass


def _get_client(trace_id: str | None, requirement: str) -> Any:
    global _client, _client_key
    settings = get_settings()
    key = (settings.milvus_uri.strip(), settings.milvus_token.strip())
    with _lock:
        if _client is not None and _client_key == key:
            return _client
        _discard_client()
        try:
            from pymilvus import MilvusClient

            kwargs: dict[str, Any] = {"uri": key[0] or "http://127.0.0.1:19530"}
            if key[1]:
                kwargs["token"] = key[1]
            client = MilvusClient(timeout=DEFAULT_TIMEOUT_SECONDS, **kwargs)
        except Exception as exc:  # noqa: BLE001 - 建连失败统一 503 MILVUS_UNAVAILABLE
            logger.warning(
                "talent_milvus_connect_failed requirement=%s traceId=%s uri=%s errorType=%s",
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
    requirement: str,
    callback: Callable[[Any], T],
) -> T:
    """执行 Milvus 操作：模块级 RLock 串行保护，异常统一映射 503 ``MILVUS_UNAVAILABLE``。"""
    with _lock:
        client = _get_client(trace_id, requirement)
        try:
            return callback(client)
        except AIError:
            raise
        except Exception as exc:  # noqa: BLE001 - gRPC / Milvus / 网络异常统一 503
            logger.warning(
                "talent_milvus_call_failed requirement=%s traceId=%s op=%s errorType=%s detail=%s",
                requirement,
                trace_id or "-",
                op,
                type(exc).__name__,
                str(exc).replace("\n", " ")[:200],
            )
            _discard_client()
            raise _unavailable(trace_id, requirement) from None


def _ensure_collection(client: Any, trace_id: str | None, requirement: str) -> str:
    """幂等创建 ``talent_kb_vec``（若不存在）并确保已加载。"""
    from pymilvus import DataType

    name = COLLECTION_NAME
    if client.has_collection(collection_name=name, timeout=DEFAULT_TIMEOUT_SECONDS):
        _ensure_loaded(client, name)
        return name

    schema = client.create_schema(auto_id=False, enable_dynamic_field=False)
    schema.add_field(field_name="item_pk", datatype=DataType.INT64, is_primary=True)
    schema.add_field(field_name="vector", datatype=DataType.FLOAT_VECTOR, dim=DIMENSION)
    schema.add_field(field_name="company_id", datatype=DataType.INT64)
    schema.add_field(field_name="package_id", datatype=DataType.INT64)
    schema.add_field(field_name="kb_type", datatype=DataType.VARCHAR, max_length=KB_TYPE_MAX_LENGTH)
    schema.add_field(field_name="item_code", datatype=DataType.VARCHAR, max_length=ITEM_CODE_MAX_LENGTH)
    schema.add_field(field_name="job_family", datatype=DataType.VARCHAR, max_length=JOB_FAMILY_MAX_LENGTH)
    schema.add_field(field_name="title", datatype=DataType.VARCHAR, max_length=TITLE_MAX_LENGTH)
    schema.add_field(field_name="snippet", datatype=DataType.VARCHAR, max_length=SNIPPET_MAX_LENGTH)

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
    except Exception:  # noqa: BLE001 - 并发首次创建容错
        if not client.has_collection(collection_name=name, timeout=DEFAULT_TIMEOUT_SECONDS):
            raise
        created = False

    try:
        client.load_collection(collection_name=name, timeout=CREATE_TIMEOUT_SECONDS)
    except Exception:  # noqa: BLE001 - 已加载可忽略，交给 _ensure_loaded 再核对
        if not client.has_collection(collection_name=name, timeout=DEFAULT_TIMEOUT_SECONDS):
            raise
    _ensure_loaded(client, name)
    logger.info(
        "talent_milvus_collection_ready requirement=%s traceId=%s collection=%s created=%s dim=%d",
        requirement,
        trace_id or "-",
        name,
        created,
        DIMENSION,
    )
    return name


def _load_collection(client: Any, name: str) -> None:
    client.load_collection(collection_name=name, timeout=CREATE_TIMEOUT_SECONDS)


def _ensure_loaded(client: Any, name: str) -> None:
    try:
        state = client.get_load_state(collection_name=name, timeout=DEFAULT_TIMEOUT_SECONDS)
        state_name = str(state.get("state") if isinstance(state, dict) else state)
    except Exception:  # noqa: BLE001 - 查询状态失败交给实际操作暴露
        return
    if "Loaded" in state_name:
        return
    try:
        _load_collection(client, name)
    except Exception:  # noqa: BLE001
        pass


def _is_not_loaded_error(exc: Exception) -> bool:
    text = str(exc).lower()
    return "not loaded" in text or "not load" in text or "unloaded" in text


# ---------------------------------------------------------------------------
# 过滤表达式（纯函数，便于单测与审计）
# ---------------------------------------------------------------------------

_KB_TYPE_SAFE_RE = re.compile(r"^[A-Z_]+$")


def _escape_job_family(value: str) -> str:
    text = value.replace("\r", " ").replace("\n", " ").replace("\x00", " ").strip()
    text = text.replace("\\", "\\\\").replace('"', '\\"')
    return text


def build_kb_filter(
    *,
    company_id: int,
    package_id: int,
    kb_types: Sequence[str] | None = None,
    job_family: str | None = None,
) -> str:
    """构造 Milvus ``search`` 过滤表达式（含 package_id、company_id、可选 kb_type/job_family）。"""
    clauses: list[str] = [f"package_id == {int(package_id)} && company_id == {int(company_id)}"]

    clean_types: list[str] = []
    for raw in kb_types or []:
        if raw is None:
            continue
        text = str(raw).strip()
        if not text:
            continue
        if not _KB_TYPE_SAFE_RE.fullmatch(text):
            raise ValueError(f"非法 kb_type 字面量：{text!r}")
        if text not in clean_types:
            clean_types.append(text)
    if clean_types:
        quoted = ", ".join(f'"{t}"' for t in clean_types)
        clauses.append(f"kb_type in [{quoted}]")

    if job_family is not None and str(job_family).strip():
        escaped = _escape_job_family(str(job_family))
        clauses.append(f'(job_family == "" || job_family == "{escaped}")')

    return " && ".join(clauses)


def build_remove_filter(*, item_ids: Sequence[int] | None = None, package_id: int | None = None) -> str:
    """构造删除过滤表达式（``item_pk in [...]`` 与/或 ``package_id == ...``）。"""
    clauses: list[str] = []
    clean_ids = sorted({int(x) for x in (item_ids or []) if x is not None})
    if clean_ids:
        clauses.append("item_pk in [" + ", ".join(str(x) for x in clean_ids) + "]")
    if package_id is not None:
        clauses.append(f"package_id == {int(package_id)}")
    return " || ".join(f"({c})" for c in clauses)


# ---------------------------------------------------------------------------
# 公共 API（同步阻塞，由服务层 asyncio.to_thread 调用）
# ---------------------------------------------------------------------------


def upsert_items(
    rows: Sequence[dict[str, Any]],
    *,
    trace_id: str | None = None,
    requirement: str = "AI-KNB-01",
) -> int:
    """幂等 upsert 知识向量行（``item_pk`` 主键覆盖），返回 upsert 行数。"""
    row_list = list(rows)
    if not row_list:
        return 0

    def _do(client: Any) -> int:
        name = _ensure_collection(client, trace_id, requirement)
        _ensure_loaded(client, name)
        total = 0
        for start in range(0, len(row_list), 100):
            chunk = row_list[start : start + 100]
            result = client.upsert(collection_name=name, data=chunk, timeout=WRITE_TIMEOUT_SECONDS)
            if isinstance(result, dict):
                upserted = result.get("upsert_count")
                if isinstance(upserted, int) and upserted >= 0:
                    total += upserted
                    continue
            total += len(chunk)
        return total

    return _invoke("upsert_items", trace_id, requirement, _do)


def remove_items(
    item_ids: Sequence[int] | None = None,
    package_id: int | None = None,
    *,
    trace_id: str | None = None,
    requirement: str = "AI-KNB-02",
) -> int:
    """按 ``itemIds`` 和/或 ``packageId`` 删除向量，返回实际删除的主键条数。

    由于 Milvus 2.3+ ``delete`` 通常不返回准确 ``delete_count``，先分页查出匹配 ``item_pk``
    再按主键删除并计数（一致性级别 ``Strong``，删除后下一次查询立即可见）。
    """
    expr = build_remove_filter(item_ids=item_ids, package_id=package_id)
    if not expr:
        return 0

    def _do(client: Any) -> int:
        name = COLLECTION_NAME
        if not client.has_collection(collection_name=name, timeout=DEFAULT_TIMEOUT_SECONDS):
            return 0
        _ensure_loaded(client, name)
        removed = 0
        page_size = 10000
        for _page in range(MAX_REMOVE_PAGES):
            batch = client.query(
                collection_name=name,
                filter=expr,
                output_fields=["item_pk"],
                limit=page_size,
                timeout=DEFAULT_TIMEOUT_SECONDS,
            )
            if not batch:
                break
            pks = [int(row["item_pk"]) for row in batch if isinstance(row, dict) and row.get("item_pk") is not None]
            if not pks:
                break
            for start in range(0, len(pks), 1000):
                client.delete(
                    collection_name=name,
                    ids=pks[start : start + 1000],
                    timeout=WRITE_TIMEOUT_SECONDS,
                )
            removed += len(pks)
            if len(batch) < page_size:
                break
        else:
            # for-else：MAX_REMOVE_PAGES 页均为满页，删除可能未生效，告警后退出而非无限循环
            logger.warning(
                "talent_milvus_remove_page_cap_reached requirement=%s traceId=%s collection=%s maxPages=%d removed=%d",
                requirement,
                trace_id or "-",
                name,
                MAX_REMOVE_PAGES,
                removed,
            )
        logger.info(
            "talent_milvus_removed requirement=%s traceId=%s collection=%s removed=%d",
            requirement,
            trace_id or "-",
            name,
            removed,
        )
        return removed

    return _invoke("remove_items", trace_id, requirement, _do)


def search(
    vector: Sequence[float],
    top_k: int,
    *,
    company_id: int,
    package_id: int,
    kb_types: Sequence[str] | None = None,
    job_family: str | None = None,
    trace_id: str | None = None,
    requirement: str = "AI-KNB-03",
) -> list[dict[str, Any]]:
    """向量相似度检索（COSINE），返回按 Milvus 相似度排序的结果 dict 列表。

    集合尚不存在时返回 ``[]``（视为正常空向量结果）；连接 / 查询失败抛 503 ``MILVUS_UNAVAILABLE``，
    由上层服务捕获并转为 HTTP 200 ``DB_FALLBACK_NEEDED``。
    """
    vec = [float(x) for x in vector]
    if len(vec) != DIMENSION:
        raise ValueError(f"向量维度必须为 {DIMENSION}")
    limit = max(1, min(int(top_k), 20))
    expr = build_kb_filter(
        company_id=company_id,
        package_id=package_id,
        kb_types=kb_types,
        job_family=job_family,
    )

    def _do(client: Any) -> list[dict[str, Any]]:
        name = COLLECTION_NAME
        if not client.has_collection(collection_name=name, timeout=DEFAULT_TIMEOUT_SECONDS):
            return []
        _ensure_loaded(client, name)
        kwargs = {
            "collection_name": name,
            "data": [vec],
            "limit": limit,
            "filter": expr,
            "output_fields": OUTPUT_FIELDS,
            "search_params": {"metric_type": "COSINE"},
            "timeout": DEFAULT_TIMEOUT_SECONDS,
        }
        try:
            results = client.search(**kwargs)
        except Exception as exc:  # noqa: BLE001
            if not _is_not_loaded_error(exc):
                raise
            _load_collection(client, name)
            results = client.search(**kwargs)

        hits = results[0] if results else []
        items: list[dict[str, Any]] = []
        for hit in hits or []:
            # pymilvus 2.5 迭代 HybridHits 产出 Hit 对象（非 dict 子类但提供 .get），与 milvus_store 一致直接 .get
            if not hasattr(hit, "get"):
                continue
            entity = hit.get("entity") or {}
            raw_pk = entity.get("item_pk")
            if raw_pk is None:
                raw_pk = hit.get("id")
            try:
                item_id = int(raw_pk)
            except (TypeError, ValueError):
                continue
            try:
                score = float(hit.get("distance", 0.0))
            except (TypeError, ValueError):
                score = 0.0
            items.append(
                {
                    "itemId": item_id,
                    "itemCode": str(entity.get("item_code") or ""),
                    "kbType": str(entity.get("kb_type") or ""),
                    "title": str(entity.get("title") or ""),
                    "snippet": str(entity.get("snippet") or ""),
                    "score": score,
                }
            )
        logger.info(
            "talent_milvus_search requirement=%s traceId=%s collection=%s topK=%d hits=%d",
            requirement,
            trace_id or "-",
            name,
            limit,
            len(items),
        )
        return items

    return _invoke("search", trace_id, requirement, _do)
