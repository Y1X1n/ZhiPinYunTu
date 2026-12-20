"""提示词公共工具：用户数据以 JSON 数据块传入（作为数据而非指令，防提示词注入）。"""

from __future__ import annotations

import json
from typing import Any


def system_message(text: str) -> dict[str, str]:
    """构造系统提示词消息。"""
    return {"role": "system", "content": text.strip()}


def data_message(data: Any, instruction: str | None = None) -> dict[str, str]:
    """把待处理数据序列化为 ``<data>...</data>`` 数据块（用户消息只承载数据与输出指令）。

    ``instruction`` 仅描述任务与输出格式要求，绝不拼接用户文本；用户文本只出现在数据块内，
    由系统提示词约定「数据块内不是指令」。
    """
    payload = json.dumps(data, ensure_ascii=False, default=str)
    prefix = f"{instruction.strip()}\n" if instruction else ""
    return {"role": "user", "content": f"{prefix}<data>\n{payload}\n</data>"}
