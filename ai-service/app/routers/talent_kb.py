"""人才知识向量底座 AI 路由（AI-KNB-01~03，内部接口，必须校验 X-Internal-Token）。

端点（由知识底座波次实现）：
- ``POST /api/ai/talent-kb/embed``：已发布知识条目 ONNX 向量化并写入 Milvus ``talent_kb_vec``
- ``POST /api/ai/talent-kb/remove``：按 itemIds 或 packageId 删除向量
- ``POST /api/ai/talent-kb/search``：向量检索（Milvus 不可用时如实返回 ``retrievalMode="DB_FALLBACK_NEEDED"`` 交由 Java 降级）
"""

from fastapi import APIRouter

router = APIRouter(prefix="/api/ai/talent-kb", tags=["人才知识向量 AI-KNB"])
