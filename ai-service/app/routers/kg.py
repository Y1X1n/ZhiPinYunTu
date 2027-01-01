"""知识图谱路由（AI-KG）：技能图谱构建与关系召回（Neo4j，M4 真实实现）。

- ``POST /api/ai/kg/build``：内部写接口（按调用方 sourceId MERGE / DELETE），须校验 ``X-Internal-Token``；
- ``POST /api/ai/kg/recall``：公开只读接口（网关 JWT），前端 / E2E 直接调用，不加内部 Token。
"""

from fastapi import APIRouter

from app.core.internal_auth import internal_guard
from app.schemas.common import DEFAULT_ERROR_RESPONSES
from app.schemas.kg import KgBuildRequest, KgBuildResponse, KgRecallRequest, KgRecallResponse
from app.services import kg as kg_service

router = APIRouter(prefix="/api/ai/kg", tags=["知识图谱 AI-KG"])


@router.post(
    "/build",
    response_model=KgBuildResponse,
    responses=DEFAULT_ERROR_RESPONSES,
    summary="技能图谱构建（AI-KG-01）",
    dependencies=[internal_guard("AI-KG-01")],
)
async def build_skill_graph(payload: KgBuildRequest) -> KgBuildResponse:
    """AI-KG-01 技能图谱构建（Neo4j + DeepSeek，真实实现）。

    鉴权：请求头 ``X-Internal-Token`` 须与服务端配置一致，否则 403 ``FORBIDDEN``（先于请求体校验）。

    输入（见 KgBuildRequest）：``{type:"JOB"|"RESUME", sourceId, text?, skills?}``；
    校验：``type`` 非法、``sourceId`` 为空、``skills`` 与 ``text`` 同时为空 → HTTP 422 ``VALIDATION_ERROR``
    （requirement ``AI-KG-01``）。

    处理：``skills`` 提供（非空）时用 LLM 归一为规范技能名（同义合并如 Vue.js / Vue3 → Vue3、
    Java / J2SE → Java、SpringBoot → Spring Boot，未识别项保留原样）；仅提供 ``text`` 时用 LLM 抽取
    关键技能（≤ 15 个）。随后写入 Neo4j：``MERGE (s:Skill {name})``、
    ``MERGE (e:Job|Candidate {sourceId})``、``(e)-[:REQUIRES_SKILL|HAS_SKILL]->(s)``；同来源技能两两
    共现 ``(a)-[:RELATED_TO {weight}]->(b)``（规范名字典序方向、weight 累加）。

    输出：``{type, sourceId, skills:[规范名去重], relationships}``；``relationships`` 为本次合并的
    来源-技能关系数与技能共现关系数之和。Neo4j 连接 / 认证失败 → HTTP 503 ``KG_UNAVAILABLE``；
    LLM 失败沿用 502 / 503 / 504。提示词版本 ``AI-KG-01:v1``。
    """
    return await kg_service.build(payload)


@router.post(
    "/recall",
    response_model=KgRecallResponse,
    responses=DEFAULT_ERROR_RESPONSES,
    summary="图谱关系召回（AI-KG-02）",
)
async def recall_from_graph(payload: KgRecallRequest) -> KgRecallResponse:
    """AI-KG-02 图谱关系召回（Neo4j + DeepSeek，真实实现）。

    输入（见 KgRecallRequest）：``{targetType:"RESUME"|"JOB", skills:[...], limit?}``；
    校验：``targetType`` 非法、``skills`` 为空 → HTTP 422 ``VALIDATION_ERROR``（requirement ``AI-KG-02``）；
    ``limit`` 默认 10、最大 50（越界钳制）。

    处理：入参技能先经 LLM 归一并与图内已有 ``Skill.name`` 对齐（规范化后精确匹配 + 不区分大小写兜底），
    再经 ``RELATED_TO`` 一跳（无向）扩展；对目标节点（``targetType=RESUME`` → Candidate / ``HAS_SKILL``，
    ``JOB`` → Job / ``REQUIRES_SKILL``）计算 ``score = c1*1.0 + c2*0.5``（c1 为直接共享技能数，
    c2 为扩展共享技能数），仅返回 score > 0 的节点，按 score DESC 取 ``limit``。

    输出：``{expandedSkills:[通过 RELATED_TO 扩展出的技能名], matches:[{sourceType, sourceId, score, sharedSkills}]}``。
    Neo4j 连接 / 认证失败 → HTTP 503 ``KG_UNAVAILABLE``；LLM 失败沿用 502 / 503 / 504。
    提示词版本 ``AI-KG-02:v1``（复用归一模板）。
    """
    return await kg_service.recall(payload)
