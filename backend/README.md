# 智聘云图 · 后端（backend）

Maven 多模块工程：**公共库 + API 网关 + 9 个业务服务**。M0 骨架之上已完成 M0-2：JWT 认证基础设施（`zpy-common`）、用户注册/登录/个人中心接口（`zpy-user-service`）、6 个服务的 PostgreSQL Flyway 迁移（单库多 schema）、网关 9 条路由 + JWT 校验过滤器（`zpy-gateway`）。

**M1-B1 增量**：`zpy-common` 新增内部接口鉴权（`@InternalApi` + `X-Internal-Token`）、`S3StorageClient`（MinIO SDK，optional 自动装配）、`EventPublisher`（spring-kafka optional 自动装配，信封 + `notifyUser`）、`PageResult`；`zpy-company-service` 实现企业入驻认证全部 9 个接口（S3 资质文件上传 + 审核状态机 + Kafka 通知，迁移 `V2__add_qual_files.sql`）；`zpy-notify-service` 实现 Kafka 消费 `zpy.notify.event`（eventId 幂等）+ 4 个站内信接口（迁移 `V2__add_event_id.sql`）；网关 `JwtGatewayFilter` 调整为「带 `Authorization` 验签（无效/过期 401/20001）、无 `Authorization` 直接放行由下游最终鉴权」。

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

# 单测（不依赖数据库 / Nacos / Kafka / S3）：
#   zpy-common（JwtService / PasswordHasher / AuthInterceptor / EventPublisher / S3StorageClient）、
#   zpy-gateway（JwtGatewayFilter）、zpy-company-service（CompanyService / CompanyAuditService / CompanyFileService / Roles）、
#   zpy-notify-service（NotificationService / NotificationEventConsumer）
$MVN -q -pl zpy-common,zpy-user-service test
$MVN -q -pl zpy-common,zpy-gateway -am test
$MVN -q -pl zpy-common,zpy-company-service,zpy-notify-service -am test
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

### 3.4 对象存储（S3 兼容 RustFS，M1）

| 变量 | 默认值 | 说明 |
| --- | --- | --- |
| `S3_ENDPOINT` | `http://127.0.0.1:9000` | S3 端点（本地 `deploy/docker-compose.yml` 的 `zpy-objectstorage` RustFS） |
| `S3_ACCESS_KEY` | `minioadmin` | Access Key（本地开发默认值，**生产必须覆盖**） |
| `S3_SECRET_KEY` | `minioadmin` | Secret Key（本地开发默认值，**生产必须覆盖**） |
| `S3_BUCKET` | `zpy` | 存储桶（首次构造 `S3StorageClient` 时自动创建） |

- 对应配置项：`zpy.s3.endpoint/access-key/secret-key/bucket`（`zpy-company-service` 等引入 minio SDK 的服务配置；`zpy-common` 的 `S3StorageClient` 绑定同一前缀）。
- 生效条件：classpath 存在 `io.minio.MinioClient`（`zpy-common` 中 minio 依赖 `<optional>true</optional>`，需服务自身显式引入）且配置了 `zpy.s3.endpoint`。
- 访问对象一律走预签名 URL（`presignedGetUrl(key, 600)`，默认 600s、最大 7 天），不开放桶直读。

### 3.5 Kafka（`zpy-company-service` 生产者 / `zpy-notify-service` 消费者）

| 变量 | 默认值 | 说明 |
| --- | --- | --- |
| `KAFKA_BOOTSTRAP` | `127.0.0.1:9092` | Kafka bootstrap servers |
| `INTERNAL_TOKEN` | `zpy-internal-dev-token` | 服务间内部接口 `X-Internal-Token` 校验值（`@InternalApi`，M1） |

- `zpy-company-service`（`spring.kafka.producer.*`）：`key-serializer` / `value-serializer` 均为 `StringSerializer`（消息信封 UTF-8 JSON 字符串，key=eventId）；`properties.max.block.ms=5000`（通知为 best-effort，broker 不可用时不长时间阻塞审核接口）。
- `zpy-notify-service`（`spring.kafka.consumer.*`）：`group-id=zpy-notify`、`key/value-deserializer=StringDeserializer`、`auto-offset-reset=earliest`；`@KafkaListener(topics="zpy.notify.event", groupId="zpy-notify")`。
- Topic 约定：`zpy.notify.event`（站内信事件，`eventType="notify.event"`，信封 `{eventId, eventType, occurredAt, traceId, payload:{userId,type,title,content}}`）；本地 KRaft 默认 `auto.create.topics.enable=true`，首次发送自动建 topic。
- 验证 Kafka 链路前需先启动 `zpy-kafka`（`docker compose up -d kafka`）；未启动时 `zpy-notify-service` 消费容器会持续重连（不影响其余 REST 接口）。

