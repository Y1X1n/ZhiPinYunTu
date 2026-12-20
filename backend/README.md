# 智聘云图 · 后端（backend）

Maven 多模块工程：**公共库 + API 网关 + 9 个业务服务**。M0 骨架之上已完成 M0-2：JWT 认证基础设施（`zpy-common`）、用户注册/登录/个人中心接口（`zpy-user-service`）、6 个服务的 PostgreSQL Flyway 迁移（单库多 schema）、网关 9 条路由 + JWT 校验过滤器（`zpy-gateway`）。

- JDK 17 · Spring Boot 3.5.16 · Spring Cloud 2025.0.3 · Spring Cloud Alibaba 2025.0.0.0（Nacos）
- 规范依据：[docs/DEV_STANDARDS.md](../docs/DEV_STANDARDS.md) §1 / §2 / §4；错误码表：[docs/error-codes.md](../docs/error-codes.md)

## 1. 模块与端口

| 模块 | 类型 | 端口 | `spring.application.name` | 健康检查（业务） | 健康检查（Actuator） |
| --- | --- | --- | --- | --- | --- |
| `zpy-common` | jar 公共库（不启动） | — | — | — | — |
| `zpy-gateway` | API 网关（Gateway · WebFlux） | **18080**（`SERVER_PORT` 可覆盖） | `zpy-gateway` | — | `GET /actuator/health` |
| `zpy-user-service` | 用户服务（用户管理 · 权限） | 8101 | `zpy-user-service` | `GET /api/user/health` | `GET /actuator/health` |
| `zpy-company-service` | 企业服务（企业认证 · 入驻审核） | 8102 | `zpy-company-service` | `GET /api/company/health` | `GET /actuator/health` |
| `zpy-job-service` | 职位服务（职位发布 · 职位管理） | 8103 | `zpy-job-service` | `GET /api/job/health` | `GET /actuator/health` |
| `zpy-resume-service` | 简历服务（简历解析 · 简历管理） | 8104 | `zpy-resume-service` | `GET /api/resume/health` | `GET /actuator/health` |
| `zpy-application-service` | 投递服务（简历投递 · 进度跟踪） | 8105 | `zpy-application-service` | `GET /api/application/health` | `GET /actuator/health` |
| `zpy-fair-service` | 招聘会服务（校园/社会招聘会） | 8106 | `zpy-fair-service` | `GET /api/fair/health` | `GET /actuator/health` |
| `zpy-notify-service` | 通知服务（站内信 · 邮件/短信） | 8107 | `zpy-notify-service` | `GET /api/notify/health` | `GET /actuator/health` |
| `zpy-analytics-service` | 数据服务（数据统计 · 报表分析） | 8108 | `zpy-analytics-service` | `GET /api/analytics/health` | `GET /actuator/health` |
| `zpy-hub-service` | 智能调度中枢（事件消费 · 任务派发 · 结果回传） | 8109 | `zpy-hub-service` | `GET /api/hub/health` | `GET /actuator/health` |

> 端口与 [DEV_STANDARDS.md](../docs/DEV_STANDARDS.md) §2.1 一致；端口被占用时先查明进程，禁止擅自改默认端口（确需修改须同步更新规范文档与本表）。

**本轮已接入数据库与 Flyway 的服务**：`zpy-user-service`、`zpy-company-service`、`zpy-job-service`、`zpy-application-service`、`zpy-notify-service`、`zpy-hub-service`（`resume / fair / analytics` 本轮不含 DB 配置）。

## 2. 构建与启动

本机工具链：JDK 17 在 `E:\Develop\JDK17`；Maven 3.9.9 不在 PATH，用绝对路径。

```bash
export JAVA_HOME=/e/Develop/JDK17
MVN=/c/Users/yixin/.m2/wrapper/dists/apache-maven-3.9.9-bin/33b4b2b4/apache-maven-3.9.9/bin/mvn

cd /e/My_project/ZhiPinYunTu/backend

# 全量构建（首次会下载依赖；产物为各模块 target/*-0.1.0-SNAPSHOT.jar）
$MVN -DskipTests package
# 静默模式
$MVN -q -DskipTests package

# 单测（不依赖数据库 / Nacos）：JwtService、PasswordHasher、AuthInterceptor、JwtGatewayFilter
$MVN -q -pl zpy-common,zpy-user-service test
$MVN -q -pl zpy-common,zpy-gateway -am test
```

