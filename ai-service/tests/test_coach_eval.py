"""AI-CCH-02 ``POST /api/ai/coach/evaluate`` 与 ``coach_eval_graph`` 单元测试（LLM 打桩）。"""

from __future__ import annotations

from decimal import Decimal, ROUND_HALF_UP
from typing import Any, Callable

import pytest
from fastapi.testclient import TestClient
from langgraph.graph.state import CompiledStateGraph

from app.core.config import get_settings
from app.core.errors import LLMNotConfiguredError, LLMUpstreamError
from app.graphs.coach_eval_graph import get_coach_eval_graph
from app.main import app
from app.services.llm import DeepSeekClient

client = TestClient(app)
URL = "/api/ai/coach/evaluate"

# 真实逐字子串（面试官原话）
Q1 = "请介绍一下你最近参与的投行项目"
Q1B = "重点说说你的个人分工"
Q2 = "那你在项目中具体采取了哪些核查行动"
Q2B = "有什么量化结果"

# 不合法 quote
Q_FROM_CANDIDATE = "收入增长率是 4.6%"  # 只在 candidateText 中
Q_NOT_IN_TEXT = "你在这个项目里到底做了什么贡献"  # 编造
Q_TOO_SHORT = "投行"  # 长度 <4
Q_SPLICED = "请介绍一下...个人分工"  # 非连续拼接


def auth_headers() -> dict[str, str]:
    return {"X-Internal-Token": get_settings().internal_token}


@pytest.fixture(autouse=True)
def _block_real_llm(monkeypatch: pytest.MonkeyPatch) -> None:
    async def _forbidden(self: Any, *args: Any, **kwargs: Any) -> dict[str, Any]:
        raise AssertionError("单测禁止真实 DeepSeek 网络调用，请使用 stub")

    monkeypatch.setattr(DeepSeekClient, "chat_json", _forbidden)


def install_llm_stub(
    monkeypatch: pytest.MonkeyPatch,
    handler: Callable[[int, list[dict[str, str]], dict[str, Any]], Any],
) -> list[dict[str, Any]]:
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


def make_rubric(
    code: str,
    dim: str,
    label: str,
    *,
    item_code: str = "KB_ITEM",
    content: str = "知识条目内容",
) -> dict[str, Any]:
    return {
        "checkpointCode": code,
        "dimensionCode": dim,
        "label": label,
        "itemCode": item_code,
        "content": content,
        "anchorLevels": {"1": "差", "2": "较弱", "3": "一般", "4": "良好", "5": "优秀"},
        "weight": 1,
    }


def make_eval_payload() -> dict[str, Any]:
    return {
        "traceId": "trace-cch-eval-001",
        "sessionId": 1001,
        "kbPackageId": 12,
        "turns": [
            {
                "turnNo": 1,
                "interviewerText": "请介绍一下你最近参与的投行项目，重点说说你的个人分工。",
                "candidateText": "我负责财务核查，收入增长率是 4.6%。",
                "candidateQuestion": "团队对新人的培养机制如何？",
                "ruleTags": ["S_BACKGROUND"],
            },
            {
                "turnNo": 2,
                "interviewerText": "那你在项目中具体采取了哪些核查行动，有什么量化结果？",
                "candidateText": "我抽查了凭证并做了管理层访谈。",
                "candidateQuestion": None,
                "ruleTags": ["A_ACTION"],
            },
        ],
        "scenarioSnapshot": {"scenarioName": "投行承做初面识人", "jobFamily": "投行"},
        "rubricItems": [
            make_rubric("CP_1", "STAR_PROBE", "个人行动深挖", item_code="KB_A", content="追问个人行动与分工"),
            make_rubric("CP_2", "STAR_PROBE", "量化结果核实", item_code="KB_R", content="追问可量化结果数据"),
            make_rubric("CP_3", "COVERAGE", "项目背景覆盖", item_code="KB_B", content="询问项目背景与业务场景全貌"),
        ],
        "ruleConfigSnapshot": {
            "weights": {"COVERAGE": 25, "STAR_PROBE": 60, "QUESTION_QUALITY": 15},
            "dimensionNames": {"COVERAGE": "岗位考察覆盖与规划"},
            "anchorLevelScores": {"1": 20, "2": 40, "3": 60, "4": 80, "5": 100},
            "dimensionDeductions": {"STAR_PROBE": 0},
            "forbiddenLabelPhrases": [],
        },
    }


