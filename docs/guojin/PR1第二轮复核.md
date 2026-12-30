# 国金 V2 · PR #1 第二轮复核

本轮从 `5b7efed` 起修正本地复查发现的问题。下表和两套离线环境对应同一份代码 `7e110690075a4492e653a1d0bd3b402ae83cc5ef`，证据随后单独归档。原始评审意见的完整列表见[首轮记录](PR1复核.md)。涉及评分、日期、失败统计与验证数字时，以本页为准。

## 本轮结论

离线合成场景可送维护者复审。两轮严格全流程各通过 **331** 次断言，均为十阶段完整运行，失败断言、执行异常、失败小节、正式运行期间外部模型调用均为 0。保留在线语音、独立盲评、志愿者试评三项待验。Windows 兼容性仍需实机复跑。

| 原问题 | 现在的行为 | 复核依据 |
| --- | --- | --- |
| H1 自定义权重被替换成默认权重 | 数值、文本、带空格文本、混合编码走同一十进制解析。权重 40/15/15/15/15，只有第一维得 100。无论历史规则还是冻结快照、回传权重与否，16 种组合均得 40.0。自定义锚点与维度原始分均为 42.5，扣除 2.5 后为 40.0 | `CoachInternalServiceTest`、`CoachOfflineReportGenerator`、[复现实验输出](evidence/pr1-round2/checks.txt) |
| H1 旧场次反复失败 | 新规则展开兼容字段后校验建场，单维 100.01 和单次扣分 2.5 均拒绝。旧场次保留历史有效值，旧顶层 2.5 按 2、旧嵌套值按默认 10，新嵌套整数 7 按 7。重试不改用新发布版本 | `RuleConfigValidator`、`KbPublishValidatorTest`、`CoachServiceTest`、`GuojinPg` |
| H1 投递失败或回调丢失 | 同步与异步发送失败、回调明确失败、超时均可手动重试。新任务独立执行。同轮重复拦截，取输入仅作读取，首次及退避重试均检查当前任务，获取配额后发起请求前再查 PG。旧任务不再覆盖完成指标 | `CoachDeliveryTest`、`TalentAiTaskProcessorTest`、`TalentHubClientTest`。真实 PG 验证两个扫描任务同时执行、过期输入、失败与完成审计。并发测试模拟 A 等待期间新任务 B 生效，仅 B 调用模型，两次名额均归还 |
| H1 不完整对话仍可评分 | 取输入不初始化 Mongo 文档，检查归属、轮次、序号和问答内容。缺对话、只存一轮均拒绝，补回原有两轮后可重试 | `CoachInternalServiceTest`、`GuojinPg`。缺失场景使用 Mongo 仓储替身，PG 实测未生成分数，恢复后仅一次完成审计 |
| H2 同编码日期差异被忽略 | 两个日期逐项核对。单边缺失、值不一致或提交后被改动均拒绝，错误码 45020。两边同一字段均空允许复用。核验后保留原 ID，发展证据保留日期和批准批次 | `ProjectFields`、`InventoryApprovalFlowServiceTest`、[真实 PG 用例](../../scripts/e2e/isolated/GuojinPg.java) |
| M1 问预期却解锁结果 | “预计上线后提升多少”“预期转化率提升多少”“上线后预计提升多少”以及含 KPI 空格、询问预期效果的样例只算目标。既问目标又问实际改善时保留两个标签 | `CoachProbeRegressionTest`，开发样例 30/30，含 6 个对照零触发 |
| L5 中断漏计或虚报断言失败 | 不把超时算成断言失败。同小节两次通过、两次失败后中断可分别记录 2 次通过、2 次失败、1 个失败小节、1 次执行异常 | `test_gj_run.py` 覆盖异常、超时、跨节中断与正常汇总。私有进度只写位置和计数 |
| L6 项目重复组范围 | 同批底表部门唯一时按部门裁剪，存在歧义或缺底表时仅全公司可见。该组专项用模拟身份和真实仓储，未扩展为三组独立 UI 场景 | `GuojinPg` 的 PROJECT 归属检查及两轮独立的 51 行前端翻页 |

## 审查与验收范围

本地 GitHub 会话对 `71093c1..7e11069` 重点核查了缺失对话、配额等待、嵌套规则和问句。它独立复算 9 个规则断言与 17 条问句，未发现阻断送审的具体问题。独立审查未重跑服务。以下实测由 capability-test 执行，仍待项目维护者作出决定。


- [本地及数据库摘要](evidence/pr1-round2/checks.txt) 记录 Java 12 模块 2,093 项（人才服务 407 项），失败、错误、跳过为 0。编排脚本 42 项，AI 85 项，含本地 ONNX 与独立 Milvus。Node v24.15.0 下 HR、管理端和 H5 类型检查、构建通过，前两端仍有产物体积告警。AI 与前端本轮未改源文件，沿用本次整改期间对相同源码执行的结果。
- [环境 A](evidence/pr1-round2/gjtest-eb0802cd3d8663b6/run.json) `gjtest-eb0802cd3d8663b6` 和 [环境 B](evidence/pr1-round2/gjtest-8f6306bfd7d91714/run.json) `gjtest-8f6306bfd7d91714` 使用独立的目录、内部网络和数据。各阶段用时合计 34.3 秒和 35.4 秒，不含环境启动、补充实验和清理。
- 下表按已执行检查逐项计数。两轮均采用离线规则模式，严格执行 `--with-ui --require-full`。未复用首轮数据。整改期间另有三次启动在预检时发现代码变化被拦截，均未执行业务检查，未计入两轮结果。

