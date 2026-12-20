"""服务层：外部依赖（DeepSeek LLM、ASR/TTS 工具、Embedding、Milvus、Neo4j）统一封装。

约定（DEV_STANDARDS §5.1 / §5.3）：所有 LLM 与 ASR/TTS 调用必须经 services/ 统一封装，
Key 只来自环境变量，不落库、不写日志。

M0 骨架仅包含 llm.py 的客户端骨架；tools.py（AI-VOC-03 工具能力适配层）、embedding、
milvus、neo4j 与 prompts 提示词模板随 M1+ 按需补齐。
"""
