"""智聘云图 AI 服务入口（FastAPI · M8）。

职责（DEV_STANDARDS §5.1 / §5.2）：
- 装配 FastAPI 应用，仅本地开发环境（APP_ENV=dev）开启前端 localhost CORS；
- 注册按能力拆分的全部 routers（前缀 ``/api/ai/...``，与 PRD 7.5 需求编号一一对应）；
- 注册统一异常处理器：业务错误 ``AIError`` / LLM 异常 / 请求校验失败 / 未预期异常，
  统一输出 ``{"code":"...","message":"...","requirement":"..."}`` 错误体；
- 提供 ``GET /healthz`` 健康检查（返回服务状态与 LLM Key 是否已配置，不触发任何外部调用）。

M1 已实现（真实调用 DeepSeek）：AI-PRS-01 简历解析、AI-PRS-02 简历诊断、AI-MTC-02 匹配评估、
AI-JOB-01 职位描述与画像生成、AI-CRC-01 内容合规识别；
M2 已实现（真实调用 DeepSeek）：AI-INT-01 面试出题、AI-INT-02 追问决策、AI-INT-03 作答评分、
AI-INT-04 评估报告；AI-VOC-01 语音识别 / AI-VOC-02 语音合成为 DeepSeek 工具 API
（/v1/tools/asr、/v1/tools/tts，PRD D21）；
M3 已实现（真实调用 DeepSeek）：AI-QA-01/02 求职助手多轮问答（简历优化 / 面试准备 / 职位解读 /
平台使用答疑，结合上下文，安全边界与防注入，JSON 校验失败降级纯文本）、AI-ANL-01 招聘分析洞察
（HR / PLATFORM 视角的摘要、关键发现与可执行建议）；
M4 已实现（DeepSeek + Neo4j）：AI-KG-01 技能图谱构建、AI-KG-02 图谱关系召回（Neo4j 不可用返回
HTTP 503 KG_UNAVAILABLE）；
M8 已实现：AI-QA-01/02 流式回答（SSE ``POST /api/ai/qa/chat/stream``）、AI-ANL-02 预测分析
（``POST /api/ai/analysis/forecast``）、AI-MTC-01/03 本地 ONNX Embedding + Milvus 向量写入 / 召回
（``/api/ai/matching/embed|embed/remove|recommend``，PRD 7.5 全部能力已落地，无 501 占位）。
"""

from fastapi import FastAPI
from fastapi.exceptions import RequestValidationError
from fastapi.middleware.cors import CORSMiddleware

from app.core.config import get_settings
from app.core.errors import (
    AIError,
    LLMError,
    ai_error_handler,
    llm_error_handler,
    unhandled_error_handler,
    validation_error_handler,
)
from app.core.logging import setup_logging
from app.routers import (
    analysis,
    coach,
    compliance,
    interview,
    job,
    kg,
    matching,
    qa,
    resume,
    talent_insight,
    talent_kb,
    voice,
)

API_VERSION = "0.8.0"

# 本地前端 dev 端口（DEV_STANDARDS §2.1）：hr-web 5173 / h5-web 5174 / admin-web 5175
DEV_CORS_ORIGINS = [
    "http://localhost:5173",
    "http://localhost:5174",
    "http://localhost:5175",
    "http://127.0.0.1:5173",
    "http://127.0.0.1:5174",
    "http://127.0.0.1:5175",
]

# 按 PRD 7.5 能力域顺序注册全部路由模块（job 为 M1 新增的职位描述与画像生成）
ROUTER_MODULES = (resume, job, matching, kg, interview, voice, qa, analysis, compliance, coach, talent_kb, talent_insight)


def create_app() -> FastAPI:
    """创建并装配 FastAPI 应用。"""
    setup_logging()
    settings = get_settings()
    app = FastAPI(
        title="智聘云图 AI 服务",
        version=API_VERSION,
        description=(
            "AI 驱动智能招聘平台「智聘云图」的 AI 服务（M8）：M1 简历解析 / 诊断、匹配评估、职位描述与画像生成、"
            "内容合规识别；M2 AI 面试出题 / 追问 / 评分 / 评估报告与语音识别 ASR / 语音合成 TTS（DeepSeek 工具 API）；"
            "M3 求职助手多轮问答（AI-QA-01/02，含流式 SSE）与招聘分析洞察（AI-ANL-01）；M4 Neo4j 技能图谱（AI-KG-01/02）；"
            "M8 预测分析（AI-ANL-02）与本地 ONNX Embedding + Milvus 向量写入 / 召回（AI-MTC-01/03），"
            "全部能力均真实实现，不返回编造结果。"
        ),
    )

    if settings.is_dev:
        # 仅本地开发开启 CORS（DEV_STANDARDS §5.1）；非 dev 环境不注册该中间件
        app.add_middleware(
            CORSMiddleware,
            allow_origins=DEV_CORS_ORIGINS,
            allow_credentials=True,
            allow_methods=["*"],
            allow_headers=["*"],
        )

    # 统一错误响应（错误体、状态码约定见 app/core/errors.py）
    app.add_exception_handler(RequestValidationError, validation_error_handler)
    app.add_exception_handler(AIError, ai_error_handler)
    app.add_exception_handler(LLMError, llm_error_handler)
    app.add_exception_handler(Exception, unhandled_error_handler)

    for module in ROUTER_MODULES:
        app.include_router(module.router)

    @app.get("/healthz", tags=["系统"], summary="健康检查")
    async def healthz() -> dict[str, object]:
        """健康检查：确认服务存活并回报 LLM Key 是否已配置（不触发任何外部调用）。

        输出：``{"status":"ok","service":"ai-service","llm_configured": bool}``；
        ``llm_configured`` 在 ``DEEPSEEK_API_KEY`` 非空时为 true。
        """
        current = get_settings()
        return {
            "status": "ok",
            "service": "ai-service",
            "llm_configured": current.llm_configured,
        }

    return app


app = create_app()