## 4. 统一响应、错误码与 traceId（zpy-common）

- `Result<T>`：`{"code":0,"message":"ok","data":{...},"traceId":"..."}`；`Result.ok()/ok(data)/fail(...)`。
- `PageResult<T>`（M1）：分页响应 `{"total":n,"page":p,"pageSize":s,"items":[...]}`；`PageResult.of(total, page, pageSize, items)` + `clampPage(page)`（<1 取 1）/ `clampPageSize(pageSize, defaultSize)`（<1 取默认，最大 100）。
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
| `InternalApi`（M1） | 注解（方法或类），标记服务间内部接口（不经网关，仅内网/直连）：`AuthInterceptor` 校验请求头 `X-Internal-Token` 等于 `${INTERNAL_TOKEN:zpy-internal-dev-token}` 才放行（不要求 JWT），不匹配返回 HTTP 403 + `Result` JSON（`code=20003`） |
| `AuthInterceptor` | `HandlerInterceptor`：`@InternalApi` 校验 `X-Internal-Token`（错误 20003）；放行 `@PublicApi`；其余读取 `Authorization: Bearer <token>` 并解析写入 `UserContext`；失败返回 HTTP 401 + `Result` JSON（`code=20001`，含 `traceId`）；`afterCompletion` 清理 ThreadLocal |
| `PasswordHasher` | BCrypt 封装（`hash` / `matches`），仅依赖 `spring-security-crypto` |

- 自动装配（`ZpyCommonAutoConfiguration`，仅 Servlet Web 应用）：注册 `JwtService`、`PasswordHasher`、`AuthInterceptor` 与 `WebMvcConfigurer`——拦截 `/api/**`，排除 `/api/*/health`、`/actuator/**`、`/error`（不拦截 actuator）。内部 Token 取值优先级：`zpy.internal-token` 配置项 → 环境变量 `INTERNAL_TOKEN` → 默认 `zpy-internal-dev-token`。
- 网关（WebFlux）在 `GatewayJwtConfig` 中复用 `JwtService`（绑定同一 `zpy.jwt.*` 配置）；S3 / EventPublisher 自动装配独立于 Servlet 条件，不会影响网关。

### 4.2 新增基础设施（M1，均在 `zpy-common` 中以 optional 依赖 + 条件自动装配提供）

| 类 | 包 | 说明 |
| --- | --- | --- |
| `S3StorageClient` / `S3Properties` / `StorageException` | `com.zhipinyuntu.common.storage` | 基于 `io.minio:minio:8.5.17`（common 中 `optional`）。配置 `zpy.s3.endpoint/access-key/secret-key/bucket`（默认 `http://127.0.0.1:9000` / `minioadmin` / `minioadmin` / `zpy`）；**构造后自动确保 bucket 存在**。方法：`put(key, byte[] data, contentType)`、`byte[] get(key)`、`presignedGetUrl(key, expirySeconds)`（默认 600s）、`presignedGetUrl(key)`、`delete(key)`；底层异常统一包装为 `StorageException`。自动装配 `S3AutoConfiguration`：classpath 有 `io.minio.MinioClient` 且配置了 `zpy.s3.endpoint` |
| `EventPublisher` | `com.zhipinyuntu.common.mq` | 基于 `spring-kafka`（common 中 `optional`）。`publish(topic, eventType, payload)`：构造信封 `{eventId(UUID), eventType, occurredAt(ISO-8601 带时区), traceId(TraceContext 或新生成), payload}` → `KafkaTemplate.send(topic, eventId, json)`；`notifyUser(userId, type, title, content)`：等价于向 `zpy.notify.event` 发 `eventType="notify.event"`、`payload={userId,type,title,content}`。发送为异步 best-effort，失败只记 error 日志不抛异常。自动装配 `EventPublisherAutoConfiguration`：存在 `KafkaTemplate` bean 时生效（`@AutoConfigureAfter(KafkaAutoConfiguration)`） |

