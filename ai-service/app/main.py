"""智聘云图 AI 服务入口（FastAPI · M0 骨架）。

职责（DEV_STANDARDS §5.1 / §5.2）：
- 装配 FastAPI 应用，仅本地开发环境（APP_ENV=dev）开启前端 localhost CORS；
- 注册按能力拆分的全部 routers（前缀 ``/api/ai/...``，与 PRD 7.5 需求编号一一对应）；
- 提供 ``GET /healthz`` 健康检查（返回服务状态与 LLM Key 是否已配置，不触发任何外部调用）。

未实现接口统一返回 HTTP 501 + ``{"code":"NOT_IMPLEMENTED","message":"...","requirement":"..."}``，
绝不返回编造的解析 / 评分 / 推荐结果。
"""

from fastapi import FastAPI
from fastapi.middleware.cors import CORSMiddleware

from app.core.config import get_settings
from app.routers import analysis, compliance, interview, kg, matching, qa, resume, voice

API_VERSION = "0.1.0"

# 本地前端 dev 端口（DEV_STANDARDS §2.1）：hr-web 5173 / h5-web 5174 / admin-web 5175
DEV_CORS_ORIGINS = [
    "http://localhost:5173",
    "http://localhost:5174",
    "http://localhost:5175",
    "http://127.0.0.1:5173",
    "http://127.0.0.1:5174",
    "http://127.0.0.1:5175",
]

# 按 PRD 7.5 能力域顺序注册全部路由模块
ROUTER_MODULES = (resume, matching, kg, interview, voice, qa, analysis, compliance)


def create_app() -> FastAPI:
    """创建并装配 FastAPI 应用。"""
    settings = get_settings()
    app = FastAPI(
        title="智聘云图 AI 服务",
        version=API_VERSION,
        description=(
            "AI 驱动智能招聘平台「智聘云图」的 AI 服务（M0 骨架）："
            "接口按 PRD 7.5 需求编号占位，未实现能力统一返回 HTTP 501，不返回编造结果。"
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
