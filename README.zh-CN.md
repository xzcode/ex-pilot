# EX Pilot

> 原名 Execvori EX；仓库已原地改名为 xzcode/ex-pilot；应用标识、CLI 与数据路径保持兼容。

<img src="assets/ex-brand/icon.png" width="80" height="80" alt="EX Pilot logo" />

**统一 AI 智能体控制与执行平台**

从智能到执行。

[English](README.md) · [开发指南](docs/development.md) · [架构](docs/architecture.md) · [开发路线](docs/roadmap.md)

EX Pilot 是本地优先的 AI Agent 管理与执行平台，长期采用第三方运行时适配与自研 Harness 并行发展的路线。

可选的 **EX Agent** 运行时通过带认证的 JSON API v1 接入独立 Rust 引擎。宿主配置启用后，
可在对话工作区选择 EX Agent，并沿用精确工具审批、持久事件游标以及服务结果未知时保留占用的恢复规则。
配置方式和当前范围见 [EX Agent 接入指南](docs/ex-agent-integration.md)。

[名称迁移说明](docs/branding.md)记录当前 EX Pilot 显示文案、仓库链接和统一的桌面下载文件名。
[更名验收记录](docs/verification/branding.md)单独跟踪后续源码的结果，不沿用下方原始 M12 的验收结论。
现有安装标识与数据路径保持兼容；安装器内部名称仍可能显示 Execvori EX。

## Web、Android 与 iOS 任务客户端

Web 工作台增加 Command/Ctrl+K 快捷查找，以及任务搜索和状态筛选。远程客户端提供任务、对话、
结果与活动视图，并采用独立的手机导航布局。本地创建 OPERATOR 邀请时，可显式开启
`allowTaskCreation`，允许设备在已授权项目的现有会话中发起任务，以及审阅上下文后继续追问。
已有 VIEWER／OPERATOR 设备保留原权限，新增能力需要重新明确授予。

独立 Android Kotlin 与 iOS SwiftUI 工程提供原生连接管理、HTTPS 信任与导航边界、应用生命周期
处理，并复用同一套任务界面。详见 [Web／移动体验说明](docs/dual-client-experience.md)、
[原生移动端构建指南](docs/mobile-client.md)和[实际验收记录](docs/verification/dual-client-experience.md)。

