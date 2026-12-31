"""AI-KNB-01/02/03 测试（talent_kb 路由 + 本地 ONNX + 真实 Milvus ``talent_kb_vec``）。

运行方式（ai-service 目录）：
``/e/My_project/ZhiPinYunTu/ai-service/.venv/Scripts/python.exe -m pytest tests/test_talent_kb.py -q``

真实 Milvus 测试只使用大 ``packageId``（990001 / 990002），测完清理自己的向量，
绝不触碰 ``zpy_jobs_vec``、``zpy_resumes_vec`` 等既有集合。
"""

from __future__ import annotations

from typing import Any

import pytest
from fastapi.testclient import TestClient
from pymilvus import MilvusClient

from app.core.config import get_settings
from app.core.errors import AIError
from app.main import app
from app.services import embedding, talent_milvus

client = TestClient(app)

TOKEN = get_settings().internal_token
AUTH_HEADERS = {"X-Internal-Token": TOKEN}

EMBED_URL = "/api/ai/talent-kb/embed"
REMOVE_URL = "/api/ai/talent-kb/remove"
SEARCH_URL = "/api/ai/talent-kb/search"

PKG_MAIN = 990001
PKG_OTHER = 990002
COMPANY_MAIN = 880001
COMPANY_OTHER = 880002

ITEM_DD = 990001001
ITEM_STAR = 990001002
ITEM_LONG = 990001003
ITEM_OTHER_COMPANY = 990001004
ITEM_OTHER_PKG = 990002001


def _embed_payload() -> dict[str, Any]:
    long_text = "投行业务合规与风险控制要点说明。" * 60  # ~840 汉字 > 1024 UTF-8 字节
    return {
        "traceId": "test-knb-embed-001",
        "packageId": PKG_MAIN,
        "items": [
            {
                "itemId": ITEM_DD,
                "companyId": COMPANY_MAIN,
                "itemCode": "COMP-IB-DD-001",
                "kbType": "COMPETENCY",
                "jobFamily": "投行",
                "title": "投行财务尽职调查与估值建模能力",
                "text": "投行承做人员需掌握财务尽职调查流程、收入真实性核查、现金流分析与 DCF 估值建模方法。",
            },
            {
                "itemId": ITEM_STAR,
                "companyId": COMPANY_MAIN,
                "itemCode": "STAR-BG-001",
                "kbType": "STAR_METHOD",
                "jobFamily": None,  # 通用条目：Milvus 中 job_family 存 ""
                "title": "STAR 追问法情境背景挖掘",
                "text": "面试追问先问清项目发生的情境与背景，再确认任务目标、个人行动与量化结果。",
            },
            {
                "itemId": ITEM_LONG,
                "companyId": COMPANY_MAIN,
                "itemCode": "COMP-GEN-LONG",
                "kbType": "ATTRACTION",
                "jobFamily": "投行",
                "title": "合规风控长文本条目",
                "text": long_text,
            },
        ],
    }


@pytest.fixture
def cleanup_kb_vectors():
    """测试前后仅清理本测试 packageId 的向量，不碰其它集合或其它包。"""
    yield
    for pkg in (PKG_MAIN, PKG_OTHER):
        try:
            talent_milvus.remove_items(package_id=pkg, trace_id="test-cleanup", requirement="AI-KNB-02")
        except Exception:  # noqa: BLE001 - 清理失败不掩盖测试结果
            pass


# ---------------------------------------------------------------------------
# 鉴权与参数校验
# ---------------------------------------------------------------------------


