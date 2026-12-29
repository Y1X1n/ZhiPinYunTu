#!/usr/bin/env python3
"""G2 E2E：AI 模拟候选人对练（AI 扮候选人、真人面试官提问）防剧透、解锁、语音回环与报告反馈。

DeepSeek 预算控制：单场 3–4 轮文本问答 + 1 次报告生成 + 1 次短句 TTS→ASR 真实回环。
"""
from __future__ import annotations

import json
import sys
import time
import uuid

from gj_common import AssertCounter, clients_from_context, load_demo_context


def turn_of(data: dict) -> dict:
    t = data.get("turn")
    if isinstance(t, dict):
        return t
    return data


def candidate_text_of(t: dict) -> str:
    return str(t.get("candidateText") or t.get("answerText") or (t.get("candidateAnswer") or {}).get("text") or "")


def interviewer_text_of(t: dict) -> str:
    return str(t.get("text") or t.get("interviewerText") or "")


def main() -> int:
    ctx = load_demo_context()
    c = clients_from_context(ctx)
    itv, biz, hr = c["interviewer"], c["biz"], c["hr"]
    counter = AssertCounter()

    counter.section("C01 场景/候选人列表与会话中隐藏剧本不泄露")
    scenarios = itv.data("GET", "/talent/coach/scenarios")
    counter.check(isinstance(scenarios, list) and len(scenarios) >= 1, "对练场景列表非空", scenarios)
    scenario = next((s for s in scenarios if s.get("scenarioType") == "MIXED_FULL"), scenarios[0])

    candidates = itv.data("GET", "/talent/coach/candidates", params={"jobFamily": scenario.get("jobFamily")})
    if not candidates:
        candidates = itv.data("GET", "/talent/coach/candidates")
    counter.check(isinstance(candidates, list) and len(candidates) >= 1, "候选人模板列表非空")
    c_raw_json = json.dumps(candidates, ensure_ascii=False)
    counter.check("layerText" not in c_raw_json, "候选人列表响应不包含隐藏层 layerText 字段/文本", c_raw_json[:120])
    cand = next((x for x in candidates if x.get("jobFamily") == scenario.get("jobFamily")), candidates[0])

    sess = itv.data("POST", "/talent/coach/sessions", body={
        "scenarioId": scenario["id"], "candidateProfileId": cand["id"], "mode": "FREE",
    })
    sid = int(sess["id"])
    from gj_run import record_ids
    record_ids(sessionId=sid)
    counter.check(sid > 0 and sess.get("status") == "READY", "创建对练会话返回 READY")

    raw_before = itv.raw("GET", f"/talent/coach/sessions/{sid}").text
    counter.check("layerText" not in raw_before and "releasedPlaybook" not in raw_before,
                  "开始前的会话详情不含隐藏 layerText 与揭示剧本", raw_before[:200])

    counter.section("C02 自由提问、clientTurnId 幂等与 STAR 追问解锁")
    started = itv.data("POST", f"/talent/coach/sessions/{sid}/start", body={})
    counter.check(started.get("status") in ("IN_PROGRESS", "READY"), "开始对练会话进入进行中", started.get("status"))

    q1 = "请先简单介绍一下你参与过的一个代表性项目。"
    body1 = {"clientTurnId": str(uuid.uuid4()), "text": q1, "channel": "TEXT"}
    r_t1 = itv.call("POST", f"/talent/coach/sessions/{sid}/turns", body=body1, expect_code=None)
    counter.check(r_t1.get("code") == 0, "第 1 轮自由提问成功返回 AI 候选人应答", r_t1.get("message"))
    d1 = r_t1.get("data") or {}
    t1 = turn_of(d1)
    ctext1 = candidate_text_of(t1)
    counter.check(len(ctext1.strip()) > 0, "第 1 轮候选人回答非空", t1)
    counter.check(d1.get("turnCount") == 1, "第 1 轮后 turnCount=1", d1.get("turnCount"))

    r_t1_dup = itv.call("POST", f"/talent/coach/sessions/{sid}/turns", body=body1, expect_code=None)
    counter.check(r_t1_dup.get("code") == 0, "相同 clientTurnId 重复提交幂等成功")
    d1_dup = r_t1_dup.get("data") or {}
    counter.check(d1_dup.get("turnCount") == 1 or turn_of(d1_dup).get("turnNo") == t1.get("turnNo"),
                  "幂等重发不增加轮次 turnCount", (d1.get("turnCount"), d1_dup.get("turnCount")))
    sess_mid = itv.data("GET", f"/talent/coach/sessions/{sid}")
    counter.check(int(sess_mid.get("turnCount", 0)) == 1, "服务端会话实际轮数仍为 1（无重复轮次）")
    counter.check("layerText" not in json.dumps(sess_mid, ensure_ascii=False), "第 1 轮后会话接口仍无隐藏 layerText 泄露")

    q2 = "你在这个项目里本人具体负责什么分工？你采取了哪些关键行动？最后结果占比和量化指标是多少？"
    body2 = {"clientTurnId": str(uuid.uuid4()), "text": q2, "channel": "TEXT"}
    r_t2 = itv.call("POST", f"/talent/coach/sessions/{sid}/turns", body=body2, expect_code=None)
    counter.check(r_t2.get("code") == 0, "第 2 轮精准 STAR 追问成功", r_t2.get("message"))
    d2 = r_t2.get("data") or {}
    t2 = turn_of(d2)
    counter.check(d2.get("turnCount") == 2, "第 2 轮后 turnCount=2", d2.get("turnCount"))
    counter.check(len(candidate_text_of(t2).strip()) > 0, "第 2 轮候选人回答非空")

    counter.section("C03 真实 TTS→WAV→ASR 转写可编辑→原声回放与非本人越权")
    tts_resp = itv.raw("POST", "/ai/voice/tts", body={
        "text": "当时团队遇到了什么困难，最后项目的推进结果怎么样？", "voiceId": "stella", "format": "wav",
    })
    counter.check(tts_resp.status_code == 200 and len(tts_resp.content) > 100, "DeepSeek TTS 合成测试提问 WAV 成功", tts_resp.status_code)
    if tts_resp.status_code == 200 and len(tts_resp.content) > 100:
        trans = itv.call("POST", f"/talent/coach/sessions/{sid}/transcribe",
                         files={"file": ("q3.wav", tts_resp.content, "audio/wav")}, expect_code=None)
        counter.check(trans.get("code") == 0, "对练录音上传与 ASR 转写接口返回成功", trans.get("message"))
        tr_data = trans.get("data") or {}
        asr_text = tr_data.get("rawAsrText") or ""
        audio_key = tr_data.get("audioKey")
        counter.check(len(asr_text.strip()) > 0, "ASR 转写文本非空（真实语音转文字）", asr_text)

        edited_text = (asr_text.strip() + "（请重点说结果）") if asr_text else "请重点说结果"
        v_now = itv.data("GET", f"/talent/coach/sessions/{sid}")["version"]
        r_voice_turn = itv.call("POST", f"/talent/coach/sessions/{sid}/turns", body={
            "clientTurnId": str(uuid.uuid4()), "text": edited_text, "channel": "VOICE",
            "rawAsrText": asr_text, "audioKey": audio_key, "expectedTurnCount": 2,
        }, expect_code=None)
        counter.check(r_voice_turn.get("code") == 0, "语音提问确认文本后提交第 3 轮成功", r_voice_turn.get("message"))

        if audio_key:
            au = itv.raw("GET", f"/talent/coach/sessions/{sid}/audio", params={"key": audio_key})
            counter.check(au.status_code == 200 and len(au.content) > 100 and au.content[:4] == b"RIFF",
                          "面试官本人可下载原声录音且为有效 WAV（RIFF 头）", au.status_code)

            # 非本人（同企业 HR 但非本对练会话所有者）尝试读取进行中对练或录音
            other_get = hr.raw("GET", f"/talent/coach/sessions/{sid}")
            counter.check(other_get.json().get("code") == 20003, "他人读取进行中的对练会话被拒绝（20003）", other_get.json().get("code"))
            other_au = hr.raw("GET", f"/talent/coach/sessions/{sid}/audio", params={"key": audio_key})
            other_code = None
            if other_au.headers.get("content-type", "").startswith("application/json"):
                other_code = other_au.json().get("code")
            counter.check(other_au.status_code == 403 or other_code == 20003,
                          "他人下载本人对练录音被拒绝", (other_au.status_code, other_code))

    counter.section("C04 结束生成异步报告（Hub+LangGraph）与逐字证据/算分校验")
    v_end = itv.data("GET", f"/talent/coach/sessions/{sid}")["version"]
    fin = itv.call("POST", f"/talent/coach/sessions/{sid}/finish", body={"expectedVersion": v_end}, expect_code=None)
    counter.check(fin.get("code") == 0, "结束对练并触发报告生成接口成功", fin.get("message"))

    report_data = None
    last_status = None
    for _ in range(50):
        time.sleep(3)
        rep = itv.data("GET", f"/talent/coach/sessions/{sid}/report")
        last_status = (rep.get("status"), rep.get("reportStatus"))
        if rep.get("reportStatus") == "DONE" and rep.get("report") is not None:
            report_data = rep
            break
        if rep.get("status") == "REPORT_FAILED" or rep.get("reportStatus") == "FAILED":
            break
    counter.check(report_data is not None, "异步报告在时限内成功生成 DONE（失败请查 Hub 任务与 AI 日志）", last_status)

    if report_data:
        overall = report_data.get("overallScore")
        dims = report_data.get("dimensionScores") or []
        counter.check(isinstance(overall, (int, float)) and 0 <= float(overall) <= 100, "综合分在 0–100 范围内", overall)
        counter.check(len(dims) >= 1, "返回明确维度的 dimensionScores")
        if dims:
            w_sum = sum(float(d.get("weight", 0)) for d in dims)
            counter.check(abs(w_sum - 100.0) < 0.2, "维度权重合计为 100%", w_sum)
            recomputed = round(sum(float(d.get("adjustedScore", 0)) * float(d.get("weight", 0)) for d in dims) / w_sum, 1) if w_sum else 0.0
            counter.check(abs(float(overall) - recomputed) <= 0.11, "overallScore 与维度分权重确定性重算一致", (overall, recomputed))

        report = report_data.get("report") or {}
        cps = report.get("checkpoints") or []
        counter.check(isinstance(cps, list) and len(cps) > 0, "报告含逐考察点明细 checkpoints")
        missed = report.get("missedCheckpoints") or []
        counter.check(isinstance(missed, list) and len(missed) >= 1, "3 轮简短对练能指出遗漏/未深挖的考察点", len(missed))

        full_sess = itv.data("GET", f"/talent/coach/sessions/{sid}")
        turns = full_sess.get("turns") or []
        turn_map = {int(t["turnNo"]): interviewer_text_of(t) for t in turns if "turnNo" in t}
        bad_quotes = []
        checked_quotes = 0
        for cp in cps:
            if cp.get("coverageStatus") == "MISSING":
                continue
            for ev in (cp.get("evidence") or []):
                quote = str(ev.get("quote") or "").strip()
                if not quote:
                    continue
                checked_quotes += 1
                tno = int(ev.get("turnNo") or 0)
                src = turn_map.get(tno, "")
                if quote not in src:
                    bad_quotes.append((tno, quote[:40]))
        counter.check(len(bad_quotes) == 0, "所有非 MISSING 逐字证据 quote 都能在对应面试官原话中逐字找到（0 幻觉引用）", bad_quotes)
        print(f"  [info] verified verbatim quotes: {checked_quotes}, turns: {len(turns)}")

        notice = str(report_data.get("boundaryNotice") or "")
        counter.check("语音" in notice and ("非语言" in notice or "情绪" in notice), "报告返回语音/情绪/非语言边界声明全文")

        playbook = report_data.get("revealedPlaybook") or []
        counter.check(isinstance(playbook, list) and len(playbook) >= 1, "报告完成后可查看候选人隐藏信息揭示复盘")

        orig_score = report_data.get("overallScore")
        reviews_before = report_data.get("reviews") or []
        rev_resp = hr.call("POST", f"/talent/coach/sessions/{sid}/reviews", body={
            "reviewScope": "OVERALL", "reviewScore": 88.0,
            "comment": "E2E 人工复核：整体追问有针对性，建议后续核对量化口径与数据出处。",
        }, expect_code=None)
        counter.check(rev_resp.get("code") == 0, "具备复核权限的管理者可追加人工复核意见", rev_resp.get("message"))
        rep_after = itv.data("GET", f"/talent/coach/sessions/{sid}/report")
        counter.check(len(rep_after.get("reviews") or []) == len(reviews_before) + 1, "人工复核记录新增一条且可查询")
        counter.check(rep_after.get("overallScore") == orig_score, "人工复核不覆盖 AI 原始综合分（AI 原稿保留）")

    for cli in c.values():
        cli.close()
    return counter.summary("e2e_talent_g2_coach")


if __name__ == "__main__":
    sys.exit(main())