### 2.1 本地启动前置：先起 PostgreSQL

接入数据库的 6 个服务启动时会自动执行 Flyway 迁移（`create-schemas: true` 自动建 schema 与表），**因此必须先启动 PostgreSQL**（`deploy/docker-compose.yml`）。未启动 PG 时这些服务会启动失败（Hikari 连接超时）。

```bash
cd /e/My_project/ZhiPinYunTu/deploy
docker compose up -d postgres            # 仅 PG；全部中间件：docker compose up -d
docker exec zpy-postgres pg_isready -U zpy -d zpy   # 期望：accepting connections
```

连接默认值（均可用环境变量覆盖）：`127.0.0.1:5432/zpy`，用户 `zpy`，密码 `zpy_dev_password`（来自 `deploy/.env`）。
临时跳过迁移可设 `FLYWAY_ENABLED=false`（仅调试用；此时依赖表的接口不可用）。

### 2.2 启动与验证

启动（可执行 jar，后台运行请自行 `nohup`/重定向日志，验证完务必 `taskkill //PID <pid> //F` 并确认端口释放）：

```bash
$JAVA_HOME/bin/java -jar zpy-user-service/target/zpy-user-service-0.1.0-SNAPSHOT.jar
$JAVA_HOME/bin/java -jar zpy-gateway/target/zpy-gateway-0.1.0-SNAPSHOT.jar
```

Maven 插件方式（开发期；单模块运行前先 `install` 一次，把父 POM 与 `zpy-common` 装入本地仓库）：

```bash
$MVN -DskipTests install
$MVN -pl zpy-hub-service spring-boot:run
```

验证：

```bash
curl http://localhost:8101/actuator/health      # {"status":"UP"}
curl http://localhost:8101/api/user/health      # {"code":0,"message":"ok","data":{"service":"zpy-user-service","status":"UP"},"traceId":"..."}
curl http://localhost:18080/actuator/health      # 网关 {"status":"UP"}
```

> 网关默认端口为 **18080**（非 8080）：本机 8080 常被 Steam 的 `steamwebhelper.exe`（CEF 调试端口）占用；
> 可用 `SERVER_PORT` 环境变量或 `--server.port=` 覆盖。端口被占用时先 `netstat -ano | findstr :18080` 查明进程，不要杀无关进程。
> 本机内存较紧时，同时只能跑少量 Java 进程，建议验证时加 `-Xms32m -Xmx256m`。

## 3. 环境变量

所有环境相关值通过环境变量注入（禁止硬编码 IP / 密码 / Key）。

### 3.1 Nacos 服务发现

各业务服务与 `zpy-gateway` 的 `application.yml` 中：

```yaml
spring:
  cloud:
    nacos:
      discovery:
        enabled: "${NACOS_ENABLED:false}"
        server-addr: "${NACOS_ADDR:127.0.0.1:8848}"
        namespace: "${NACOS_NAMESPACE:}"
        group: "${NACOS_GROUP:DEFAULT_GROUP}"
```

| 变量 | 默认值 | 说明 |
| --- | --- | --- |
| `NACOS_ENABLED` | `false` | **本地默认关闭服务发现**：不启动 Nacos 也能构建、启动、单测。`NACOS_ENABLED=true` 后业务服务与网关注册到 Nacos |

### 3.2 PostgreSQL / Flyway

| 变量 | 默认值 | 说明 |
| --- | --- | --- |
| `POSTGRES_HOST` | `127.0.0.1` | PostgreSQL 主机 |
| `POSTGRES_PORT` | `5432` | 端口 |
| `POSTGRES_DB` | `zpy` | 数据库（单库多 schema） |
| `POSTGRES_USER` | `zpy` | 用户 |
| `POSTGRES_PASSWORD` | `zpy_dev_password` | 密码（本地开发默认值，生产必须覆盖） |
| `FLYWAY_ENABLED` | `true` | 是否在启动时执行 Flyway 迁移 |