@pytest.mark.parametrize("url", [EMBED_URL, REMOVE_URL, SEARCH_URL])
@pytest.mark.parametrize("token_kind", ["missing", "wrong"])
def test_kb_endpoints_require_internal_token(url: str, token_kind: str) -> None:
    headers = {} if token_kind == "missing" else {"X-Internal-Token": "wrong-token"}
    body: dict[str, Any]
    if url == EMBED_URL:
        body = {"packageId": PKG_MAIN, "items": []}
    elif url == REMOVE_URL:
        body = {"packageId": PKG_MAIN}
    else:
        body = {"companyId": COMPANY_MAIN, "packageId": PKG_MAIN, "queryText": "尽职调查"}
    resp = client.post(url, json=body, headers=headers)
    assert resp.status_code == 403
    data = resp.json()
    assert data["code"] == "FORBIDDEN"
    expected_req = {EMBED_URL: "AI-KNB-01", REMOVE_URL: "AI-KNB-02", SEARCH_URL: "AI-KNB-03"}[url]
    assert data["requirement"] == expected_req


@pytest.mark.parametrize("body", [{}, {"itemIds": []}, {"itemIds": None}])
def test_remove_requires_item_ids_or_package_id(body: dict[str, Any]) -> None:
    resp = client.post(REMOVE_URL, json=body, headers=AUTH_HEADERS)
    assert resp.status_code == 422
    assert resp.json()["code"] == "VALIDATION_ERROR"
    assert resp.json()["requirement"] == "AI-KNB-02"


@pytest.mark.parametrize(
    "body",
    [
        {"companyId": COMPANY_MAIN, "packageId": PKG_MAIN, "queryText": "   "},
        {"companyId": COMPANY_MAIN, "packageId": PKG_MAIN},
        {
            "companyId": COMPANY_MAIN,
            "packageId": PKG_MAIN,
            "queryText": "尽职调查",
            "kbTypes": ['COMPETENCY" || "1"=="1'],
        },
        {
            "companyId": COMPANY_MAIN,
            "packageId": PKG_MAIN,
            "queryText": "尽职调查",
            "kbTypes": ["competency;drop"],
        },
    ],
)
def test_search_invalid_params_and_kb_type_injection_return_422(
    body: dict[str, Any], monkeypatch: pytest.MonkeyPatch
) -> None:
    called = {"search": False}

    def _spy_search(*args: Any, **kwargs: Any) -> list[Any]:
        called["search"] = True
        return []

    monkeypatch.setattr(talent_milvus, "search", _spy_search)
    resp = client.post(SEARCH_URL, json=body, headers=AUTH_HEADERS)
    assert resp.status_code == 422
    assert resp.json()["code"] == "VALIDATION_ERROR"
    assert called["search"] is False, "非法参数必须在进入 Milvus 检索前被拒绝"


def test_top_k_clamped_and_filter_escaped(monkeypatch: pytest.MonkeyPatch) -> None:
    captured: dict[str, Any] = {}
    monkeypatch.setattr(embedding, "embed_texts", lambda texts, **kw: [[0.01] * 512 for _ in texts])

    def _fake_search(vector: Any, top_k: int, **kwargs: Any) -> list[dict[str, Any]]:
        captured["top_k"] = top_k
        captured["kwargs"] = kwargs
        return []

    monkeypatch.setattr(talent_milvus, "search", _fake_search)
    resp = client.post(
        SEARCH_URL,
        json={
            "companyId": COMPANY_MAIN,
            "packageId": PKG_MAIN,
            "queryText": "估值建模",
            "kbTypes": ["COMPETENCY"],
            "jobFamily": '投行"\\测试',
            "topK": 99,
        },
        headers=AUTH_HEADERS,
    )
    assert resp.status_code == 200
    assert captured["top_k"] == 20
    assert captured["kwargs"]["kb_types"] == ["COMPETENCY"]

    resp2 = client.post(
        SEARCH_URL,
        json={"companyId": COMPANY_MAIN, "packageId": PKG_MAIN, "queryText": "估值建模", "topK": 0},
        headers=AUTH_HEADERS,
    )
    assert resp2.status_code == 200
    assert captured["top_k"] == 1


