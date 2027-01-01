"""AI-CCH-01 ``POST /api/ai/coach/turn`` 与 ``coach_turn_graph`` 单元测试（LLM 全部打桩，不调真实网络）。"""

from __future__ import annotations

import asyncio
from typing import Any, Callable

import pytest
from fastapi.testclient import TestClient
from langgraph.graph.state import CompiledStateGraph

from app.core.config import get_settings
from app.core.errors import LLMNotConfiguredError, LLMTimeoutError
from app.graphs.coach_turn_graph import get_coach_turn_graph, prepare_context
from app.main import app
from app.services.llm import DeepSeekClient

client = TestClient(app)
URL = "/api/ai/coach/turn"


def auth_headers() -> dict[str, str]:
    return {"X-Internal-Token": get_settings().internal_token}


@pytest.fixture(autouse=True)
def _block_real_llm(monkeypatch: pytest.MonkeyPatch) -> None:
    """兜底拦截一切未显式打桩的真实 LLM 调用。"""

    async def _forbidden(self: Any, *args: Any, **kwargs: Any) -> dict[str, Any]:
        raise AssertionError("单测禁止真实 DeepSeek 网络调用，请使用 stub")

    monkeypatch.setattr(DeepSeekClient, "chat_json", _forbidden)


def install_llm_stub(
    monkeypatch: pytest.MonkeyPatch,
    handler: Callable[[int, list[dict[str, str]], dict[str, Any]], Any],
) -> list[dict[str, Any]]:
    """按 ``chat_json`` 真实行为打桩：记录入参并按 ``response_schema`` 校验返回。"""
    calls: list[dict[str, Any]] = []

    async def fake_chat_json(self: Any, messages: list[dict[str, str]], **kwargs: Any) -> dict[str, Any]:
        index = len(calls)
        calls.append({"messages": [dict(m) for m in messages], "kwargs": dict(kwargs)})
        result = handler(index, messages, kwargs)
        schema = kwargs.get("response_schema")
        if schema is not None:
            return schema.model_validate(result).model_dump()
        return result

    monkeypatch.setattr(DeepSeekClient, "chat_json", fake_chat_json)
    return calls


def make_turn_payload() -> dict[str, Any]:
    return {
        "traceId": "trace-cch-001",
        "sessionId": 1001,
        "jobFamily": "投行",
        "positionTitle": "投行承做岗",
        "kbPackageId": 12,
        "sanitizedResume": {"alias": "候选人甲", "skills": ["财务核查"], "years": 2},
        "persona": "表达简洁保守，务实诚恳",
        "publicFacts": [
            {"factKey": "F_P1", "text": "候选人曾参与某制造业 IPO 项目，负责财务核查底稿整理。"}
        ],
        "unlockedLayers": [
            {
                "factKey": "F_IPO_S",
                "triggerTags": ["S_BACKGROUND"],
                "layerText": "该项目收入增长率约为 4.6%，团队共 3 人参与财务核查。",
            }
        ],
        "unlockedFactKeys": ["F_IPO_S"],
        "revealedFactKeys": [],
        "history": [{"role": "INTERVIEWER", "text": "你好，先简单介绍一下自己"}],
        "currentQuestion": "请介绍一下这个项目背景和你的分工",
        "candidateConcerns": [{"concernCode": "C1", "questionHint": "关注新人培养与带教机制"}],
        "knowledgeSnippets": [
            {
                "itemCode": "KB_STAR_01",
                "kbType": "STAR_METHOD",
                "title": "STAR 结构化表达",
                "content": "Situation Task Action Result 方法参考框架",
            }
        ],
        "retrievalModeHint": "VECTOR",
    }


def clean_llm_turn() -> dict[str, Any]:
    return {
        "answerText": "我参与过一个制造业 IPO 项目，主要负责财务核查底稿整理。该项目收入增长率约为 4.6%，团队共 3 人参与财务核查，我负责凭证抽查与底稿归档。",
        "candidateQuestion": "请问团队对新人的带教机制是怎样的？",
        "usedFactKeys": ["F_P1", "F_IPO_S"],
        "intentTags": ["STAR_PARTIAL"],
    }