### 3.3 JWT 与初始管理员（ACC-01 / ACC-02）

| 变量 | 默认值 | 说明 |
| --- | --- | --- |
| `JWT_SECRET` | `zpy-dev-jwt-secret-change-me-0123456789` | HS256 签名密钥（**不少于 32 字节**）。网关与所有业务服务必须一致；默认值仅供本地开发，**生产必须覆盖** |
| `JWT_EXPIRE_HOURS` | `168` | Token 有效期（小时，默认 7 天） |
| `ADMIN_PHONE` | `13800000000` | 初始平台管理员手机号（仅当库中不存在 `role=ADMIN` 用户时创建） |
| `ADMIN_PASSWORD` | `Admin@123456` | 初始平台管理员密码（首次登录后请修改） |

- 对应配置项：`zpy.jwt.secret: ${JWT_SECRET:...}`、`zpy.jwt.expire-hours: ${JWT_EXPIRE_HOURS:168}`（网关与 9 个业务服务均已配置，保证验签一致）。
- `AdminUserInitializer`（`zpy-user-service`，`CommandLineRunner`）在启动时检查：若不存在 `role=ADMIN` 用户，则用 `ADMIN_PHONE` / `ADMIN_PASSWORD` 创建 `nickname=平台管理员` 的账号；日志只打印脱敏手机号与创建提示，**不打印密码**。
- 网关默认 `NACOS_ENABLED=false` 时 `lb://` 路由没有可用实例（转发返回 503）；开启 Nacos 并启动业务服务后网关转发才生效。

## 4. 统一响应、错误码与 traceId（zpy-common）

- `Result<T>`：`{"code":0,"message":"ok","data":{...},"traceId":"..."}`；`Result.ok()/ok(data)/fail(...)`。
- `ErrorCode` 接口 + `CommonErrorCode` 枚举：与 [docs/error-codes.md](../docs/error-codes.md) 对齐（0 / 10001 / 10002 / 20001 / 20003–20006 / 30001 / 30002 / 40001–40004 / 50001–50003 / 50099 / 60001–60003 / 60999）。**新增错误码先登记 `docs/error-codes.md`**；业务模块可自定义枚举实现 `ErrorCode`。
- `BizException(ErrorCode)`：业务分支失败一律抛出它，由 `GlobalExceptionHandler`（`@RestControllerAdvice`）统一处理：

| 异常 | HTTP 状态 | 响应体 `code` |
| --- | --- | --- |
| `BizException` | 200 | 异常携带的已登记业务错误码 |
| 参数校验类（`MethodArgumentNotValidException` / `BindException` / `HandlerMethodValidationException` / 类型不匹配 / 请求体解析失败） | 400 | 10002（`PARAM_INVALID`） |
| 缺少必填参数 / 请求头 | 400 | 10001（`PARAM_MISSING`） |
| 未知异常 `Exception` | 500 | 60999（`INTERNAL_ERROR`），堆栈只进日志不进响应 |

- traceId：请求头 `X-Trace-Id`（缺省自动生成 32 位十六进制）→ 写入 SLF4J MDC（键 `traceId`，日志 pattern 可用 `%X{traceId}`）→ 回显到响应头与响应体 `traceId` 字段；请求结束清理，防止线程复用串号。网关 401 响应同样携带 `traceId`。
- **依赖边界**：`zpy-common` 的 web / autoconfigure 依赖全部 `<optional>true</optional>`，不会向调用方传递 `spring-boot-starter-web` / servlet 依赖，WebFlux 网关可安全依赖。公共 Bean 通过 `META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports` 自动装配，且仅对 Servlet Web 应用生效（网关不加载）；业务服务**无需**把 `com.zhipinyuntu.common` 加入组件扫描。

### 4.1 认证基础设施（`com.zhipinyuntu.common.auth`）

