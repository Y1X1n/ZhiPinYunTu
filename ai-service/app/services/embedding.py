"""本地 Embedding 服务（AI-MTC-01/03；M8，PRD D19 更新）。

模型：``BAAI/bge-small-zh-v1.5`` 的 ONNX 版本（Xenova 转换，512 维），文件位于
``settings.embedding_model_path``（默认 ``ai-service/models/bge-small-zh-v1.5``），
由 ``scripts/download_embedding_model.py`` 下载（``model.onnx`` + ``tokenizer.json``）。

实现要点（DEV_STANDARDS §5.1 / §5.3）：
- 懒加载：首次调用 ``embed_texts`` 时初始化 ONNX Runtime ``InferenceSession`` 与
  ``tokenizers.Tokenizer`` 并缓存（进程内单例），不在应用启动时加载，不发起任何外部请求；
- 输入适配：探查模型真实输入名（``input_ids`` / ``attention_mask`` / ``token_type_ids``）
  与输出名（``last_hidden_state``）；``tokenizers``（1.x）侧设置 ``Truncation(max_length=512)`` 与
  批内动态 ``Padding(pad_id=0, pad_token="[PAD]")`` 后 ``compile()`` 得到编码器；
- 池化：CLS pooling（取 ``last_hidden_state[:, 0, :]``）+ L2 归一化 → 512 维 float 列表；
- 错误映射（requirement 由调用方传入，默认 AI-MTC-01；召回 queryText 回退传 AI-MTC-03）：
  - 模型文件缺失 → HTTP 503 ``EMBEDDING_NOT_CONFIGURED``；
  - 模型加载 / 推理异常 → HTTP 502 ``AI_UPSTREAM_ERROR``。

日志只记录观测字段（traceId、条数、维度、耗时），**不记录待向量化正文**。
"""

from __future__ import annotations

import logging
import threading
import time
from dataclasses import dataclass
from typing import Any, Sequence

from app.core.config import get_settings
from app.core.errors import AIError

logger = logging.getLogger("ai_service.embedding")

REQUIREMENT = "AI-MTC-01"
PROVIDER = "local"
MODEL_NAME = "bge-small-zh-v1.5"
DIMENSION = 512
MAX_SEQ_LENGTH = 512
MODEL_FILENAME = "model.onnx"
TOKENIZER_FILENAME = "tokenizer.json"
PAD_TOKEN = "[PAD]"
PAD_TOKEN_ID = 0

_KNOWN_INPUT_NAMES = frozenset({"input_ids", "attention_mask", "token_type_ids"})

_load_lock = threading.Lock()
_infer_lock = threading.Lock()
_state: "_ModelState | None" = None


@dataclass
class _ModelState:
    """已加载的本地模型：编译后的 tokenizer 编码器 + ONNX session 输入输出元数据。"""

    encoder: Any
    session: Any
    input_names: tuple[str, ...]
    output_name: str


def _not_configured(trace_id: str | None, requirement: str = REQUIREMENT) -> AIError:
    return AIError(
        code="EMBEDDING_NOT_CONFIGURED",
        message="向量模型未安装，请先运行下载脚本",
        requirement=requirement,
        status_code=503,
        trace_id=trace_id,
    )


def _inference_failed(message: str, trace_id: str | None, requirement: str = REQUIREMENT) -> AIError:
    return AIError(
        code="AI_UPSTREAM_ERROR",
        message=message,
        requirement=requirement,
        status_code=502,
        trace_id=trace_id,
    )


def model_files_present() -> bool:
    """模型关键文件（model.onnx + tokenizer.json）是否存在于模型目录。"""
    model_dir = get_settings().embedding_model_path
    return (model_dir / MODEL_FILENAME).is_file() and (model_dir / TOKENIZER_FILENAME).is_file()


def _load_state(trace_id: str | None, requirement: str = REQUIREMENT) -> _ModelState:
    """加载并缓存模型（调用方需持有 ``_load_lock``）。"""
    global _state
    if _state is not None:
        return _state

    settings = get_settings()
    model_dir = settings.embedding_model_path
    model_path = model_dir / MODEL_FILENAME
    tokenizer_path = model_dir / TOKENIZER_FILENAME
    if not model_path.is_file() or not tokenizer_path.is_file():
        logger.warning(
            "embedding_load requirement=%s traceId=%s status=model_missing modelDir=%s",
            requirement,
            trace_id or "-",
            model_dir,
        )
        raise _not_configured(trace_id, requirement)

    started = time.perf_counter()
    try:
        import onnxruntime as ort
        from tokenizers import Padding, Tokenizer, Truncation

        # tokenizers 1.x API：Tokenizer 仅承载配置，设置 padding/truncation 后 compile() 得到编码器
        # （1.x 已移除 enable_padding / enable_truncation / encode_batch 旧方法）
        tokenizer = Tokenizer.from_file(str(tokenizer_path))
        tokenizer.truncation = Truncation(max_length=MAX_SEQ_LENGTH)
        tokenizer.padding = Padding(pad_id=PAD_TOKEN_ID, pad_token=PAD_TOKEN)
        encoder = tokenizer.compile()

        session = ort.InferenceSession(str(model_path), providers=["CPUExecutionProvider"])
        input_names = tuple(item.name for item in session.get_inputs())
        output_names = [item.name for item in session.get_outputs()]
    except AIError:
        raise
    except Exception as exc:  # noqa: BLE001 - 模型加载失败统一映射 502
        logger.warning(
            "embedding_load requirement=%s traceId=%s status=load_failed errorType=%s modelDir=%s",
            requirement,
            trace_id or "-",
            type(exc).__name__,
            model_dir,
        )
        raise _inference_failed("向量模型加载失败，请检查模型文件", trace_id, requirement) from exc

    unknown_inputs = [name for name in input_names if name not in _KNOWN_INPUT_NAMES]
    if not output_names or "input_ids" not in input_names or unknown_inputs:
        logger.warning(
            "embedding_load requirement=%s traceId=%s status=unsupported_graph inputs=%s outputs=%s",
            requirement,
            trace_id or "-",
            list(input_names),
            output_names,
        )
        raise _inference_failed("向量模型输入输出不兼容，请检查模型文件", trace_id, requirement)
    if "last_hidden_state" in output_names:
        output_name = "last_hidden_state"
    else:
        output_name = output_names[0]

    _state = _ModelState(
        encoder=encoder,
        session=session,
        input_names=input_names,
        output_name=output_name,
    )
    logger.info(
        "embedding_loaded requirement=%s traceId=%s model=%s dimension=%d inputs=%s output=%s latencyMs=%d",
        requirement,
        trace_id or "-",
        MODEL_NAME,
        DIMENSION,
        list(input_names),
        output_name,
        int((time.perf_counter() - started) * 1000),
    )
    return _state


