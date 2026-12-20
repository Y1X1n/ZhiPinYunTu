"""按能力拆分的路由模块：resume / matching / kg / interview / voice / qa / analysis / compliance。

路由前缀统一为 ``/api/ai/...``，与 PRD 7.5 需求编号一一对应（DEV_STANDARDS §5.2）。
M0 骨架阶段所有业务接口均为占位，未实现能力统一返回 HTTP 501，绝不返回编造结果。
"""
