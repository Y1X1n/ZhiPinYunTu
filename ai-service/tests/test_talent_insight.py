"""AI-INV-01 与 AI-DVP-01 测试（LangGraph 真实图 + 守卫 + 条件边 + 纯代码降级分支）。

全部用例 mock ``get_llm_client``（不发起真实 DeepSeek 网络调用）；
真实 DeepSeek 冒烟在单独脚本/命令中限量执行（最多 2 次）。
"""

from __future__ import annotations

from typing import Any

import pytest
from fastapi.testclient import TestClient

from app.core.config import get_settings
from app.core.errors import LLMNotConfiguredError, LLMTimeoutError
from app.graphs import dev_plan_graph as dev_graph_mod
from app.graphs import inventory_insight_graph as inv_graph_mod
from app.main import app
from app.schemas.talent_insight import DevPlanLLMOutput, InventoryLLMOutput

client = TestClient(app)

TOKEN = get_settings().internal_token
AUTH_HEADERS = {"X-Internal-Token": TOKEN}

INV_URL = "/api/ai/talent-insight/inventory"
DEV_URL = "/api/ai/talent-insight/development"


class FakeLLMClient:
    """按队列返回 ``chat_json`` 结果并记录调用次数的假 LLM 客户端。"""

    def __init__(self, responses: list[Any]) -> None:
        self.responses = list(responses)
        self.calls: list[dict[str, Any]] = []
        self.chat_model = "fake-deepseek"

    async def chat_json(self, messages: list[dict[str, str]], **kwargs: Any) -> dict[str, Any]:
        self.calls.append({"messages": messages, "kwargs": kwargs})
        assert kwargs.get("response_schema") in (InventoryLLMOutput, DevPlanLLMOutput)
        item = self.responses.pop(0) if self.responses else {}
        if isinstance(item, Exception):
            raise item
        if callable(item):
            item = item(messages, kwargs)
        return item


@pytest.fixture
def install_llm(monkeypatch: pytest.MonkeyPatch):
    def _install(fake: FakeLLMClient) -> FakeLLMClient:
        monkeypatch.setattr(inv_graph_mod, "get_llm_client", lambda: fake)
        monkeypatch.setattr(dev_graph_mod, "get_llm_client", lambda: fake)
        return fake

    return _install


def _inv_payload() -> dict[str, Any]:
    return {
        "traceId": "trace-inv-test-01",
        "batchId": 100,
        "dataHash": "abc123hash",
        "ruleConfigVersion": 1,
        "factsSnapshot": {
            "factCatalog": [
                {"factId": "f_headcount", "label": "总人数", "valueText": "120 人", "numericValue": 120},
                {"factId": "f_hp", "label": "高潜占比", "valueText": "30.0% (36/120)", "numericValue": 30.0},
            ],
            "summaryText": "本批次总人数 120 人，高潜占比 30.0% (36/120)，规则事实摘要模板。",
        },
        "baselinePendingItems": [
            {"pendingItemId": "issue_1", "label": "编制人数差异", "bizKey": "D01", "detail": "请核实 D01 部门编制人数上报差异原因。"},
            {"pendingItemId": "issue_2", "label": "后备比例偏低", "bizKey": "P02", "detail": "请核实 P02 关键岗位后备推荐覆盖不足情况。"},
            {"pendingItemId": "issue_3", "label": "潜力评级缺失", "bizKey": "E03"},
        ],
    }