# ---------------------------------------------------------------------------
# 鉴权与参数校验
# ---------------------------------------------------------------------------
def test_turn_missing_token_returns_403(monkeypatch: pytest.MonkeyPatch) -> None:
    calls = install_llm_stub(monkeypatch, lambda i, m, k: clean_llm_turn())
    resp = client.post(URL, json=make_turn_payload())
    assert resp.status_code == 403
    body = resp.json()
    assert body["code"] == "FORBIDDEN"
    assert body["requirement"] == "AI-CCH-01"
    assert len(calls) == 0


def test_turn_wrong_token_returns_403_even_with_invalid_body(monkeypatch: pytest.MonkeyPatch) -> None:
    calls = install_llm_stub(monkeypatch, lambda i, m, k: clean_llm_turn())
    resp = client.post(URL, json={}, headers={"X-Internal-Token": "wrong-token"})
    assert resp.status_code == 403
    assert resp.json()["code"] == "FORBIDDEN"
    assert len(calls) == 0


def test_turn_missing_current_question_returns_422(monkeypatch: pytest.MonkeyPatch) -> None:
    calls = install_llm_stub(monkeypatch, lambda i, m, k: clean_llm_turn())
    payload = make_turn_payload()
    payload.pop("currentQuestion")
    resp = client.post(URL, json=payload, headers=auth_headers())
    assert resp.status_code == 422
    body = resp.json()
    assert body["code"] == "VALIDATION_ERROR"
    assert body["requirement"] == "AI-CCH-01"
    assert len(calls) == 0


def test_turn_blank_current_question_returns_422(monkeypatch: pytest.MonkeyPatch) -> None:
    install_llm_stub(monkeypatch, lambda i, m, k: clean_llm_turn())
    payload = make_turn_payload()
    payload["currentQuestion"] = "   "
    resp = client.post(URL, json=payload, headers=auth_headers())
    assert resp.status_code == 422
    assert resp.json()["requirement"] == "AI-CCH-01"


# ---------------------------------------------------------------------------
# 正常路径、条件边与 prompt 隔离
# ---------------------------------------------------------------------------
def test_turn_success_flat_fields_and_visited_nodes(monkeypatch: pytest.MonkeyPatch) -> None:
    calls = install_llm_stub(monkeypatch, lambda i, m, k: clean_llm_turn())
    resp = client.post(URL, json=make_turn_payload(), headers=auth_headers())
    assert resp.status_code == 200, resp.text
    body = resp.json()

    expected_keys = {
        "answerText",
        "candidateQuestion",
        "usedFactKeys",
        "intentTags",
        "retrievalMode",
        "guardReport",
        "model",
        "promptVersion",
        "tokenUsage",
    }
    assert set(body.keys()) == expected_keys
    assert "4.6%" in body["answerText"]
    assert "带教机制" not in body["answerText"]  # answerText 只放回答，不混入反问
    assert body["candidateQuestion"] == "请问团队对新人的带教机制是怎样的？"
    assert set(body["usedFactKeys"]) == {"F_P1", "F_IPO_S"}
    assert body["intentTags"] == ["STAR_PARTIAL", "ASK_BACK"]  # 带反问自动补 ASK_BACK
    assert body["retrievalMode"] == "VECTOR"
    assert body["promptVersion"] == "AI-CCH-01:v1"
    assert isinstance(body["model"], str) and body["model"]

    guard = body["guardReport"]
    assert guard["visitedNodes"] == ["prepare_context", "generate_candidate_turn", "fact_boundary_guard"]
    assert guard["retryCount"] == 0
    assert guard["droppedItems"] == 0
    assert guard["warnings"] == []
    assert isinstance(guard["totalItems"], int) and guard["totalItems"] == 2

    usage = body["tokenUsage"]
    assert set(usage.keys()) == {"promptTokens", "completionTokens", "totalTokens"}
    assert all(isinstance(usage[k], int) and usage[k] > 0 for k in usage)
    assert usage["totalTokens"] == usage["promptTokens"] + usage["completionTokens"]

    assert len(calls) == 1
    assert calls[0]["kwargs"]["temperature"] == 0.3
    assert calls[0]["kwargs"]["requirement"] == "AI-CCH-01"
    assert calls[0]["kwargs"]["prompt_version"] == "AI-CCH-01:v1"


