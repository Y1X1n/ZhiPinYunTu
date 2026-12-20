"""Neo4j 技能图谱服务（AI-KG-01 技能图谱构建 / AI-KG-02 图谱关系召回，M4_CONTRACTS §4）。

- 连接：``neo4j`` 官方异步驱动，按需惰性创建（按运行事件循环复用）；首次使用建立唯一约束
  （``Skill.name`` / ``Job.sourceId`` / ``Candidate.sourceId``，``CREATE CONSTRAINT ... IF NOT EXISTS``，
  约束创建失败仅告警容错）；连通性 / 认证 / 查询异常统一映射为 HTTP 503 ``KG_UNAVAILABLE``：
  ``{"code":"KG_UNAVAILABLE","message":"知识图谱服务暂不可用","requirement":"AI-KG-01|02"}``；
- AI-KG-01 ``build``：技能归一 / 抽取（DeepSeek，提示词 ``app/prompts/kg.py`` ``v1``）→ Cypher MERGE 写入：
  ``MERGE (s:Skill {name})``、``MERGE (e:Job|Candidate {sourceId})``、
  ``(e)-[:REQUIRES_SKILL|HAS_SKILL]->(s)``；同来源技能两两共现
  ``(a)-[:RELATED_TO {weight}]->(b)``（按规范名字典序统一方向避免双向重复，weight 累加）；
- AI-KG-02 ``recall``：入参技能 LLM 归一（复用 build 的归一函数）→ 与图内 Skill 名对齐
  （精确匹配优先 + 不区分大小写兜底）→ ``RELATED_TO`` 一跳无向扩展 → 直接共享技能数 c1、
  扩展共享技能数 c2，``score = c1*1.0 + c2*0.5``（保留两位小数），仅返回 score > 0，
  按 score DESC 取 ``limit``，响应 ``{expandedSkills, matches:[{sourceType, sourceId, score, sharedSkills}]}``；
- 幂等性（简化实现，README 已说明）：每次 build 先删除该来源旧 ``HAS_SKILL`` / ``REQUIRES_SKILL`` 关系再重建
  （来源技能变化时不留脏关系），``RELATED_TO`` 按本次来源内技能配对 ``weight += 1``——同一来源重复 build
  会使 weight 虚增（契约允许的简化）。
"""

from __future__ import annotations

import asyncio
import logging
from typing import Any

from fastapi import status
from neo4j import AsyncDriver, AsyncGraphDatabase, EagerResult
from neo4j.exceptions import GqlError

from app.core.config import get_settings
from app.core.errors import AIError, LLMError, to_ai_error
from app.prompts import kg as kg_prompts
from app.schemas.kg import (
    MAX_KG_BUILD_TEXT_CHARS,
    MAX_KG_EXTRACTED_SKILLS,
    MAX_KG_INPUT_SKILLS,
    MAX_KG_SKILL_NAME_CHARS,
    KgBuildRequest,
    KgBuildResponse,
    KgExtractLLMOutput,
    KgNormalizeLLMOutput,
    KgRecallMatch,
    KgRecallRequest,
    KgRecallResponse,
    normalize_skill_items,
)
from app.services.llm import get_llm_client

logger = logging.getLogger("ai_service.kg")

KG_UNAVAILABLE_CODE = "KG_UNAVAILABLE"
KG_UNAVAILABLE_MESSAGE = "知识图谱服务暂不可用"

# 驱动连接超时（秒）：Neo4j 不可达时尽快失败并返回 503
DRIVER_CONNECTION_TIMEOUT_SECONDS = 5.0

# 召回打分权重（M4_CONTRACTS §4 AI-KG-02）：直接共享 1.0 / RELATED_TO 一跳扩展 0.5
DIRECT_SKILL_WEIGHT = 1.0
EXPANDED_SKILL_WEIGHT = 0.5

# 来源类型 → (Neo4j 节点标签, 实体-技能关系类型)；仅内部常量参与 Cypher 拼接，不含用户输入
_ENTITY_SPECS: dict[str, tuple[str, str]] = {
    "JOB": ("Job", "REQUIRES_SKILL"),
    "RESUME": ("Candidate", "HAS_SKILL"),
}