def _dev_payload(level: str = "SUFFICIENT") -> dict[str, Any]:
    missing_items = [
        {
            "code": "MISSING_PROJECT_EXP",
            "label": "缺少已核实项目经历",
            "reason": "已核实项目数为 0",
            "actionHint": "在员工详情补充项目经历",
            "actionRoute": "/talent/development/1003",
            "customField": "keep-me",
        }
    ]
    if level == "INSUFFICIENT":
        missing_items = [
            {
                "code": "MISSING_OFFICIAL_EVAL",
                "label": "缺少已审批正式评价",
                "reason": "已审批正式评价为 0 条",
                "actionHint": "前往人才盘点完成审批",
                "actionRoute": "/talent/inventory",
            },
            {
                "code": "MISSING_WISH",
                "label": "缺少本人发展意愿",
                "reason": "无有效意愿",
                "actionHint": "提醒员工本人提交意愿",
                "actionRoute": "/talent/my-development",
            },
        ]
    return {
        "traceId": "trace-dev-test-01",
        "planId": 300,
        "employeeRef": "GJ0003",
        "currentJob": {"jobFamily": "投行", "jobLevel": "VP", "positionName": "投行承做岗"},
        "targetPosition": {"positionId": 1, "positionName": "投行项目负责人岗", "jobFamily": "投行"},
        "officialEvaluations": [
            {
                "refId": "EVAL:10",
                "evalId": 10,
                "periodLabel": "2026H1",
                "performanceRating": "A",
                "potentialLevel": "HIGH",
                "successorReadiness": "READY_1Y",
            }
        ],
        "projects": [
            {
                "refId": "PROJECT:5",
                "projectId": 5,
                "projectCode": "P1",
                "projectName": "某 IPO 项目",
                "roleInProject": "核心成员",
                "outcomeSummary": "完成尽调底稿",
            }
        ],
        "wish": {
            "refId": "WISH:3",
            "wishId": 3,
            "targetDirection": "投行项目负责人",
            "rotationScope": "NO_ROTATION",
            "preferredActions": ["TRAINING", "PROJECT_STRETCH"],
            "careerInterestText": "希望深耕承做与质控",
        },
        "competencyRequirements": [
            {"refId": "COMPETENCY:IT1", "itemCode": "IT1", "title": "项目统筹与风险控制", "dimensionCode": "IB_PM", "content": "能独立统筹项目节点"}
        ],
        "candidateMeasures": [
            {"measureId": "MS-TRN-IB", "actionType": "TRAINING", "title": "项目统筹训练营", "content": "学习项目统筹方法", "prerequisites": ["基础尽调经验"], "suggestedDuration": "4周", "reviewCadence": "双周复盘"},
            {"measureId": "MS-ROT-IB", "actionType": "ROTATION", "title": "异地轮岗历练", "content": "异地分支机构轮岗"},
            {"measureId": "MS-PRJ-IB", "actionType": "PROJECT_STRETCH", "title": "项目负责人助理历练", "content": "在项目中承担协调职责"},
            {"measureId": "MS-MEN-IB", "actionType": "MENTORING", "title": "资深保代导师辅导", "content": "导师一对一复盘"},
        ],
        "evidenceAssessment": {
            "level": level,
            "checks": {"hasOfficialEval": level != "INSUFFICIENT"},
            "missingItems": missing_items,
        },
        "ruleConfigSnapshot": {"forbiddenLabelPhrases": ["不适合做管理", "只能做", "必然晋升"]},
    }


# ---------------------------------------------------------------------------
# 鉴权与图编译缓存
# ---------------------------------------------------------------------------


@pytest.mark.parametrize("url,req", [(INV_URL, "AI-INV-01"), (DEV_URL, "AI-DVP-01")])
@pytest.mark.parametrize("token_kind", ["missing", "wrong"])
def test_insight_endpoints_require_token(url: str, req: str, token_kind: str) -> None:
    headers = {} if token_kind == "missing" else {"X-Internal-Token": "bad-token"}
    body = _inv_payload() if url == INV_URL else _dev_payload("INSUFFICIENT")
    resp = client.post(url, json=body, headers=headers)
    assert resp.status_code == 403
    assert resp.json()["code"] == "FORBIDDEN"
    assert resp.json()["requirement"] == req


def test_graphs_are_compiled_singletons_with_conditional_edges() -> None:
    assert inv_graph_mod.get_inventory_insight_graph() is inv_graph_mod.get_inventory_insight_graph()
    assert dev_graph_mod.get_dev_plan_graph() is dev_graph_mod.get_dev_plan_graph()
    inv_g = inv_graph_mod.get_inventory_insight_graph().get_graph()
    dev_g = dev_graph_mod.get_dev_plan_graph().get_graph()
    assert sum(1 for e in inv_g.edges if e.conditional) >= 1
    assert sum(1 for e in dev_g.edges if e.conditional) >= 2