- 未引入 minio / spring-kafka 的服务（user/job/resume/application/fair/analytics/hub/gateway 等）不会加载上述基础设施，启动不受影响。
- `AutoConfiguration.imports` 注册：`ZpyCommonAutoConfiguration`、`S3AutoConfiguration`、`EventPublisherAutoConfiguration`。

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

## 6. 企业服务接口（zpy-company-service，`/api/company`，M1）

依据 [docs/M1_CONTRACTS.md](../docs/M1_CONTRACTS.md) §2。公司对象（前端/管理端共用）：

```json
{ "id": 1, "ownerUserId": 4, "name": "某某科技", "creditCode": "91310000XXXX", "industry": "互联网", "scale": "100-499人",
  "city": "上海", "address": "...", "description": "...", "logoUrl": null,
  "qualFiles": [{ "fileKey": "company/cert/uuid.pdf", "fileName": "营业执照.pdf" }],
  "certStatus": "DRAFT", "rejectReason": null, "submittedAt": null, "reviewedAt": null,
  "createdAt": "...", "updatedAt": "..." }
```

- `certStatus`：`DRAFT` →(submit)→ `REVIEWING` →(approve)→ `APPROVED` / →(reject)→ `REJECTED`（可修改后重新提交）；时间字段为 ISO-8601 带时区（如 `2026-12-21T00:11:32.101384+08:00`）。
- 角色约束：HR 接口要求 `role=HR`，管理端接口要求 `role=ADMIN`，不符合 → `20003`（`Roles.requireHr/requireAdmin`）。
- 错误码（`com.zhipinyuntu.company.error.CompanyErrorCode`，实现 `ErrorCode`，已在 `docs/error-codes.md` 登记）：`30003 COMPANY_NOT_FOUND 企业资料不存在`、`30004 COMPANY_INFO_INCOMPLETE 请完善企业资料与资质后再提交`、`30005 COMPANY_AUDIT_STATE_INVALID 当前认证状态不可执行该操作`、`60004 FILE_UPLOAD_FAILED 文件上传失败`、`60005 FILE_TOO_LARGE 文件大小超出限制`；另复用 `CommonErrorCode`：`30002`（审核中重复提交）、`60001`（文件类型不支持）、`20003`（无权限/角色不符）、`10002`（参数校验）等。

| 方法 | 路径 | 权限 | 说明 | 需求 |
| --- | --- | --- | --- | --- |
| POST | `/api/company/files` | HR | multipart `file`（jpg/jpeg/png/pdf，≤10MB；扩展名 + 魔数双校验）；存 S3 key `company/cert/{uuid}.{ext}`；返回 `{fileKey, fileName}`；类型不符 60001、超限 60005、存储异常 60004 | HR-ENT-02 |
| GET | `/api/company/companies/mine` | HR | 返回自己的公司对象；无则 `data: null` | HR-ENT-02/03 |
| PUT | `/api/company/companies/mine` | HR | 新建/更新自己公司（仅 `DRAFT`/`REJECTED` 可改，否则 30005）；body `{name*, creditCode, industry, scale, city, address, description, logoUrl?, qualFiles?}`；`name` 必填；`logoUrl`/`qualFiles` 未传(null)保留原值，传 `[]` 清空资质文件；返回公司对象 | HR-ENT-02/03 |
| POST | `/api/company/companies/mine/submit` | HR | 提交认证：无公司 30003；`REVIEWING`→30002；`APPROVED`→30005；缺 `name/creditCode/city` 或 `qualFiles` 为空→30004；成功置 `REVIEWING`、`submittedAt=now`、清 `rejectReason`、写 `company_audits(SUBMIT, auditor=uid)`；返回公司对象 | HR-ENT-03 |
| GET | `/api/company/companies/{id}` | `@PublicApi` | 企业主页（仅 `APPROVED` 可见，否则 30003）：`{id,name,industry,scale,city,address,description,logoUrl}` | HR-ENT-04 |
| GET | `/api/company/admin/audits?status=REVIEWING&page=1&pageSize=10&keyword=` | ADMIN | 审核队列（默认 `status=REVIEWING`、`page=1`、`pageSize=10`，最大 100；`keyword` 按 name 模糊且经 ILIKE 转义）：`PageResult<{id,name,creditCode,industry,scale,city,certStatus,submittedAt,rejectReason}>`，按 submittedAt 倒序 | ADM-AUD-01 |
| GET | `/api/company/admin/audits/{companyId}` | ADMIN | `{company: <公司对象>, qualFileUrls: [{fileKey,fileName,url}], audits: [{id,action,reason,auditorId,createdAt}]}`；`url` 为 S3 `presignedGetUrl(fileKey, 600)`（600s 有效）；不存在 30003 | ADM-AUD-02 |
| POST | `/api/company/admin/audits/{companyId}/approve` | ADMIN | 仅 `REVIEWING`（否则 30005）→ `APPROVED`、`reviewedAt=now`、`reviewerId=uid`；audit(APPROVE)；事务提交后 Kafka 通知 owner：`type=COMPANY_AUDIT`、title `企业认证通过`、content `<name> 的企业认证已通过审核`；返回公司对象 | ADM-AUD-03/04 |
| POST | `/api/company/admin/audits/{companyId}/reject` | ADMIN | body `{reason}` 必填（空/缺 → 400/10002）；仅 `REVIEWING`（否则 30005）→ `REJECTED`、`rejectReason=reason`、`reviewedAt=now`；audit(REJECT, reason)；事务提交后通知 owner：`type=COMPANY_AUDIT`、title `企业认证被驳回`、content `驳回原因：<reason>`；返回公司对象 | ADM-AUD-03/04 |

