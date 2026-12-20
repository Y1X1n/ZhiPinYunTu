"""DeepSeek LLM 客户端封装（OpenAI 兼容协议）。

约定（DEV_STANDARDS §5.3 / PRD 7.5「AI 服务通用要求」）：
- LLM 统一经本模块调用 DeepSeek API；Key 只来自环境变量 ``DEEPSEEK_API_KEY``（PRD D4），
  不落库、不写日志；
- 每次调用必须记录调用观测日志：traceId、模型、token 用量（prompt / completion / total）、
  耗时、结果状态，支撑成本与质量分析；
- 结构化输出（解析 / 匹配评估 / 出题 / 评分）必须用 pydantic 模型校验，校验失败有限重试后降级，
  不写入半成品；
- 统一处理超时、有限重试（指数退避）与熔断降级，错误类别与后端 50xxx 错误码对齐；
- 用户文本仅作为数据传入，不作为指令拼接（防提示词注入）。

M0 骨架：只完成客户端构造与最小 ``chat_json`` 方法框架，不实际发起任何网络请求。
"""

from __future__ import annotations

from functools import lru_cache
from typing import Any

from openai import AsyncOpenAI
from pydantic import BaseModel

from app.core.config import Settings, get_settings


class LLMNotConfiguredError(RuntimeError):
    """未配置 DEEPSEEK_API_KEY 时调用 LLM 抛出（由中枢 / 业务服务映射为后端错误码）。"""


class DeepSeekClient:
    """DeepSeek OpenAI 兼容异步客户端。

    M0 骨架：构造本身不发起网络请求、不校验 Key 有效性；未配置 Key 时延迟到真实调用才抛出
    :class:`LLMNotConfiguredError`，保证应用在无 Key 环境下也能正常启动（``/healthz`` 返回
    ``llm_configured=false``）。
    """

    def __init__(self, settings: Settings | None = None) -> None:
        self._settings = settings or get_settings()
        self._client: AsyncOpenAI | None = None

    @property
    def configured(self) -> bool:
        """DEEPSEEK_API_KEY 是否已配置。"""
        return self._settings.llm_configured

    @property
    def chat_model(self) -> str:
        """默认对话模型名（DEEPSEEK_CHAT_MODEL）。"""
        return self._settings.deepseek_chat_model

    def _build_client(self) -> AsyncOpenAI:
        """懒加载 AsyncOpenAI 客户端；Key 为空时拒绝构造（绝不使用占位 Key 发起请求）。"""
        if not self.configured:
            raise LLMNotConfiguredError(
                "未配置 DEEPSEEK_API_KEY，无法调用 DeepSeek API（请在环境变量或 ai-service/.env 中配置）"
            )
        if self._client is None:
            self._client = AsyncOpenAI(
                api_key=self._settings.deepseek_api_key,
                base_url=self._settings.deepseek_base_url,
                timeout=30.0,  # 连接 / 读取超时（秒），M1 可配置化
                max_retries=2,  # SDK 内置有限重试（指数退避），M1 结合熔断 / 降级统一收敛
            )
        return self._client

    async def chat_json(
        self,
        messages: list[dict[str, str]],
        *,
        model: str | None = None,
        response_schema: type[BaseModel] | None = None,
        trace_id: str | None = None,
        temperature: float = 0.2,
        max_tokens: int | None = None,
    ) -> dict[str, Any]:
        """最小结构化对话方法框架（M0 不发起真实请求，M1 补齐实现）。

        参数：
        - ``messages``：OpenAI 兼容消息列表（role / content）；系统提示词来自版本化模板
          （app/prompts/），用户输入只能作为数据消息传入，禁止拼进系统指令。
        - ``model``：模型名，默认 ``DEEPSEEK_CHAT_MODEL``。
        - ``response_schema``：期望的结构化输出 pydantic 模型；M1 实现时以
          ``response_format={"type": "json_object"}`` 请求 JSON 并用该模型校验，
          校验失败按有限次数重试，仍失败则降级报错，不返回半成品。
        - ``trace_id``：链路追踪 ID，用于跨服务串联。
        - ``temperature`` / ``max_tokens``：采样参数。

        返回：通过 ``response_schema`` 校验的结构化 dict（未指定 schema 时返回解析后的 JSON dict）。

        M1 待补齐（每次真实调用都必须执行，DEV_STANDARDS §5.3 / PRD 7.5「调用观测」）：
        1. 记录调用观测日志：traceId、模型名、token 用量（prompt / completion / total）、耗时、
           结果状态（成功 / 超时 / 校验失败 / 降级），纳入限流与成本监控；
        2. 超时、有限重试（指数退避）与熔断 / 降级，错误类别映射后端 50xxx（如 50001 模型调用超时）；
        3. 结构化输出校验失败重试后降级，不写入半成品；
        4. Key 只经 ``_build_client`` 注入，严禁出现在日志或异常消息中。
        """
        raise NotImplementedError("M1 待实现：DeepSeek chat_json 结构化调用（含超时重试、pydantic 校验与调用观测）")


@lru_cache
def get_llm_client() -> DeepSeekClient:
    """返回进程级缓存的 DeepSeek 客户端（不发起任何网络请求）。"""
    return DeepSeekClient()
