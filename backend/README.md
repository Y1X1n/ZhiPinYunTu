# 智聘云图 · 后端（backend）

Maven 多模块工程（M0 骨架）：**公共库 + API 网关 + 9 个业务服务**。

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
```

启动（可执行 jar，后台运行请自行 `nohup`/重定向日志，验证完务必 kill 并确认端口释放）：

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

## 3. 环境变量与 Nacos

所有环境相关值通过环境变量注入（禁止硬编码 IP / 密码 / Key）。各业务服务 `application.yml` 中：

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
| `NACOS_ENABLED` | `false` | **本地默认关闭服务发现**：不启动 Nacos 也能构建、启动、联调。`deploy/docker-compose.yml` 的 Nacos 就绪后设为 `true` 即注册服务 |
| `NACOS_ADDR` | `127.0.0.1:8848` | Nacos 地址（`host:port`） |
| `NACOS_NAMESPACE` | 空（public） | 环境隔离用命名空间 |
| `NACOS_GROUP` | `DEFAULT_GROUP` | 分组 |

- `zpy-gateway` 当前不带 Nacos 依赖；路由占位示例（`lb://zpy-*-service`）在
  `zpy-gateway/src/main/resources/application.yml` 中以注释给出，接入 Nacos + LoadBalancer 后取消注释启用。
- 各服务 `application.yml` 还留有被注释的 `datasource` / `redis` / `kafka` 占位；M0 不引入 jdbc / redis / kafka 客户端依赖（DEV_STANDARDS §1.3）。

## 4. 统一响应、错误码与 traceId（zpy-common）

- `Result<T>`：`{"code":0,"message":"ok","data":{...},"traceId":"..."}`；`Result.ok()/ok(data)/fail(...)`。
- `ErrorCode` 接口 + `CommonErrorCode` 枚举：与 [docs/error-codes.md](../docs/error-codes.md) 对齐（0 / 10001 / 10002 / 20001 / 20003 / 30001 / 30002 / 40001–40004 / 50001–50003 / 50099 / 60001–60003 / 60999）。**新增错误码先登记 `docs/error-codes.md`**；业务模块可自定义枚举实现 `ErrorCode`。
- `BizException(ErrorCode)`：业务分支失败一律抛出它，由 `GlobalExceptionHandler`（`@RestControllerAdvice`）统一处理：

| 异常 | HTTP 状态 | 响应体 `code` |
| --- | --- | --- |
| `BizException` | 200 | 异常携带的已登记业务错误码 |
| 参数校验类（`MethodArgumentNotValidException` / `BindException` / `HandlerMethodValidationException` / 类型不匹配 / 请求体解析失败） | 400 | 10002（`PARAM_INVALID`） |
| 缺少必填参数 / 请求头 | 400 | 10001（`PARAM_MISSING`） |
| 未知异常 `Exception` | 500 | 60999（`INTERNAL_ERROR`），堆栈只进日志不进响应 |

- traceId：请求头 `X-Trace-Id`（缺省自动生成 32 位十六进制）→ 写入 SLF4J MDC（键 `traceId`，日志 pattern 可用 `%X{traceId}`）→ 回显到响应头与响应体 `traceId` 字段；请求结束清理，防止线程复用串号。
- **依赖边界**：`zpy-common` 的 web / autoconfigure 依赖全部 `<optional>true</optional>`，不会向调用方传递 `spring-boot-starter-web` / servlet 依赖，WebFlux 网关可安全依赖。公共 Bean 通过 `META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports` 自动装配，且仅对 Servlet Web 应用生效（网关不加载）；业务服务**无需**把 `com.zhipinyuntu.common` 加入组件扫描。

## 5. 包结构约定

```text
backend/
├─ pom.xml                                 父 POM：Boot 3.5.16 parent + Spring Cloud / SCA BOM + 模块聚合
├─ zpy-common/src/main/java/com/zhipinyuntu/common/
│  ├─ autoconfigure/  ZpyCommonAutoConfiguration（自动装配入口）
│  ├─ error/          ErrorCode、CommonErrorCode、BizException、GlobalExceptionHandler
│  ├─ result/         Result
│  └─ trace/          TraceContext、TraceIdFilter
├─ zpy-gateway/src/main/java/com/zhipinyuntu/gateway/
│  └─ GatewayApplication.java
└─ zpy-<domain>-service/src/main/java/com/zhipinyuntu/<domain>/
   ├─ <Domain>ServiceApplication.java      启动类（@SpringBootApplication，位于包根）
   ├─ controller/                          参数校验 + 编排（M0 仅 HealthController）
   └─ （后续按需新增）service/ · repository/ · domain/ · dto/ · event/ · config/
```

- 包根 `com.zhipinyuntu.<domain>`（`user`、`company`、`job`、`resume`、`application`、`fair`、`notify`、`analytics`、`hub`、`gateway`、`common`），启动类放包根，子包自动扫描。
- 分层（DEV_STANDARDS §4.1）：`controller` → `service`（业务 + 事务）→ `repository/mapper`（数据访问）；`domain`（实体/聚合）、`dto`（请求/响应，与实体分离）、`event`（Kafka 消息体）、`config`。未用到的层不提前建空包、不写空壳服务。
- 接口路径 `/api/<domain>/<资源复数>`；每个控制器注释引用 PRD 需求编号；未实现接口返回已登记错误码或 501，不返回编造数据。
- 测试放 `src/test/java` 对应包（JUnit 5 + Mockito），核心业务逻辑带单测。

## 6. 依赖版本说明（父 POM 统一管理）

| 依赖 | 版本 | 说明 |
| --- | --- | --- |
| `spring-boot-starter-parent` | 3.5.16 | 父 POM；`java.version=17` |
| `spring-cloud-dependencies` | 2025.0.3 | BOM import；管理 Gateway 4.3.5、Spring Cloud 4.3.x |
| `spring-cloud-alibaba-dependencies` | 2025.0.0.0 | BOM import；管理 `spring-cloud-starter-alibaba-nacos-discovery`（nacos-client 3.0.3） |
| `spring-cloud-starter-gateway-server-webflux` | 由 BOM 管理（4.3.5） | 仅 `zpy-gateway` 使用 |
| `spring-boot-starter-web` / `-actuator` | 3.5.16 | 各业务服务 |
| `spring-cloud-starter-alibaba-nacos-discovery` | 2025.0.0.0 | 各业务服务；默认 `NACOS_ENABLED=false` 不连接 Nacos |

版本变更统一改父 POM `<dependencyManagement>` / `<properties>`，子模块不写版本号。