# 唯一约束（幂等，IF NOT EXISTS）；Neo4j 5.x 语法
_CONSTRAINT_STATEMENTS: tuple[str, ...] = (
    "CREATE CONSTRAINT skill_name_unique IF NOT EXISTS FOR (s:Skill) REQUIRE s.name IS UNIQUE",
    "CREATE CONSTRAINT job_source_id_unique IF NOT EXISTS FOR (j:Job) REQUIRE j.sourceId IS UNIQUE",
    "CREATE CONSTRAINT candidate_source_id_unique IF NOT EXISTS FOR (c:Candidate) REQUIRE c.sourceId IS UNIQUE",
)

# 图谱驱动相关的可预期异常（连接 / 认证 / 会话 / Cypher 执行失败 → 503 KG_UNAVAILABLE）
_DRIVER_ERRORS = (GqlError, OSError, ValueError)

# ---- 进程级惰性连接状态 ----
_driver: AsyncDriver | None = None
_driver_loop: asyncio.AbstractEventLoop | None = None
_constraints_ready: bool = False


# ---------------------------------------------------------------------------
# 错误映射
# ---------------------------------------------------------------------------
def _unavailable(requirement: str, trace_id: str | None, exc: BaseException) -> AIError:
    """把 Neo4j 驱动层异常映射为 HTTP 503 ``KG_UNAVAILABLE``（日志不含密码）。"""
    detail = " ".join(str(exc).split())[:160]
    logger.warning(
        "kg_unavailable requirement=%s traceId=%s errorType=%s error=%s",
        requirement,
        trace_id or "-",
        type(exc).__name__,
        detail,
    )
    return AIError(
        code=KG_UNAVAILABLE_CODE,
        message=KG_UNAVAILABLE_MESSAGE,
        requirement=requirement,
        status_code=status.HTTP_503_SERVICE_UNAVAILABLE,
        trace_id=trace_id,
    )


# ---------------------------------------------------------------------------
# 连接与执行
# ---------------------------------------------------------------------------
def _get_driver(requirement: str, trace_id: str | None) -> AsyncDriver:
    """按需惰性创建（并在同一事件循环内复用）Neo4j 异步驱动；配置非法 → 503。"""
    global _driver, _driver_loop, _constraints_ready
    loop = asyncio.get_running_loop()
    if _driver is not None and _driver_loop is loop:
        return _driver
    settings = get_settings()
    try:
        driver = AsyncGraphDatabase.driver(
            settings.neo4j_uri,
            auth=(settings.neo4j_user, settings.neo4j_password),
            connection_timeout=DRIVER_CONNECTION_TIMEOUT_SECONDS,
        )
    except Exception as exc:  # noqa: BLE001 - URI 非法 / 配置错误统一视为图谱不可用
        raise _unavailable(requirement, trace_id, exc) from exc
    _driver = driver
    _driver_loop = loop
    _constraints_ready = False
    return driver


async def _ensure_ready(driver: AsyncDriver, *, requirement: str, trace_id: str | None) -> None:
    """校验连通性 / 认证，并在首次使用时建立唯一约束（约束创建失败仅告警，不阻断请求）。"""
    global _constraints_ready
    try:
        await driver.verify_connectivity()
    except _DRIVER_ERRORS as exc:
        raise _unavailable(requirement, trace_id, exc) from exc
    if _constraints_ready:
        return
    for index, statement in enumerate(_CONSTRAINT_STATEMENTS, start=1):
        try:
            await driver.execute_query(statement)
        except _DRIVER_ERRORS as exc:
            logger.warning(
                "kg_constraint_failed requirement=%s traceId=%s constraint=%d errorType=%s",
                requirement,
                trace_id or "-",
                index,
                type(exc).__name__,
            )
    _constraints_ready = True


async def _execute(
    driver: AsyncDriver,
    query: str,
    params: dict[str, Any] | None,
    *,
    requirement: str,
    trace_id: str | None,
    routing: str = "w",
) -> EagerResult:
    """执行单条 Cypher 查询；驱动层异常统一映射为 503 ``KG_UNAVAILABLE``。"""
    try:
        return await driver.execute_query(query, params or {}, routing_=routing)
    except _DRIVER_ERRORS as exc:
        raise _unavailable(requirement, trace_id, exc) from exc


