# LedgerPilot 模拟环境

LedgerPilot 仅处理合成样本。平台不连接真实银行系统，没有人工执行核对、补账、重跑或调用上游重跑的入口。

## 访问

服务启动后，可在部署主机访问 [LedgerPilot](http://127.0.0.1:18745/)。如需从 Windows 远程访问，在 PowerShell 中运行以下命令，输入已配置的 SSH 主机别名或“用户名@主机名”。保持会话打开，在本机浏览器访问同一地址。

```powershell
$destination = Read-Host "SSH 主机别名或用户名@主机名"
ssh -o ExitOnForwardFailure=yes -N -L 127.0.0.1:18745:127.0.0.1:18745 $destination
```

模拟密码由项目生成并保存在服务器 `.secrets/users`。只能在受信任的服务器终端查看，禁止提交到代码库或截图分享。所有服务只绑定服务器回环地址。数据库由项目专用 Docker Compose 管理，其余进程由项目脚本管理。

提交前请检查 `git status --short` 和 `git diff --cached`，确认未包含环境配置、私钥、数据库备份、业务文件或本机连接信息。请勿强制添加被忽略的敏感文件。

| 账号 | 用途 |
| --- | --- |
| U-HQ-INV | 双行授权查询、导出和调查，可以核实已接入的脱敏业务日志 |
| U-HQ-SUM | 预定义汇总和报告，没有明细、穿透、企业知识或调查权限 |
| U-SZ、U-GZ | 本行授权范围内的查询、追溯、文件分析、调查和经验 |
| U-SIM、U-EXAM | 生成演练来源、只读查看演练域 |
| U-DATA、U-REVIEW | 登记模拟业务对象、复核发布 |
| U-KB、U-KB-REVIEW | 录入与审核知识、审核脱敏经验 |
| U-OPS、U-SOURCE | 前者可暂停或恢复后续采集，后者只读监测信号 |
| U-AUTH、U-AUDIT | 申请模拟账号停启、独立复核及查看审计 |

## 验证业务流程

1. 使用 U-SIM 生成 B0，等待采集。U-HQ-INV 查看对应快照。正常样例有 3 笔本金、1 笔手续费、10 条分录、6 条凭证行。转出本金 1,200.00 元，净手续费 2.00 元。
2. 用 U-SIM 生成 F1_LATE，观察整批等待，然后补交缺件。平台自动发布第一版，显示 A 重复接收、B 遗漏。账务净差为零，涉及本金 200.00 元。业务用户只对本人的权限范围可见。
3. 在该快照先问“有什么异常”，再问“调查 A 为什么重复”。第一句只查摘要，第二句目标唯一时发起一次有授权的调查。查看历史任务可回放取证步骤。切换 F1_RETRY 样本调查 B 时，因缺少直接证据，根因应为无法判断。
4. U-SIM 选择“先交更正接口”，确认仍保留原完整结果，补交总账 v2 后，系统自动复对。查看新版两条差异的消除依据，并确认历史调查仍指向旧版。
5. 用 SWAP 验证数据库和文件通道互换。VERIFY_OK、VERIFY_BLOCK、VERIFY_HINT 分别覆盖双渠道一致、必需核查不一致及可选核查不一致。
6. 其他演练样本及预期断言见 `simulator/scenarios.py` 和 `tests/`。演练域按 UUID 隔离。每次生成新样本会增加历史数据，不会清空或改写以前的快照。

## 目录和故障定位

| 位置 | 用途 |
| --- | --- |
| `server/src/main/java/com/ledgerpilot` | Java 21、Spring Boot 业务层。按接入、核对、权限、查询、调查、文件、知识、记忆、报告、计划等领域分包。共用逻辑在 common，核算实体在 reconciliation/model |
| `server/src/main/resources/db/migration` | 平台 Flyway 迁移，已执行脚本不可原地改写 |
| `web/src/modules`、`web/src/common` | Vue、Pinia、ECharts 各业务模块和共享组件 |
| `agent/common`、`agent/investigation` | 模型出站白名单、数据模型、只读工具与 LangGraph 检查点 |
| `simulator`、`tools/source-feed.sql` | 隔离上游和只增交付变更清单 |
| `.runtime` | 运行日志、收件目录、模拟库、平台库、对象存储、PID 及本次运行的 JAR 副本 |
| `.tools`、`.venv`、`.cache` | 项目内依赖、编译工具、包缓存。Java 使用 Maven 仓库 .cache/m2，Python 精确版本见 agent/requirements.lock，前端见 web/package-lock.json |
| `.secrets`、`.env` | 模拟账号、非模型凭据和用户自行提供的模型密钥。均排除在版本控制外 |

| 服务 | 监听端口 | 健康检查 |
| --- | --- | --- |
| Nginx | 18745 | 登录页，禁止从此入口访问内部工具 |
| Java API | 18740 | server.log，认证、只读工具和业务接口 |
| Java Worker | 无 | worker.log，采集、自动核对、任务、调查及到期清理 |
| Python Agent | 18741 | agent.log，界面“智能助手”显示模型是否已配置 |
| PostgreSQL 平台与模拟来源 | 18742、18743 | Compose 健康状态 |
| 模拟交付服务 | 18744 | simulator.log |
| S3Proxy | 18746 | objects.log，匿名读取应拒绝 |

### 模型

服务器项目根目录 `.env` 读取 `DEEPSEEK_API_KEY`，每次模型请求重新读取，不将该文件作为 Shell 脚本执行。建议权限 600。模型服务为 `https://api.deepseek.com`，模型为 `deepseek-flash`。意图识别使用当前模拟提问和相关轮次。知识回答使用已授权召回的模拟原文。账务指标由平台计算并标注来源。密钥仅用于模型接口认证。模型不可用时仍可查看检索到的原文片段。

### 企业知识检索与回答

知识正文、版本、附件元数据和片段索引保存在 PostgreSQL。原附件保存在项目对象存储，提交草稿后与文档版本关联。已发布版本自动排队建索引，成功后才进入关键词与语义混合检索。已撤回版本的引用失效。聊天记录保存检索用时、生成模型、答案要点和引用片段编号。

首次部署在项目虚拟环境安装 agent/requirements.lock，并执行 bash tools/knowledge-model.sh。脚本会把经摘要校验的 BGE-M3 INT8 模型存入项目缓存，向量计算在服务器 CPU 本地完成。默认分块 500 字、重叠 80 字、检索 6 个片段，可通过 LP_RAG_CHUNK_CHARS、LP_RAG_OVERLAP_CHARS 和 LP_RAG_TOP_K 配置。调整分块参数后需要重建对应版本的索引。

### 父子索引检索

已发布知识同时构建平铺索引和父子索引。按标题、完整条款及表格记录组织父块，BGE-M3 的相邻相似度用于调整同一章节内的分块。pgvector 检索子块，回溯父块后使用本地 BGE-Reranker-v2-M3 重排候选。超时或服务不可用时沿用 RRF。DeepSeek 收到父块上下文和可授权引用的原始条款，旧会话继续使用各自的索引版本。

首次部署执行 bash tools/knowledge-reranker.sh 安装经摘要校验的 CPU 模型。用 source tools/env.sh && python -m tests.parent_child_eval 运行模拟用例对照，结果写入 .runtime/knowledge-parent-eval.json。仅在已确认上线时追加 --cutover，脚本验证必要条款覆盖、实际重排和历史引用后切换。数据库 app.knowledge_retrieval_config 的 mode 为 FLAT 时使用旧索引。

### 原样导入工作簿

「文件分析」接收多工作表 XLSX，分别识别说明、字典、规则参考页和明细，保留原件、表头、结构化行和源行号。员工可以切换工作表，按字段计数、求和或导出 CSV。个人文件沿用 24 小时有效期。

「企业知识」从工作簿中提取说明、字段字典和规则参考页，走原有审核和 RAG 索引流程。未知结构或部分行不符合表头时，数据管理员可在「表格识别复核」确认版式。同机构、同工作表名及同表头结构可复用确认后的映射。

### 启动、验证和停止

请在已配置好依赖的部署主机上，从项目根目录执行以下操作。`build` 构建新版本，运行中的 Java 服务继续使用原运行副本。`restart` 会短暂中断项目服务。运行测试会创建模拟演练记录。

```bash
# 当前目录应包含 tools/manage.sh 和 compose.yaml
bash tools/manage.sh status
bash tools/manage.sh build
bash tools/manage.sh restart
bash tools/manage.sh check
```

用 `bash tools/manage.sh stop` 停止项目服务并保留数据，用 `bash tools/manage.sh start` 再次启动。单服务可用 `bash tools/service.sh worker restart`。重启后如遇异常，先检查对应日志和数据库健康，再检查收件清单。恢复测试单独运行 `source tools/env.sh && python -m tests.recovery`，会短暂停采并关闭、恢复 Java API 和 Worker。此测试限隔离演练环境。

### 验收范围

自动化测试结果按实际命令输出判定。数目不能等同于 V1.1 第 7 章全部测试签收。模拟业务时钟以封批样本表示截止时点，业务日计划暂按周一至周五。知识搜索结合本地 BGE-M3 语义向量和关键词。来源以模拟库封批对象及文件为主，通用扩展覆盖按字段契约登记并汇总的样例。个人文件保留类型、大小、解压、宏及公式等校验，按用户确认移除病毒扫描。文件解析在 Java 服务内运行，仅可使用可信模拟文件。

尚未完成完整的可配置核算规则发布、动态多岗位和调岗管理、全部报告模板、完整 Agent 对照评测与性能及容灾验收。当前版本不得直接用于生产。