已验收实现源码为
[`e0e4208d`](https://github.com/xzcode/ex-pilot/commit/e0e4208d5b2e3d517c9a94a834d58296cc319995)，
该源码对应的核心、桌面和移动端共十项必需 CI 作业全部通过。Linux 通过 488 项 Java 测试和
全部 46 项浏览器用例，11 张 Web 截图已检查；Android、iOS 各通过七项策略测试，以及实际
模拟器安装、启动与界面检查。

开发版下载：[包含 Web 客户端的 Java 21 服务端](https://github.com/xzcode/ex-pilot/actions/runs/50481161629/artifacts/17306878815)、
[Android 预览 APK](https://github.com/xzcode/ex-pilot/actions/runs/50481161671/artifacts/17307501228)、
[iOS 开发包](https://github.com/xzcode/ex-pilot/actions/runs/50481161671/artifacts/17307422314)、
[四平台桌面包](https://github.com/xzcode/ex-pilot/actions/runs/50481161617)。
移动端版本为 **0.1.0-preview.1**。Android 使用调试签名；iOS 包含模拟器应用与未签名真机归档，
真机安装需要完成签名。这些是有保留期限的 CI 产物，尚未作为稳定版或应用商店版本发布；
真机任务验收与公网 HTTPS 部署分别记录。

## 界面与交互更新

本次统一工作台的字号、卡片、控件和选中状态，协调纯黑、灰色、亮白、柔白四种主题。
对话与文件审阅增加直接入口；输入区将 Agent 选择、输入辅助工具和发送分组，文本框随草稿
自动增高。待审批提示可以定位到确切请求，查看提示本身不会批准操作。

Agent 设置支持本地筛选、键盘切换分类和直接聚焦编辑字段；弹窗限制焦点在当前窗口内，
关闭时恢复触发位置，并保留用户已经转移到其他控件的新焦点。聊天支持消息、代码、工具输出
复制及主动切换代码换行。远程监督页增加配对码显隐与手机端任务列表／详情跳转；
启动、文件、工作流、工程、记忆、Worker、
远程访问和团队页面同步采用统一样式。

EX Agent 的实际模型连接仍由宿主配置，选择器显示服务绑定，不把它表示为可在浏览器更改的
模型设置。完整范围和实际验收见[界面操作说明](docs/interface-refresh.md)及
[验证记录](docs/verification/interface-refresh.md)。

## 当前 M17：工作区界面首批实现

M17 首批工作区实现已通过 [PR #22](https://github.com/xzcode/ex-pilot/pull/22) 合入，
**本批范围内无需外部账号的验收已通过**。
本轮将现有本机控制台整理为项目／会话导航、对话工作区和可隐藏的执行
详情栏。会话标签在当前页面内保留输入草稿与阅读位置，两侧面板可调整宽度。工作流、工程
交付、上下文与记忆分别提供入口；设置集中管理外观、供应商／模型、Worker、远程访问和团队。
聊天界面补充更清晰的执行状态、工具输出、消息／代码复制和代码换行，并保留中英文及四种主题。

模型设置位于右上角 **设置 → Agent 工作台 → 供应商／模型／Agent 模板**。保存配置后，创建
会话时选择；已有会话保留原来的模型绑定。详细操作见[工作区指南](docs/m17-workspace.md)。

macOS 图标导出移除既有品牌图形外侧的额外内缩；原生窗口隐藏标题文字，保留系统标题栏拖动
区域和窗口按钮。实际 Dock 外观、标题栏操作与 Gatekeeper 表现仍需在用户的 Mac 上验收。

下方首批验收保留其历史范围，**不代表 M17.1–M17.10 全部完成**。后续工作区增量已提供
受限文件浏览、带版本核对的文本编辑、Git 版本比较、会话附件，以及明确审阅后的文档／图片
输入。可交互 PTY 终端仍待实现；“输出文件”是任务记录的产物，“执行日志”展示执行事件。
详见[工作区指南](docs/m17-workspace.md)、[附件指南](docs/m17-attachment-storage.md)和
[路线图](docs/roadmap.md)。

首批已验收软件包源码及包内构建修订为
[`e3042df5be723540256df40cb693120043c8341d`](https://github.com/xzcode/ex-pilot/commit/e3042df5be723540256df40cb693120043c8341d)，
其独立[核心／浏览器检查](https://github.com/xzcode/ex-pilot/actions/runs/47276601671)和
[原生包检查](https://github.com/xzcode/ex-pilot/actions/runs/47276601882)均为 push/master 工作流，
首次尝试即完成 Linux x64、Windows x64、macOS ARM64、macOS Intel 四平台全新执行并通过。
Linux 全部 28 项浏览器用例通过，其中 25 项为实际页面流程、3 项为客户端状态检查；
七张最终源码的 CI 截图已逐张检查。前一候选
`0321ad3…` 因浏览器导航断言读取隐藏的旧任务详情而未获验收；修正与原始失败保留在
[M17 验证记录](docs/verification/m17.md)。已核对的
[v0.17.0-preview.1 草稿](https://github.com/xzcode/ex-pilot/releases/tag/untagged-1e3961d4e5dd5edc462c)
由[准备工作流 47280175278](https://github.com/xzcode/ex-pilot/actions/runs/47280175278)首次尝试成功创建。
九个附件均已上传，四个平台软件包的 SHA-256 与已验收原生工件一致。当前仍为
`draft: true`、`prerelease: true`、`published_at: null`，公开发布尚待完成。
当前开发应用／软件包版本为 **0.17.0-SNAPSHOT／0.17.0**，里程碑为 **M17**，数据库保留
**schema 15**，原生协议仍为 **0.7.0／检查点 v3**。独立准备的 M16 preview.3 保留其原始
0.16 源码与附件；[0.17 预览说明](docs/releases/0.17.0-preview.md)记录本次首批范围与待验收项。

## 已验收 M16：多 Agent 协作增强

M16 补齐从目标到协作结果的完整本地流程：模型生成任务图，系统在用户选定的可用 Agent
中分配独立工作区，用户审阅后启动，并由持久化调度器执行依赖与并发约束。尚未启动的节点
可以改派；已经确认停止的失败任务可以交给新的工作区接管，同时保留每次执行及其归属。

分支集成会审阅真实的源文件变化，包括未提交文件，并使用独立 Git 索引保护各 Agent 的
文件和暂存区。真实冲突会阻止应用；源文件或目标发生变化后，旧审阅失效。中断的集成保留
持久化意图和目标占用，只有明确检查并结束不确定状态后才能开始新工作。中英文协作界面
支持执行历史、原请求恢复和移动布局。M16 已验收版本为 **0.16.0-SNAPSHOT／0.16.0**，数据库为
**schema 12**。

**M16.1–M16.10 实现与本阶段无需外部账号的验收范围已完成**，已通过
[PR #17](https://github.com/xzcode/ex-pilot/pull/17) 合入主分支。已验收软件包源码及包内构建修订
[`52162094f9443106ed13f7345201e4afbdb4a62a`](https://github.com/xzcode/ex-pilot/commit/52162094f9443106ed13f7345201e4afbdb4a62a)
通过独立主分支[核心构建](https://github.com/xzcode/ex-pilot/actions/runs/47031510486)与
[原生包](https://github.com/xzcode/ex-pilot/actions/runs/47031510600)验收；两个工作流都在首次尝试中
完成三平台全新执行：

| 已验收软件包平台 | Java 通过 | Java 显式跳过 | 打包检查通过组数 |
| --- | ---: | ---: | ---: |
| Linux | 438 | 0 | 119 |
| Windows | 381 | 57 | 85 |
| macOS | 383 | 55 | 85 |

全部 25 项 Linux 浏览器套件用例通过，其中 22 项为实际页面流程、3 项为客户端状态检查。
两条新增协作流程覆盖原生工具审批、真实本地 Git 整合、失败接管、原请求恢复与过期审阅拒绝。
六张最终主分支截图已逐张检查，涵盖四种主题、中文移动布局与保留的执行历史。
每个平台都执行全部九组 M16 打包检查及实际原生包生命周期；实现 PR 另通过 39 项预览工具契约。
在已测试的 Windows／macOS 主机上，安全目录原生模型／文件执行仍不受支持；其可移植协作
与软件包生命周期检查保持独立记录。

项目仍在开发阶段，M16 不增加旧开发版本兼容工作；当前版本的持久化、执行归属与不确定
操作处理继续保留。Runner 自动化不代表真实供应商质量或用户机器实测。
[协作指南](docs/agent-collaboration.md)说明操作流程，
[M16 验证记录](docs/verification/m16.md)记录准确的已验收源码、实际执行的检查、已核验工件与
保留限制。仅修改验收文档的收尾保留已验收软件包源码与随包指南字节。发布通道仍为
**DEVELOPMENT**，软件包未签名、macOS 未公证，升级仍为手动替换。M16 实现收尾本身未发布
Release；后续预览版准备独立跟踪，历史 M13 草稿、请求和附件保留原有身份。

## 已验收 M15：Harness 增强

M15 在工作台中增加持久化项目记忆、显式审阅的上下文选择、每轮执行的冻结记忆快照、可见的
原生请求预算与上下文压缩、持久化任务计划，以及对已确认错误的有限自动纠错。记忆由用户逐轮
选择，不赋予工具权限；修改或删除当前记忆不会改写历史任务。提交响应丢失后使用原幂等键和
原上下文找回已创建的任务。

任务计划明确区分模型自报进度与独立验收。纠错遵守已有工作区授权、工具审批和执行预算，
重复相同失败会停止，结果不确定的操作不会自动重放。中英文桌面和移动界面展示本轮选中记忆、
计划、最近请求前的预算快照，以及纠错状态。

M15 当时已验收的 Java 版本为 **0.15.0-SNAPSHOT**，Web／桌面版本为 **0.15.0**，数据库为 **schema 11**。
原生协议 **0.7.0** 使用 **v3 检查点**；旧 v1/v2 检查点保留历史，但不由新运行时继续执行。
升级前应妥善完成或停止旧的待处理工作。

**M15.1–M15.10 实现与本阶段无需外部账号的验收范围已完成**，已通过
[PR #16](https://github.com/xzcode/ex-pilot/pull/16) 合入主分支。已验收软件包源码及包内构建修订
[`ef54843bec34a60892521ee02c01d2bf15ad7e0d`](https://github.com/xzcode/ex-pilot/commit/ef54843bec34a60892521ee02c01d2bf15ad7e0d)
通过独立主分支[核心构建](https://github.com/xzcode/ex-pilot/actions/runs/47011154195)与
[原生包](https://github.com/xzcode/ex-pilot/actions/runs/47011154213)验收；两个工作流都在首次尝试中
完成三平台全新执行：

| 已验收软件包平台 | Java 通过 | Java 显式跳过 | 打包检查通过组数 |
| --- | ---: | ---: | ---: |
| Linux | 419 | 0 | 110 |
| Windows | 362 | 57 | 76 |
| macOS | 364 | 55 | 76 |

最终源码还通过全部 23 项 Linux 浏览器用例，其中 20 项为实际页面流程、3 项为客户端状态
检查；三平台原生包生命周期均通过。三张最终源码的 Harness 截图已逐张检查。实现 PR 另通过
39 项预览工具契约。M15 在支持的 Linux 原生环境中执行九组打包检查，Windows／macOS 执行
四组可移植检查；后两者的安全目录原生模型／文件执行仍明确记录为
`NOT_RUN_UNSUPPORTED_SECURE_DIRECTORY`。

[M15 验证记录](docs/verification/m15.md)区分 PR 的 Linux 重跑与主分支全新执行，记录准确源码、
平台覆盖、工件核验和截图检查；[Harness 指南](docs/harness-enhancement.md)说明使用与升级边界。
仅修改验收文档的收尾保留已验收软件包源码与随包指南字节。

发布通道仍为 **DEVELOPMENT**，软件包未签名，macOS 未公证，升级仍为手动替换。
真实供应商账号验收继续独立延期；本阶段不创建 M15 Release，历史 M13 草稿、请求与附件
继续保留原有身份。

## 已验收 M14：Agent 工作台

M14 新增供应商、模型配置和可复用 Agent 模板的图形界面。配置原生 API 凭据或本机已安装的
Codex、Claude Code、OpenCode 后，设置会在重启后保留。API Key 在界面中只写不回显，
配置使用应用生成的本地密钥加密，并保存在仅当前用户可访问的文件中。

成功完成的独立本地任务可以通过已审阅的对话记录继续，并明确选择下一轮模型。每次继续都创建
关联的新一轮执行，记录来源任务与上下文摘要；这不会恢复供应商内部的私有会话线程。已有会话
保留原来的模型、权限和计价配置；中断的原生执行仍使用独立的检查点恢复流程，并保留已消耗预算。
原生模板支持逐项审批、自动批准经过类型校验的本地读取，以及拒绝其他操作的只读模式，所有自动
决定均保留审批记录。CLI 模板仅支持 ASK 人工审批。聊天界面显示实际流式 Markdown、代码与工具
事件，并展示已报告的 Token、调用次数、耗时及按保存价格计算的费用估算。

已验收的 M14 Java 工件为 **0.14.0-SNAPSHOT**，Web／桌面为 **0.14.0**，数据库为 **schema 10**。
**M14.1–M14.10 实现与本阶段无需外部账号的验收范围已完成**，通过
[PR #15](https://github.com/xzcode/ex-pilot/pull/15) 合入主分支。已验收软件包源码
[`d82fb304ee3759c1a2f083ff041abaae816445bd`](https://github.com/xzcode/ex-pilot/commit/d82fb304ee3759c1a2f083ff041abaae816445bd) 通过独立主分支
[核心构建](https://github.com/xzcode/ex-pilot/actions/runs/46962306937)与
[原生构建](https://github.com/xzcode/ex-pilot/actions/runs/46962307020)：

| 平台 | Java 通过 | Java 显式跳过 | 打包检查通过组数 |
| --- | ---: | ---: | ---: |
| Linux | 393 | 0 | 101 |
| Windows | 345 | 48 | 72 |
| macOS | 347 | 46 | 72 |

最终源码的验收还通过全部 21 项 Linux 浏览器用例，其中 18 项为实际页面流程、3 项为客户端
状态检查；三平台原生包验收均通过。实现版本的 PR 另外通过 39 项未改变的预览工具测试。
在已测试的 Windows、macOS 主机上，
原生安全目录执行能力尚不支持：配置及重启检查通过，未执行的原生工具场景仍明确记录。
[M14 验证记录](docs/verification/m14.md)保存准确的 PR／主分支源码、平台覆盖、修复与证据；
[工作台指南](docs/agent-workbench.md)说明设置、继续对话、历史凭据与备份。

发布通道仍为 **DEVELOPMENT**，软件包尚未签名，macOS 尚未公证，升级仍为手动替换。
真实供应商账号验收继续单独延期；用量估算不等于供应商账单。本里程碑没有公开发布 M14 Release。
下方已验收的 M13 草稿继续绑定原有 0.12 源码与附件。

## 已验收 M13：可验证预览分发

M3–M12 与 EX Pilot 更名修复已通过 [PR #12](https://github.com/xzcode/ex-pilot/pull/12)
合入 `master`，保留原始提交历史；PR #2–#11 均已合并。[整合记录](docs/verification/integration.md)
分别记录原有里程碑／更名验收、源码树一致性，以及本次主分支验证。

M13 已提供离线构建产物校验与组装工具，以及需要明确启动、只生成预发布草稿的工作流。
下载文件绑定实际源码版本、已成功完成的构建工作流和文件校验值。
上述 M13 的 Java 工件仍为 **0.12.0-SNAPSHOT**，Web／桌面仍为 **0.12.0**，发布通道仍为 **DEVELOPMENT**。
软件包尚未签名，macOS 软件包尚未公证。**M13 本轮开发预览分发与草稿核验范围已完成。**
[预览分发指南](docs/preview-distribution.md)和[英中草稿说明](docs/releases/0.12.0-preview.md)
说明已交付草稿的范围；公开分发所需的依赖归属审查尚未完成。

已核验的 [v0.12.0-preview.1 GitHub 草稿](https://github.com/xzcode/ex-pilot/releases/tag/untagged-2d96b37c7aa76b9edb33)
包含全部八个已上传附件，其中包括三平台软件包及其验证元数据。GitHub 返回的附件大小与 SHA-256
均匹配已校验的上传文件。实际状态为 `draft: true`、`prerelease: true`、`published_at: null`；
尚未公开发布 Release。

本轮还修复七项审查发现：删除工作树时遗漏路径别名的占用、原生工具／模型结果不明时过早释放占用、
外部进程清理期间的取消时序、仅暂存于 Git 索引的路径冲突证据、恢复提交时认证失效导致请求键丢失、
原生工具可选字段的 schema 兼容，以及较大的已配置工具目录。回归覆盖与本次源码验收见
[M13 验证记录](docs/verification/m13.md)。
实现与修复已通过三平台 PR 验收，并经 [PR #13](https://github.com/xzcode/ex-pilot/pull/13) 合并。
软件包源码
[`6822015c83722303be7708eac919fb492047745d`](https://github.com/xzcode/ex-pilot/commit/6822015c83722303be7708eac919fb492047745d)
还通过独立主分支[核心构建](https://github.com/xzcode/ex-pilot/actions/runs/46906353718)与
[原生构建](https://github.com/xzcode/ex-pilot/actions/runs/46906353714)的全部三平台验收。
[草稿准备工作流](https://github.com/xzcode/ex-pilot/actions/runs/46916597811)在 attempt 1 成功，
发布执行版本为经 [PR #14](https://github.com/xzcode/ex-pilot/pull/14) 合并的
[`b5889846fe99a7ef25a763e938271950c488cc3c`](https://github.com/xzcode/ex-pilot/commit/b5889846fe99a7ef25a763e938271950c488cc3c)。
该发布执行版本及后续仅修改文档的版本用于记录交付，不会改变所选软件包的源码版本。
公开分发、签名、公证、自动更新，以及已延期的真实供应商验收仍为独立项目。

## 已验收 M12 基线：团队治理与商业服务基础

M12 新增团队对项目和已有 Worker 的明确归属、成员范围内的设备配对、带版本检查的策略、
真实任务准入与调度限制，以及不产生费用的用量报告。本机管理员仍管理整个部署；资源经过明确纳管后
才受团队策略约束，团队不会扩大 M9 人类访问权限，也不会替代 M8 Worker 或工程操作的授权。

Java 工件版本为 **0.12.0-SNAPSHOT**，Web／桌面版本为 **0.12.0**。数据库新增 schema 9，
升级继续使用 M11 的迁移前验证快照。**M12 实现与本阶段无需外部账号的全部验收项已完成。**
已验收源码 [5e45bd57](https://github.com/xzcode/ex-pilot/commit/5e45bd57451522d1a28ec7db22d9168f50e172fd)
通过[核心 CI](https://github.com/xzcode/ex-pilot/actions/runs/46826134793)和
[原生包 CI](https://github.com/xzcode/ex-pilot/actions/runs/46826134795)，两项工作流均在 attempt 1 成功：

| 平台 | Java 通过 | Java 显式跳过 | 打包检查通过组数 |
| --- | ---: | ---: | ---: |
| Linux | 355 | 0 | 92 |
| Windows | 314 | 41 | 68 |
| macOS | 315 | 40 | 68 |

三平台均实际执行原有 10 组 M9 HTTPS 检查和 9 组 M12 团队治理检查。Linux 通过全部 18 项浏览器用例，
其中 15 项为实际页面流程、3 项为客户端状态检查；英文桌面、中文手机及四主题成功截图均已查看。
Linux Debian 包解包后的程序、Windows NSIS 安装后的程序和 macOS ARM64 应用均通过实际生命周期验收，
Linux 另外通过 4 项真实原生 WebView 检查。桌面包中的 M12 执行 4 组子集，
人类 HTTPS 入口与独立 Worker 场景由核心 CI 单独验证。

[PR #11](https://github.com/xzcode/ex-pilot/pull/11)最初在 `milestone/m12-team-governance` 开发，
叠加于 M11 已验收的文档版本，现已通过 PR #12 合入 `master`。
原来的文档收尾未改变已测试实现或随包指南；合并详情见[整合记录](docs/verification/integration.md)。
[团队服务指南](docs/team-services.md)说明归属、配对、策略、用量与商业边界；
[M12 验收记录](docs/verification/m12.md)保存准确源码与实际构建身份、平台覆盖、此前修正及产物摘要。
软件包仍是未签名的开发候选版本。托管资源采购、外部身份、定价结算、真实供应商验收和公网部署
保留为独立接入项；本阶段不创建云资源、订阅、发票或扣款。

## 已验收 M11 基线：质量与产品化

M11 新增完整安装包校验、统一产品与构建标识、自带的离线数据检查／备份／隔离恢复工具，以及迁移前快照。
恢复副本保持隔离，不会因还原旧文件而重启旧任务或恢复已撤销的设备权限。各面板和标签页共享语言与主题偏好，
完整支持英文／中文和四种主题；本机“关于”界面提供明确限制字段的诊断摘要。三种适配器使用统一任务评测入口，
协议契约通过与独立验证后的任务成功分别记录。

M11 基线使用 **0.11.0-SNAPSHOT／0.11.0**。**M11 实现与本阶段无需外部账号的全部验收项已完成。**
已验收源码 [8ff15d30](https://github.com/xzcode/ex-pilot/commit/8ff15d30fd1f16384d87c3c3ecc53973d245aa3a)
通过[核心 CI](https://github.com/xzcode/ex-pilot/actions/runs/46805409032)和
[原生包 CI](https://github.com/xzcode/ex-pilot/actions/runs/46805408890)：

| 平台 | Java 通过 | Java 显式跳过 | 打包检查通过组数 |
| --- | ---: | ---: | ---: |
| Linux | 342 | 0 | 83 |
| Windows | 301 | 41 | 59 |
| macOS | 302 | 40 | 59 |

Linux 还通过全部 16 项浏览器用例和 4 项原生 WebView 检查。三平台的实际包生命周期均通过，
涵盖 Linux Debian 包解包后的程序、Windows NSIS 安装后的程序以及 macOS ARM64 应用。
M11 夹具评测在 Linux 和 macOS 各通过 18 项契约；Windows 实际执行并通过 6 项契约，
另有 12 项明确记录为 `NOT_RUN_UNSUPPORTED`，并通过针对不受支持适配器的 2 项实际创建会话拒绝检查。
独立任务验证器的结果与协议契约结果分别记录。

[PR #10](https://github.com/xzcode/ex-pilot/pull/10)最初在
`milestone/m11-quality-productization` 分支开发，基线为 `milestone/m10-engineering-automation`，
现已通过 PR #12 合入 `master`。原来的文档收尾未改变已验收实现；历史 CI 证据仍绑定上述实现提交。
完整范围、任务与产物标识见[产品质量与数据保护指南](docs/product-quality.md)和
[M11 验收记录](docs/verification/m11.md)。真实供应商及账号验收继续延期并单独跟踪；
软件包仍是未签名的开发候选版本，升级采用手动更换完整包。M12 当前进展见上文。

M10 新增默认关闭的宿主固定命令目录：按顺序执行 **构建 → 测试 → 审查**，逐步审批，
持久化不可变计划与证据，再由用户明确审阅结果、接纳具体里程碑。Git 精确 index 提交、
指定 SHA 推送、CI 请求和部署请求分别创建独立操作，并引用已经审阅的源码与证据。
结果不明时保留操作意图和工作区占用，不自动重发；M9 远程角色不会获得工程操作权限。

**M10 实现与本阶段无需账号的验收项已全部完成。** 已验收源码
[39a6876f](https://github.com/xzcode/ex-pilot/commit/39a6876f2a491bc913d2d6d1c3cb559946376fb4)
通过最终源码的三平台核心 CI 与实际原生包生命周期验收。Linux 通过 334 项 Java、77 组打包检查，
以及 9 条浏览器流程和 3 项客户端状态检查；Windows 为 293 项 Java 通过、41 项显式跳过，
macOS 为 294 项通过、40 项显式跳过，两者均通过 53 组打包检查。三平台都执行并通过全部 10 组 M10 场景。
英文桌面与中文手机成功截图已完成视觉检查。[PR #9](https://github.com/xzcode/ex-pilot/pull/9)
最初叠加于 M9 最终版本，现已通过 PR #12 合入 `master`。完整配置、源码绑定与恢复流程见[工程自动化指南](docs/engineering-automation.md)；
[M10 验收记录](docs/verification/m10.md)保留准确源码树、实际任务、产物及此前修正。
产品 CI/部署适配器的受控验收证明适配器行为，真实账号流程和实际部署完成状态继续单独验证。
M11 质量与产品化的当前范围见上文。

M9 新增独立的人类用户 HTTPS 入口、本机一次性设备配对、明确的项目与角色权限、可撤销会话，
以及适配手机的任务审批、取消、事件与文本产物界面。完整配置见[远程访问指南](docs/remote-access.md)，
完整验收见[M9 记录](docs/verification/m9.md)。本机管理与 Worker 执行凭证继续保持独立。

**M9 实现与本阶段无需账号的验收项已全部完成。** 已验收源码
[3bbf2cfa](https://github.com/xzcode/ex-pilot/commit/3bbf2cfa2559f54f82c3e7286dd717941e93ea4e)
通过三平台核心 CI 与实际原生包生命周期验证：Linux 为 317 项 Java、67 组打包检查，以及
8 条浏览器流程和 3 项客户端状态检查；Windows 为 276 项 Java 通过、41 项显式跳过，macOS 为
277 项通过、40 项显式跳过，两者均通过 43 组打包检查。三个平台都执行并通过全部 10 组 M9 HTTPS 场景。
[M9 记录](docs/verification/m9.md)保留准确源码树、实际任务、产物、测试夹具修正与 macOS 执行器重试说明。
[PR #8](https://github.com/xzcode/ex-pilot/pull/8)最初叠加在 M8 分支上，现已通过 PR #12 合入 `master`。
M9 当时的手机验收范围为响应式 Web，当前原生移动客户端进展见本文顶部。
公网部署和真实供应商验收继续单独跟踪。

M8 新增独立的认证 TLS Worker 通道、短期注册、明确的远端工作区绑定、持久化租约、审批/事件/产物回传，
以及保留不确定状态的重连、撤销和崩溃恢复。Worker 使用独立进程及自己的本地数据库。
完整配置见[远程 Worker 指南](docs/remote-workers.md)，实际验证见[M8 验收记录](docs/verification/m8.md)。

**M8 实现及所有无需账号的验收项已完成。** 已验收源码
[a70acdbc](https://github.com/xzcode/ex-pilot/commit/a70acdbc1cec26154ff43a2e5e8bc7cbd649b319)
通过 Linux、Windows、macOS 核心 CI 及实际原生桌面包生命周期验收，包括 Linux 浏览器与原生 WebView
流程、Windows NSIS 安装后的程序，以及 macOS ARM64 应用。
[M8 记录](docs/verification/m8.md)列出准确源码、成功任务及覆盖范围。
这些检查使用受信 Worker、同一主机上的 TLS 和回环模型模拟，并不证明 WAN 可用性或真实供应商质量。
软件包仍是未签名的开发候选版本；M10 工程自动化的当前进展见上文。

M7 新增持久化依赖图、独立 Git worktree 内的有限并发、整组取消和带 SHA-256 的真实文件重叠与工具执行证据。
任务组全部运行成功后进入“等待验收”，保留人工整合与独立验收步骤。详见[多 Agent 指南](docs/multi-agent.md)和[M7 验收记录](docs/verification/m7.md)。

EX Pilot 已具备 SQLite 项目、会话、任务、有序事件、审批与产物存储，以及本地 WebFlux API、
CLI、Vue 控制台和 Tauri 桌面端。可选 Codex、Claude Code、OpenCode 适配器与新增 `native-api`
共用工作区授权、持久化事件、取消和恢复流程。原生 Harness 提供直连流式模型 HTTP、类型化文件工具、
逐次审批的固定命令、上下文压缩及显式检查点续跑。M6 新增可选本地 MCP 工具、版本与 SHA-256
固定的 Skills，以及按目录生效的仓库指令优先级，继续保留持久化操作日志和 HTTP/CLI 提交去重。
**所有模型运行时、本地扩展、远程执行和用户 HTTPS 入口默认关闭。** 确定性 stub 和 M4/M5/M6/M7/M8/M9/M10/M11/M12 模拟验收无需供应商账号。

| 已实现 | 后续阶段 |
| --- | --- |
| 明确的团队／项目／Worker 归属、成员范围、强制策略和实际用量 | 托管资源采购、外部身份与付费结算 |
| 完整包校验、本机诊断、离线快照与隔离恢复副本 | 签名发布、自动更新及明确审阅后的恢复激活 |
| 持久化项目、会话、任务、审批、产物和幂等提交 | 真实供应商任务级效果评测 |
| 原生模型 API、类型化工具循环、文件/命令审批和预算 | 更多受支持的工具模式 |
| 逐次审批的本地 MCP 发现与调用、固定 Skills 和分层仓库指令 | 远程 MCP 传输和更广的扩展兼容性 |
| 本地上下文压缩、检查点暂停和原生续跑 | 供应商内部会话与检查点恢复 |
| 可选 Codex app-server、Claude Code stdio、OpenCode ACP 接入 | 更多供应商适配 |
| 限定范围的文件变更审批、取消和关联重试 | 更广的工具执行与审批策略 |
| Git 工作树、审阅后的自动任务拆分与分配、显式接管和本地分支集成 | 远程 Worker DAG、未经审阅的集成和不确定操作自动重放 |
| 本地 Web、自带 Java 的桌面包、有认证的移动 Web 及 Android／iOS 原生客户端工程 | 移动端签名分发、真机验收与托管访问服务 |
| 远程 Worker 认证、固定 TLS 身份、明确绑定、租约及不确定状态保留 | 远端任务组和更多 Worker 运行时模式 |
| 固定工程流水线、绑定源码的 Git/CI/部署操作及明确的里程碑验收 | 更多集成适配器及真实账号验收 |
| 中英文、系统语言与四种主题 | 签名发布、升级和更多语言 |

[原生运行时指南](docs/native-harness.md)说明配置、工具范围和预算；
[M6 扩展指南](docs/extensions.md)说明 MCP 启动与调用审批、固定 Skills 和来源优先级，
[M6 验收记录](docs/verification/m6.md)记录该范围的验收证据；
[M5 上下文与恢复指南](docs/context-recovery.md)说明安全续跑、压缩和提交去重，
[M5 验收记录](docs/verification/m5.md)记录已验收的 M5 基线。[M4 验收记录](docs/verification/m4.md)保留更早的无需账号测试基线。已按用户要求暂缓依赖账号的验收并继续开发。
实现与真实验收分开记录。[M3 验收记录](docs/verification/m3.md)列出实际结果与剩余账号、外发授权条件。
此前 Linux、Windows、macOS 的原生包安装后验收已经通过，各里程碑记录注明了实际测试的源码版本。
版本预检、协议模拟或 CLI 握手成功均不等于真实模型任务成功。
此前的 [M2 Codex 真实验收](docs/verification/m2.md)继续独立跟踪，不会因 M3 推进而自动完成。

提示词、工作区路径和保留的输出以明文存入 SQLite。启用后的供应商可以接收项目上下文并修改明确
授权的 Git 工作区。EX Pilot 不复制供应商认证文件，不提供订阅，也不存储供应商凭据。
详见[本地执行边界](docs/security/threat-model.md)。

## Web 与桌面工作流程

Vue 3 / TypeScript 控制台可管理项目、会话和任务，显示实际运行时可用性与能力，订阅持久化 SSE
事件，查看审批与产物，取消任务、请求检查点暂停与续跑或创建关联全新重试。支持英文、简体中文、跟随系统语言，以及纯黑、灰色、
柔和白、白色和跟随系统主题，并保留外观偏好。界面使用已核准的 EX Brand V1.0 图标。

在已授权项目中，“查看上下文”展示指令作用域、Skill 版本与摘要及配置的 MCP 工具白名单。
该元数据预览不会启动 MCP 程序或联系模型。

先构建前端，再构建 Maven 工程（CI 使用 Node.js 24）：

    cd apps/web
    npm ci --ignore-scripts --no-audit --no-fund
    npm run build
    cd ../..
    ./mvnw -B -ntp clean verify

启动服务端 JAR 后，在本机访问 [http://127.0.0.1:7820/](http://127.0.0.1:7820/)。
不构建前端也可使用 Java API 与 CLI。浏览器修改请求要求准确的本机同源校验和进程级凭证。
详见[控制台指南](docs/web-console.md)。

[Tauri 桌面包](docs/desktop.md)包含同一控制台、服务端和针对目标平台生成的 Java 21 运行时。
原生窗口管理自己的动态回环端口服务，跨启动保留数据库，并通过正常生命周期关闭服务，无需另装
Java。当前包为未签名的开发候选版本；Linux 使用 WebKitGTK，Windows 要求 Windows 10 1903 或
更高版本及 WebView2。Windows Java 启动器的程序清单经过调整以支持中文等 Unicode 路径；
原有设置、修改记录和哈希说明见[桌面指南](docs/desktop.md)。桌面不会向 Web 内容授予原生
shell 或文件系统 IPC。

在已授权的 Git 项目中，点击“新建工作树”可创建新分支、独立检出目录、项目和初始会话。
新目录必须单独授权执行。“移除工作树”会拒绝存在修改、未跟踪、被忽略内容或运行占用的目录，
并保留分支和执行历史。中断操作需要先核实原操作进程已停止，再显式恢复检查。
详见[工作树指南](docs/managed-worktrees.md)。

## 多 Agent 任务组

在父项目中选择各自已经授权的独立 worktree 会话，填写任务、依赖与并发数。每个节点继续使用原有运行详情、
工具审批、事件回放和产物查看。前置任务失败或暂停会阻止新节点调度；整组取消先冻结所有排队节点，再处理运行中的任务。

全部任务停止后，可采集真实 Git 改动、同路径或文件/目录重叠、文件及产物摘要、命令退出结果的验收报告，并查看历史版本。
依赖仅控制先后顺序，代码整合和整合后验证需要明确操作。任务组节点禁止使用脱离依赖图的普通重试或检查点续跑。
详见[多 Agent 工作流指南](docs/multi-agent.md)。

## 远程 Web 与移动端监督控制

使用明确的 HTTPS origin 和私有 PKCS12 身份启用独立的 `execvori.access` 监听器。
在本机界面或 CLI 创建短期配对码，指定设备名称、项目 ID 和只读 VIEWER 或可审批／取消的 OPERATOR 角色。
目标浏览器在该 HTTPS 地址配对，会话凭证只进入 Secure／HttpOnly／SameSite Cookie。
只有邀请中明确授予独立 `allowTaskCreation` 能力的 OPERATOR 设备，才可创建普通任务和提交审阅后的后续任务。
该能力默认关闭，已有授权保持原范围。工作区授权、脱离上下文的重试／恢复及设备管理仍由本机执行。

手机布局提供项目、会话和任务导航，显示完整审批描述、保留的日志、断线重连的事件流及文本产物。
本机撤销设备和远程退出都会使服务端会话失效。M7 任务组取消仍通过本机整图控制进行。
[Android／iOS 原生客户端](docs/mobile-client.md)连接同一套 HTTPS 任务界面。
公网部署、证书配置及离线模式继续单独跟踪。
详见[远程访问指南](docs/remote-access.md)与[ADR 0008](docs/adr/0008-authenticated-remote-supervision.md)。

## 安全远程 Worker

控制端的浏览器及管理 API 继续只监听本机。独立、显式启用的 TLS 监听器只接受 Worker 协议；
Worker 主动向控制端连接，核对操作者固定的证书摘要，并在注册前持久保存自己的私有凭证。
控制端仅保留凭证摘要。Worker 进程不提供管理 HTTP 监听器。

操作者先在 Worker 主机配置明确授权、互不重叠的规范目录及 `stub`/`native-api` 运行时白名单。
在“远程 Worker”中签发短期注册令牌，审查连接后的工作区目录，再将已授权的本机项目绑定到某个远端工作区别名及运行时。
创建独立的 `remote` 会话后，继续使用现有审批、事件历史、产物与取消流程。本机项目目录仅作为授权范围，
文件不会自动复制或同步；M7 本地任务组会拒绝远程会话。

同一个服务端 JAR 提供独立 Worker 入口：

```bash
java -jar execvori-server/target/execvori-server-0.17.0-SNAPSHOT.jar worker --config /absolute/private/worker.json
```

每个 Worker 同时处理一个尚未解决的租约。心跳续租，重连只重传已保留的同一份证据；租约过期、撤销或任一进程重启后，
不确定的执行保留待检查。本机跨进程占用记录还会阻止另一个 Worker 状态目录接管尚未核实停止的重叠工作区。
恢复时先在 Worker 主机核实并解除本机占用，再在控制端确认解除；已接受的任务不会被自动重放。
完整配置及恢复命令见[远程 Worker 指南](docs/remote-workers.md)。

远端 `native-api` 保留现有 Linux 安全文件工具范围与逐次审批；Windows/macOS 使用可移植的 `stub` 模式。
固定命令使用宿主权限，没有操作系统沙箱。远端供应商适配器、MCP/Skills 配置、检查点续跑及远端 Git 任务组不在本次 M8 模式内。
供应商凭证始终留在 Worker 主机。

## 原生模型 API 与工具

选择 `native-api` 可使用 EX Pilot 自身的模型/工具循环。操作者配置 HTTPS Chat Completions
接口、模型和保存 API 密钥的环境变量名称。可用性信息展示目标地址；只有启用运行时并授权工作区后，
才向该地址发送提示词及选定工具结果。文件写入展示完整修改前后内容。固定命令由操作者预先配置 argv，
每次执行单独审批，使用宿主账号权限，没有操作系统沙箱；默认不配置任何命令。

M4 文件工具要求 POSIX 身份检查及安全相对目录访问。采用 Java 21 基线时，Linux 提供所需能力，
macOS 和 Windows 明确显示此模式不可用；实际能力检查会在发现和打开工作区时进行。模型响应完整结束、
用量记录校验通过后才执行工具；轮数、工具次数、字节数和时间均有边界，用量事件支持重连和重启读取。
供应商报告的 token 阈值在响应后检查，不是精确的调用前费用上限。
完整配置及支持范围见[原生 Harness 指南](docs/native-harness.md)。

构建后运行 `python3 scripts/m4-smoke.py`，可通过本地模型模拟服务检验实际文件修改、命令验证、
审批、取消及重启。该验收无需供应商凭据，与真实模型验收分别记录。

## MCP、Skills 与仓库指令

原生运行时可显式启用 MCP **2025-11-25 stdio 工具**，使用操作者固定的程序参数和明确的工具
白名单。每次启动可信宿主程序需要审批，每次工具调用还需单独展示完整参数和固定定义摘要并获得
审批，包括声明为只读的工具。stdio 程序使用宿主文件系统和网络权限；当前没有操作系统沙箱、
远程 MCP 传输、OAuth 流程或自动操作重试。

仓库指令来自有数量和大小边界的根目录及嵌套 `AGENTS.md`，保留各自作用域，优先级低于运行时
策略和原始用户任务。选定的本地 Skill 必须声明版本并固定完整 SHA-256；起初仅提供元数据，模型
显式调用 `load_skill` 后才加载正文，且在压缩及续跑后继续保留。说明文字不能授予工具权限或执行
Skill 脚本。来源或配置变化会拒绝旧检查点续跑；实时 MCP 目录在重新审批程序启动后核对，未通过
时不会继续模型请求或工具调用。

[M6 扩展指南](docs/extensions.md)列出准确配置、支持格式、限制、元数据 API/CLI 与恢复边界。
`python3 scripts/m6-smoke.py` 使用合成协议端检验真实本地 MCP 进程、审批、实际效果及恢复，
无需供应商账号。

## 启用 Claude Code 或 OpenCode

Claude Code 先通过自己的受支持 CLI 安装和登录，再显式启用适配器：

```bash
java -jar execvori-server/target/execvori-server-0.17.0-SNAPSHOT.jar \
  --execvori.providers.claude.enabled=true \
  --execvori.providers.claude.executable=/absolute/path/to/claude
```

创建会话时选择 `claude-code` 或 `opencode`，并准确确认工作区路径以授权执行。
每个任务使用新的供应商会话，不恢复旧供应商线程。当前支持限定范围的文件读取和编辑，文件变更逐项
审批；这些适配器不开放 shell、网络工具、委派或第三方工具，保留原有强制策略和供应商认证。
OpenCode 当前仅支持已审阅的官方 `@opencode/cli` 2.4.3，并需显式选择一次性状态模式。
共享数据库及 OAuth 模式暂不支持：服务启动可能执行已保存计划任务，换数据库又可能遗漏组织策略。
检测到已保存身份或无法验证账号状态时，适配器会拒绝一次性模式；它不会移动或复制凭证。
旧 `opencode-ai` 1.x 不视为兼容安装。
设置、协议版本、限制和独立真实供应商验收命令见[外部运行时指南](docs/external-runtimes.md)。

当前 Claude/OpenCode 文件工具模式支持 Linux/macOS，在 Windows 上明确显示不可用。
Claude 还要求直接 Git 检出目录，拒绝 linked worktree，以及此模式无法保留其策略的本地设置和指令来源。
桌面平台打包与供应商支持分别验收。

## 构建

需要 **JDK 21**，首次构建需联网下载依赖。Maven Wrapper 固定使用 **Maven 3.9.11**；冒烟脚本另需 Python 3，外部供应商和工作树流程还需要 Git。

```bash
./mvnw -B -ntp clean verify
python3 scripts/smoke.py
python3 scripts/m1-smoke.py
python3 scripts/m2-smoke.py
python3 scripts/m4-smoke.py
python3 scripts/m5-smoke.py
python3 scripts/m6-smoke.py
python3 scripts/m7-smoke.py
```

Windows 将 `./mvnw` 换为 `mvnw.cmd`，Python 使用 `python` 或 `py -3`。打包后的冒烟测试使用临时数据库和工作区。普通 CI 使用模拟协议进程，无需供应商登录；真实供应商结果必须独立记录，并注明平台和供应商版本。Node 工具边界测试与浏览器验收见[开发指南](docs/development.md)。

## 启动与使用

```bash
java -jar execvori-server/target/execvori-server-0.17.0-SNAPSHOT.jar
```

默认地址为 `http://127.0.0.1:7820`，数据默认保存在 `~/.execvori/execvori.db`。可指定其他本地路径和端口：

```bash
java -jar execvori-server/target/execvori-server-0.17.0-SNAPSHOT.jar \
  --execvori.database.path=/absolute/local/path/execvori.db \
  --server.port=7830
```

在另一终端使用 CLI。`--server` 需要放在命令前；省略时使用默认地址：

```bash
java -jar execvori-cli/target/execvori-cli-0.17.0-SNAPSHOT.jar --help
java -jar execvori-cli/target/execvori-cli-0.17.0-SNAPSHOT.jar projects list
java -jar execvori-cli/target/execvori-cli-0.17.0-SNAPSHOT.jar projects create \
  --name "示例项目" --workspace /absolute/path/to/project
java -jar execvori-cli/target/execvori-cli-0.17.0-SNAPSHOT.jar sessions create --project PROJECT_ID
java -jar execvori-cli/target/execvori-cli-0.17.0-SNAPSHOT.jar runs start \
  --session SESSION_ID --prompt "检查执行流程" --scenario approval
java -jar execvori-cli/target/execvori-cli-0.17.0-SNAPSHOT.jar approvals list --run RUN_ID
java -jar execvori-cli/target/execvori-cli-0.17.0-SNAPSHOT.jar approvals approve APPROVAL_ID
java -jar execvori-cli/target/execvori-cli-0.17.0-SNAPSHOT.jar runs watch RUN_ID
```

将大写 ID 替换为前面命令返回的实际值。持久化 CLI 命令返回 JSON，`runs watch` 接收 SSE。此示例使用默认的 `stub` 运行时；其 `normal`、`approval`、`wait` 场景验证编排，不调用模型或工作区工具。独立 `demo` 命令仍可不启动服务端直接使用，但不会持久化任务。

## 为一个工作区启用 Codex

另行安装 Codex，并通过其受支持的 CLI 完成登录。启动服务端时显式启用适配器并指定可执行文件：

```bash
java -jar execvori-server/target/execvori-server-0.17.0-SNAPSHOT.jar \
  --execvori.codex.enabled=true \
  --execvori.codex.executable=/absolute/path/to/codex
```

项目工作区必须是已有 Git 仓库的根目录。注册项目本身不授予执行权限。创建项目后，确认其完整路径并建立 Codex 会话：

```bash
java -jar execvori-cli/target/execvori-cli-0.17.0-SNAPSHOT.jar runtimes status
java -jar execvori-cli/target/execvori-cli-0.17.0-SNAPSHOT.jar projects authorize PROJECT_ID \
  --workspace /absolute/path/to/project
java -jar execvori-cli/target/execvori-cli-0.17.0-SNAPSHOT.jar sessions create \
  --project PROJECT_ID --runtime codex
java -jar execvori-cli/target/execvori-cli-0.17.0-SNAPSHOT.jar runs start \
  --session CODEX_SESSION_ID --prompt "说明失败测试的原因，并实施针对性修复"
java -jar execvori-cli/target/execvori-cli-0.17.0-SNAPSHOT.jar runs artifacts RUN_ID
```

Codex 会话仅支持 `normal` 场景。每次尝试使用新的 app-server 进程和供应商线程。适配器请求 workspace-write 沙箱、禁止工具网络访问并采用 `on-request` 审批；开始任务前校验实际工作区和策略。此执行路径还会关闭可选的继承集成。

当前审批桥接仅支持单次文件修改，且需要完整的变更路径全部位于授权工作区内。命令审批请求一律拒绝，因为该协议无法让适配器为提权建立可强制执行的上限。通过 `approvals list --run RUN_ID` 查看待处理文件请求，再对该请求单独批准或拒绝。工作区授权不允许无沙箱执行。

沙箱本身允许的常规操作可能直接执行，不产生单独的审批提示。工作区授权允许在该范围内执行任务，并不意味着每次文件修改都必须再次审批。

`runs cancel RUN_ID` 可能先返回非终态及 `cancellationRequestedAt`，完成所属进程清理后才记录取消终态。`projects revoke PROJECT_ID` 撤销授权，并请求取消正在该工作区执行的任务。工具输出及供应商报告的 diff 保留来源信息，本身不能独立证明代码正确。

## 持久化与恢复规则

- SQLite 迁移初始化存储；同一个数据库通过文件锁限制为一个服务端进程持有。
- 状态和有序事件提交后，客户端才能查询或订阅到它们。
- SSE 可从最后收到的事件序号重连，重启后仍能查询历史。
- 中断的运行任务或等待审批任务转为暂停，未完成审批过期；尚在队列中的任务在所属项目没有遗留工作区占用记录阻塞时，可在重启后开始。
- 已完成任务保持原有终态；重试创建关联的新尝试，不覆写原结果。
- 原生续跑只使用没有未确认操作的已提交检查点，保留已完成工具结果及累计预算；每个来源任务最多产生一个续跑任务。
- HTTP/CLI 提交、从头重试和检查点恢复支持幂等请求标识，在并发请求或服务重启后仍返回同一任务。

中断中的任务恢复后保持 `PAUSED`，不会自动续跑供应商状态或重放已开始的任务。**正常关闭服务端，包括按 Ctrl+C，也会暂停仍在执行的外部任务并保留工作区占用记录，即使子进程清理已完成。** 崩溃恢复和无法确认清理时同样保留该记录。本机供应商任务中断后，先用 `projects guard PROJECT_ID` 检查，确认原供应商进程**及其工具子进程**均已停止，再执行 `projects reconcile PROJECT_ID --run RUN_ID --confirm-stopped`，之后才能继续在该工作区执行、重试或取消原暂停任务。本机进程检查发现原供应商仍存活时会拒绝解除；系统不会自动杀死未知进程。

`remote` 任务需遵循[双端恢复流程](docs/remote-workers.md#recovery-procedure-worker-first-then-controller)：先在 Worker 主机检查并解除遗留占用，再在控制端执行 `workers reconcile LEASE_ID --confirm-stopped`。控制端的核对不会检查远端进程标识，也不会解除 Worker 主机保留的工作区占用。

数据库应放在本地文件系统。本机管理接口限制为回环监听，校验 Host，浏览器修改请求需具备同源及随机凭证；当前没有多用户认证、数据库加密或容器隔离。Codex 沙箱由安装的运行时与操作系统提供，具体限制见[威胁模型](docs/security/threat-model.md)。

## 工程模块与产品方向

| 模块 | 职责 |
| --- | --- |
| `execvori-domain` | 项目、会话、任务、审批、工作区授权和产物元数据 |
| `execvori-runtime-spi` | 能力声明、生命周期、取消和类型化事件 |
| `execvori-runtime-stub` | 不调用模型、不操作工作区的演示运行时 |
| `execvori-runtime-codex` | 可选 app-server 协议、限定范围审批和所属进程生命周期 |
| `execvori-runtime-external` | Claude Code stdio、OpenCode ACP、受限文件工具和所属进程管理 |
| `execvori-runtime-native` | 直连模型 API、本地/MCP 工具审批、分层指令、固定 Skills、压缩和检查点 |
| `execvori-control` | 执行编排与存储接口 |
| `execvori-storage` | SQLite 迁移、持久化记录/事件和进程所有权 |
| `execvori-server` | Spring Boot 3.5.16 / WebFlux API 与 SSE |
| `execvori-cli` | 本地诊断与 HTTP 控制命令 |

Web 控制台与 Tauri 桌面共享 Vue 3 / TypeScript 界面、语言和主题。M8 已实现远程 Worker，M9 新增有认证的
多设备与移动 Web 监督控制。Android 与 iOS 原生客户端复用 HTTPS 任务界面，并自行管理连接和会话生命周期。
更多供应商、移动端签名分发和通用成果验证服务仍属于后续阶段。

产品不设置任意的项目、会话或任务总数上限；后台并发可配置，默认 `4`，请求、事件分页和供应商输出有明确大小边界。一个会话同时仅执行一个任务，工作区执行也会串行安排以避免重叠写入。

## 开发与许可证

参见[贡献指南](CONTRIBUTING.md)、[Codex 架构决策](docs/adr/0006-optional-codex-app-server.md)、[依赖政策](docs/dependency-policy.md)及[交接文档](docs/handoff.md)。历史 [M0](docs/verification/m0.md) 与 [M1](docs/verification/m1.md) 验证均保留。

项目源码采用 [Apache License 2.0](LICENSE)，署名见 [NOTICE](NOTICE)。第三方依赖保留各自许可证。