| 类 | 说明 |
| --- | --- |
| `JwtService` | HS256 签发/解析，纯 Java（无 servlet 依赖，网关复用）。Token claims：`sub=uid`、`uid(long)`、`role(String)`。`createToken(uid, role)` 返回 `IssuedToken(token, expiresAt)`；`parse(token)` 返回 `AuthUser(uid, role)`，无效/过期/篡改抛 `BizException(20001)` |
| `JwtProperties` | `@ConfigurationProperties("zpy.jwt")`：`secret`（默认 39 字节开发密钥）、`expireHours`（默认 168） |
| `AuthUser` / `UserContext` | `AuthUser(uid, role)`；`UserContext` 以 ThreadLocal 保存当前登录用户：`get()` / `require()` / `requireUid()` / `set()` / `clear()` |
| `PublicApi` | 注解（方法或类），标记免登录接口 |
| `AuthInterceptor` | `HandlerInterceptor`：放行 `@PublicApi`；其余读取 `Authorization: Bearer <token>` 并解析写入 `UserContext`；失败返回 HTTP 401 + `Result` JSON（`code=20001`，含 `traceId`）；`afterCompletion` 清理 ThreadLocal |
| `PasswordHasher` | BCrypt 封装（`hash` / `matches`），仅依赖 `spring-security-crypto` |

- 自动装配（`ZpyCommonAutoConfiguration`，仅 Servlet Web 应用）：注册 `JwtService`、`PasswordHasher`、`AuthInterceptor` 与 `WebMvcConfigurer`——拦截 `/api/**`，排除 `/api/*/health`、`/actuator/**`、`/error`（不拦截 actuator）。
- 网关（WebFlux）在 `GatewayJwtConfig` 中复用 `JwtService`（绑定同一 `zpy.jwt.*` 配置）。

## 5. 认证接口（zpy-user-service，`/api/user`）

除 `register` / `login` / `health` 外均需登录态：请求头 `Authorization: Bearer <token>`（业务服务 `AuthInterceptor` 二次校验；经网关时网关 `JwtGatewayFilter` 先行验签）。

| 方法 | 路径 | 登录 | 说明 | 需求 |
| --- | --- | --- | --- | --- |
| POST | `/api/user/auth/register` | 否（`@PublicApi`） | 注册：`{phone, password, role, nickname?}`；`role ∈ {SEEKER, HR}`（禁止 ADMIN）；成功返回同登录 payload（自动登录） | ACC-01 |
| POST | `/api/user/auth/login` | 否（`@PublicApi`） | 登录：`{phone, password}`；返回 `{token, expiresAt, user}` | ACC-02 |
| GET | `/api/user/me` | 是 | 当前登录用户（不含 `passwordHash`） | ACC-04 |
| PUT | `/api/user/me` | 是 | 修改资料：`{nickname?, avatarUrl?}`，未传字段不改 | ACC-04 |
| PUT | `/api/user/me/password` | 是 | 修改密码：`{oldPassword, newPassword}`（新密码 ≥ 8 位） | ACC-04 |
| GET | `/api/user/health` | 否 | 健康检查 | — |

**校验与错误码**

| 场景 | HTTP | 响应体 `code` | 说明 |
| --- | --- | --- | --- |
| 参数格式错误（手机号非 `1[3-9]\d{9}`、密码 < 8 位、role 非 SEEKER/HR 等） | 400 | 10002 | Bean Validation，由 `GlobalExceptionHandler` 统一转换 |
| 未携带 / 无效 / 过期 / 篡改 Token | **401** | 20001 | 拦截器 / 网关过滤器直接返回 `Result` JSON |
| 用户不存在或密码错误 / 修改密码时旧密码错误 | 200 | 20004 | `INVALID_CREDENTIALS` |
| 账号状态非 `ACTIVE` | 200 | 20005 | `ACCOUNT_DISABLED` |
| 注册手机号已存在 | 200 | 20006 | `PHONE_ALREADY_REGISTERED` |

