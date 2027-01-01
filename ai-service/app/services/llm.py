"""DeepSeek LLM 客户端封装（OpenAI 兼容协议 · M1 真实调用实现）。

约定（DEV_STANDARDS §5.3 / PRD 7.5「AI 服务通用要求」）：
- LLM 统一经本模块调用 DeepSeek API；Key 只来自环境变量 ``DEEPSEEK_API_KEY``（PRD D4），
  不落库、不写日志（日志与异常消息中的 ``sk-`` 形态字符串统一脱敏）；
- 每次调用记录观测日志：requirement、promptVersion、traceId、模型、token 用量
  （prompt / completion / total）、耗时、结果状态（成功 / 超时 / 上游失败 / 校验失败），
  **不记录用户正文与密钥**；
- 超时：连接 10s / 读取 60s；有限重试（指数退避，最多 3 次尝试，超时最多重试 1 次）；
- 结构化输出：优先 ``response_format={"type": "json_object"}``，若上游不支持该参数自动降级为
  提示词约束（并记忆降级状态）；JSON 解析后以 pydantic 模型校验，校验失败带纠错提示重试一次，
  仍失败则抛 :class:`LLMOutputInvalidError`（不返回半成品）；另提供 :meth:`DeepSeekClient.chat_text`
  纯文本调用（不强制 JSON），用于结构化输出多次失败后的降级（如 AI-QA-01）；
- 流式输出（M8）：:meth:`DeepSeekClient.chat_stream` 基于 ``chat.completions.create(..., stream=True)``
  逐块产出 ``delta.content``（跳过空块）；仅在尚未输出任何内容时做有限重试，已输出部分不重试；
- 异常类型：:class:`LLMNotConfiguredError` / :class:`LLMTimeoutError` / :class:`LLMUpstreamError` /
  :class:`LLMOutputInvalidError`（定义于 ``app.core.errors``，由服务层映射为统一错误响应）。
"""

from __future__ import annotations

import asyncio
import json
import logging
import re
import time
from functools import lru_cache
from typing import Any, AsyncIterator

from openai import (
    APIConnectionError,
    APIStatusError,
    APITimeoutError,
    AsyncOpenAI,
    OpenAIError,
    Timeout,
)
from pydantic import BaseModel, ValidationError

from app.core.config import Settings, get_settings
from app.core.errors import (
    LLMError,
    LLMNotConfiguredError,
    LLMOutputInvalidError,
    LLMTimeoutError,
    LLMUpstreamError,
)

logger = logging.getLogger("ai_service.llm")

# 超时（秒）：连接 10s / 读取 60s（PRD 7.5 通用要求：超时 + 有限重试）
CONNECT_TIMEOUT_SECONDS = 10.0
READ_TIMEOUT_SECONDS = 60.0
# 单次调用最多 3 次尝试（首次 + 2 次重试）；超时最多 2 次尝试（重试 1 次）
MAX_API_ATTEMPTS = 3
MAX_TIMEOUT_ATTEMPTS = 2
# 结构化输出校验失败后重试 1 次（共 2 轮）
MAX_VALIDATION_ATTEMPTS = 2
# 指数退避间隔（秒）
RETRY_BACKOFF_SECONDS = (1.0, 2.0)

_KEY_PATTERN = re.compile(r"sk-[A-Za-z0-9_\-]{4,}")
_VALIDATION_RETRY_PROMPT = (
    "你上一次的输出不是合法的目标 JSON 或不符合结构要求（错误：{error}）。"
    "请修正后重新输出：只输出一个符合要求的完整 JSON 对象，不要任何解释或代码块标记。"
)


def _mask_secret(text: Any, limit: int = 200) -> str:
    """脱敏并截断文本（用于日志）：屏蔽 sk- 形态密钥、压平换行。"""
    cleaned = _KEY_PATTERN.sub("sk-***", str(text))
    cleaned = cleaned.replace("\r", " ").replace("\n", " ").strip()
    return cleaned[:limit]