def clean_eval_output() -> dict[str, Any]:
    return {
        "checkpoints": [
            {
                "checkpointCode": "CP_1",
                "coverageStatus": "PROBED",
                "anchorLevel": 4,
                "strengths": "追问了个人分工",
                "gaps": "",
                "evidence": [{"turnNo": 1, "quote": Q1B}],
                "suggestedFollowUp": "能再讲讲你具体做了什么吗？",
            },
            {
                "checkpointCode": "CP_2",
                "coverageStatus": "EVIDENCED",
                "anchorLevel": 5,
                "strengths": "追问了量化结果",
                "gaps": "",
                "evidence": [{"turnNo": 2, "quote": Q2B}],
                "suggestedFollowUp": "结果数据能否再核实来源？",
            },
            {
                "checkpointCode": "CP_3",
                "coverageStatus": "PROBED",
                "anchorLevel": 3,
                "strengths": "询问了项目背景",
                "gaps": "",
                "evidence": [{"turnNo": 1, "quote": Q1}],
                "suggestedFollowUp": "项目业务场景可以再介绍一下吗？",
            },
        ],
        "strengths": ["提问结构清晰", "能围绕 STAR 追问"],
        "improvementSuggestions": [
            {"title": "补充闭环确认", "detail": "阶段小结时可复述候选人要点确认", "evidence": [{"turnNo": 2, "quote": Q2}]}
        ],
        "attractionFeedback": {
            "summary": "对候选人培养顾虑回应不足",
            "answeredConcerns": [],
            "unansweredConcerns": ["新人培养与带教机制"],
        },
        "summary": "面试官整体提问有条理，部分考察点追问到位。",
    }


# ---------------------------------------------------------------------------
# 鉴权与外层 schema
# ---------------------------------------------------------------------------
def test_eval_missing_token_returns_403(monkeypatch: pytest.MonkeyPatch) -> None:
    calls = install_llm_stub(monkeypatch, lambda i, m, k: clean_eval_output())
    resp = client.post(URL, json=make_eval_payload())
    assert resp.status_code == 403
    assert resp.json()["code"] == "FORBIDDEN"
    assert resp.json()["requirement"] == "AI-CCH-02"
    assert len(calls) == 0


def test_eval_wrong_token_returns_403_with_bad_body(monkeypatch: pytest.MonkeyPatch) -> None:
    calls = install_llm_stub(monkeypatch, lambda i, m, k: clean_eval_output())
    resp = client.post(URL, json={}, headers={"X-Internal-Token": "bad"})
    assert resp.status_code == 403
    assert resp.json()["code"] == "FORBIDDEN"
    assert len(calls) == 0