> 响应 `user` 字段：`{id, phone, nickname, avatarUrl, role, status}`；`passwordHash` 永不出现在响应中。`createdAt` / `updatedAt` 等时间字段为 ISO-8601 带时区格式（如 `2026-12-27T23:51:08.9517756+08:00`）。

**curl 示例**

```bash
# 1) 注册（成功返回 token + expiresAt + user，自动登录）
curl -s -X POST http://localhost:8101/api/user/auth/register \
  -H "Content-Type: application/json" \
  -d '{"phone":"13912345678","password":"Passw0rd!123","role":"SEEKER","nickname":"小明"}'

# 2) 登录
TOKEN=$(curl -s -X POST http://localhost:8101/api/user/auth/login \
  -H "Content-Type: application/json" \
  -d '{"phone":"13912345678","password":"Passw0rd!123"}' | sed -E 's/.*"token":"([^"]+)".*/\1/')

# 3) 当前用户（需登录）
curl -s http://localhost:8101/api/user/me -H "Authorization: Bearer $TOKEN"
# {"code":0,"message":"ok","data":{"id":2,"phone":"13912345678","nickname":"小明","avatarUrl":null,"role":"SEEKER","status":"ACTIVE"},"traceId":"..."}

# 4) 不带 Token（HTTP 401）
curl -s -i http://localhost:8101/api/user/me
# HTTP/1.1 401 ... {"code":20001,"message":"未登录或 Token 失效","data":null,"traceId":"..."}

# 5) 修改资料
curl -s -X PUT http://localhost:8101/api/user/me -H "Authorization: Bearer $TOKEN" \
  -H "Content-Type: application/json" -d '{"nickname":"新昵称","avatarUrl":"https://example.com/a.png"}'

# 6) 修改密码（旧密码错误 -> code 20004）
curl -s -X PUT http://localhost:8101/api/user/me/password -H "Authorization: Bearer $TOKEN" \
  -H "Content-Type: application/json" -d '{"oldPassword":"Passw0rd!123","newPassword":"NewPassw0rd!456"}'
```

> 经网关调用把 `http://localhost:8101` 换成 `http://localhost:18080`（需 `NACOS_ENABLED=true` 且 user-service 已注册）。
> 说明：JWT 为无状态会话，修改密码后已签发 Token 在过期前仍有效（登出/失效黑名单依赖 Redis，属后续里程碑 ACC-02 增强项）。

## 6. 网关路由与 JWT 过滤器（zpy-gateway）

- 9 条路由（`spring.cloud.gateway.server.webflux.routes`，`lb://zpy-<domain>-service`，依赖 Nacos 注册名 + Spring Cloud LoadBalancer）：

| 路径 | 目标服务 | | 路径 | 目标服务 |
| --- | --- | --- | --- | --- |
| `/api/user/**` | `lb://zpy-user-service` | | `/api/fair/**` | `lb://zpy-fair-service` |
| `/api/company/**` | `lb://zpy-company-service` | | `/api/notify/**` | `lb://zpy-notify-service` |
| `/api/job/**` | `lb://zpy-job-service` | | `/api/analytics/**` | `lb://zpy-analytics-service` |
| `/api/resume/**` | `lb://zpy-resume-service` | | `/api/hub/**` | `lb://zpy-hub-service` |
| `/api/application/**` | `lb://zpy-application-service` | | | |

- `JwtGatewayFilter`（`GlobalFilter`，order = -100，WebFlux）：
  - 仅作用于 `/api/**`；放行 `/api/*/health`、`/api/user/auth/register`、`/api/user/auth/login`（及 OPTIONS 预检），非 `/api` 路径（`/actuator/**`）直接放行；
  - 要求 `Authorization: Bearer <token>` 且用 `zpy.jwt.secret` 验签通过，否则直接返回 HTTP 401 + `{"code":20001,"message":"未登录或 Token 失效","data":null,"traceId":"..."}`；
  - 通过则原样透传（不改写业务头）。
- `NACOS_ENABLED=false` 时无可用实例，放行后的 `/api/**` 转发返回 503（属预期）；开启 Nacos 后网关转发正常，下游业务服务仍会做二次鉴权。