def _get_state(trace_id: str | None, requirement: str = REQUIREMENT) -> _ModelState:
    if _state is not None:
        return _state
    with _load_lock:
        return _load_state(trace_id, requirement)


def _run_batch(
    state: _ModelState,
    texts: Sequence[str],
    trace_id: str | None,
    requirement: str = REQUIREMENT,
) -> list[list[float]]:
    """单批前向推理：分词 → ONNX session.run → CLS pooling + L2 归一化。"""
    import numpy as np

    try:
        encodings = state.encoder.encode_batch(list(texts))
        input_ids = np.asarray([enc.ids for enc in encodings], dtype=np.int64)
        attention_mask = np.asarray([enc.attention_mask for enc in encodings], dtype=np.int64)
        token_type_ids = np.asarray([enc.type_ids for enc in encodings], dtype=np.int64)

        candidates = {
            "input_ids": input_ids,
            "attention_mask": attention_mask,
            "token_type_ids": token_type_ids,
        }
        feed = {name: candidates[name] for name in state.input_names}
        outputs = state.session.run([state.output_name], feed)
    except AIError:
        raise
    except Exception as exc:  # noqa: BLE001 - 推理异常统一映射 502
        logger.warning(
            "embedding_infer requirement=%s traceId=%s status=infer_failed errorType=%s count=%d",
            requirement,
            trace_id or "-",
            type(exc).__name__,
            len(texts),
        )
        raise _inference_failed("向量模型推理失败，请稍后重试", trace_id, requirement) from exc

    if not outputs:
        raise _inference_failed("向量模型推理失败，请稍后重试", trace_id, requirement)
    hidden = np.asarray(outputs[0])
    if hidden.ndim != 3 or hidden.shape[0] != len(texts) or hidden.shape[2] != DIMENSION:
        logger.warning(
            "embedding_infer requirement=%s traceId=%s status=invalid_shape shape=%s count=%d",
            requirement,
            trace_id or "-",
            list(hidden.shape),
            len(texts),
        )
        raise _inference_failed("向量模型输出维度异常，请检查模型文件", trace_id, requirement)

    # CLS pooling（首 token）+ L2 归一化
    cls = hidden[:, 0, :].astype(np.float32)
    norms = np.linalg.norm(cls, axis=1, keepdims=True)
    norms = np.maximum(norms, 1e-12)
    normalized = cls / norms
    if not np.all(np.isfinite(normalized)):
        raise _inference_failed("向量模型推理失败，请稍后重试", trace_id, requirement)
    return [[float(value) for value in row] for row in normalized]


def embed_texts(
    texts: Sequence[str],
    *,
    trace_id: str | None = None,
    requirement: str = REQUIREMENT,
) -> list[list[float]]:
    """把一批文本编码为 512 维 L2 归一化向量（CLS pooling）。

    - 空列表直接返回 ``[]``（不触发模型加载）；
    - 模型文件缺失 → :class:`AIError` ``EMBEDDING_NOT_CONFIGURED``（HTTP 503）；
    - 加载 / 推理异常 → :class:`AIError` ``AI_UPSTREAM_ERROR``（HTTP 502）；
    - ``requirement`` 透传到错误体 / 日志（embed 路由默认 AI-MTC-01，召回 queryText 传 AI-MTC-03）。
    """
    items = [str(text) if text is not None else "" for text in texts]
    if not items:
        return []

    started = time.perf_counter()
    state = _get_state(trace_id, requirement)
    with _infer_lock:
        vectors = _run_batch(state, items, trace_id, requirement)

    logger.info(
        "embedding_completed requirement=%s traceId=%s provider=%s model=%s count=%d dimension=%d latencyMs=%d",
        requirement,
        trace_id or "-",
        PROVIDER,
        MODEL_NAME,
        len(vectors),
        DIMENSION,
        int((time.perf_counter() - started) * 1000),
    )
    return vectors