def test_eval_success_flat_response_and_single_pass_nodes(monkeypatch: pytest.MonkeyPatch) -> None:
    calls = install_llm_stub(monkeypatch, lambda i, m, k: clean_eval_output())
    resp = client.post(URL, json=make_eval_payload(), headers=auth_headers())
    assert resp.status_code == 200, resp.text
    body = resp.json()

    expected_outer = {
        "overallScore",
        "dimensionScores",
        "checkpoints",
        "missedCheckpoints",
        "strengths",
        "improvementSuggestions",
        "attractionFeedback",
        "summary",
        "guardReport",
        "model",
        "promptVersion",
    }
    assert set(body.keys()) == expected_outer  # 平铺，不嵌套 report
    assert "report" not in body
    assert body["promptVersion"] == "AI-CCH-02:v1"
    assert isinstance(body["model"], str) and body["model"]

    # checkpoints 11 个字段齐全
    expected_cp_keys = {
        "checkpointCode",
        "dimensionCode",
        "label",
        "coverageStatus",
        "anchorLevel",
        "anchorScore",
        "insufficientEvidence",
        "strengths",
        "gaps",
        "evidence",
        "suggestedFollowUp",
    }
    assert [c["checkpointCode"] for c in body["checkpoints"]] == ["CP_1", "CP_2", "CP_3"]
    for cp in body["checkpoints"]:
        assert set(cp.keys()) == expected_cp_keys
        assert isinstance(cp["evidence"], list)

    assert body["missedCheckpoints"] == []  # 无 MISSING / MENTIONED
    assert set(body["attractionFeedback"].keys()) == {"summary", "answeredConcerns", "unansweredConcerns"}
    assert body["attractionFeedback"]["unansweredConcerns"] == ["新人培养与带教机制"]

    guard = body["guardReport"]
    assert guard["visitedNodes"] == ["prepare_rubrics", "assess_dimensions", "evidence_guard", "compute_scores"]
    assert guard["retryCount"] == 0
    assert guard["droppedItems"] == 0
    assert guard["totalItems"] == 3

    assert len(calls) == 1
    assert calls[0]["kwargs"]["temperature"] == 0.1
    assert calls[0]["kwargs"]["requirement"] == "AI-CCH-02"
    assert calls[0]["kwargs"]["prompt_version"] == "AI-CCH-02:v1"


# ---------------------------------------------------------------------------
# 证据守卫：篡改剔除、降级 MISSING、条件边 repair 一次
# ---------------------------------------------------------------------------
def test_eval_quote_tamper_triggers_repair_and_repair_fixes(monkeypatch: pytest.MonkeyPatch) -> None:
    first = clean_eval_output()
    # CP_1 混入 1 条非原文 quote；CP_2 只有 1 条候选人回答中的 quote（非 interviewerText）
    first["checkpoints"][0]["evidence"] = [
        {"turnNo": 1, "quote": Q1B},
        {"turnNo": 1, "quote": Q_NOT_IN_TEXT},
    ]
    first["checkpoints"][1]["evidence"] = [{"turnNo": 1, "quote": Q_FROM_CANDIDATE}]

    calls = install_llm_stub(
        monkeypatch, lambda i, m, k: first if i == 0 else clean_eval_output()
    )
    resp = client.post(URL, json=make_eval_payload(), headers=auth_headers())
    assert resp.status_code == 200, resp.text
    body = resp.json()
    assert len(calls) == 2  # 修复恰好 1 次
    assert body["guardReport"]["retryCount"] == 1
    assert body["guardReport"]["visitedNodes"] == [
        "prepare_rubrics",
        "assess_dimensions",
        "evidence_guard",
        "repair_assessment",
        "evidence_guard",
        "compute_scores",
    ]
    # 修复后二次守卫干净 → droppedItems 为 0
    assert body["guardReport"]["droppedItems"] == 0
    assert body["checkpoints"][0]["coverageStatus"] == "PROBED"
    # 修复 prompt 中带有具体失败原因
    repair_prompt = "\n".join(m["content"] for m in calls[1]["messages"])
    assert "guardFailureReasons" in repair_prompt
    assert "CP_2" in repair_prompt