**实现要点**

- 状态变更使用 `SELECT ... FOR UPDATE` 行锁 + 业务状态校验（防并发重复提交/重复审核）；审核记录 `company_audits` 只追加（SUBMIT/APPROVE/REJECT）。
- Kafka 通知在**事务提交后**（`TransactionSynchronization.afterCommit`）发送，避免事务回滚仍发通知；发送失败只记日志不影响审核结果。
- 上传校验：扩展名白名单（jpg/jpeg/png/pdf）+ 文件头魔数（PNG/JPEG/PDF），防止伪造扩展名；multipart 容器上限放宽为 `max-file-size: 20MB`、`max-request-size: 25MB`，业务层显式校验 ≤10MB 以返回 60005。
- 迁移：`V2__add_qual_files.sql` → `ALTER TABLE company_svc.companies ADD COLUMN IF NOT EXISTS qual_files JSONB;`（不改 V1）。

**curl 示例（经网关 `http://localhost:18080`）**

```bash
# 1) 上传资质文件
curl -s -X POST http://localhost:18080/api/company/files -H "Authorization: Bearer $HR_TOKEN" -F "file=@cert.pdf"
# {"code":0,"message":"ok","data":{"fileKey":"company/cert/7b72...f1.pdf","fileName":"cert.pdf"},"traceId":"..."}

# 2) 保存公司资料（注意：Windows Git Bash 命令行中文可能按 GBK 编码导致 JSON 解析失败，中文 body 建议写入 UTF-8 文件后 --data-binary @file）
curl -s -X PUT http://localhost:18080/api/company/companies/mine -H "Authorization: Bearer $HR_TOKEN" \
  -H "Content-Type: application/json; charset=utf-8" --data-binary @company.json

# 3) 提交认证 / 4) 管理端审核
curl -s -X POST http://localhost:18080/api/company/companies/mine/submit -H "Authorization: Bearer $HR_TOKEN"
curl -s "http://localhost:18080/api/company/admin/audits?status=REVIEWING" -H "Authorization: Bearer $ADMIN_TOKEN"
curl -s http://localhost:18080/api/company/admin/audits/1 -H "Authorization: Bearer $ADMIN_TOKEN"
curl -s -X POST http://localhost:18080/api/company/admin/audits/1/approve -H "Authorization: Bearer $ADMIN_TOKEN"
curl -s -X POST http://localhost:18080/api/company/admin/audits/2/reject -H "Authorization: Bearer $ADMIN_TOKEN" \
  -H "Content-Type: application/json; charset=utf-8" --data-binary @reject.json   # {"reason":"资质文件不清晰"}
```

## 7. 通知服务接口（zpy-notify-service，`/api/notify`，M1）