## 7. 数据库与 Flyway（单库多 schema）

- 库：`zpy`（PostgreSQL 16）；每个服务独占一个 schema，表结构变更**只通过** `src/main/resources/db/migration/V<序号>__<描述>.sql`（已发布脚本只增不改，DEV_STANDARDS §4.4）。
- 迁移配置（各服务 `application.yml`）：

```yaml
spring:
  datasource:
    url: jdbc:postgresql://${POSTGRES_HOST:127.0.0.1}:${POSTGRES_PORT:5432}/${POSTGRES_DB:zpy}?currentSchema=<schema>
    username: ${POSTGRES_USER:zpy}
    password: ${POSTGRES_PASSWORD:zpy_dev_password}
    driver-class-name: org.postgresql.Driver
  flyway:
    enabled: ${FLYWAY_ENABLED:true}
    schemas: <schema>
    default-schema: <schema>
    create-schemas: true
    locations: classpath:db/migration
```

**schema 与表清单（V1__init.sql）**

| schema | 表 | 说明 |
| --- | --- | --- |
| `user_svc` | `users` | 用户（phone 唯一 `uk_users_phone`；role/status CHECK；BCrypt `password_hash`） |
| `company_svc` | `companies`、`company_audits` | 企业（认证状态 DRAFT/REVIEWING/APPROVED/REJECTED）、企业认证审核记录（追加式） |
| `job_svc` | `jobs`、`job_reviews` | 职位（7 状态 + `version` 乐观锁）、职位内容风控审核记录 |
| `application_svc` | `applications`、`application_timeline` | 投递（12 状态英文码 + `version` 乐观锁 + 简历快照 JSONB）、状态流转时间线 |
| `notify_svc` | `notifications` | 通知（`(user_id, is_read, created_at DESC)` 索引） |
| `hub_svc` | `hub_tasks` | 调度任务（`event_id` 唯一用于消费幂等） |

- 所有表 `id BIGSERIAL` 主键、`created_at`/`updated_at TIMESTAMPTZ DEFAULT now()`（只追加的审核/时间线表仅 `created_at`）。
- 投递防重（`application_svc.applications`）：`resume_id` 允许为空（首版简历存文档库/附件投递尚未回填 id），故**主防重为 `UNIQUE (job_id, seeker_user_id)`**（`uniq_application_job_seeker`，业务语义：同一求职者对同一职位仅可投递一次，换简历亦不可重复）；另加部分唯一索引 `uniq_application_job_resume (job_id, resume_id) WHERE resume_id IS NOT NULL` 作为简历维度双重保护。
- 校验建表结果：`docker exec zpy-postgres psql -U zpy -d zpy -c "\dt user_svc.*"`（其余 schema 同理）。

## 8. 包结构约定

```text
backend/
├─ pom.xml                                 父 POM：Boot 3.5.16 parent + Spring Cloud / SCA BOM + jjwt 版本管理 + 模块聚合
├─ zpy-common/src/main/java/com/zhipinyuntu/common/
│  ├─ autoconfigure/  ZpyCommonAutoConfiguration（自动装配入口：异常处理、traceId、JWT 认证）
│  ├─ auth/           JwtService、JwtProperties、IssuedToken、AuthUser、UserContext、PublicApi、AuthInterceptor、PasswordHasher
│  ├─ error/          ErrorCode、CommonErrorCode、BizException、GlobalExceptionHandler
│  ├─ result/         Result
│  └─ trace/          TraceContext、TraceIdFilter
├─ zpy-gateway/src/main/java/com/zhipinyuntu/gateway/
│  ├─ GatewayApplication.java
│  ├─ config/         GatewayJwtConfig（复用 JwtService）
│  └─ filter/         JwtGatewayFilter（GlobalFilter）
└─ zpy-<domain>-service/src/main/java/com/zhipinyuntu/<domain>/
   ├─ <Domain>ServiceApplication.java      启动类（@SpringBootApplication，位于包根）
   ├─ controller/                          AuthController、UserController、HealthController（其余服务暂仅 HealthController）
   ├─ service/                             AuthService、UserService（业务 + 事务）
   ├─ repository/                          UserRepository（JdbcClient，参数化 SQL）
   ├─ domain/                              User、UserRole、UserStatus
   ├─ dto/                                 RegisterRequest、LoginRequest、UpdateProfileRequest、ChangePasswordRequest、AuthResponse、UserResponse
   ├─ config/                              AdminUserInitializer
   └─ resources/db/migration/V1__init.sql  Flyway 迁移脚本
```