# ---------------------------------------------------------------------------
# AI-INV-01 盘点洞察图与守卫
# ---------------------------------------------------------------------------


def test_inventory_valid_ai_summary_clues_filter_and_baseline_conservation(install_llm) -> None:
    fake = install_llm(
        FakeLLMClient(
            [
                {
                    "factsSummary": "本批次高潜占比为 30.0%，整体人才结构保持稳定。",
                    "analysisClues": [
                        {"title": "高潜梯队基础", "detail": "高潜占比具备一定基础", "inferenceBasis": "f_hp=30.0%", "factRefs": ["f_hp"]},
                        {"title": "空引用线索", "detail": "不应保留", "inferenceBasis": "无", "factRefs": []},
                        {"title": "伪造引用线索", "detail": "不应保留", "inferenceBasis": "无", "factRefs": ["f_hp", "fake_fact_id"]},
                    ],
                    "pendingQuestions": [
                        {"pendingItemId": "issue_1", "questionToVerify": "D01 部门本次人数上报差异主要来自哪些人员变动？"},
                        {"pendingItemId": "not_in_baseline", "questionToVerify": "多余 ID 必须丢弃"},
                    ],
                }
            ]
        )
    )
    resp = client.post(INV_URL, json=_inv_payload(), headers=AUTH_HEADERS)
    assert resp.status_code == 200, resp.text
    data = resp.json()
    assert "code" not in data and "data" not in data  # 裸 JSON
    assert data["summarySource"] == "AI"
    assert data["factsSummary"] == "本批次高潜占比为 30.0%，整体人才结构保持稳定。"
    assert len(fake.calls) == 1
    assert data["promptVersion"] == "AI-INV-01:v1"
    assert isinstance(data["model"], str) and data["model"]

    assert len(data["analysisClues"]) == 1
    assert data["analysisClues"][0]["factRefs"] == ["f_hp"]
    guard = data["guardReport"]
    assert guard["droppedClues"] == 2
    assert guard["retried"] is False
    assert guard["visitedNodes"] == [
        "verify_snapshot",
        "draft_insights",
        "three_way_guard",
        "finalize_insight",
    ]

    pending = data["pendingVerification"]
    assert {p["pendingItemId"] for p in pending} == {"issue_1", "issue_2", "issue_3"}
    assert [p["pendingItemId"] for p in pending] == ["issue_1", "issue_2", "issue_3"]
    assert pending[0]["questionToVerify"] == "D01 部门本次人数上报差异主要来自哪些人员变动？"
    assert pending[1]["questionToVerify"] == "请核实 P02 关键岗位后备推荐覆盖不足情况。"  # detail 兜底
    assert pending[2]["questionToVerify"]  # label 默认问题兜底且非空


def test_inventory_number_hallucination_repair_success(install_llm) -> None:
    fake = install_llm(
        FakeLLMClient(
            [
                {
                    "factsSummary": "高潜占比达到 88.8%，明显超出预期。",
                    "analysisClues": [{"title": "线索", "detail": "d", "inferenceBasis": "i", "factRefs": ["f_hp"]}],
                    "pendingQuestions": [{"pendingItemId": "issue_1", "questionToVerify": "请核实差异？"}],
                },
                {
                    "factsSummary": "高潜占比为 30.0%，可结合梯队结构继续观察。",
                    "analysisClues": [{"title": "线索", "detail": "d", "inferenceBasis": "i", "factRefs": ["f_hp"]}],
                    "pendingQuestions": [{"pendingItemId": "issue_1", "questionToVerify": "请核实差异？"}],
                },
            ]
        )
    )
    resp = client.post(INV_URL, json=_inv_payload(), headers=AUTH_HEADERS)
    assert resp.status_code == 200
    data = resp.json()
    assert len(fake.calls) == 2
    assert data["summarySource"] == "AI"
    assert "30.0%" in data["factsSummary"]
    assert "88.8" not in data["factsSummary"]
    assert data["guardReport"]["retried"] is True
    assert "repair_facts_summary" in data["guardReport"]["visitedNodes"]
    assert data["guardReport"]["visitedNodes"].count("three_way_guard") == 2
    # 修复提示词中带有上次违规数字反馈
    repair_msg_text = " ".join(m["content"] for m in fake.calls[1]["messages"])
    assert "88.8" in repair_msg_text