def test_turn_retrieval_mode_fallback_to_hint_or_vector(monkeypatch: pytest.MonkeyPatch) -> None:
    install_llm_stub(monkeypatch, lambda i, m, k: clean_llm_turn())
    payload = make_turn_payload()
    payload["retrievalModeHint"] = "DB_FALLBACK"
    r1 = client.post(URL, json=payload, headers=auth_headers())
    assert r1.json()["retrievalMode"] == "DB_FALLBACK"

    payload["retrievalModeHint"] = None
    r2 = client.post(URL, json=payload, headers=auth_headers())
    assert r2.json()["retrievalMode"] == "VECTOR"


def test_turn_prompt_excludes_locked_and_unlisted_text(monkeypatch: pytest.MonkeyPatch) -> None:
    calls = install_llm_stub(monkeypatch, lambda i, m, k: clean_llm_turn())
    payload = make_turn_payload()
    # 模拟调用方误带未解锁字段 / 额外字段（schema extra=ignore 且 prepare_context 白名单组装）
    payload["hiddenLayers"] = [{"factKey": "F_LOCKED", "layerText": "绝密暗号 BLUEWHALE 利润 88.8%"}]
    payload["lockedLayers"] = [{"factKey": "F_LOCKED2", "layerText": "未解锁密文 REDDRAGON"}]
    # unlockedLayers 中混入未列入 unlockedFactKeys 的层，防御性过滤不应进 prompt
    payload["unlockedLayers"].append(
        {"factKey": "F_NOT_UNLOCKED", "triggerTags": ["X"], "layerText": "越权层密文 SECRETORANGE"}
    )

    resp = client.post(URL, json=payload, headers=auth_headers())
    assert resp.status_code == 200
    all_prompt_text = "\n".join(m["content"] for m in calls[0]["messages"])
    assert "候选人曾参与某制造业 IPO 项目" in all_prompt_text  # publicFact 在 prompt
    assert "4.6%" in all_prompt_text  # 已解锁层文本在 prompt
    assert "STAR 结构化表达" in all_prompt_text  # knowledgeSnippets 作为参考方法在 prompt
    assert "BLUEWHALE" not in all_prompt_text
    assert "88.8" not in all_prompt_text
    assert "REDDRAGON" not in all_prompt_text
    assert "SECRETORANGE" not in all_prompt_text
    assert "F_NOT_UNLOCKED" not in all_prompt_text


