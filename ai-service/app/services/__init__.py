"""服务层：外部依赖（DeepSeek LLM、简历附件文本抽取、能力编排）统一封装。

约定（DEV_STANDARDS §5.1 / §5.3）：所有 LLM 与 ASR/TTS 调用必须经 services/ 统一封装，
Key 只来自环境变量，不落库、不写日志。

- ``llm.py``：DeepSeek OpenAI 兼容客户端（真实调用：超时 / 有限重试 / JSON 模式降级 / pydantic 校验 / 观测日志）；
- ``resume_parser.py``：简历附件纯文本抽取（pypdf / python-docx，AI-PRS-01）；
- ``capabilities.py``：M1 六个 AI 能力的编排（提示词 → LLM → 确定性后处理，含匹配总分加权算法）；
- ``interview.py``：M2 面试能力编排（AI-INT-01~04，真实调用 DeepSeek；报告综合分 / 维度分由 Python 确定性计算）；
- ``asr.py``：M2 语音识别适配层（AI-VOC-01，OpenAI 兼容 /audio/transcriptions；未配置 503 降级文字作答）；
- ``qa.py``：M3 求职助手编排（AI-QA-01/02）；``analysis.py``：M3 招聘分析洞察编排（AI-ANL-01）；
- ``kg.py``：M4 Neo4j 技能图谱服务（AI-KG-01 构建 / AI-KG-02 召回；不可用 503 KG_UNAVAILABLE）。

tools.py（AI-VOC-03 工具能力适配层）、embedding、milvus 随后续里程碑按需补齐。
"""