def _safe_validation_error(exc: Any) -> str:
    """校验异常的安全摘要。

    pydantic ``ValidationError`` 的 ``str(exc)`` 含 ``input_value=``（模型原文 / 用户 PII），
    故只保留前 5 条 ``(type, loc)``；其它异常沿用密钥脱敏 + 截断。
    """
    if isinstance(exc, ValidationError):
        return repr([(e.get("type"), e.get("loc")) for e in exc.errors()[:5]])
    return _mask_secret(exc, 300)


def _parse_json_content(content: str) -> Any:
    """解析模型输出的 JSON 文本（容错剥离 Markdown 代码块围栏与前后缀文字）。"""
    text = (content or "").strip()
    if not text:
        raise ValueError("模型返回内容为空")
    if text.startswith("```"):
        text = re.sub(r"^```[A-Za-z0-9_-]*\s*", "", text)
        text = re.sub(r"\s*```$", "", text)
        text = text.strip()
    try:
        return json.loads(text)
    except json.JSONDecodeError:
        start = text.find("{")
        end = text.rfind("}")
        if start != -1 and end > start:
            return json.loads(text[start : end + 1])
        raise


class DeepSeekClient:
    """DeepSeek OpenAI 兼容异步客户端（真实调用实现）。

    构造本身不发起网络请求、不校验 Key 有效性；未配置 Key 时延迟到真实调用才抛出
    :class:`LLMNotConfiguredError`，保证无 Key 环境下应用仍能正常启动（``/healthz`` 返回
    ``llm_configured=false``），调用 LLM 能力时返回 HTTP 503。
    """

    def __init__(self, settings: Settings | None = None) -> None:
        self._settings = settings or get_settings()
        self._client: AsyncOpenAI | None = None
        # None=尚未探测；True=支持 response_format json_object；False=已降级为提示词约束
        self._json_mode_supported: bool | None = None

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
                timeout=Timeout(READ_TIMEOUT_SECONDS, connect=CONNECT_TIMEOUT_SECONDS),
                # 关闭 SDK 内置重试，由本模块统一控制重试次数、退避与观测（max_retries=0）
                max_retries=0,
            )
        return self._client

    # ------------------------------------------------------------------
    # 对外主方法
    # ------------------------------------------------------------------
    async def chat_json(
        self,
        messages: list[dict[str, str]],
        *,
        model: str | None = None,
        response_schema: type[BaseModel] | None = None,
        trace_id: str | None = None,
        temperature: float = 0.2,
        max_tokens: int | None = None,
        requirement: str | None = None,
        prompt_version: str | None = None,
    ) -> dict[str, Any]:
        """调用 DeepSeek 对话补全并返回校验后的结构化 dict。

        参数：
        - ``messages``：OpenAI 兼容消息列表（role / content）；系统提示词来自 ``app/prompts/`` 版本化模板，
          用户输入只作为 ``<data>`` 数据消息传入（防提示词注入）；
        - ``model``：模型名，默认 ``DEEPSEEK_CHAT_MODEL``；
        - ``response_schema``：期望的结构化输出 pydantic 模型；用 ``response_format={"type": "json_object"}``
          请求 JSON 并以该模型校验，校验失败带纠错提示重试 1 次，仍失败抛 :class:`LLMOutputInvalidError`；
        - ``trace_id`` / ``requirement`` / ``prompt_version``：仅用于观测日志（不写入用户正文）；
        - ``temperature`` / ``max_tokens``：采样参数。

        返回：通过 ``response_schema`` 校验的 dict（未指定 schema 时返回解析后的 JSON dict）。
        异常：:class:`LLMNotConfiguredError` / :class:`LLMTimeoutError` / :class:`LLMUpstreamError` /
        :class:`LLMOutputInvalidError`。
        """
        client = self._build_client()
        model_name = model or self.chat_model
        ctx = {
            "requirement": requirement or "-",
            "promptVersion": prompt_version or "-",
            "traceId": trace_id or "-",
            "model": model_name,
        }
        conversation: list[dict[str, str]] = [dict(item) for item in messages]
        last_error: Exception | None = None

        for validation_attempt in range(1, MAX_VALIDATION_ATTEMPTS + 1):
            content, _usage = await self._request_with_retries(
                client,
                model_name=model_name,
                messages=conversation,
                temperature=temperature,
                max_tokens=max_tokens,
                ctx=ctx,
                stage=validation_attempt,
            )
            try:
                data = _parse_json_content(content)
                if response_schema is not None:
                    validated = response_schema.model_validate(data)
                    return validated.model_dump()
                if not isinstance(data, dict):
                    raise ValueError("JSON 顶层必须是对象")
                return data
            except (ValueError, TypeError, ValidationError) as exc:
                last_error = exc
                logger.warning(
                    "llm_invalid_output requirement=%s promptVersion=%s traceId=%s model=%s stage=%d errorType=%s error=%r",
                    ctx["requirement"],
                    ctx["promptVersion"],
                    ctx["traceId"],
                    ctx["model"],
                    validation_attempt,
                    type(exc).__name__,
                    _safe_validation_error(exc),
                )
                if validation_attempt >= MAX_VALIDATION_ATTEMPTS:
                    break
                # 把不合格输出作为 assistant 轮次带回，并附上纠错提示（含 JSON 字样，兼容 json 模式要求）
                conversation.append({"role": "assistant", "content": (content or "")[:4000]})
                conversation.append(
                    {
                        "role": "user",
                        "content": _VALIDATION_RETRY_PROMPT.format(error=_safe_validation_error(exc)),
                    }
                )

        raise LLMOutputInvalidError(f"模型结构化输出校验失败：{_safe_validation_error(last_error)}")

    async def chat_text(
        self,
        messages: list[dict[str, str]],
        *,
        model: str | None = None,
        trace_id: str | None = None,
        temperature: float = 0.4,
        max_tokens: int | None = None,
        requirement: str | None = None,
        prompt_version: str | None = None,
    ) -> str:
        """调用 DeepSeek 对话补全并返回纯文本回复（不强制 ``response_format=json_object``）。

        用于结构化 JSON 输出多次校验失败后的纯文本降级（如 AI-QA-01 求职助手）；超时 / 有限重试 /
        异常映射 / 脱敏观测日志与 :meth:`chat_json` 完全一致，异常同为 :class:`LLMError` 子类。
        """
        client = self._build_client()
        model_name = model or self.chat_model
        ctx = {
            "requirement": requirement or "-",
            "promptVersion": prompt_version or "-",
            "traceId": trace_id or "-",
            "model": model_name,
        }
        content, _usage = await self._request_with_retries(
            client,
            model_name=model_name,
            messages=[dict(item) for item in messages],
            temperature=temperature,
            max_tokens=max_tokens,
            ctx=ctx,
            stage=1,
            json_mode=False,
        )
        return content or ""

    async def chat_stream(
        self,
        messages: list[dict[str, str]],
        *,
        trace_id: str | None = None,
        requirement: str,
        prompt_version: str,
        temperature: float = 0.4,
        max_tokens: int = 1500,
        model: str | None = None,
    ) -> AsyncIterator[str]:
        """流式调用 DeepSeek 对话补全，逐块产出 ``delta.content``（跳过空块）。

        用于 AI-QA-01 流式问答：基于现有 ``AsyncOpenAI`` 客户端 ``chat.completions.create(..., stream=True)``，
        每收到一个带非空文本增量的 chunk 就 yield 该文本片段。

        - 未配置 Key → :class:`LLMNotConfiguredError`；
        - 超时 → :class:`LLMTimeoutError`；其它失败 → :class:`LLMUpstreamError`（异常消息统一脱敏，不含 Key）；
        - 重试策略：仅在**尚未产出任何增量**时对超时 / 连接失败 / 可重试 HTTP 状态（408/409/429/5xx）做有限重试；
          一旦已输出部分内容，后续异常立即抛出、不重试（不重试已输出部分）；
        - 观测日志与 :meth:`chat_json` 一致（不含用户正文与密钥）；流结束 / 异常时均关闭上游流。
        """
        client = self._build_client()
        model_name = model or self.chat_model
        ctx = {
            "requirement": requirement or "-",
            "promptVersion": prompt_version or "-",
            "traceId": trace_id or "-",
            "model": model_name,
        }
        kwargs: dict[str, Any] = {
            "model": model_name,
            "messages": [dict(item) for item in messages],
            "temperature": temperature,
            "max_tokens": max_tokens,
            "stream": True,
        }

        attempt = 0
        timeout_failures = 0
        last_exc: Exception | None = None

        while attempt < MAX_API_ATTEMPTS:
            attempt += 1
            started = time.perf_counter()
            stream = None
            stream_chunks = 0
            stream_chars = 0
            try:
                stream = await client.chat.completions.create(**kwargs)
                async for chunk in stream:
                    choices = getattr(chunk, "choices", None) or []
                    if not choices:
                        continue
                    delta = getattr(choices[0], "delta", None)
                    piece = getattr(delta, "content", None) if delta is not None else None
                    if not piece:
                        continue
                    stream_chunks += 1
                    stream_chars += len(piece)
                    yield piece
            except (APITimeoutError, TimeoutError, asyncio.TimeoutError) as exc:
                latency_ms = int((time.perf_counter() - started) * 1000)
                timeout_failures += 1
                last_exc = exc
                self._log_attempt(
                    ctx,
                    1,
                    attempt,
                    "timeout",
                    latency_ms,
                    error=exc,
                    json_mode=False,
                    extra={"chunks": stream_chunks, "chars": stream_chars},
                )
                if stream_chunks > 0 or timeout_failures >= MAX_TIMEOUT_ATTEMPTS:
                    raise self._map_failure(exc) from exc
                await asyncio.sleep(self._backoff(attempt))
                continue
            except APIConnectionError as exc:
                latency_ms = int((time.perf_counter() - started) * 1000)
                last_exc = exc
                self._log_attempt(
                    ctx,
                    1,
                    attempt,
                    "connection_error",
                    latency_ms,
                    error=exc,
                    json_mode=False,
                    extra={"chunks": stream_chunks, "chars": stream_chars},
                )
                if stream_chunks > 0 or attempt >= MAX_API_ATTEMPTS:
                    raise self._map_failure(exc) from exc
                await asyncio.sleep(self._backoff(attempt))
                continue
            except APIStatusError as exc:
                latency_ms = int((time.perf_counter() - started) * 1000)
                http_status = getattr(exc, "status_code", None)
                last_exc = exc
                retryable = http_status in (408, 409, 429) or (
                    isinstance(http_status, int) and http_status >= 500
                )
                self._log_attempt(
                    ctx,
                    1,
                    attempt,
                    "http_error",
                    latency_ms,
                    http_status=http_status,
                    error=exc,
                    json_mode=False,
                    extra={"chunks": stream_chunks, "chars": stream_chars},
                )
                if stream_chunks > 0 or not retryable or attempt >= MAX_API_ATTEMPTS:
                    raise self._map_failure(exc) from exc
                await asyncio.sleep(self._backoff(attempt))
                continue
            except OpenAIError as exc:
                latency_ms = int((time.perf_counter() - started) * 1000)
                last_exc = exc
                self._log_attempt(
                    ctx,
                    1,
                    attempt,
                    "client_error",
                    latency_ms,
                    error=exc,
                    json_mode=False,
                    extra={"chunks": stream_chunks, "chars": stream_chars},
                )
                raise self._map_failure(exc) from exc
            except Exception as exc:  # noqa: BLE001 - 兜底，避免未预期异常裸抛
                latency_ms = int((time.perf_counter() - started) * 1000)
                last_exc = exc
                self._log_attempt(
                    ctx,
                    1,
                    attempt,
                    "unexpected_error",
                    latency_ms,
                    error=exc,
                    json_mode=False,
                    extra={"chunks": stream_chunks, "chars": stream_chars},
                )
                raise self._map_failure(exc) from exc
            finally:
                if stream is not None:
                    try:
                        await stream.close()
                    except Exception:  # noqa: BLE001 - 关闭上游流失败不影响已产出内容
                        pass

            latency_ms = int((time.perf_counter() - started) * 1000)
            self._log_attempt(
                ctx,
                1,
                attempt,
                "ok",
                latency_ms,
                json_mode=False,
                extra={"chunks": stream_chunks, "chars": stream_chars},
            )
            return

        raise self._map_failure(last_exc)

    # ------------------------------------------------------------------
    # 网络调用与重试
    # ------------------------------------------------------------------
    async def _request_with_retries(
        self,
        client: AsyncOpenAI,
        *,
        model_name: str,
        messages: list[dict[str, str]],
        temperature: float,
        max_tokens: int | None,
        ctx: dict[str, str],
        stage: int,
        json_mode: bool = True,
    ) -> tuple[str, dict[str, Any]]:
        """带有限重试的单次对话补全调用（返回 content 与 usage）；失败时抛出映射后的 LLM 异常。"""
        attempt = 0
        timeout_failures = 0
        last_exc: Exception | None = None

        while attempt < MAX_API_ATTEMPTS:
            attempt += 1
            use_json_mode = json_mode and self._json_mode_supported is not False
            kwargs: dict[str, Any] = {
                "model": model_name,
                "messages": messages,
                "temperature": temperature,
            }
            if max_tokens is not None:
                kwargs["max_tokens"] = max_tokens
            if use_json_mode:
                kwargs["response_format"] = {"type": "json_object"}

            started = time.perf_counter()
            try:
                response = await client.chat.completions.create(**kwargs)
            except APITimeoutError as exc:
                latency_ms = int((time.perf_counter() - started) * 1000)
                timeout_failures += 1
                last_exc = exc
                self._log_attempt(ctx, stage, attempt, "timeout", latency_ms, error=exc, json_mode=use_json_mode)
                if timeout_failures >= MAX_TIMEOUT_ATTEMPTS:
                    break
                await asyncio.sleep(self._backoff(attempt))
                continue
            except APIConnectionError as exc:
                latency_ms = int((time.perf_counter() - started) * 1000)
                last_exc = exc
                self._log_attempt(ctx, stage, attempt, "connection_error", latency_ms, error=exc, json_mode=use_json_mode)
                if attempt >= MAX_API_ATTEMPTS:
                    break
                await asyncio.sleep(self._backoff(attempt))
                continue
            except APIStatusError as exc:
                latency_ms = int((time.perf_counter() - started) * 1000)
                http_status = getattr(exc, "status_code", None)
                lowered = str(exc).lower()
                if (
                    use_json_mode
                    and http_status in (400, 404, 422)
                    and ("response_format" in lowered or "json_object" in lowered or "json mode" in lowered)
                ):
                    # 上游不支持 response_format：降级为提示词约束后立即重发（不计入重试次数）
                    self._json_mode_supported = False
                    attempt -= 1
                    self._log_attempt(
                        ctx,
                        stage,
                        attempt + 1,
                        "json_mode_fallback",
                        latency_ms,
                        http_status=http_status,
                        error=exc,
                        json_mode=True,
                    )
                    continue
                last_exc = exc
                retryable = http_status in (408, 409, 429) or (
                    isinstance(http_status, int) and http_status >= 500
                )
                self._log_attempt(
                    ctx,
                    stage,
                    attempt,
                    "http_error",
                    latency_ms,
                    http_status=http_status,
                    error=exc,
                    json_mode=use_json_mode,
                )
                if not retryable or attempt >= MAX_API_ATTEMPTS:
                    break
                await asyncio.sleep(self._backoff(attempt))
                continue
            except OpenAIError as exc:
                latency_ms = int((time.perf_counter() - started) * 1000)
                last_exc = exc
                self._log_attempt(ctx, stage, attempt, "client_error", latency_ms, error=exc, json_mode=use_json_mode)
                break
            except Exception as exc:  # noqa: BLE001 - 兜底，避免未预期异常裸抛 500
                latency_ms = int((time.perf_counter() - started) * 1000)
                last_exc = exc
                self._log_attempt(ctx, stage, attempt, "unexpected_error", latency_ms, error=exc, json_mode=use_json_mode)
                break

            # 调用成功
            latency_ms = int((time.perf_counter() - started) * 1000)
            choices = response.choices or []
            content = ""
            finish_reason = None
            if choices:
                finish_reason = choices[0].finish_reason
                content = choices[0].message.content or ""
            usage = response.usage
            usage_info = {
                "promptTokens": getattr(usage, "prompt_tokens", None),
                "completionTokens": getattr(usage, "completion_tokens", None),
                "totalTokens": getattr(usage, "total_tokens", None),
            }
            self._log_attempt(
                ctx,
                stage,
                attempt,
                "ok",
                latency_ms,
                finish_reason=finish_reason,
                usage=usage_info,
                json_mode=use_json_mode,
            )
            return content, usage_info

        raise self._map_failure(last_exc)

    @staticmethod
    def _backoff(attempt: int) -> float:
        index = min(max(attempt - 1, 0), len(RETRY_BACKOFF_SECONDS) - 1)
        return RETRY_BACKOFF_SECONDS[index]

    @staticmethod
    def _map_failure(exc: Exception | None) -> LLMError:
        if exc is None:
            return LLMUpstreamError("DeepSeek 调用失败：未知错误")
        if isinstance(exc, (APITimeoutError, TimeoutError, asyncio.TimeoutError)):
            return LLMTimeoutError(f"DeepSeek 调用超时：{_mask_secret(exc, 150)}")
        return LLMUpstreamError(f"DeepSeek 调用失败（{type(exc).__name__}）：{_mask_secret(exc, 150)}")

    @staticmethod
    def _log_attempt(
        ctx: dict[str, str],
        stage: int,
        attempt: int,
        status_label: str,
        latency_ms: int,
        *,
        http_status: int | None = None,
        finish_reason: str | None = None,
        usage: dict[str, Any] | None = None,
        json_mode: bool | None = None,
        error: Exception | None = None,
        extra: dict[str, Any] | None = None,
    ) -> None:
        """输出单行观测日志（事件 llm_call）：不含用户正文与密钥。"""
        usage = usage or {}
        parts = [
            "llm_call",
            f"requirement={ctx['requirement']}",
            f"promptVersion={ctx['promptVersion']}",
            f"traceId={ctx['traceId']}",
            f"model={ctx['model']}",
            f"status={status_label}",
            f"stage={stage}",
            f"attempt={attempt}",
            f"latencyMs={latency_ms}",
        ]
        if json_mode is not None:
            parts.append(f"jsonMode={json_mode}")
        if http_status is not None:
            parts.append(f"httpStatus={http_status}")
        if finish_reason is not None:
            parts.append(f"finishReason={finish_reason}")
        if usage:
            parts.append(f"promptTokens={usage.get('promptTokens')}")
            parts.append(f"completionTokens={usage.get('completionTokens')}")
            parts.append(f"totalTokens={usage.get('totalTokens')}")
        if extra:
            for key, value in extra.items():
                parts.append(f"{key}={value}")
        if error is not None:
            parts.append(f"errorType={type(error).__name__}")
            parts.append(f"error={_mask_secret(error, 200)!r}")
        line = " ".join(parts)
        if status_label == "ok":
            logger.info(line)
        else:
            logger.warning(line)


@lru_cache
def get_llm_client() -> DeepSeekClient:
    """返回进程级缓存的 DeepSeek 客户端（不发起任何网络请求）。"""
    return DeepSeekClient()