def test_eval_still_invalid_after_repair_sanitized_no_422(monkeypatch: pytest.MonkeyPatch) -> None:
    dirty = clean_eval_output()
    # CP_1：1 条真 + 1 条假 → 剔除假的后仍 PROBED
    dirty["checkpoints"][0]["evidence"] = [
        {"turnNo": 1, "quote": Q1B},
        {"turnNo": 1, "quote": Q_TOO_SHORT},  # 长度<4 即使在原文中也不合法
    ]
    # CP_2：只有候选人文本 quote → 过滤后空 → 强制 MISSING，anchorLevel 保持 5 但得分 0
    dirty["checkpoints"][1]["coverageStatus"] = "EVIDENCED"
    dirty["checkpoints"][1]["anchorLevel"] = 5
    dirty["checkpoints"][1]["evidence"] = [{"turnNo": 1, "quote": Q_FROM_CANDIDATE}]
    # CP_3：LLM 漏返 → 代码补齐 MISSING

    def handler(index: int, m: Any, k: Any) -> dict[str, Any]:
        out = dirty if index == 0 else {
            "checkpoints": dirty["checkpoints"][:2],
            "strengths": dirty["strengths"],
            "improvementSuggestions": [],
            "attractionFeedback": dirty["attractionFeedback"],
            "summary": dirty["summary"],
        }
        return out

    calls = install_llm_stub(monkeypatch, handler)
    resp = client.post(URL, json=make_eval_payload(), headers=auth_headers())
    assert resp.status_code == 200, resp.text  # 二次仍不合规不抛错，守卫兜底清洗
    body = resp.json()
    assert len(calls) == 2  # 绝不调第 3 次 LLM
    assert body["guardReport"]["retryCount"] == 1
    assert body["guardReport"]["droppedItems"] >= 2
    assert body["guardReport"]["visitedNodes"] == [
        "prepare_rubrics",
        "assess_dimensions",
        "evidence_guard",
        "repair_assessment",
        "evidence_guard",
        "compute_scores",
    ]

    cps = {c["checkpointCode"]: c for c in body["checkpoints"]}
    assert set(cps.keys()) == {"CP_1", "CP_2", "CP_3"}
    assert cps["CP_1"]["coverageStatus"] == "PROBED"
    assert cps["CP_1"]["evidence"] == [{"turnNo": 1, "quote": Q1B}]
    assert cps["CP_2"]["coverageStatus"] == "MISSING"
    assert cps["CP_2"]["insufficientEvidence"] is True
    assert cps["CP_2"]["anchorLevel"] == 5  # 保持 anchorLevel
    assert cps["CP_2"]["anchorScore"] == 0.0  # MISSING 得分按 0
    assert cps["CP_2"]["evidence"] == []
    assert cps["CP_3"]["coverageStatus"] == "MISSING"
    assert cps["CP_3"]["anchorLevel"] == 1
    assert cps["CP_3"]["insufficientEvidence"] is True

    # missedCheckpoints：CP_2(MISSING 因降级)、CP_3(代码补齐，content 兜底 suggestedQuestion)
    missed_codes = {m["checkpointCode"] for m in body["missedCheckpoints"]}
    assert "CP_2" in missed_codes and "CP_3" in missed_codes
    m_cp3 = next(m for m in body["missedCheckpoints"] if m["checkpointCode"] == "CP_3")
    assert m_cp3["suggestedQuestion"] == "询问项目背景与业务场景全貌"
    assert m_cp3["itemCode"] == "KB_B"

    # 维度分只按清洗后的结果计算：STAR_PROBE = CP_1(80) + CP_2(0) 平均 = 40.0
    star_dim = next(d for d in body["dimensionScores"] if d["dimensionCode"] == "STAR_PROBE")
    assert star_dim["rawScore"] == 40.0
    assert star_dim["adjustedScore"] == 40.0


def test_eval_missing_status_forces_empty_evidence_without_repair(monkeypatch: pytest.MonkeyPatch) -> None:
    out = clean_eval_output()
    out["checkpoints"][2]["coverageStatus"] = "MISSING"
    out["checkpoints"][2]["evidence"] = [{"turnNo": 1, "quote": Q1}]  # MISSING 却给了证据

    calls = install_llm_stub(monkeypatch, lambda i, m, k: out)
    resp = client.post(URL, json=make_eval_payload(), headers=auth_headers())
    assert resp.status_code == 200
    body = resp.json()
    assert len(calls) == 1  # 单纯 MISSING 清空 evidence 不触发重试
    cp3 = next(c for c in body["checkpoints"] if c["checkpointCode"] == "CP_3")
    assert cp3["coverageStatus"] == "MISSING"
    assert cp3["evidence"] == []
    assert cp3["anchorScore"] == 0.0


