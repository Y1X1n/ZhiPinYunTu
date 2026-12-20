"""职位匹配（AI-MTC）请求模型占位：向量化入库、匹配评估与推荐。"""

from typing import Any

from pydantic import Field

from app.schemas.common import ApiRequest


class MatchingEmbedRequest(ApiRequest):
    """AI-MTC-01 向量化写入输入占位（M1 定稿）。

    输入（预期）：业务类型（简历 / 岗位画像）、业务 id、待向量化内容、标量过滤字段
    （状态、城市、职位类别等）。
    输出（M1 实现）：写入 Milvus 集合 ``vec_resume`` / ``vec_job_profile`` 的结果，
    携带业务 id、Embedding 模型与版本、标量过滤字段、updatedAt。
    """

    bizType: str | None = Field(default=None, description="业务类型：RESUME（简历）/ JOB_PROFILE（岗位画像）")
    bizId: str | None = Field(default=None, description="业务 id（简历 id / 职位 id）")
    content: dict[str, Any] | None = Field(default=None, description="待向量化的结构化内容（简历或岗位画像）")
    status: str | None = Field(default=None, description="标量过滤字段：业务状态")
    city: str | None = Field(default=None, description="标量过滤字段：城市")
    category: str | None = Field(default=None, description="标量过滤字段：职位类别")


class MatchingEvaluateRequest(ApiRequest):
    """AI-MTC-02 匹配评估输入占位（M1 定稿）。

    输入（预期）：职位（JD 文本 + 岗位画像）+ 简历（结构化内容或快照引用）。
    输出（M1 实现）：匹配总分（0–100）+ 分维度分（技能、经验、学历、薪资、城市，PRD D7）+
    引用简历证据的推荐理由，结构化 JSON；评估维度不得包含性别、民族、婚育等歧视性因素（NFR-10）。
    """

    job: dict[str, Any] | None = Field(default=None, description="职位信息：JD 文本 + 岗位画像")
    resume: dict[str, Any] | None = Field(default=None, description="简历快照或结构化简历内容")


class MatchingRecommendRequest(ApiRequest):
    """AI-MTC-03 推荐输入占位（M1 定稿）。

    输入（预期）：推荐侧（求职者侧职位推荐 / HR 侧候选人推荐，HR 侧为 P1）、主体业务 id、Top-K 数量。
    输出（M1 实现）：Milvus 向量 Top-K 召回 + 规则过滤 + 重排后的推荐列表（含分数与理由）。
    """

    side: str | None = Field(default=None, description="推荐侧：CANDIDATE（求职者侧职位推荐）/ HR（HR 侧候选人推荐，P1）")
    bizId: str | None = Field(default=None, description="主体业务 id（求职者 id 或职位 id）")
    topK: int | None = Field(default=None, description="召回数量 Top-K")
