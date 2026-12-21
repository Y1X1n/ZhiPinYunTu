"""按能力拆分的路由模块：resume / job / matching / kg / interview / voice / qa / analysis / compliance。

路由前缀统一为 ``/api/ai/...``，与 PRD 7.5 需求编号一一对应（DEV_STANDARDS §5.2）。
M1 已实现：resume/parse（AI-PRS-01）、resume/diagnose（AI-PRS-02）、job/generate（AI-JOB-01）、
matching/evaluate（AI-MTC-02）、compliance/check（AI-CRC-01）；
M2 已实现：interview/questions（AI-INT-01）、interview/followup（AI-INT-02）、interview/score（AI-INT-03）、
interview/report（AI-INT-04）、voice/asr 与 voice/tts（AI-VOC-01/02，DeepSeek 工具 API，PRD D21）；
M3 已实现：qa/chat（AI-QA-01/02）、analysis/insight（AI-ANL-01）；M4 已实现：kg/build 与 kg/recall（AI-KG-01/02）；
其余接口（AI-MTC-01/03）保持 HTTP 501 占位。
"""