@pytest.mark.parametrize("bad_quote", [Q_TOO_SHORT, Q_SPLICED, Q_NOT_IN_TEXT])
def test_eval_various_bad_quotes_filtered(monkeypatch: pytest.MonkeyPatch, bad_quote: str) -> None:
    out = clean_eval_output()
    out["checkpoints"][0]["evidence"] = [
        {"turnNo": 1, "quote": bad_quote},
        {"turnNo": 1, "quote": Q1B},  # 有效证据保留
    ]
    out["checkpoints"][0]["suggestedFollowUp"] = "建议补问量化结果"

    # 两轮都返回相同（确保即便进入 repair，最终仍只剩合法 quote）
    install_llm_stub(monkeypatch, lambda i, m, k: out)
    resp = client.post(URL, json=make_eval_payload(), headers=auth_headers())
    assert resp.status_code == 200
    cp1 = next(c for c in resp.json()["checkpoints"] if c["checkpointCode"] == "CP_1")
    assert cp1["evidence"] == [{"turnNo": 1, "quote": Q1B}]
    assert cp1["coverageStatus"] == "PROBED"


def test_eval_unknown_checkpoint_dropped_and_missing_filled_without_loop(monkeypatch: pytest.MonkeyPatch) -> None:
    first = clean_eval_output()
    first["checkpoints"].append(
        {
            "checkpointCode": "CP_HACK_UNKNOWN",
            "dimensionCode": "COVERAGE",
            "label": "伪造考察点",
            "coverageStatus": "EVIDENCED",
            "anchorLevel": 5,
            "evidence": [{"turnNo": 1, "quote": Q1}],
            "strengths": "",
            "gaps": "",
            "suggestedFollowUp": "",
        }
    )
    # 第二次只返回 CP_1（CP_2/CP_3 漏返由代码补齐，不应再触发第 3 次 LLM）
    second = {
        "checkpoints": [clean_eval_output()["checkpoints"][0]],
        "strengths": ["亮点"],
        "improvementSuggestions": [],
        "attractionFeedback": {"summary": "", "answeredConcerns": [], "unansweredConcerns": []},
        "summary": "总结",
    }
    calls = install_llm_stub(monkeypatch, lambda i, m, k: first if i == 0 else second)
    resp = client.post(URL, json=make_eval_payload(), headers=auth_headers())
    assert resp.status_code == 200
    body = resp.json()
    assert len(calls) == 2
    assert [c["checkpointCode"] for c in body["checkpoints"]] == ["CP_1", "CP_2", "CP_3"]
    assert all(c["coverageStatus"] == "MISSING" for c in body["checkpoints"][1:])


def test_eval_missing_only_from_llm_does_not_trigger_repair(monkeypatch: pytest.MonkeyPatch) -> None:
    out = clean_eval_output()
    out["checkpoints"] = out["checkpoints"][:1]  # 只返回 CP_1，漏掉 CP_2/CP_3
    calls = install_llm_stub(monkeypatch, lambda i, m, k: out)
    resp = client.post(URL, json=make_eval_payload(), headers=auth_headers())
    assert resp.status_code == 200
    body = resp.json()
    assert len(calls) == 1
    assert body["guardReport"]["retryCount"] == 0
    assert body["guardReport"]["visitedNodes"] == [
        "prepare_rubrics",
        "assess_dimensions",
        "evidence_guard",
        "compute_scores",
    ]