- 包根 `com.zhipinyuntu.<domain>`（`user`、`company`、`job`、`resume`、`application`、`fair`、`notify`、`analytics`、`hub`、`gateway`、`common`），启动类放包根，子包自动扫描。
- 分层（DEV_STANDARDS §4.1）：`controller` → `service`（业务 + 事务）→ `repository`（数据访问，JdbcClient，不引 JPA/MyBatis）；`domain`（实体/聚合）、`dto`（请求/响应，与实体分离）、`event`（Kafka 消息体）、`config`。未用到的层不提前建空包、不写空壳服务。
- 接口路径 `/api/<domain>/<资源复数>`；每个控制器注释引用 PRD 需求编号；未实现接口返回已登记错误码或 501，不返回编造数据。
- 测试放 `src/test/java` 对应包（JUnit 5 + AssertJ），核心业务逻辑带单测；`zpy-common`（`JwtServiceTest` 7 用例 / `PasswordHasherTest` 3 用例 / `AuthInterceptorTest` 5 用例，共 15 用例）与 `zpy-gateway`（`JwtGatewayFilterTest` 5 用例）单测不依赖数据库与 Nacos。

## 9. 依赖版本说明（父 POM 统一管理）

| 依赖 | 版本 | 说明 |
| --- | --- | --- |
| `spring-boot-starter-parent` | 3.5.16 | 父 POM；`java.version=17` |
| `spring-cloud-dependencies` | 2025.0.3 | BOM import；管理 Gateway 4.3.5、Spring Cloud 4.3.x、LoadBalancer |
| `spring-cloud-alibaba-dependencies` | 2025.0.0.0 | BOM import；管理 `spring-cloud-starter-alibaba-nacos-discovery`（nacos-client 3.0.3） |
| `spring-cloud-starter-gateway-server-webflux` | 由 BOM 管理（4.3.5） | 仅 `zpy-gateway` 使用 |
| `spring-cloud-starter-alibaba-nacos-discovery` | 2025.0.0.0 | 各业务服务 + `zpy-gateway`；默认 `NACOS_ENABLED=false` 不连接 Nacos |
| `spring-cloud-starter-loadbalancer` | 由 BOM 管理 | 仅 `zpy-gateway`（`lb://` 路由负载均衡） |
| `io.jsonwebtoken:jjwt-api` / `jjwt-impl`(runtime) / `jjwt-jackson`(runtime) | 0.12.6（父 POM `jjwt.version`） | Apache-2.0；在 `zpy-common` 中声明并传递到网关与各业务服务 |
| `org.springframework.security:spring-security-crypto` | 由 Boot BOM 管理（6.5.11） | 仅用 BCrypt，不引入 Spring Security 全套 |
| `spring-boot-starter-jdbc` + `org.postgresql:postgresql`(runtime) + `flyway-core` + `flyway-database-postgresql` | 由 Boot BOM 管理（PostgreSQL 驱动 42.7.11 / Flyway 11.7.2） | 6 个接入数据库的服务（user/company/job/application/notify/hub） |
| `spring-boot-starter-validation` | 3.5.16 | 仅 `zpy-user-service`（Bean Validation 参数校验） |
| `spring-boot-starter-test`（test） | 3.5.16 | `zpy-common`、`zpy-user-service`、`zpy-gateway` 单测 |

版本变更统一改父 POM `<dependencyManagement>` / `<properties>`，子模块不写版本号（jjwt 三件套由父 POM 统一管理；Boot BOM 已管理的 Spring / Flyway / PostgreSQL 等直接省略版本）。
