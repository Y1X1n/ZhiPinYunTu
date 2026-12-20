"""AI 服务配置：pydantic-settings 读取环境变量与本地未入库的 .env（模板见 .env.example）。

约定（DEV_STANDARDS §8.1）：密钥只来自环境变量 / 本地 .env，不写日志、不入库；
真实环境变量优先级高于 .env 文件。
"""

from functools import lru_cache
from pathlib import Path
from typing import Any

from pydantic import Field, field_validator
from pydantic_settings import BaseSettings, SettingsConfigDict

# ai-service/ 目录（app/core/config.py → parents[2]），保证从任意工作目录启动都能定位 .env
BASE_DIR = Path(__file__).resolve().parents[2]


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
    deepseek_asr_base_url: str = Field(
        default="",
        validation_alias="DEEPSEEK_ASR_BASE_URL",
        description="ASR 接口根地址（OpenAI 兼容 /audio/transcriptions；PRD D20：默认空表示未配置，降级为文字作答）",
    )
    deepseek_asr_model: str = Field(
        default="",
        validation_alias="DEEPSEEK_ASR_MODEL",
        description="ASR 模型名（待定，PRD D1）；与 DEEPSEEK_ASR_BASE_URL 任一为空即视为未配置",
    )
    deepseek_tts_model: str = Field(
        default="",
        validation_alias="DEEPSEEK_TTS_MODEL",
        description="TTS 模型名（待定，PRD D1）",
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

    # ---- 派生属性 ----

    @property
    def llm_configured(self) -> bool:
        """DEEPSEEK_API_KEY 是否已配置（非空即视为已配置；不发起任何外部请求）。"""
        return bool(self.deepseek_api_key.strip())

    @property
    def asr_configured(self) -> bool:
        """ASR 是否已配置：DEEPSEEK_ASR_BASE_URL 与 DEEPSEEK_ASR_MODEL 均非空（且 LLM Key 已配置）。"""
        return bool(
            self.deepseek_asr_base_url.strip()
            and self.deepseek_asr_model.strip()
            and self.deepseek_api_key.strip()
        )

    @property
    def is_dev(self) -> bool:
        """是否本地开发环境（决定是否开启 CORS）。"""
        return self.app_env.strip().lower() == "dev"


@lru_cache
def get_settings() -> Settings:
    """返回进程级缓存的配置单例。"""
    return Settings()