def test_inventory_persistent_number_violation_degrades_rule_template(install_llm) -> None:
    fake = install_llm(
        FakeLLMClient(
            [
                {
                    "factsSummary": "高潜占比为 77.7%。",
                    "analysisClues": [{"title": "有效线索", "detail": "保留我", "inferenceBasis": "占比", "factRefs": ["f_hp"]}],
                    "pendingQuestions": [{"pendingItemId": "issue_2", "questionToVerify": "P02 后备缺口如何补充？"}],
                },
                # 第二次只返回 factsSummary（测合并容错），且仍幻觉数字 66.6%
                {"factsSummary": "高潜占比为 66.6%。"},
            ]
        )
    )
    payload = _inv_payload()
    resp = client.post(INV_URL, json=payload, headers=AUTH_HEADERS)
    assert resp.status_code == 200
    data = resp.json()
    assert len(fake.calls) == 2
    assert data["summarySource"] == "RULE_TEMPLATE"
    assert data["factsSummary"] == payload["factsSnapshot"]["summaryText"]
    assert data["guardReport"]["retried"] is True
    # 首轮合法 clue 在修复响应缺省时仍保留；pending 基线仍严格守恒
    assert len(data["analysisClues"]) == 1 and data["analysisClues"][0]["title"] == "有效线索"
    assert {p["pendingItemId"] for p in data["pendingVerification"]} == {"issue_1", "issue_2", "issue_3"}
    assert next(p for p in data["pendingVerification"] if p["pendingItemId"] == "issue_2")["questionToVerify"] == "P02 后备缺口如何补充？"


def test_inventory_whitelist_extracts_all_snapshot_numbers() -> None:
    snapshot = {
        "stats": {"perf": {"aPct": 23.5, "num": 47}, "level": "0–3"},
        "summaryText": "占比 23.5%",
    }
    tokens = inv_graph_mod.extract_whitelist_tokens(snapshot)
    assert inv_graph_mod.normalize_number_token("23.50") in tokens
    assert inv_graph_mod.normalize_number_token("47.0") in tokens
    assert "23.5" in tokens and "47" in tokens
    assert inv_graph_mod.extract_summary_bad_tokens("当前 aPct 为 23.5%，共 47 人，其它 99 人", tokens) == ["99"]


# ---------------------------------------------------------------------------
# AI-DVP-01 发展建议图与守卫
# ---------------------------------------------------------------------------


def test_development_insufficient_never_calls_llm(install_llm) -> None:
    fake = install_llm(FakeLLMClient([RuntimeError("INSUFFICIENT branch must never call LLM")]))
    payload = _dev_payload("INSUFFICIENT")
    original_missing = payload["evidenceAssessment"]["missingItems"]
    resp = client.post(DEV_URL, json=payload, headers=AUTH_HEADERS)
    assert resp.status_code == 200, resp.text
    data = resp.json()

    assert len(fake.calls) == 0, "INSUFFICIENT 分支 chat_json 调用次数必须为 0"
    assert data["outcomeType"] == "NEED_MORE_EVIDENCE"
    assert data["missingEvidence"] == original_missing  # 原样回传
    guide = data["discussionGuide"]
    assert isinstance(guide, list) and len(guide) >= 3
    for entry in guide:
        assert set(entry.keys()) == {"question", "purpose"}
        assert isinstance(entry["question"], str) and entry["question"].strip()
        assert isinstance(entry["purpose"], str) and entry["purpose"].strip()

    assert [s["stage"] for s in data["stages"]] == ["SHORT_TERM", "MID_TERM", "LONG_TERM"]
    assert [s["stageLabel"] for s in data["stages"]] == ["短期（0–3个月）", "中期（3–12个月）", "中长期（1–3年）"]
    for s in data["stages"]:
        assert s["actions"] == []

    visited = data["guardReport"]["visitedNodes"]
    assert "evidence_gate" in visited and "build_supplement_guide" in visited
    assert "draft_actions" not in visited and "repair_actions" not in visited
    assert data["guardReport"]["retryCount"] == 0
    assert data["promptVersion"] == "AI-DVP-01:v1"


