"""pydantic 请求 / 响应模型（含结构化输出校验模型）。

- ``common.py``：请求基类 ``ApiRequest``、统一错误体 ``ErrorResponse``、未实现占位响应、共享分数校验器；
- ``job.py``：AI-JOB-01 职位描述与画像生成；
- ``compliance.py``：AI-CRC-01 内容合规识别；
- ``matching.py``：AI-MTC-02 匹配评估（另含 AI-MTC-01/03 占位请求）；
- ``resume.py``：AI-PRS-01 简历解析、AI-PRS-02 简历诊断；
- ``interview.py``：AI-INT-01~04 面试出题 / 追问 / 评分 / 评估报告（M2）；
- ``voice.py``：AI-VOC-01 ASR 响应与 AI-VOC-02 TTS 请求（M2，DeepSeek 工具 API，PRD D21）；
- ``kg.py``：M4 AI-KG-01 技能图谱构建 / AI-KG-02 图谱关系召回（请求 / 响应 / LLM 归一与抽取输出模型）；
- 其余模块为未实现能力占位请求模型。
"""