依据 [docs/M1_CONTRACTS.md](../docs/M1_CONTRACTS.md) §3。

**Kafka 消费**（`com.zhipinyuntu.notify.consumer.NotificationEventConsumer`）：

- `@KafkaListener(topics = "zpy.notify.event", groupId = "zpy-notify")`；String 反序列化、`auto-offset-reset: earliest`（见 §3.5）。
- 解析信封 `{eventId, eventType, occurredAt, traceId, payload:{userId,type,title,content}}` → 插入 `notify_svc.notifications`（`event_id=eventId`、`channel=IN_APP`、`is_read=false`）。
- **幂等**：`INSERT ... ON CONFLICT (event_id) WHERE event_id IS NOT NULL DO NOTHING`（部分唯一索引 `uniq_notifications_event_id`），重复 eventId 忽略并记日志。
- **异常处理**：空消息 / JSON 非法 / 缺 `eventId` / 缺 `userId|type|title` / 落库异常一律只记日志不抛出（避免 Kafka 容器无限重试或阻塞后续消息）。
- 迁移：`V2__add_event_id.sql` → 新增 `event_id VARCHAR(100)` 列 + 部分唯一索引（不改 V1）。

| 方法 | 路径 | 权限 | 说明 | 需求 |
| --- | --- | --- | --- | --- |
| GET | `/api/notify/notifications?page=1&pageSize=20&unreadOnly=false` | 登录 | 当前用户站内信，按 `created_at desc, id desc`：`PageResult<{id,type,title,content,channel,isRead,createdAt}>`（pageSize 默认 20、最大 100） | NTF-01 |
| GET | `/api/notify/notifications/unread-count` | 登录 | `{ "count": n }` | NTF-01 |
| POST | `/api/notify/notifications/{id}/read` | 登录（本人） | 标已读（已读幂等）；非本人 / 不存在 20003；返回 `{id,isRead:true}` | NTF-01 |
| POST | `/api/notify/notifications/read-all` | 登录 | 全部标已读；返回 `{updated: n}`（本次实际更新条数） | NTF-01 |

```bash
curl -s http://localhost:18080/api/notify/notifications -H "Authorization: Bearer $HR_TOKEN"
# {"code":0,"message":"ok","data":{"total":1,"page":1,"pageSize":20,"items":[{"id":1,"type":"COMPANY_AUDIT","title":"企业认证通过","content":"智聘测试科技有限公司 的企业认证已通过审核","channel":"IN_APP","isRead":false,"createdAt":"..."}]},"traceId":"..."}
curl -s http://localhost:18080/api/notify/notifications/unread-count -H "Authorization: Bearer $HR_TOKEN"
curl -s -X POST http://localhost:18080/api/notify/notifications/1/read -H "Authorization: Bearer $HR_TOKEN"
curl -s -X POST http://localhost:18080/api/notify/notifications/read-all -H "Authorization: Bearer $HR_TOKEN"
```

## 8. 网关路由与 JWT 过滤器（zpy-gateway）

- 9 条路由（`spring.cloud.gateway.server.webflux.routes`，`lb://zpy-<domain>-service`，依赖 Nacos 注册名 + Spring Cloud LoadBalancer）：

| 路径 | 目标服务 | | 路径 | 目标服务 |
| --- | --- | --- | --- | --- |
| `/api/user/**` | `lb://zpy-user-service` | | `/api/fair/**` | `lb://zpy-fair-service` |
| `/api/company/**` | `lb://zpy-company-service` | | `/api/notify/**` | `lb://zpy-notify-service` |
| `/api/job/**` | `lb://zpy-job-service` | | `/api/analytics/**` | `lb://zpy-analytics-service` |
| `/api/resume/**` | `lb://zpy-resume-service` | | `/api/hub/**` | `lb://zpy-hub-service` |
| `/api/application/**` | `lb://zpy-application-service` | | | |