# ---------------------------------------------------------------------------
# 确定性算分（Decimal ROUND_HALF_UP，与手算/Java 复算一致）
# ---------------------------------------------------------------------------
def test_eval_scores_match_manual_decimal_half_up(monkeypatch: pytest.MonkeyPatch) -> None:
    payload = make_eval_payload()
    payload["rubricItems"] = [
        make_rubric("A1", "COVERAGE", "覆盖点1"),
        make_rubric("A2", "COVERAGE", "覆盖点2"),
        make_rubric("B1", "STAR_PROBE", "深挖点1"),
        make_rubric("B2", "STAR_PROBE", "深挖点2"),
        make_rubric("C1", "QUESTION_QUALITY", "质量点1"),
    ]
    payload["ruleConfigSnapshot"] = {
        "weights": {"COVERAGE": 2, "STAR_PROBE": 1, "QUESTION_QUALITY": 3},
        "dimensionNames": {},
        "anchorLevelScores": {"1": 20.5, "2": 20, "3": 60, "4": 80, "5": 100},
        "dimensionDeductions": {"STAR_PROBE": 60, "QUESTION_QUALITY": 10},
        "forbiddenLabelPhrases": [],
    }
    llm_out = {
        "checkpoints": [
            {"checkpointCode": "A1", "coverageStatus": "PROBED", "anchorLevel": 1, "anchorScore": 999,
             "evidence": [{"turnNo": 1, "quote": Q1}], "strengths": "", "gaps": "", "suggestedFollowUp": ""},
            {"checkpointCode": "A2", "coverageStatus": "PROBED", "anchorLevel": 2,
             "evidence": [{"turnNo": 1, "quote": Q1B}], "strengths": "", "gaps": "", "suggestedFollowUp": ""},
            {"checkpointCode": "B1", "coverageStatus": "MISSING", "anchorLevel": 2,
             "evidence": [], "strengths": "", "gaps": "未提问", "suggestedFollowUp": ""},
            {"checkpointCode": "B2", "coverageStatus": "EVIDENCED", "anchorLevel": 5,
             "evidence": [{"turnNo": 2, "quote": Q2}], "strengths": "", "gaps": "", "suggestedFollowUp": ""},
            {"checkpointCode": "C1", "coverageStatus": "PROBED", "anchorLevel": 4,
             "evidence": [{"turnNo": 2, "quote": Q2B}], "strengths": "", "gaps": "", "suggestedFollowUp": ""},
        ],
        "strengths": [],
        "improvementSuggestions": [],
        "attractionFeedback": {"summary": "", "answeredConcerns": [], "unansweredConcerns": []},
        "summary": "",
    }
    calls = install_llm_stub(monkeypatch, lambda i, m, k: llm_out)
    resp = client.post(URL, json=payload, headers=auth_headers())
    assert resp.status_code == 200, resp.text
    body = resp.json()
    assert len(calls) == 1

    dims = {d["dimensionCode"]: d for d in body["dimensionScores"]}
    # COVERAGE：(20.5+20)/2=20.25 → ROUND_HALF_UP 20.3（Python 内置 round 会给 20.2）
    assert dims["COVERAGE"]["rawScore"] == 20.3
    assert dims["COVERAGE"]["adjustedScore"] == 20.3
    assert dims["COVERAGE"]["dimensionName"] == "岗位考察覆盖与规划"
    assert dims["COVERAGE"]["weight"] == 2
    # STAR_PROBE：(0+100)/2=50.0 → 扣 60 后 max(0, -10)=0.0
    assert dims["STAR_PROBE"]["rawScore"] == 50.0
    assert dims["STAR_PROBE"]["adjustedScore"] == 0.0
    assert dims["STAR_PROBE"]["dimensionName"] == "STAR 追问与证据深挖"
    # QUESTION_QUALITY：80.0 - 10 = 70.0
    assert dims["QUESTION_QUALITY"]["rawScore"] == 80.0
    assert dims["QUESTION_QUALITY"]["adjustedScore"] == 70.0
    assert dims["QUESTION_QUALITY"]["dimensionName"] == "提问质量与节奏把控"

    # overall = (20.3*2 + 0.0*1 + 70.0*3) / 6 = 250.6 / 6 = 41.7666... → 41.8
    assert body["overallScore"] == 41.8

    # 模拟 Java 用返回的 adjustedScore/weight 复算核对（容差内且量化后严格一致）
    num = sum(
        Decimal(str(d["adjustedScore"])) * Decimal(str(d["weight"])) for d in body["dimensionScores"]
    )
    den = sum(Decimal(str(d["weight"])) for d in body["dimensionScores"])
    java_overall = (num / den).quantize(Decimal("0.1"), rounding=ROUND_HALF_UP)
    assert java_overall == Decimal(str(body["overallScore"]))

    # 模型传入的 anchorScore=999 被忽略，由规则映射；B1 MISSING 得 0
    cp_scores = {c["checkpointCode"]: c["anchorScore"] for c in body["checkpoints"]}
    assert cp_scores == {"A1": 20.5, "A2": 20.0, "B1": 0.0, "B2": 100.0, "C1": 80.0}