# ---------------------------------------------------------------------------
# LLM：技能归一 / 文本技能抽取
# ---------------------------------------------------------------------------
async def _call_llm_json(
    messages: list[dict[str, str]],
    *,
    schema: type[Any],
    requirement: str,
    prompt_version: str,
    trace_id: str | None,
    temperature: float,
    max_tokens: int,
) -> dict[str, Any]:
    """调用 DeepSeek 结构化输出；LLM 异常统一映射为带 HTTP 状态的 AIError（502 / 503 / 504）。"""
    client = get_llm_client()
    try:
        return await client.chat_json(
            messages,
            response_schema=schema,
            trace_id=trace_id,
            requirement=requirement,
            prompt_version=prompt_version,
            temperature=temperature,
            max_tokens=max_tokens,
        )
    except LLMError as exc:
        raise to_ai_error(exc, requirement=requirement, trace_id=trace_id) from exc


async def normalize_skill_names(
    skills: list[str],
    *,
    requirement: str,
    prompt_version: str,
    trace_id: str | None,
) -> list[str]:
    """用 LLM 把技能列表归一为规范名（同义合并；LLM 未覆盖的条目保留原样；结果去重、保持顺序）。

    ``/kg/build``（requirement=AI-KG-01）与 ``/kg/recall``（requirement=AI-KG-02）复用本函数。
    """
    cleaned = normalize_skill_items(skills, limit=MAX_KG_INPUT_SKILLS)
    if not cleaned:
        return []
    messages = kg_prompts.build_normalize_messages(cleaned)
    raw = await _call_llm_json(
        messages,
        schema=KgNormalizeLLMOutput,
        requirement=requirement,
        prompt_version=prompt_version,
        trace_id=trace_id,
        temperature=0.0,
        max_tokens=max(600, min(2000, 120 * len(cleaned))),
    )
    output = KgNormalizeLLMOutput.model_validate(raw)

    # raw（忽略大小写）→ canonical；只采纳首次出现的有效映射
    mapping: dict[str, str] = {}
    for item in output.normalized:
        key = item.raw.strip().casefold()
        canonical = item.canonical.strip()[:MAX_KG_SKILL_NAME_CHARS].strip()
        if key and canonical and key not in mapping:
            mapping[key] = canonical

    result: list[str] = []
    seen: set[str] = set()
    for original in cleaned:
        canonical = mapping.get(original.casefold(), original)
        dedupe_key = canonical.casefold()
        if dedupe_key in seen:
            continue
        seen.add(dedupe_key)
        result.append(canonical)
    return result


async def extract_skill_names(text: str, *, trace_id: str | None) -> list[str]:
    """用 LLM 从职位 / 简历文本中抽取关键技能（≤ 15 个，规范写法，去重）。"""
    excerpt = text.strip()[:MAX_KG_BUILD_TEXT_CHARS]
    if not excerpt:
        return []
    messages = kg_prompts.build_extract_messages(excerpt)
    raw = await _call_llm_json(
        messages,
        schema=KgExtractLLMOutput,
        requirement=kg_prompts.PROMPT_ID,
        prompt_version=kg_prompts.PROMPT_FULL_VERSION,
        trace_id=trace_id,
        temperature=0.0,
        max_tokens=800,
    )
    output = KgExtractLLMOutput.model_validate(raw)
    return normalize_skill_items(output.skills, limit=MAX_KG_EXTRACTED_SKILLS)


# ---------------------------------------------------------------------------
# AI-KG-01 技能图谱构建
# ---------------------------------------------------------------------------
def _build_cooccurrence_pairs(skills: list[str]) -> list[list[str]]:
    """同来源技能两两共现配对：按规范名字典序排序后取 (i<j)，统一 a→b 方向避免双向重复。"""
    ordered = sorted(skills)
    pairs: list[list[str]] = []
    for i in range(len(ordered)):
        for j in range(i + 1, len(ordered)):
            pairs.append([ordered[i], ordered[j]])
    return pairs