- `JwtGatewayFilter`（`GlobalFilter`，order = -100，WebFlux；M1_CONTRACTS §1.4 调整）：
  - 仅作用于 `/api/**`；非 `/api` 路径（`/actuator/**`）与 OPTIONS 预检直接放行；
  - 请求**未携带** `Authorization` 头时直接放行，由下游 `@PublicApi` / `AuthInterceptor` 做最终鉴权（双层校验）：公开接口无需 Token，受保护接口由业务服务返回 HTTP 401 + `code=20001`；
  - 请求**携带** `Authorization` 头时，要求 `Bearer <token>` 且用 `zpy.jwt.secret` 验签通过；无效 / 过期 / 格式错误 / 签名不符直接返回 HTTP 401 + `{"code":20001,"message":"未登录或 Token 失效","data":null,"traceId":"..."}`；
  - 验签通过则原样透传（不改写业务头）。
- `NACOS_ENABLED=false` 时无可用实例，放行后的 `/api/**` 转发返回 503（属预期）；开启 Nacos 后网关转发正常，下游业务服务仍会做二次鉴权与角色校验。

## 9. 数据库与 Flyway（单库多 schema）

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

**schema 与表清单（V1__init.sql + M1 增量 V2）**

| schema | 表 | 说明 |
| --- | --- | --- |
| `user_svc` | `users` | 用户（phone 唯一 `uk_users_phone`；role/status CHECK；BCrypt `password_hash`） |
| `company_svc` | `companies`、`company_audits` | 企业（认证状态 DRAFT/REVIEWING/APPROVED/REJECTED；**V2 `qual_files JSONB`** 资质文件列表）、企业认证审核记录（追加式） |
| `job_svc` | `jobs`、`job_reviews` | 职位（7 状态 + `version` 乐观锁）、职位内容风控审核记录 |
| `application_svc` | `applications`、`application_timeline` | 投递（12 状态英文码 + `version` 乐观锁 + 简历快照 JSONB）、状态流转时间线 |
| `notify_svc` | `notifications` | 通知（`(user_id, is_read, created_at DESC)` 索引；**V2 `event_id VARCHAR(100)` + 部分唯一索引 `uniq_notifications_event_id`** 用于 Kafka 消费幂等） |
| `hub_svc` | `hub_tasks` | 调度任务（`event_id` 唯一用于消费幂等） |

> M1-B1 迁移：`zpy-company-service/src/main/resources/db/migration/V2__add_qual_files.sql`、`zpy-notify-service/src/main/resources/db/migration/V2__add_event_id.sql`（只增不改 V1）。

- 所有表 `id BIGSERIAL` 主键、`created_at`/`updated_at TIMESTAMPTZ DEFAULT now()`（只追加的审核/时间线表仅 `created_at`）。
- 投递防重（`application_svc.applications`）：`resume_id` 允许为空（首版简历存文档库/附件投递尚未回填 id），故**主防重为 `UNIQUE (job_id, seeker_user_id)`**（`uniq_application_job_seeker`，业务语义：同一求职者对同一职位仅可投递一次，换简历亦不可重复）；另加部分唯一索引 `uniq_application_job_resume (job_id, resume_id) WHERE resume_id IS NOT NULL` 作为简历维度双重保护。
- 校验建表结果：`docker exec zpy-postgres psql -U zpy -d zpy -c "\dt user_svc.*"`（其余 schema 同理）。

## 10. 包结构约定