def test_turn_empty_unlocked_fact_keys_is_fail_closed_and_hidden_layers_never_enter_prompt(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    """fail-closed：``unlockedFactKeys`` 为空时 ``unlockedLayers`` 一层都不放行（旧逻辑曾把全部层视为已解锁）。"""
    # LLM 只引用公开事实，确保若守卫触发必是数字白名单 / 层文本泄露所致
    public_only = clean_llm_turn()
    public_only["answerText"] = "我参与过一个制造业 IPO 项目，主要负责财务核查底稿整理。"
    public_only["usedFactKeys"] = ["F_P1"]
    calls = install_llm_stub(monkeypatch, lambda i, m, k: public_only)

    payload = make_turn_payload()
    payload["unlockedFactKeys"] = []
    payload["unlockedLayers"][0]["layerText"] = (
        "该项目收入增长率约为 4.6%，团队共 3 人参与财务核查，绝密暗号 PURPLEEAGLE 利润 77.7%。"
    )

    # 上下文层：fail-closed 后一层都不放行，隐藏层文本里的数字也不进入数值白名单
    context = asyncio.run(prepare_context({"payload": payload}))["contextData"]
    assert context["unlockedLayers"] == []
    assert context["allowedFactKeys"] == ["F_P1"]  # 只剩公开事实 key
    assert "4.6" not in context["allowedQuantitativeNumbers"]
    assert "77.7" not in context["allowedQuantitativeNumbers"]

    # HTTP 层：prompt 不含隐藏层文本，公开事实仍正常进入 prompt
    resp = client.post(URL, json=payload, headers=auth_headers())
    assert resp.status_code == 200, resp.text
    assert resp.json()["usedFactKeys"] == ["F_P1"]
    all_prompt_text = "\n".join(m["content"] for m in calls[0]["messages"])
    assert "候选人曾参与某制造业 IPO 项目" in all_prompt_text  # publicFacts 仍然正常进入 prompt
    assert "PURPLEEAGLE" not in all_prompt_text  # 隐藏层文本不得进入 prompt
    assert "77.7" not in all_prompt_text
    assert "团队共 3 人" not in all_prompt_text
    assert len(calls) == 1  # 守卫一次通过，未触发修复重试


# ---------------------------------------------------------------------------
# 事实边界守卫：数字 / factKey / 长度 / 手机号 / 重试与 422
# ---------------------------------------------------------------------------
def test_turn_hallucinated_number_triggers_repair_then_passes(monkeypatch: pytest.MonkeyPatch) -> None:
    bad = clean_llm_turn()
    bad["answerText"] = "该项目收入增长了 37.5%，团队扩充到 12 人，表现非常好。"

    def handler(index: int, messages: list[dict[str, str]], kwargs: dict[str, Any]) -> dict[str, Any]:
        return bad if index == 0 else clean_llm_turn()

    calls = install_llm_stub(monkeypatch, handler)
    resp = client.post(URL, json=make_turn_payload(), headers=auth_headers())
    assert resp.status_code == 200, resp.text
    body = resp.json()
    assert body["answerText"] == clean_llm_turn()["answerText"]
    assert body["guardReport"]["retryCount"] == 1
    assert body["guardReport"]["visitedNodes"] == [
        "prepare_context",
        "generate_candidate_turn",
        "fact_boundary_guard",
        "repair_candidate_turn",
        "fact_boundary_guard",
    ]
    assert len(calls) == 2  # 只修复 1 次
    repair_text = "\n".join(m["content"] for m in calls[1]["messages"])
    assert "37.5" in repair_text  # 修复 prompt 带具体失败原因（含幻觉数字）
    assert "guardFailureReasons" in repair_text


def test_turn_hallucinated_number_twice_raises_422(monkeypatch: pytest.MonkeyPatch) -> None:
    bad = clean_llm_turn()
    bad["answerText"] = "我们去年完成了 99.9% 的业绩增长。"
    calls = install_llm_stub(monkeypatch, lambda i, m, k: bad)

    resp = client.post(URL, json=make_turn_payload(), headers=auth_headers())
    assert resp.status_code == 422
    body = resp.json()
    assert body["code"] == "AI_CANDIDATE_GUARD_REJECTED"
    assert body["requirement"] == "AI-CCH-01"
    assert len(calls) == 2


def test_turn_number_normalization_and_plain_integer_allowed(monkeypatch: pytest.MonkeyPatch) -> None:
    payload = make_turn_payload()
    payload["unlockedLayers"][0]["layerText"] = "该项目增长率约为 4.60%，历时 18 个月。"
    llm_out = clean_llm_turn()
    llm_out["answerText"] = "该项目增长率为 4.6%，项目周期 18 个月，整体分 2 个方向推进，处于第 3 阶段。"

    calls = install_llm_stub(monkeypatch, lambda i, m, k: llm_out)
    resp = client.post(URL, json=payload, headers=auth_headers())
    assert resp.status_code == 200, resp.text
    body = resp.json()
    assert body["guardReport"]["retryCount"] == 0  # 4.60→4.6 去尾零匹配，2/3 无单位不误杀
    assert len(calls) == 1


def test_turn_unlisted_decimal_without_unit_rejected(monkeypatch: pytest.MonkeyPatch) -> None:
    payload = make_turn_payload()
    bad = clean_llm_turn()
    bad["answerText"] = "当时测算的内部收益率达到 8.8 左右。"  # 无单位小数也在守卫范围
    good = clean_llm_turn()

    calls = install_llm_stub(
        monkeypatch, lambda i, m, k: bad if i == 0 else good
    )
    resp = client.post(URL, json=payload, headers=auth_headers())
    assert resp.status_code == 200
    assert resp.json()["guardReport"]["retryCount"] == 1
    assert len(calls) == 2


def test_turn_out_of_bounds_fact_key_dropped_with_warning(monkeypatch: pytest.MonkeyPatch) -> None:
    out = clean_llm_turn()
    out["usedFactKeys"] = ["F_P1", "F_GHOST_HALLUCINATION"]
    install_llm_stub(monkeypatch, lambda i, m, k: out)

    resp = client.post(URL, json=make_turn_payload(), headers=auth_headers())
    assert resp.status_code == 200
    body = resp.json()
    assert body["usedFactKeys"] == ["F_P1"]
    assert "F_GHOST_HALLUCINATION" not in body["usedFactKeys"]
    assert body["guardReport"]["droppedItems"] == 1
    assert len(body["guardReport"]["warnings"]) >= 1
    assert body["guardReport"]["retryCount"] == 0


def test_turn_zero_unlocked_layers_with_non_public_key_rejected(monkeypatch: pytest.MonkeyPatch) -> None:
    payload = make_turn_payload()
    payload["unlockedLayers"] = []
    payload["unlockedFactKeys"] = []
    out = clean_llm_turn()
    out["answerText"] = "我参与了公开项目财务核查工作。"
    out["usedFactKeys"] = ["F_P1", "F_IPO_S"]  # 0 层却返回非公开 key
    calls = install_llm_stub(monkeypatch, lambda i, m, k: out)

    resp = client.post(URL, json=payload, headers=auth_headers())
    assert resp.status_code == 422
    assert resp.json()["code"] == "AI_CANDIDATE_GUARD_REJECTED"
    assert resp.json()["requirement"] == "AI-CCH-01"
    assert len(calls) == 2


def test_turn_empty_used_fact_keys_triggers_repair(monkeypatch: pytest.MonkeyPatch) -> None:
    empty_keys = clean_llm_turn()
    empty_keys["usedFactKeys"] = []
    calls = install_llm_stub(
        monkeypatch, lambda i, m, k: empty_keys if i == 0 else clean_llm_turn()
    )
    resp = client.post(URL, json=make_turn_payload(), headers=auth_headers())
    assert resp.status_code == 200
    assert resp.json()["guardReport"]["retryCount"] == 1
    assert len(calls) == 2


@pytest.mark.parametrize(
    "bad_answer",
    [
        "我的手机号是 13812345678，欢迎联系。",  # 手机号
        "",  # 空回答
        "很" * 1201,  # 超 1200 字
    ],
)
def test_turn_phone_empty_or_overlong_rejected(monkeypatch: pytest.MonkeyPatch, bad_answer: str) -> None:
    bad = clean_llm_turn()
    bad["answerText"] = bad_answer
    calls = install_llm_stub(monkeypatch, lambda i, m, k: bad)
    resp = client.post(URL, json=make_turn_payload(), headers=auth_headers())
    assert resp.status_code == 422
    assert resp.json()["code"] == "AI_CANDIDATE_GUARD_REJECTED"
    assert len(calls) == 2


def test_turn_phone_repair_success(monkeypatch: pytest.MonkeyPatch) -> None:
    bad = clean_llm_turn()
    bad["answerText"] = "电话 13987654321，其余项目经历见公开简历。"

    calls = install_llm_stub(
        monkeypatch, lambda i, m, k: bad if i == 0 else clean_llm_turn()
    )
    resp = client.post(URL, json=make_turn_payload(), headers=auth_headers())
    assert resp.status_code == 200
    assert "13987654321" not in resp.json()["answerText"]
    assert resp.json()["guardReport"]["retryCount"] == 1
    assert len(calls) == 2


def test_turn_llm_errors_mapped_via_to_ai_error(monkeypatch: pytest.MonkeyPatch) -> None:
    async def timeout_chat(self: Any, messages: Any, **kwargs: Any) -> dict[str, Any]:
        raise LLMTimeoutError("DeepSeek timeout")

    monkeypatch.setattr(DeepSeekClient, "chat_json", timeout_chat)
    r1 = client.post(URL, json=make_turn_payload(), headers=auth_headers())
    assert r1.status_code == 504
    assert r1.json()["code"] == "AI_TIMEOUT"
    assert r1.json()["requirement"] == "AI-CCH-01"

    async def no_key_chat(self: Any, messages: Any, **kwargs: Any) -> dict[str, Any]:
        raise LLMNotConfiguredError("no key")

    monkeypatch.setattr(DeepSeekClient, "chat_json", no_key_chat)
    r2 = client.post(URL, json=make_turn_payload(), headers=auth_headers())
    assert r2.status_code == 503
    assert r2.json()["code"] == "AI_NOT_CONFIGURED"


def test_turn_graph_real_compiled_and_cached() -> None:
    g1 = get_coach_turn_graph()
    g2 = get_coach_turn_graph()
    assert g1 is g2
    assert isinstance(g1, CompiledStateGraph)
    node_names = set(g1.get_graph().nodes.keys())
    assert {
        "prepare_context",
        "generate_candidate_turn",
        "fact_boundary_guard",
        "repair_candidate_turn",
        "guard_rejected",
    }.issubset(node_names)