async def build(payload: KgBuildRequest) -> KgBuildResponse:
    """AI-KG-01 技能图谱构建：技能归一 / 抽取 → Neo4j MERGE 写入（幂等）。"""
    requirement = kg_prompts.PROMPT_ID
    trace_id = payload.traceId
    driver = _get_driver(requirement, trace_id)
    await _ensure_ready(driver, requirement=requirement, trace_id=trace_id)

    if payload.skills:
        skills = await normalize_skill_names(
            payload.skills,
            requirement=requirement,
            prompt_version=kg_prompts.PROMPT_FULL_VERSION,
            trace_id=trace_id,
        )
    else:
        skills = await extract_skill_names(payload.text or "", trace_id=trace_id)

    entity_label, relation_type = _ENTITY_SPECS[payload.type]
    source_id = payload.sourceId

    # 1) 清理该来源旧的实体-技能关系（来源技能发生变化时不留脏关系；Skill 节点保留供共现复用）
    await _execute(
        driver,
        f"MATCH (e:{entity_label} {{sourceId: $sourceId}})-[r:{relation_type}]->(:Skill) DELETE r",
        {"sourceId": source_id},
        requirement=requirement,
        trace_id=trace_id,
    )
    # 2) MERGE 实体 / 技能节点并建立实体-技能关系
    await _execute(
        driver,
        (
            f"MERGE (e:{entity_label} {{sourceId: $sourceId}}) "
            "WITH e "
            "UNWIND $skills AS name "
            "MERGE (s:Skill {name: name}) "
            f"MERGE (e)-[:{relation_type}]->(s) "
            "RETURN count(s) AS skillCount"
        ),
        {"sourceId": source_id, "skills": skills},
        requirement=requirement,
        trace_id=trace_id,
    )
    # 3) 同来源技能两两共现 RELATED_TO（weight：首次 1，已存在则 +1）
    pairs = _build_cooccurrence_pairs(skills)
    if pairs:
        await _execute(
            driver,
            (
                "UNWIND $pairs AS pair "
                "MATCH (a:Skill {name: pair[0]}) "
                "MATCH (b:Skill {name: pair[1]}) "
                "MERGE (a)-[r:RELATED_TO]->(b) "
                "ON CREATE SET r.weight = 1 "
                "ON MATCH SET r.weight = coalesce(r.weight, 0) + 1 "
                "RETURN count(r) AS pairCount"
            ),
            {"pairs": pairs},
            requirement=requirement,
            trace_id=trace_id,
        )

    # relationships = 本次合并的来源-技能关系数 + 技能共现关系数
    relationships = len(skills) + len(pairs)
    logger.info(
        "kg_build_done requirement=%s traceId=%s type=%s sourceId=%s skills=%d pairs=%d relationships=%d",
        requirement,
        trace_id or "-",
        payload.type,
        source_id,
        len(skills),
        len(pairs),
        relationships,
    )
    return KgBuildResponse(
        type=payload.type,
        sourceId=source_id,
        skills=skills,
        relationships=relationships,
    )


# ---------------------------------------------------------------------------
# AI-KG-02 图谱关系召回
# ---------------------------------------------------------------------------
async def _align_with_graph_skills(
    driver: AsyncDriver,
    names: list[str],
    *,
    requirement: str,
    trace_id: str | None,
) -> list[str]:
    """把归一后的技能名与图内已有 Skill.name 对齐：精确匹配优先，不区分大小写兜底；未命中则丢弃。"""
    if not names:
        return []
    result = await _execute(
        driver,
        (
            "UNWIND $names AS name "
            "MATCH (s:Skill) "
            "WHERE s.name = name OR toLower(s.name) = toLower(name) "
            "RETURN s.name AS graphName, name AS queryName, s.name = name AS exact"
        ),
        {"names": names},
        requirement=requirement,
        trace_id=trace_id,
        routing="r",
    )
    exact: dict[str, str] = {}
    loose: dict[str, set[str]] = {}
    for record in result.records:
        graph_name = record["graphName"]
        query_name = record["queryName"]
        if not isinstance(graph_name, str) or not isinstance(query_name, str):
            continue
        if record["exact"]:
            exact[query_name] = graph_name
        else:
            loose.setdefault(query_name, set()).add(graph_name)
    aligned: list[str] = []
    seen: set[str] = set()
    for name in names:
        target = exact.get(name)
        if target is None:
            candidates = loose.get(name)
            target = sorted(candidates)[0] if candidates else None
        if target and target not in seen:
            seen.add(target)
            aligned.append(target)
    return aligned


async def _expanded_skills(
    driver: AsyncDriver,
    aligned: list[str],
    *,
    requirement: str,
    trace_id: str | None,
) -> list[str]:
    """经 RELATED_TO 一跳（无向）扩展出的技能名（不含直接命中的技能本身），按 weight DESC、name ASC 排序。"""
    result = await _execute(
        driver,
        (
            "UNWIND $names AS name "
            "MATCH (s:Skill {name: name})-[r:RELATED_TO]-(n:Skill) "
            "WHERE NOT n.name IN $names "
            "RETURN n.name AS name, max(coalesce(r.weight, 1)) AS weight "
            "ORDER BY weight DESC, name ASC"
        ),
        {"names": aligned},
        requirement=requirement,
        trace_id=trace_id,
        routing="r",
    )
    expanded: list[str] = []
    seen: set[str] = set()
    for record in result.records:
        name = record["name"]
        if isinstance(name, str) and name not in seen:
            seen.add(name)
            expanded.append(name)
    return expanded


