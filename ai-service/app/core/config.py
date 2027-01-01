"""AI 服务配置：pydantic-settings 读取环境变量与本地未入库的 .env（模板见 .env.example）。

约定（DEV_STANDARDS §8.1）：密钥只来自环境变量 / 本地 .env，不写日志、不入库；
真实环境变量优先级高于 .env 文件。
"""

import logging
from functools import lru_cache
from pathlib import Path
from typing import Any, Self

from pydantic import Field, field_validator, model_validator
from pydantic_settings import BaseSettings, SettingsConfigDict

# ai-service/ 目录（app/core/config.py → parents[2]），保证从任意工作目录启动都能定位 .env
BASE_DIR = Path(__file__).resolve().parents[2]

logger = logging.getLogger("ai_service.config")

# 本地开发默认内部 Token；非 dev 环境仍使用该值时启动告警（须通过 INTERNAL_TOKEN 覆盖）
DEFAULT_INTERNAL_TOKEN = "zpy-internal-dev-token"


class Settings(BaseSettings):
    """AI 服务配置项（环境变量名与字段别名一致，大小写不敏感）。"""

    model_config = SettingsConfigDict(
        env_file=BASE_DIR / ".env",
        env_file_encoding="utf-8",
        case_sensitive=False,
        extra="ignore",
    )

    # ---- 运行环境 ----
    app_env: str = Field(
        default="dev",
        validation_alias="APP_ENV",
        description="运行环境：dev 开启本地前端 CORS，其他值不开启",
    )

    # ---- 服务间内部接口鉴权（X-Internal-Token，AI-MTC-01/03 向量写入 / 召回）----
    internal_token: str = Field(
        default=DEFAULT_INTERNAL_TOKEN,
        validation_alias="INTERNAL_TOKEN",
        description="内部接口鉴权 Token（请求头 X-Internal-Token，须与后端服务 zpy.internal-token 一致）",
    )

    # ---- DeepSeek（LLM 与全家桶工具 API 共用同一套 Key，PRD D4）----
    deepseek_api_key: str = Field(
        default="",
        validation_alias="DEEPSEEK_API_KEY",
        description="DeepSeek API Key；为空表示尚未配置",
    )
    deepseek_base_url: str = Field(
        default="https://api.deepseek.com",
        validation_alias="DEEPSEEK_BASE_URL",
        description="DeepSeek OpenAI 兼容接口地址",
    )
    deepseek_chat_model: str = Field(
        default="deepseek-chat",
        validation_alias="DEEPSEEK_CHAT_MODEL",
        description="对话 / 结构化输出模型",
    )
    # 语音能力（AI-VOC-01/02）走 DeepSeek 工具 API：{DEEPSEEK_BASE_URL}/v1/tools/asr 与 /v1/tools/tts，
    # 复用同一套 Key 与 BASE_URL，无需单独配置（PRD D21）

    # ---- 本地向量召回（AI-MTC-01/03；D19 更新：本地 ONNX embedding + Milvus，M8）----
    embedding_model_dir: str = Field(
        default="",
        validation_alias="EMBEDDING_MODEL_DIR",
        description="本地 embedding 模型目录（为空时使用 {ai-service}/models/bge-small-zh-v1.5）",
    )
    milvus_uri: str = Field(
        default="http://127.0.0.1:19530",
        validation_alias="MILVUS_URI",
        description="Milvus 服务地址",
    )
    milvus_token: str = Field(
        default="",
        validation_alias="MILVUS_TOKEN",
        description="Milvus 访问 Token（本地未开启鉴权时为空）",
    )

    # ---- AI 面试（M2）----
    interview_question_count: int = Field(
        default=5,
        validation_alias="INTERVIEW_QUESTION_COUNT",
        description="AI 面试默认出题数量（3-8，默认 5；越界自动钳制，非法值回退默认）",
    )

    # ---- Neo4j（技能图谱，PRD D17）----
    neo4j_uri: str = Field(
        default="bolt://localhost:7687",
        validation_alias="NEO4J_URI",
        description="Neo4j Bolt 地址",
    )
    neo4j_user: str = Field(
        default="neo4j",
        validation_alias="NEO4J_USER",
        description="Neo4j 用户名",
    )
    neo4j_password: str = Field(
        default="",
        validation_alias="NEO4J_PASSWORD",
        description="Neo4j 密码",
    )

    @field_validator("interview_question_count", mode="before")
    @classmethod
    def _coerce_question_count(cls, value: Any) -> int:
        """题量容错：非法值回退默认 5，越界钳制到 3-8。"""
        try:
            count = int(str(value).strip())
        except (TypeError, ValueError):
            return 5
        return max(3, min(8, count))

    @model_validator(mode="after")
    def _warn_default_internal_token(self) -> Self:
        """非 dev 环境仍使用默认内部 Token → 仅告警不阻断（部署时须通过 INTERNAL_TOKEN 覆盖）。"""
        if not self.is_dev and self.internal_token == DEFAULT_INTERNAL_TOKEN:
            logger.warning(
                "internal_token_default_in_non_dev app_env=%s：非本地部署必须通过 INTERNAL_TOKEN 更换默认内部 Token",
                self.app_env,
            )
        return self

    # ---- 派生属性 ----

    @property
    def llm_configured(self) -> bool:
        """DEEPSEEK_API_KEY 是否已配置（非空即视为已配置；不发起任何外部请求）。"""
        return bool(self.deepseek_api_key.strip())

    @property
    def asr_configured(self) -> bool:
        """ASR 是否可用：与 LLM 共用 DEEPSEEK_API_KEY（PRD D21），Key 非空即可用。"""
        return self.llm_configured

    @property
    def tts_configured(self) -> bool:
        """TTS 是否可用：与 LLM 共用 DEEPSEEK_API_KEY（PRD D21），Key 非空即可用。"""
        return self.llm_configured

    @property
    def asr_endpoint(self) -> str:
        """ASR 端点：{DEEPSEEK_BASE_URL}/v1/tools/asr（DeepSeek 工具 API）。"""
        return f"{self.deepseek_base_url.strip().rstrip('/')}/v1/tools/asr"

    @property
    def tts_endpoint(self) -> str:
        """TTS 端点：{DEEPSEEK_BASE_URL}/v1/tools/tts（DeepSeek 工具 API）。"""
        return f"{self.deepseek_base_url.strip().rstrip('/')}/v1/tools/tts"

    @property
    def embedding_model_path(self) -> Path:
        """本地 embedding 模型目录：显式配置优先，否则 {ai-service}/models/bge-small-zh-v1.5。"""
        configured = self.embedding_model_dir.strip()
        if configured:
            return Path(configured)
        return BASE_DIR / "models" / "bge-small-zh-v1.5"

    @property
    def is_dev(self) -> bool:
        """是否本地开发环境（决定是否开启 CORS）。"""
        return self.app_env.strip().lower() == "dev"


@lru_cache
def get_settings() -> Settings:
    """返回进程级缓存的配置单例。"""
    return Settings()