```text
backend/
├─ pom.xml                                 父 POM：Boot 3.5.16 parent + Spring Cloud / SCA BOM + jjwt 版本管理 + 模块聚合
├─ zpy-common/src/main/java/com/zhipinyuntu/common/
│  ├─ autoconfigure/  ZpyCommonAutoConfiguration（异常处理、traceId、JWT 认证）、
│  │                  S3AutoConfiguration（MinioClient + zpy.s3.endpoint 条件）、EventPublisherAutoConfiguration（KafkaTemplate 条件）
│  ├─ auth/           JwtService、JwtProperties、IssuedToken、AuthUser、UserContext、PublicApi、InternalApi、AuthInterceptor、PasswordHasher
│  ├─ error/          ErrorCode、CommonErrorCode、BizException、GlobalExceptionHandler
│  ├─ mq/             EventPublisher（信封 EventEnvelope、NotifyPayload、notifyUser）
│  ├─ result/         Result、PageResult
│  ├─ storage/        S3StorageClient、S3Properties、StorageException
│  └─ trace/          TraceContext、TraceIdFilter
├─ zpy-gateway/src/main/java/com/zhipinyuntu/gateway/
│  ├─ GatewayApplication.java
│  ├─ config/         GatewayJwtConfig（复用 JwtService）
│  └─ filter/         JwtGatewayFilter（GlobalFilter：带 Authorization 验签 / 无 Authorization 放行）
├─ zpy-company-service/src/main/java/com/zhipinyuntu/company/
│  ├─ controller/     CompanyController（/api/company 文件/资料/提交/公开主页）、CompanyAdminController（/api/company/admin/audits）、Roles、HealthController
│  ├─ service/        CompanyService、CompanyAuditService、CompanyFileService
│  ├─ repository/     CompanyRepository、CompanyAuditRepository（JdbcClient）
│  ├─ domain/         Company、CertStatus、QualFile、CompanyAudit、AuditAction
│  ├─ dto/            CompanyResponse、CompanyPublicResponse、UpdateCompanyRequest、FileUploadResponse、AuditListItem、AuditDetailResponse、QualFileUrl、AuditRecordResponse、RejectRequest
│  ├─ error/          CompanyErrorCode
│  └─ resources/db/migration/  V1__init.sql、V2__add_qual_files.sql
├─ zpy-notify-service/src/main/java/com/zhipinyuntu/notify/
│  ├─ controller/     NotificationController、HealthController
│  ├─ consumer/       NotificationEventConsumer（@KafkaListener zpy.notify.event / group zpy-notify）
│  ├─ service/        NotificationService
│  ├─ repository/     NotificationRepository（JdbcClient，event_id 幂等插入）
│  ├─ domain/         Notification
│  ├─ dto/            NotificationResponse、UnreadCountResponse、ReadResponse、ReadAllResponse
│  └─ resources/db/migration/  V1__init.sql、V2__add_event_id.sql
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
- 分层（DEV_STANDARDS §4.1）：`controller` → `service`（业务 + 事务）→ `repository`（数据访问，JdbcClient，不引 JPA/MyBatis）；`domain`（实体/聚合）、`dto`（请求/响应，与实体分离）、`event`（Kafka 消息体）、`error`（服务内错误码枚举）、`config`。未用到的层不提前建空包、不写空壳服务。
- 接口路径 `/api/<domain>/<资源复数>`；每个控制器注释引用 PRD 需求编号；未实现接口返回已登记错误码或 501，不返回编造数据。
- 测试放 `src/test/java` 对应包（JUnit 5 + AssertJ + Mockito），核心业务逻辑带单测；M1-B1 后共 113 用例（`zpy-common` 36：JwtService / PasswordHasher / AuthInterceptor / EventPublisher / S3StorageClient；`zpy-gateway` 10：JwtGatewayFilter；`zpy-company-service` 48：CompanyService / CompanyAuditService / CompanyFileService / Roles；`zpy-notify-service` 19：NotificationService / NotificationEventConsumer），均不依赖数据库、Nacos、Kafka 与 S3。

## 11. 依赖版本说明（父 POM 统一管理）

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
| `spring-boot-starter-validation` | 3.5.16 | `zpy-user-service`、`zpy-company-service`（Bean Validation 参数校验） |
| `org.springframework.kafka:spring-kafka` | 由 Boot BOM 管理（3.3.16，kafka-clients 3.9.2） | `zpy-company-service`（生产者通知）、`zpy-notify-service`（消费者）；`zpy-common` 中为 `optional` |
| `io.minio:minio` | 8.5.17（Apache-2.0） | S3 兼容对象存储 SDK（本地 RustFS）；`zpy-common` 中为 `optional`，`zpy-company-service` 显式引入 |
| `spring-boot-starter-test`（test） | 3.5.16 | `zpy-common`、`zpy-user-service`、`zpy-gateway`、`zpy-company-service`、`zpy-notify-service` 单测 |

版本变更统一改父 POM `<dependencyManagement>` / `<properties>`，子模块不写版本号（jjwt 三件套由父 POM 统一管理；Boot BOM 已管理的 Spring / Flyway / PostgreSQL / spring-kafka 等直接省略版本）。
> 说明：`io.minio:minio:8.5.17` 目前在 `zpy-common` 与 `zpy-company-service` 的 pom 中显式写明版本（本次 B1 范围不含父 `backend/pom.xml`，后续可由主会话移入父 POM `dependencyManagement` 统一管理）。
