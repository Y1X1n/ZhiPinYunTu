# 国金隔离集成测试

两个脚本在本机 Linux Docker 上使用已下载的镜像。运行时不拉镜像，不映射宿主机端口，不读取外部数据库地址。每次创建新的服务容器，网络设置为 `none`，测试客户端仅加入本次服务的网络命名空间。服务只依赖本次临时数据，正常退出后 Docker 回收测试容器。

## PostgreSQL

需要本地 JDK 17、Python 3.10 以上、`postgres:16-alpine` 和一个有 Bash、glibc 的 Java 运行镜像。以下命令从仓库根目录执行。

~~~bash
mvn -f backend/pom.xml -pl zpy-talent-service -am test
python3 -B scripts/e2e/isolated/postgres.py --jdk "$JAVA_HOME" --bench
~~~

脚本用人才服务的 Surefire 报告获取测试依赖路径，复制必要类、依赖和迁移文件至临时目录，编译独立的 `GuojinPg.java`。宿主机 JDK 和测试文件以只读方式挂载。数据库只接受独立容器内的回环连接。`--image` 可指定本地 PostgreSQL 镜像，`--runner-image` 可替换默认 `eclipse-temurin:17-jre`。数据库名固定为 `gjtest`，探针先核对一次性标记表。Flyway 执行用户域 V1 空表结构供审批人姓名联查，再执行人才域 V1–V6。

- 审批验证同一提交版两位复核人并发批准、自审、撤回、重提、版本、摘要和部门范围。审计插入时注入故障，检查状态、评价、审批和项目来源一起回滚。成功重试后同项目保留两批来源，内容变化时拒绝。
- 发展验证 16 种证据组合、错引用、经理并发编辑、共享与导出。追加三个批准批次后，Python 使用实际 Java 服务返回值及数据库只读查询复核原始评价，确保错误修订无法通过。
- 沟通验证计划级历史、同一事件并发重试、争用旧进度、重开、员工反馈和暂停写入。检查原稿不变，每条沟通均有审计。
- 盘点检查 49/50/51 行重复组、旧数组、部门可见行、暂停写入以及 120/119/118 三种统计口径。
- `--bench` 追加 3 次预热和 20 个独立批次。每批从服务接收合成 XLSX、解析、计算、写入 PG 到查询原始统计，逐批检查 2,700 行已存储且无异常。P95 取 20 次升序第 19 个。日志提供文件摘要、时间序列、SQL 调用统计与 25 毫秒采样堆峰值。另跑 20,000 行单一重复组和 20,001 行超限样本。

程序使用实际服务对象、Spring 事务、JDBC 和独立 PostgreSQL。用户上下文由合成夹具提供，对象存储和通知使用替身，未经过网关、文件网络传输、真实身份签发或外部消息服务。数据库在临时内存文件系统上运行。上述时间仅供本地集成回归。

## Milvus

需要带项目运行依赖的本地 AI 镜像、`milvusdb/milvus:v2.4.15`、本地 ONNX 模型和完整的 pytest 依赖目录。`PYTEST_SITE` 指向安装了 pytest、pluggy、iniconfig 和 pygments 的 `site-packages` 目录。`MODEL_DIR` 指向模型本身的目录。

~~~bash
python3 -B scripts/e2e/isolated/milvus.py --models "$MODEL_DIR" --pytest-site "$PYTEST_SITE"
~~~

`--server-image`、`--client-image` 可指定本地镜像标签。测试容器只读挂载仓库中的 `app`、`tests`、模型及 pytest 所需包，使用内嵌 etcd 和本地存储。空集群没有招聘向量集合，脚本先用项目适配器各写一条合成职位和简历向量。执行全部 AI 测试后逐值复核这两条向量。只有全部测试和保护性检查同时通过才返回成功。无须接入任何现有向量服务。

## 结果边界

两套独立测试不签发全栈 `run.json`。网关、队列、真实会话、浏览器、外呼计量与回退联演仍按 [V2 实施与验收](../../../docs/guojin/V2实施与验收.md) 单独验收。