def _valid_action(mid: str, atype: str, stage: str, ref_id: str, title: str, **extra: Any) -> dict[str, Any]:
    base = {
        "stage": stage,
        "actionType": atype,
        "measureId": mid,
        "title": title,
        "rationale": "结合 2026H1 正式评价表现建议尝试",
        "evidenceRefs": [{"type": "EVAL", "id": ref_id}],
        "actionDetail": "在导师指导下完成阶段性任务并输出复盘材料",
        "expectedOutcome": "形成可观察的方法改进",
        "prerequisites": ["确认业务安排"],
        "durationHint": "4周",
        "reviewMilestone": "第 4 周复盘",
        "evidenceLevel": "MEDIUM",
        "riskNote": "避免与在手项目冲突",
    }
    base.update(extra)
    return base


def test_development_sufficient_clean_single_call_and_finalize_fields(install_llm) -> None:
    fake = install_llm(
        FakeLLMClient(
            [
                {
                    "actions": [
                        _valid_action("MS-TRN-IB", "TRAINING", "SHORT_TERM", "EVAL:10", "项目统筹训练营"),
                        _valid_action("MS-PRJ-IB", "PROJECT_STRETCH", "MID_TERM", "PROJECT:5", "项目负责人助理历练", actionKey="custom-key-1"),
                    ],
                    "discussionGuide": [{"question": "你希望导师重点反馈哪方面？", "purpose": "对齐辅导预期"}],
                }
            ]
        )
    )
    payload = _dev_payload("SUFFICIENT")
    payload["evidenceAssessment"]["missingItems"] = []
    resp = client.post(DEV_URL, json=payload, headers=AUTH_HEADERS)
    assert resp.status_code == 200, resp.text
    data = resp.json()
    assert len(fake.calls) == 1
    assert data["outcomeType"] == "DRAFT"
    assert data["missingEvidence"] == []
    assert data["discussionGuide"] == [{"question": "你希望导师重点反馈哪方面？", "purpose": "对齐辅导预期"}]
    assert data["guardReport"]["retryCount"] == 0
    assert data["guardReport"]["droppedItems"] == 0

    stages = data["stages"]
    assert [s["stage"] for s in stages] == ["SHORT_TERM", "MID_TERM", "LONG_TERM"]
    assert [s["stageLabel"] for s in stages] == ["短期（0–3个月）", "中期（3–12个月）", "中长期（1–3年）"]
    assert len(stages[0]["actions"]) == 1 and len(stages[1]["actions"]) == 1 and stages[2]["actions"] == []

    expected_keys = {
        "actionKey",
        "stage",
        "actionType",
        "measureId",
        "isCustom",
        "title",
        "rationale",
        "evidenceRefs",
        "actionDetail",
        "expectedOutcome",
        "prerequisites",
        "durationHint",
        "reviewMilestone",
        "evidenceLevel",
        "riskNote",
    }
    a0 = stages[0]["actions"][0]
    a1 = stages[1]["actions"][0]
    assert set(a0.keys()) == expected_keys and set(a1.keys()) == expected_keys
    assert a0["actionKey"] == "act-300-1"
    assert a1["actionKey"] == "custom-key-1"
    assert a0["isCustom"] is False
    assert a0["evidenceRefs"] == [{"type": "EVAL", "id": "EVAL:10", "label": "2026H1 正式评价"}]
    assert data["guardReport"]["visitedNodes"] == [
        "evidence_gate",
        "draft_actions",
        "action_guard",
        "finalize_actions",
    ]


