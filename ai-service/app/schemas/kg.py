"""知识图谱（AI-KG）请求模型占位：技能图谱构建与关系召回（Neo4j，PRD D17，P1）。"""

from typing import Any

from pydantic import Field

from app.schemas.common import ApiRequest


class KgBuildRequest(ApiRequest):
    """AI-KG-01 技能图谱构建输入占位（M3 实现，P1）。

    输入（预期）：来源类型（岗位画像 / 简历）、待抽取技能实体的内容或业务 id 列表、是否全量重建。
    输出（M3 实现）：技能实体抽取与归一 / 同义合并结果，共现与关联关系写入 Neo4j 的统计
    （节点 Candidate / Job / Skill / Company，关系 HAS_SKILL / REQUIRES_SKILL / RELATED_TO / POSTS，
    技能归一规则版本化，支持增量更新与全量重建）。
    """

    sourceType: str | None = Field(default=None, description="来源类型：JOB_PROFILE（岗位画像）/ RESUME（简历）")
    items: list[dict[str, Any]] | None = Field(default=None, description="待抽取技能实体的岗位画像或简历列表")
    fullRebuild: bool | None = Field(default=None, description="是否全量重建（false = 增量更新）")


class KgRecallRequest(ApiRequest):
    """AI-KG-02 关系召回输入占位（M3 实现，P1）。

    输入（预期）：技能列表（用于图谱扩展）、目标业务 id（候选人 / 职位）、Top-K 数量。
    输出（M3 实现）：技能扩展结果、相似候选人 / 职位关系列表与图谱解释路径，
    供与 Milvus 向量召回、ES 检索融合（推荐）及匹配理由解释使用。
    """

    skills: list[str] | None = Field(default=None, description="待扩展的技能列表")
    candidateId: str | None = Field(default=None, description="候选人业务 id")
    jobId: str | None = Field(default=None, description="职位业务 id")
    topK: int | None = Field(default=None, description="召回数量 Top-K")
