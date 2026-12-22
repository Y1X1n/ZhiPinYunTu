"""人才盘点洞察与员工发展建议 AI 路由（AI-INV-01 / AI-DVP-01~02，内部接口，必须校验 X-Internal-Token）。

端点（由对应波次实现）：
- ``POST /api/ai/talent-insight/inventory``：盘点三分类洞察（inventory_insight_graph）
- ``POST /api/ai/talent-insight/development``：员工发展建议草稿（dev_plan_graph）
"""

from fastapi import APIRouter

router = APIRouter(prefix="/api/ai/talent-insight", tags=["人才洞察与发展 AI-INV/AI-DVP"])