| 阶段 | 标识 | A 断言 | B 断言 | A 毫秒 | B 毫秒 |
| --- | --- | ---: | ---: | ---: | ---: |
| 隔离预检 | preflight | 4 | 4 | 471 | 745 |
| 合成角色与企业 | bootstrap | 6 | 6 | 15068 | 15995 |
| 知识库与权限 | g1 | 75 | 75 | 3529 | 3747 |
| 导入、盘点和审批 | g3 | 66 | 66 | 3438 | 3451 |
| 本人意愿与缺失对照 | fixture | 2 | 2 | 384 | 383 |
| 对练与报告 | off1 | 9 | 9 | 1597 | 1606 |
| 盘点洞察 | off2 | 4 | 4 | 185 | 183 |
| 发展与共享 | off3 | 14 | 14 | 324 | 324 |
| 数据库对账 | flow | 35 | 35 | 874 | 865 |
| 浏览器 | ui | 116 | 116 | 8468 | 8097 |

### 单列的补充实验

1. 两轮各 4 岗位，核对[面试官原话与新事实](evidence/pr1-round2/gjtest-eb0802cd3d8663b6/practice.json)，复述、行动、结果新增事实为 0、1、1。前后核对员工、正式评价、项目、发展计划写入状态。
2. [三类主题九个分区](evidence/pr1-round2/gjtest-eb0802cd3d8663b6/queue.json) 在离线模式下无业务消息，独立控制消息往返成功。结束后向内部计量器发送一条探针，[计数从 0 到 1](evidence/pr1-round2/gjtest-8f6306bfd7d91714/meter-control.json)。在线业务故障测试使用本地替身，未发生真实付费调用，未验证生产消息投递。
3. [写入、暂停、恢复](evidence/pr1-round2/gjtest-8f6306bfd7d91714/rehearsal.json) 验证旧组读取、历史事件重放及恢复后追加。[页面](evidence/pr1-round2/gjtest-8f6306bfd7d91714/views.json) 覆盖 51 条关联记录按 50→1→50 往返翻页以及浏览器推进 9 天后的经理和员工状态。没有执行数据库降级。
4. [环境 B 网关负载](evidence/pr1-round2/gjtest-8f6306bfd7d91714/load.json) 含 2,000 名员工、200 条编制、500 条后备推荐。预热 3 批后串行测量 20 批，全部成功，从上传到 RAW 统计可读为 403–616 毫秒。第 19 个有序样本为 **520 毫秒**，门槛 8,000 毫秒。独立 PG 专项使用文件与身份替身，P95 为 279 毫秒，另跑 20,000 条重复项及 200 页读取。两套环境在同一主机错峰启动，测试可能共享算力，以上不作为生产容量承诺。

### 只读复核

在仓库根目录运行以下命令。文件清单覆盖两套主流程、补充实验和摘要。摘要校验用于发现内容变化，无法独立证明运行环境或外部服务状态。补充实验使用本机测试工具，不属于仓库十阶段脚本。

~~~bash
(cd docs/guojin/evidence/pr1-round2 && sha256sum -c SHA256SUMS)
python3 -B - <<'PY'
import sys
from pathlib import Path
sys.path.insert(0, 'scripts/e2e')
from gj_manifest import check_manifest, read
from gj_metrics import inventory
root = Path('docs/guojin/evidence/pr1-round2')
runs = sorted(root.glob('gjtest-*/run.json'))
assert len(runs) == 2
for path in runs:
    data = read(path)
    check_manifest(data, path.parent)
    assert data['sourceCommit'] == '7e110690075a4492e653a1d0bd3b402ae83cc5ef' and data['environment'] == path.parent.name
    print(data['environment'], sum(t['passed'] for t in data['stages']))
load, = root.glob('gjtest-*/load.json')
perf = read(load)
assert inventory(perf) == perf['result'] and perf['result']['passed']
print(perf['result'])
PY
~~~

## 上线前的约束

[升级与兼容说明](V2实施与验收.md#对练任务升级与项目日期兼容) 和 [内部契约](../TALENT_CONTRACTS.md) 约定先升级 Hub 再升级 Talent，回退时先回退 Talent。混合版本不兼容，切换前先暂停新报告并等在途任务结束。过期检查不能撤销已经发出的请求。默认超龄阈值为 15 分钟，扫描间隔为 60 秒，每批 100 条，积压时恢复可能更晚。无自动付费重试。历史日期不齐须核对原始材料，禁止静默补录。

离线核验通过后的下一步是项目维护者复审。仅在另行授权后安排 H01 在线语音、H02 封存题与盲评、H03 自愿试点。暂不据此宣称识人或培训效果提升。
