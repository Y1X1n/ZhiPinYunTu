"""按能力拆分的路由模块：resume / job / matching / kg / interview / voice / qa / analysis / compliance。

路由前缀统一为 ``/api/ai/...``，与 PRD 7.5 需求编号一一对应（DEV_STANDARDS §5.2）。
M1 已实现：resume/parse（AI-PRS-01）、resume/diagnose（AI-PRS-02）、job/generate（AI-JOB-01）、
matching/evaluate（AI-MTC-02）、compliance/check（AI-CRC-01）；其余接口保持 HTTP 501 占位。
"""