def test_development_action_guard_rules_and_repair_once(install_llm) -> None:
    first_bad_actions = [
        # 0: 合法 action，但 refs 里混入 1 个伪造 ref（应被过滤而保留有效 ref）
        _valid_action(
            "MS-TRN-IB",
            "TRAINING",
            "SHORT_TERM",
            "EVAL:10",
            "首轮可保留训练营",
            evidenceRefs=[{"type": "EVAL", "id": "EVAL:10"}, {"type": "EVAL", "id": "EVAL:404", "label": "假评价"}],
        ),
        # 1-8: 各类非法项
        _valid_action("MS-NOT-EXIST", "TRAINING", "SHORT_TERM", "EVAL:10", "伪造措施"),
        _valid_action(None, "TRAINING", "SHORT_TERM", "EVAL:10", "空措施ID"),
        _valid_action("MS-PRJ-IB", "PROJECT_STRETCH", "MID_TERM", "EVAL:404", "全无效引用"),
        _valid_action("MS-PRJ-IB", "PROJECT_STRETCH", "MID_TERM", "EVAL:10", "空引用", evidenceRefs=[]),
        _valid_action("MS-TRN-IB", "TRAINING", "INVALID_STAGE", "EVAL:10", "非法阶段"),
        _valid_action("MS-TRN-IB", "BAD_TYPE", "SHORT_TERM", "EVAL:10", "非法类型"),
        _valid_action("MS-ROT-IB", "ROTATION", "MID_TERM", "WISH:3", "违背不轮岗意愿"),
        _valid_action("MS-MEN-IB", "MENTORING", "SHORT_TERM", "EVAL:10", "不适合做管理的人"),
    ]
    # 把第 3 条 evidenceRefs 改成一个不在白名单的 id（覆盖默认构造的合法 ref）
    first_bad_actions[3]["evidenceRefs"] = [{"type": "EVAL", "id": "EVAL:999"}]

    second_actions = [
        _valid_action("MS-PRJ-IB", "PROJECT_STRETCH", "MID_TERM", "PROJECT:5", "项目负责人助理历练"),
        _valid_action("MS-MEN-IB", "MENTORING", "LONG_TERM", "EVAL:10", "依然命中必然晋升禁词"),
        _valid_action("MS-HACK-2", "TRAINING", "SHORT_TERM", "EVAL:10", "依然伪造措施"),
    ]
    fake = install_llm(FakeLLMClient([{"actions": first_bad_actions}, {"actions": second_actions}]))

    resp = client.post(DEV_URL, json=_dev_payload("SUFFICIENT"), headers=AUTH_HEADERS)
    assert resp.status_code == 200, resp.text
    data = resp.json()

    assert len(fake.calls) == 2, "有违规且 retryCount==0 应触发一次 repair_actions"
    assert data["outcomeType"] == "DRAFT"
    guard = data["guardReport"]
    assert guard["retryCount"] == 1
    visited = guard["visitedNodes"]
    assert "repair_actions" in visited and visited.count("action_guard") == 2
    assert visited[0] == "evidence_gate" and visited[-1] == "finalize_actions"

    # 最终只保留第二轮合法的 MS-PRJ-IB 一条；其余（含仍违规的禁词条目）全部剔除
    all_final_actions = [a for s in data["stages"] for a in s["actions"]]
    assert [a["measureId"] for a in all_final_actions] == ["MS-PRJ-IB"]
    assert all_final_actions[0]["stage"] == "MID_TERM"
    assert guard["totalItems"] == 3 and guard["droppedItems"] == 2

    # 响应全文不包含禁词与 NO_ROTATION 轮岗措施
    import json

    raw_text = json.dumps(data, ensure_ascii=False)
    assert "必然晋升" not in raw_text and "不适合做管理" not in raw_text
    assert "MS-ROT-IB" not in raw_text

    # repair 提示词携带守卫失败原因
    repair_msg = " ".join(m["content"] for m in fake.calls[1]["messages"])
    assert "guardViolations" in repair_msg

    # evidenceRefs 引用 label 默认从输入证据名补齐（PROJECT:5 -> 某 IPO 项目）
    assert all_final_actions[0]["evidenceRefs"][0]["id"] == "PROJECT:5"
    assert all_final_actions[0]["evidenceRefs"][0]["label"] == "某 IPO 项目"


