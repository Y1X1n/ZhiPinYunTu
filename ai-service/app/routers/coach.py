"""识人模拟对练 AI 路由（AI-CCH-01 / AI-CCH-02，内部接口，必须校验 X-Internal-Token）。

端点（由国金对练波次实现）：
- ``POST /api/ai/coach/turn``：AI 候选人单轮动态应答（LangGraph coach_turn_graph）
- ``POST /api/ai/coach/evaluate``：对练报告评估（LangGraph coach_eval_graph，锚点判级 + 逐字证据守卫 + 确定性加权）
"""

from fastapi import APIRouter

router = APIRouter(prefix="/api/ai/coach", tags=["识人模拟对练 AI-CCH"])