def test_eval_missed_checkpoints_reason_types_and_default_question(monkeypatch: pytest.MonkeyPatch) -> None:
    out = clean_eval_output()
    # CP_1 改 MENTIONED（SHALLOW），CP_2 改 MISSING（LLM 返回且无 suggestedFollowUp），CP_3 PROBED
    out["checkpoints"][0]["coverageStatus"] = "MENTIONED"
    out["checkpoints"][0]["suggestedFollowUp"] = "你刚才提到的分工能再展开说说吗？"
    out["checkpoints"][1]["coverageStatus"] = "MISSING"
    out["checkpoints"][1]["evidence"] = []
    out["checkpoints"][1]["suggestedFollowUp"] = ""

    install_llm_stub(monkeypatch, lambda i, m, k: out)
    resp = client.post(URL, json=make_eval_payload(), headers=auth_headers())
    assert resp.status_code == 200
    missed = resp.json()["missedCheckpoints"]
    assert [m["checkpointCode"] for m in missed] == ["CP_1", "CP_2"]

    m1, m2 = missed
    expected_keys = {
        "checkpointCode",
        "dimensionCode",
        "label",
        "reasonType",
        "reason",
        "suggestedQuestion",
        "itemCode",
    }
    assert set(m1.keys()) == expected_keys
    assert m1["reasonType"] == "SHALLOW"
    assert m1["suggestedQuestion"] == "你刚才提到的分工能再展开说说吗？"
    assert m1["itemCode"] == "KB_A"

    assert m2["reasonType"] == "MISSING"
    assert "量化结果核实" in m2["suggestedQuestion"]  # 按 label 生成默认追问
    assert m2["itemCode"] == "KB_R"


def test_eval_zero_weights_overall_zero_and_forbidden_phrases_filtered(monkeypatch: pytest.MonkeyPatch) -> None:
    payload = make_eval_payload()
    payload["ruleConfigSnapshot"]["weights"] = {"COVERAGE": 0, "STAR_PROBE": 0, "QUESTION_QUALITY": 0}
    payload["ruleConfigSnapshot"]["forbiddenLabelPhrases"] = ["必然晋升"]

    out = clean_eval_output()
    out["improvementSuggestions"] = [
        {"title": "绝对化建议", "detail": "该面试官必然晋升受限", "evidence": []},
        {"title": "具体练习", "detail": "多使用开放式追问", "evidence": []},
    ]
    out["strengths"] = ["好亮点", "必然晋升式夸奖"]
    calls = install_llm_stub(monkeypatch, lambda i, m, k: out)

    resp = client.post(URL, json=payload, headers=auth_headers())
    assert resp.status_code == 200
    body = resp.json()
    assert len(calls) == 1  # 禁用词剔除不触发 LLM 重试
    assert body["overallScore"] == 0.0  # 权重全 0 → overallScore 为 0
    assert all(d["weight"] == 0 for d in body["dimensionScores"])
    by_dim = {d["dimensionCode"]: d["adjustedScore"] for d in body["dimensionScores"]}
    assert by_dim["COVERAGE"] > 0 and by_dim["STAR_PROBE"] > 0  # 维度自身得分不受权重置 0 影响
    assert by_dim["QUESTION_QUALITY"] == 0.0  # 无该维度考察点 → rawScore=0.0
    assert [s["title"] for s in body["improvementSuggestions"]] == ["具体练习"]
    assert body["strengths"] == ["好亮点"]