def test_development_guard_pure_ref_filter_and_rotation_scope() -> None:
    payload = _dev_payload("SUFFICIENT")
    payload["wish"]["rotationScope"] = "LOCAL_ONLY"
    raw_actions = [
        _valid_action("MS-ROT-IB", "ROTATION", "SHORT_TERM", "WISH:3", "本地岗位轮换"),
    ]
    # 把 evidenceRefs 换成多个不同 ref 检查规范化
    raw_actions[0]["evidenceRefs"] = [
        {"type": "WISH", "id": "WISH:3"},
        {"type": "COMPETENCY", "id": "COMPETENCY:IT1", "label": "统筹能力"},
    ]
    result = dev_graph_mod.guard_development_actions_pure(raw_actions, payload)
    assert result["has_violation"] is False
    assert len(result["guarded_actions"]) == 1
    refs = result["guarded_actions"][0]["evidenceRefs"]
    assert refs[0] == {"type": "WISH", "id": "WISH:3", "label": "本人发展意愿"}
    assert refs[1] == {"type": "COMPETENCY", "id": "COMPETENCY:IT1", "label": "统筹能力"}


def test_development_partial_level_preserves_low_and_defaults_medium(install_llm) -> None:
    fake = install_llm(
        FakeLLMClient(
            [
                {
                    "actions": [
                        _valid_action("MS-TRN-IB", "TRAINING", "SHORT_TERM", "EVAL:10", "补短板训练营", evidenceLevel="LOW"),
                        _valid_action("MS-MEN-IB", "MENTORING", "SHORT_TERM", "EVAL:10", "导师沟通", evidenceLevel="INVALID_LV"),
                    ]
                }
            ]
        )
    )
    payload = _dev_payload("PARTIAL")
    resp = client.post(DEV_URL, json=payload, headers=AUTH_HEADERS)
    assert resp.status_code == 200
    data = resp.json()
    assert len(fake.calls) == 1
    assert data["outcomeType"] == "DRAFT"
    assert data["missingEvidence"] == payload["evidenceAssessment"]["missingItems"]
    levels = [a["evidenceLevel"] for s in data["stages"] for a in s["actions"]]
    assert sorted(levels) == ["LOW", "MEDIUM"]


@pytest.mark.parametrize(
    "exc,status_code,code",
    [
        (LLMTimeoutError("timeout"), 504, "AI_TIMEOUT"),
        (LLMNotConfiguredError("no key"), 503, "AI_NOT_CONFIGURED"),
    ],
)
def test_development_llm_errors_mapped_to_ai_error(install_llm, exc: Exception, status_code: int, code: str) -> None:
    install_llm(FakeLLMClient([exc, exc]))
    resp = client.post(DEV_URL, json=_dev_payload("SUFFICIENT"), headers=AUTH_HEADERS)
    assert resp.status_code == status_code
    assert resp.json()["code"] == code
    assert resp.json()["requirement"] == "AI-DVP-01"


@pytest.mark.parametrize("overall,proposed,expected", [
    ("SUFFICIENT", "HIGH", "HIGH"),
    ("PARTIAL", "HIGH", "MEDIUM"),
    ("PARTIAL", "LOW", "LOW"),
    ("PARTIAL", "MEDIUM", "MEDIUM"),
])
def test_development_action_strength_matches_frozen_evidence(install_llm, overall, proposed, expected):
    action = _valid_action("MS-TRN-IB", "TRAINING", "SHORT_TERM", "EVAL:10", "岗位训练", evidenceLevel=proposed)
    fake = install_llm(FakeLLMClient([{"actions": [action]}]))
    payload = _dev_payload(overall)
    if overall == "PARTIAL":
        payload["projects"] = []
        payload["evidenceAssessment"]["checks"].update(
            hasProjectEvidence=False, hasValidWish=True, hasCompetencyStandard=True
        )
    else:
        payload["evidenceAssessment"]["missingItems"] = []
    response = client.post(DEV_URL, json=payload, headers=AUTH_HEADERS)
    assert response.status_code == 200
    data = response.json()
    assert len(fake.calls) == 1
    assert data["outcomeType"] == "DRAFT"
    assert data["missingEvidence"] == payload["evidenceAssessment"]["missingItems"]
    item, = [a for stage in data["stages"] for a in stage["actions"]]
    assert item["evidenceLevel"] == expected
    assert ("待核实" in item["rationale"]) == (overall == "PARTIAL")
