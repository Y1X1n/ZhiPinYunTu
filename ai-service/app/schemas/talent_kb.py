"""人才知识向量底座（AI-KNB-01/02/03）请求与响应模型。

契约依据：docs/TALENT_CONTRACTS.md §6.3、§7.2。
- 字段命名直接使用 camelCase；额外字段忽略（``extra="ignore"``）；
- ``remove`` 必须至少提供非空 ``itemIds`` 或 ``packageId``，否则 422；
- ``search.kbTypes`` 仅允许安全白名单字符 ``[A-Z_]``（防 Milvus 过滤表达式注入）；
- ``search.topK`` 默认 5，钳制到 1..20。
"""

from __future__ import annotations

import re

from pydantic import BaseModel, ConfigDict, Field, field_validator, model_validator

from app.schemas.common import NonEmptyStr

KB_TYPE_WHITELIST_RE = re.compile(r"^[A-Z_]+$")


class TalentKbEmbedItem(BaseModel):
    """单条待向量化知识条目（``companyId`` 必填，用于多租户隔离过滤）。"""

    model_config = ConfigDict(extra="ignore")

    itemId: int
    companyId: int
    itemCode: str
    kbType: str
    jobFamily: str | None = None
    title: str
    text: str


class TalentKbEmbedRequest(BaseModel):
    model_config = ConfigDict(extra="ignore")

    traceId: str | None = None
    packageId: int
    items: list[TalentKbEmbedItem] = Field(default_factory=list)


class TalentKbEmbedResponse(BaseModel):
    model_config = ConfigDict(extra="ignore")

    upsertedCount: int
    collection: str = "talent_kb_vec"


class TalentKbRemoveRequest(BaseModel):
    model_config = ConfigDict(extra="ignore")

    traceId: str | None = None
    itemIds: list[int] | None = None
    packageId: int | None = None

    @model_validator(mode="after")
    def _require_selector(self) -> "TalentKbRemoveRequest":
        has_item_ids = bool(self.itemIds)
        has_package = self.packageId is not None
        if not has_item_ids and not has_package:
            raise ValueError("itemIds 与 packageId 至少传一个（itemIds 不能为空数组）")
        return self


class TalentKbRemoveResponse(BaseModel):
    model_config = ConfigDict(extra="ignore")

    removedCount: int


class TalentKbSearchRequest(BaseModel):
    model_config = ConfigDict(extra="ignore")

    traceId: str | None = None
    companyId: int
    packageId: int
    queryText: NonEmptyStr
    kbTypes: list[str] | None = None
    jobFamily: str | None = None
    topK: int = 5

    @field_validator("topK", mode="before")
    @classmethod
    def _clamp_top_k(cls, value: object) -> int:
        if value is None:
            return 5
        number = int(value)  # 非整数交给 Pydantic 统一转 422
        return max(1, min(20, number))

    @field_validator("kbTypes")
    @classmethod
    def _validate_kb_types(cls, value: list[str] | None) -> list[str] | None:
        if value is None:
            return None
        cleaned: list[str] = []
        for raw in value:
            if raw is None:
                continue
            text = str(raw).strip()
            if not text:
                continue
            if not KB_TYPE_WHITELIST_RE.fullmatch(text):
                raise ValueError("kbTypes 元素仅允许大写字母与下划线（[A-Z_]）")
            if text not in cleaned:
                cleaned.append(text)
        return cleaned or None


class TalentKbSearchItem(BaseModel):
    model_config = ConfigDict(extra="ignore")

    itemId: int
    itemCode: str
    kbType: str
    title: str
    snippet: str
    score: float


class TalentKbSearchResponse(BaseModel):
    model_config = ConfigDict(extra="ignore")

    items: list[TalentKbSearchItem]
    retrievalMode: str