def test_eval_all_five_default_dimension_names(monkeypatch: pytest.MonkeyPatch) -> None:
    payload = make_eval_payload()
    dims = ["COVERAGE", "STAR_PROBE", "QUESTION_QUALITY", "ANCHOR_FEEDBACK", "ATTRACTION_COMPLIANCE"]
    payload["rubricItems"] = [
        make_rubric(f"CP_{i}", dim, f"考察点{i}") for i, dim in enumerate(dims, start=1)
    ]
    payload["ruleConfigSnapshot"]["weights"] = {
        "COVERAGE": 25,
        "STAR_PROBE": 30,
        "QUESTION_QUALITY": 15,
        "ANCHOR_FEEDBACK": 15,
        "ATTRACTION_COMPLIANCE": 15,
    }
    payload["ruleConfigSnapshot"]["dimensionNames"] = {}

    out = {
        "checkpoints": [
            {
                "checkpointCode": f"CP_{i}",
                "coverageStatus": "MENTIONED",
                "anchorLevel": 2,
                "evidence": [{"turnNo": 1, "quote": Q1}],
                "strengths": "有提及",
                "gaps": "不够深",
                "suggestedFollowUp": "",
            }
            for i in range(1, 6)
        ],
        "strengths": [],
        "improvementSuggestions": [],
        "attractionFeedback": {"summary": "", "answeredConcerns": [], "unansweredConcerns": []},
        "summary": "五维测试",
    }
    install_llm_stub(monkeypatch, lambda i, m, k: out)
    resp = client.post(URL, json=payload, headers=auth_headers())
    assert resp.status_code == 200
    body = resp.json()
    names = [d["dimensionName"] for d in body["dimensionScores"]]
    assert names == [
        "岗位考察覆盖与规划",
        "STAR 追问与证据深挖",
        "提问质量与节奏把控",
        "基于锚点的归纳与校准意识",
        "人才吸引沟通与职业合规",
    ]
    # 全部 MENTIONED → anchorLevel 2 → 40.0；综合分 40.0
    assert body["overallScore"] == 40.0
    assert len(body["missedCheckpoints"]) == 5


def test_eval_llm_errors_mapped(monkeypatch: pytest.MonkeyPatch) -> None:
    async def upstream_err(self: Any, messages: Any, **kwargs: Any) -> dict[str, Any]:
        raise LLMUpstreamError("upstream 500")

    monkeypatch.setattr(DeepSeekClient, "chat_json", upstream_err)
    r1 = client.post(URL, json=make_eval_payload(), headers=auth_headers())
    assert r1.status_code == 502
    assert r1.json()["code"] == "AI_UPSTREAM_ERROR"
    assert r1.json()["requirement"] == "AI-CCH-02"

    async def no_key_err(self: Any, messages: Any, **kwargs: Any) -> dict[str, Any]:
        raise LLMNotConfiguredError("no key")

    monkeypatch.setattr(DeepSeekClient, "chat_json", no_key_err)
    r2 = client.post(URL, json=make_eval_payload(), headers=auth_headers())
    assert r2.status_code == 503
    assert r2.json()["code"] == "AI_NOT_CONFIGURED"


def test_eval_graph_real_compiled_cached_and_has_conditional_edges() -> None:
    g1 = get_coach_eval_graph()
    g2 = get_coach_eval_graph()
    assert g1 is g2
    assert isinstance(g1, CompiledStateGraph)
    nodes = set(g1.get_graph().nodes.keys())
    assert {
        "prepare_rubrics",
        "assess_dimensions",
        "evidence_guard",
        "repair_assessment",
        "compute_scores",
    }.issubset(nodes)