async def _match_entities(
    driver: AsyncDriver,
    target_type: str,
    direct: list[str],
    expanded: list[str],
    *,
    requirement: str,
    trace_id: str | None,
) -> list[KgRecallMatch]:
    """按直接共享技能数 c1 与扩展共享技能数 c2 计算召回得分（score 仅保留两位小数）。"""
    entity_label, relation_type = _ENTITY_SPECS[target_type]
    result = await _execute(
        driver,
        (
            f"MATCH (e:{entity_label})-[:{relation_type}]->(s:Skill) "
            "WITH e, collect(DISTINCT s.name) AS owned "
            "WITH e, "
            "[x IN owned WHERE x IN $direct] AS shared, "
            "[x IN owned WHERE x IN $expanded] AS viaExpanded "
            "WHERE size(shared) > 0 OR size(viaExpanded) > 0 "
            "RETURN toString(e.sourceId) AS sourceId, shared AS sharedSkills, "
            "size(shared) AS c1, size(viaExpanded) AS c2"
        ),
        {"direct": direct, "expanded": expanded},
        requirement=requirement,
        trace_id=trace_id,
        routing="r",
    )
    input_order = {name: index for index, name in enumerate(direct)}
    matches: list[KgRecallMatch] = []
    for record in result.records:
        raw_source_id = record["sourceId"]
        if raw_source_id is None:
            continue
        shared_names = [name for name in (record["sharedSkills"] or []) if isinstance(name, str)]
        shared_names.sort(key=lambda name: (input_order.get(name, len(input_order)), name))
        c1 = int(record["c1"] or 0)
        c2 = int(record["c2"] or 0)
        score = round(c1 * DIRECT_SKILL_WEIGHT + c2 * EXPANDED_SKILL_WEIGHT, 2)
        if score <= 0:
            continue
        matches.append(
            KgRecallMatch(
                sourceType=target_type,  # type: ignore[arg-type] - 取值来自 KgRecallRequest 的 Literal 校验
                sourceId=str(raw_source_id),
                score=score,
                sharedSkills=shared_names,
            )
        )
    return matches


async def recall(payload: KgRecallRequest) -> KgRecallResponse:
    """AI-KG-02 图谱关系召回：归一 → 图内对齐 → 一跳扩展 → 打分排序取 limit。"""
    requirement = kg_prompts.RECALL_PROMPT_ID
    trace_id = payload.traceId
    driver = _get_driver(requirement, trace_id)
    await _ensure_ready(driver, requirement=requirement, trace_id=trace_id)

    normalized = await normalize_skill_names(
        payload.skills,
        requirement=requirement,
        prompt_version=kg_prompts.RECALL_PROMPT_FULL_VERSION,
        trace_id=trace_id,
    )
    aligned = await _align_with_graph_skills(driver, normalized, requirement=requirement, trace_id=trace_id)
    if not aligned:
        logger.info(
            "kg_recall_done requirement=%s traceId=%s targetType=%s input=%d aligned=0 expanded=0 matches=0",
            requirement,
            trace_id or "-",
            payload.targetType,
            len(normalized),
        )
        return KgRecallResponse(expandedSkills=[], matches=[])

    expanded = await _expanded_skills(driver, aligned, requirement=requirement, trace_id=trace_id)
    matches = await _match_entities(
        driver,
        payload.targetType,
        aligned,
        expanded,
        requirement=requirement,
        trace_id=trace_id,
    )
    matches.sort(key=lambda item: (-item.score, -len(item.sharedSkills), item.sourceId))
    matches = matches[: payload.limit]

    logger.info(
        "kg_recall_done requirement=%s traceId=%s targetType=%s input=%d aligned=%d expanded=%d matches=%d limit=%d",
        requirement,
        trace_id or "-",
        payload.targetType,
        len(normalized),
        len(aligned),
        len(expanded),
        len(matches),
        payload.limit,
    )
    return KgRecallResponse(expandedSkills=expanded, matches=matches)
