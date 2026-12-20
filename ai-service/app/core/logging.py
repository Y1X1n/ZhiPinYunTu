"""统一日志配置：AI 服务日志输出到标准输出（由启动命令重定向到日志文件）。

红线（DEV_STANDARDS §8.5 / PRD 7.5）：日志只记录观测字段（traceId、模型、token 用量、耗时、
结果状态等），**绝不打印 API Key 与用户敏感正文**（简历 / 职位原文）。
"""

from __future__ import annotations

import logging
import sys

LOGGER_NAME = "ai_service"
_LOG_FORMAT = "%(asctime)s %(levelname)s %(name)s %(message)s"


def setup_logging(level: int = logging.INFO) -> None:
    """初始化 ``ai_service`` 日志命名空间（幂等，可重复调用）。"""
    logger = logging.getLogger(LOGGER_NAME)
    if not logger.handlers:
        handler = logging.StreamHandler(sys.stdout)
        handler.setFormatter(logging.Formatter(_LOG_FORMAT))
        logger.addHandler(handler)
    logger.setLevel(level)
    # 不向 root 传播，避免与 uvicorn 的日志处理器重复输出
    logger.propagate = False