def test_build_kb_filter_pure_escaping() -> None:
    expr = talent_milvus.build_kb_filter(
        company_id=880001,
        package_id=990001,
        kb_types=["COMPETENCY", "STAR_METHOD", "COMPETENCY"],
        job_family='投行"A\\B',
    )
    assert "package_id == 990001" in expr
    assert "company_id == 880001" in expr
    assert 'kb_type in ["COMPETENCY", "STAR_METHOD"]' in expr
    assert '(job_family == "" || job_family == "投行\\"A\\\\B")' in expr
    with pytest.raises(ValueError):
        talent_milvus.build_kb_filter(company_id=1, package_id=2, kb_types=['X" or true'])


# ---------------------------------------------------------------------------
# Milvus 异常与降级契约
# ---------------------------------------------------------------------------


def test_embed_milvus_unavailable_returns_503(monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.setattr(embedding, "embed_texts", lambda texts, **kw: [[0.02] * 512 for _ in texts])

    def _boom(*args: Any, **kwargs: Any) -> int:
        raise RuntimeError("simulated milvus connection refused")

    monkeypatch.setattr(talent_milvus, "upsert_items", _boom)
    resp = client.post(EMBED_URL, json=_embed_payload(), headers=AUTH_HEADERS)
    assert resp.status_code == 503
    data = resp.json()
    assert data["code"] == "MILVUS_UNAVAILABLE"
    assert data["requirement"] == "AI-KNB-01"


def test_remove_milvus_unavailable_returns_503(monkeypatch: pytest.MonkeyPatch) -> None:
    def _boom(*args: Any, **kwargs: Any) -> int:
        raise AIError(
            code="MILVUS_UNAVAILABLE",
            message="向量检索服务暂不可用",
            requirement="AI-KNB-02",
            status_code=503,
        )

    monkeypatch.setattr(talent_milvus, "remove_items", _boom)
    resp = client.post(REMOVE_URL, json={"packageId": PKG_MAIN}, headers=AUTH_HEADERS)
    assert resp.status_code == 503
    assert resp.json()["code"] == "MILVUS_UNAVAILABLE"
    assert resp.json()["requirement"] == "AI-KNB-02"


@pytest.mark.parametrize("exc_kind", ["runtime", "ai_error"])
def test_search_milvus_failure_returns_200_db_fallback_needed(
    monkeypatch: pytest.MonkeyPatch, exc_kind: str
) -> None:
    # Isolate the vector-store failure. Real ONNX and Milvus run in the integration test below.
    monkeypatch.setattr(embedding, "embed_texts", lambda texts, **kw: [[0.01] * 512 for _ in texts])
    def _raise(*args: Any, **kwargs: Any) -> Any:
        if exc_kind == "ai_error":
            raise AIError(
                code="MILVUS_UNAVAILABLE",
                message="向量检索服务暂不可用",
                requirement="AI-KNB-03",
                status_code=503,
            )
        raise ConnectionError("simulated milvus grpc unavailable")

    monkeypatch.setattr(talent_milvus, "search", _raise)
    resp = client.post(
        SEARCH_URL,
        json={"companyId": COMPANY_MAIN, "packageId": PKG_MAIN, "queryText": "尽职调查", "topK": 5},
        headers=AUTH_HEADERS,
    )
    assert resp.status_code == 200
    assert resp.json() == {"items": [], "retrievalMode": "DB_FALLBACK_NEEDED"}


def test_search_onnx_not_configured_raises_503_not_fallback(monkeypatch: pytest.MonkeyPatch) -> None:
    def _no_model(*args: Any, **kwargs: Any) -> Any:
        raise AIError(
            code="EMBEDDING_NOT_CONFIGURED",
            message="向量模型未安装",
            requirement="AI-KNB-03",
            status_code=503,
        )

    monkeypatch.setattr(embedding, "embed_texts", _no_model)
    resp = client.post(
        SEARCH_URL,
        json={"companyId": COMPANY_MAIN, "packageId": PKG_MAIN, "queryText": "尽职调查"},
        headers=AUTH_HEADERS,
    )
    assert resp.status_code == 503
    assert resp.json()["code"] == "EMBEDDING_NOT_CONFIGURED"


# ---------------------------------------------------------------------------
# 真实 Milvus + 本地 ONNX 端到端实测
# ---------------------------------------------------------------------------


def test_real_milvus_onnx_embed_search_isolation_and_remove(cleanup_kb_vectors) -> None:
    # 前置清理确保幂等起点
    for pkg in (PKG_MAIN, PKG_OTHER):
        talent_milvus.remove_items(package_id=pkg, trace_id="pre-clean", requirement="AI-KNB-02")

    # 1) embed 主包 3 条 + 另一个企业同包条目 + 另一包条目（验证 company_id / package_id 隔离）
    resp = client.post(EMBED_URL, json=_embed_payload(), headers=AUTH_HEADERS)
    assert resp.status_code == 200, resp.text
    assert resp.json() == {"upsertedCount": 3, "collection": "talent_kb_vec"}

    other_company_item = {
        "packageId": PKG_MAIN,
        "items": [
            {
                "itemId": ITEM_OTHER_COMPANY,
                "companyId": COMPANY_OTHER,
                "itemCode": "COMP-IB-DD-001",
                "kbType": "COMPETENCY",
                "jobFamily": "投行",
                "title": "投行财务尽职调查与估值建模能力（他企）",
                "text": "财务尽职调查与估值建模方法（其它企业同名知识，不应跨租户命中）。",
            }
        ],
    }
    resp = client.post(EMBED_URL, json=other_company_item, headers=AUTH_HEADERS)
    assert resp.status_code == 200
    assert resp.json()["upsertedCount"] == 1

    other_pkg_item = {
        "packageId": PKG_OTHER,
        "items": [
            {
                "itemId": ITEM_OTHER_PKG,
                "companyId": COMPANY_MAIN,
                "itemCode": "COMP-IB-DD-001",
                "kbType": "COMPETENCY",
                "jobFamily": "投行",
                "title": "投行财务尽职调查（其它版本包）",
                "text": "财务尽职调查与估值建模方法（其它 packageId，不应命中）。",
            }
        ],
    }
    resp = client.post(EMBED_URL, json=other_pkg_item, headers=AUTH_HEADERS)
    assert resp.status_code == 200

    # 重复 embed 幂等覆盖（item_pk 主键不重复）
    resp = client.post(EMBED_URL, json=_embed_payload(), headers=AUTH_HEADERS)
    assert resp.status_code == 200
    assert resp.json()["upsertedCount"] == 3

    # 校验 schema 字段严格符合 §6.3
    mc = MilvusClient(uri=get_settings().milvus_uri, token=get_settings().milvus_token or None)
    desc = mc.describe_collection(collection_name=talent_milvus.COLLECTION_NAME)
    fields = {f["name"]: f for f in desc["fields"]}
    expected_fields = {
        "item_pk",
        "vector",
        "company_id",
        "package_id",
        "kb_type",
        "item_code",
        "job_family",
        "title",
        "snippet",
    }
    assert expected_fields.issubset(set(fields.keys()))
    assert fields["item_pk"]["is_primary"] is True
    assert fields["vector"]["params"]["dim"] in (512, "512")

    # 2) search：向量命中 + kb_type 过滤 + company/package 隔离
    search_resp = client.post(
        SEARCH_URL,
        json={
            "companyId": COMPANY_MAIN,
            "packageId": PKG_MAIN,
            "queryText": "财务尽职调查与估值建模",
            "kbTypes": ["COMPETENCY"],
            "jobFamily": "投行",
            "topK": 5,
        },
        headers=AUTH_HEADERS,
    )
    assert search_resp.status_code == 200, search_resp.text
    body = search_resp.json()
    assert body["retrievalMode"] == "VECTOR"
    ids = [it["itemId"] for it in body["items"]]
    assert ITEM_DD in ids, f"期望向量检索命中 {ITEM_DD}，实际 {ids}"
    assert ITEM_OTHER_COMPANY not in ids, "不得命中其它 company_id 的条目"
    assert ITEM_OTHER_PKG not in ids, "不得命中其它 package_id 的条目"
    assert ITEM_STAR not in ids, "kbTypes 过滤后不应返回 STAR_METHOD 条目"
    for item in body["items"]:
        assert set(item.keys()) >= {"itemId", "itemCode", "kbType", "title", "snippet", "score"}
        assert isinstance(item["itemId"], int)
        assert isinstance(item["kbType"], str) and item["kbType"] == "COMPETENCY"
        assert isinstance(item["score"], float)
    dd_hit = next(it for it in body["items"] if it["itemId"] == ITEM_DD)
    assert dd_hit["itemCode"] == "COMP-IB-DD-001"
    assert dd_hit["snippet"] == _embed_payload()["items"][0]["text"][:900]

    # 3) jobFamily 传非空时通用条目（job_family == ""）仍可命中；长文本 snippet 字节不超限
    generic_resp = client.post(
        SEARCH_URL,
        json={
            "companyId": COMPANY_MAIN,
            "packageId": PKG_MAIN,
            "queryText": "STAR 情境背景追问",
            "kbTypes": ["STAR_METHOD"],
            "jobFamily": "投行",
            "topK": 5,
        },
        headers=AUTH_HEADERS,
    )
    assert generic_resp.status_code == 200
    g_items = generic_resp.json()["items"]
    assert ITEM_STAR in [it["itemId"] for it in g_items], "job_family 为 '' 的通用条目应被匹配"

    long_search = client.post(
        SEARCH_URL,
        json={"companyId": COMPANY_MAIN, "packageId": PKG_MAIN, "queryText": "合规风控", "kbTypes": ["ATTRACTION"], "topK": 3},
        headers=AUTH_HEADERS,
    )
    assert long_search.status_code == 200
    long_items = long_search.json()["items"]
    if long_items:
        assert len(long_items[0]["snippet"].encode("utf-8")) <= 1024

    # jobFamily 带引号反斜杠不触发 Milvus 语法错误（转义生效）
    quote_search = client.post(
        SEARCH_URL,
        json={
            "companyId": COMPANY_MAIN,
            "packageId": PKG_MAIN,
            "queryText": "尽职调查",
            "jobFamily": '投行"\\',
            "topK": 3,
        },
        headers=AUTH_HEADERS,
    )
    assert quote_search.status_code == 200
    assert quote_search.json()["retrievalMode"] == "VECTOR"

    # 4) remove 按 itemIds 删除单条，再按 packageId 删除剩余，验证 removedCount 与删净
    rm1 = client.post(REMOVE_URL, json={"itemIds": [ITEM_DD, 999999999]}, headers=AUTH_HEADERS)
    assert rm1.status_code == 200
    assert rm1.json() == {"removedCount": 1}

    search_after_one = client.post(
        SEARCH_URL,
        json={"companyId": COMPANY_MAIN, "packageId": PKG_MAIN, "queryText": "财务尽职调查与估值建模", "topK": 10},
        headers=AUTH_HEADERS,
    )
    assert ITEM_DD not in [it["itemId"] for it in search_after_one.json()["items"]]

    rm_pkg = client.post(REMOVE_URL, json={"packageId": PKG_MAIN}, headers=AUTH_HEADERS)
    assert rm_pkg.status_code == 200
    # 主包原本 4 条（DD/STAR/LONG/他企），删掉 DD 后应剩 3 条
    assert rm_pkg.json() == {"removedCount": 3}

    search_empty = client.post(
        SEARCH_URL,
        json={"companyId": COMPANY_MAIN, "packageId": PKG_MAIN, "queryText": "财务尽职调查", "topK": 10},
        headers=AUTH_HEADERS,
    )
    assert search_empty.json() == {"items": [], "retrievalMode": "VECTOR"}

    # 清理另一包并验证旧集合未受影响仍存在
    talent_milvus.remove_items(package_id=PKG_OTHER, trace_id="post-clean", requirement="AI-KNB-02")
    all_cols = set(mc.list_collections())
    assert "zpy_jobs_vec" in all_cols and "zpy_resumes_vec" in all_cols
