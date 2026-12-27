# DiLink-Auto 文档

本目录是 DiLink-Auto 的开发者文档入口。面向用户的中文介绍请看仓库根目录的 [README.md](../README.md)。

仓库 2026-05 从 [andersonlucasg3/dilink-auto-android](https://github.com/andersonlucasg3/dilink-auto-android) fork,2026-11-01 已主动脱离 GitHub fork 网络(`isFork=false`、`parent=null`),现为独立项目;面向中国手机 ROM + BYD DiLink 车机使用场景,并在 **比亚迪 秦PLUS DM-i 2023款 冠军版 55KM 领先型**(DiLink 4.0 低配,骁龙 439 / Android 9 / 1280x800)上做了针对性性能调优。语言分工:核心六篇(Setup / Architecture / Protocol / Client / Server / Progress)是英文,测试实施报告与功能提案是中文;本页与根目录中文 README 一为开发者视角、一为用户视角,互补而不重复。

**仓库改动流程(issue → plan 追评 → worktree → PR → 对账/回签)是强制规范**,总览见根目录 [AGENTS.md](../AGENTS.md),操作细节见下表的 Issue Guide 与 PR Guide。

## 文档索引

| 文档 | 读者 | 内容 |
|------|------|------|
| [Setup Guide](./setup.md) | 用户 | 安装步骤、权限引导、故障排查、DiLink 4.0 低配车机注意事项 |
| [Architecture](./architecture.md) | 开发者 | 模块设计、直连 VD 架构、安全边界（私有目录 JAR 暂存、每会话鉴权、ADB 私钥收紧）、性能与无障碍设计决策 |
| [Protocol Specification](./protocol.md) | 开发者 | 线格式、传输快路径与 gathering write、每会话鉴权握手、消息类型（含 `VD_PORTS_BOUND`、`MEDIA_ACTION`、`dpiOverride`、握手尾字段）、端口分配 |
| [Client (Phone) App](./client.md) | 开发者 | ConnectionService 编排器、VD 部署与鉴权、引导页与车机自更新、应用允许列表、手机端自更新与 `MEDIA_ACTION` 派发 |
| [Server (Car) App](./server.md) | 开发者 | 状态机、SurfaceView 解码器、CarShell 刷新（日夜主题、迷你播放器与 `MediaSession`/`AudioFocus`、常驻导航栏应用快捷入口、设置抽屉）、纯内存图标缓存、DPI 覆盖 |
| [Desktop (Windows) Receiver](./app-desktop.md) | 开发者 | `app-desktop/` 模块结构、直连端口、Shizuku / 本机 adb 部署分流、引导式连接设置、分阶段加载与断线恢复、三缓冲渲染、键盘桥接与焦点环无障碍、D3D11VA 硬解与软解回退、`--probe` 探针、jpackage 打包与日志格式 |
| [Progress Tracker](./progress.md) | 贡献者 | 功能状态、里程碑、仓库演进（含 2026-11-18 之后的独立演进期） |
| [测试覆盖补齐实施报告](./IMPLEMENTATION_REPORT_TESTING.md) | 贡献者 | 全 6 模块测试补齐与 seam 批次(24 个新文件 / 183 用例；**2026-10-09 历史快照口径**，当前静态计数见下「全模块单元测试」小节 2190/328)、锁定的跨模块不变量、可测性 seam 落地记录、未修隐患清单 |
| [功能提案:双模接收端](./FEATURE_DUAL_MODE_RECEIVER.md) | 开发者 | 接收端「模式」按钮提案(车机反向控制 / 代理转发);设计 + 可测核心已落地,上层接线与真机验证待办 |
| [Issue Guide](./ISSUE_GUIDE.md) | 贡献者 / Agent | 立单规范:标题 `type(scope)`、正文四要素、可粘贴的复现命令、`needs-repro` 与回签关闭 |
| [PR Guide](./PR_GUIDE.md) | 贡献者 / Agent | 开 PR 规范:`Closes` / `Refs`、worktree 分支与命名、正文分段、基线验证、合并条件、对账与回签 |
| [Release Guide](./release.md) | 维护者 / Agent | 正式签名 keystore 与 secrets、版本号与 tag 规则、发布步骤、`apksigner` 校验、**踩坑总账**与应急处置 |
| [BYD 车辆数据反编译笔记](./byd-vehicle-data-notes.md) | 贡献者 / Agent | 车况助手 V1.5.6 静态分析:权限与签名、反射 raw FID、转速 GB 优先策略、FID 语义表、空调写矩阵,以及对 #188 / #189 / #280 / #278 / #223 / #195 的结论 |
| [E2E 双设备运行手册](./e2e-dual-device-runbook.md) | 贡献者 / Agent | 双手机真机 E2E：拓扑速览、一键入口命令、安全检查单、产物与退出码、失败排查入口与红线速查 |
| [E2E 场景矩阵与探索策略](./e2e-scenarios.md) | 贡献者 / Agent | L1 确定性场景库、L2/L3 状态机遍历与模糊策略、会话状态机模型、每轮不变量监控规格与 ROM 差异 |
| [FLAGS 开关登记](./FLAGS.md) | 贡献者 / Agent | 临时开关登记表：名称、owner、引入 issue、到期日、默认值与状态 |
| [PIPELINE 薄指针](./PIPELINE.md) | 贡献者 / Agent | 本仓库管线等级、规范版本与检查命令；规则正文以 PIPELINE_HOME 权威源为准 |

> Windows 接收端(`app-desktop/`)的端侧文档见 [Desktop (Windows) Receiver](./app-desktop.md)；根目录 [README.md](../README.md) 的「Windows 接收端」一节为用户视角概述，链路与设计决策另见 [architecture.md](./architecture.md)。

## 本仓库独有(2026-11-17 分界及之后)

上游在 `62341007`(2026-11-17,日期版本号落地)之后与本仓库分道。以下方向只在本仓库有,详见各文档与 [progress.md](./progress.md) 的「独立演进期」:

- **车控与 CarShell 界面刷新**:在既有信息栏上新增空调 chip（44dp/48dp 触控热区）与紧凑横屏空调面板,覆盖温度(17–33 ℃)、风量(0–7)、出风模式、内外循环、通风、压缩机,BYDAUTO 反射写入后回读确认;车机端同步完成日夜语义主题（跟随系统 + 手动切换）、WCAG 配色与焦点指示、启动页设置抽屉、常驻导航栏自适应应用快捷入口与断开二次确认、可折叠迷你播放器浮层 + `MediaSession`/`AudioFocus` 联动、三端 `liveRegion` 无障碍播报与叶节点状态读取优化。
- **桌面端体验与手机端引导**:桌面端新增引导式连接设置、分阶段加载与断线恢复视图、三缓冲 `SwingVideoView`、键盘桥接与焦点环;手机端升级引导页（返回导航、通知权限、枚举驱动的车机安装阶段与内联手动 IP）、允许列表搜索过滤与异步图标加载,并支持手机端/车机端自更新。
- **VD 生命周期与安全加固**:租约收口建屏与复用判定;收尾搬迁跳过 home 任务树并按 root task / display 过滤;`vd-server.jar` 暂存至 shell 私有目录(`/data/local/tmp/dilink-auto/`)并做 SHA-256 校验（无 Shizuku 时车机经 ADB stdin 暂存）;9638/9639/9640 每会话 256-bit 密钥握手 + `CAR_HOST` 锁定、19647 回环通道每会话令牌鉴权;ADB 私钥仅限属主权限且移除 `/sdcard` 迁移;卸载请求经白名单校验后转回手机系统卸载确认框;`vd-server` 阻塞控制命令下沉至有界串行执行器。
- **稳定性与诊断**:无车机连接时按超时自动停服;CarLog 跨端时钟基准与回传延迟换算;车机崩溃报告延迟至握手后无条件回传、手机轮转日志补齐 `.log` 后缀、天气/城市日志 URL 脱敏;首帧 / SurfaceView 归因插桩。
- **工程门禁与 CI/CD**:L2 推进管线(issue → plan 追评 → worktree → PR → 对账/回签)、`evidence/` 证据台账;CI 并行运行四模块 Android Lint + 全 6 模块 Detekt + Spotless ktlint、Ubuntu/Windows 拆分单测与离线脚本测试并由 `ci-gate` 汇总;发版流水线按 `verify` → `build` → `publish` 拆分。
- **版本号**:`YYYYMMDD-HHMM` 日期-时间格式,`versionCode` 由它派生。分界点 `62341007` 本身即该改动;上游其后回到语义化版本,两边不可互比。

## 双方共有、本仓库先落地

以下路线由本仓库先落地,上游 2026-11 回灌 252 个提交后同样具备 —— 不再算「本仓库相对 upstream 的差异」(详见各文档):

- **直连 VD 架构**:VD Server 直接绑定 9638(视频)/9639(输入)/9640(音频)端口与接收端对话,手机端不做视频/触摸/音频中继。
- **音频镜像完整闭环**:9640 独立 TCP 连接、AAC-LC 48kHz 立体声(128kbps)、46.875 fps 恒定静音补帧与统计、车机端 AudioPlayer 150ms 抖动缓冲、双向能力位(`FEATURE_AUDIO`)协商与防假绿契约闭环。
- **接收端可替换**:同一份协议跑在车机(`app-server`)或 Windows(`app-desktop`);纯 JVM 的部分抽到 `protocol-core`,三端共用。
- **DiLink 4.0 低配车机适配**:编码尺寸 cap 1920x1080、码率 4Mbps、20fps、TextureView → SurfaceView、线程优先级、图标缓存清理等九项优化。
- **API 28 车机兼容**:移除 API 29+ 的硬件解码器 picker,minSdk 提到 26。
- **导航栏重设计**:精简为 Eject / Home / Back / Recent 四键(Recent 仅连接时可用);通知转发、最近任务栏、时钟、网络信息全部移除。
- **应用允许列表 + 应用置顶**:手机端选择推送到车机的应用,车机端长按置顶。
- **车机端启动 DPI 覆盖**:解决 1280x800 默认 DPI 偏小。
- **持续黑屏自愈**:判据在 `protocol-core`(`BlackScreenDetector`),车机端重握手、桌面端自动重连(有次数上限)。
- **全模块单元测试**:6 个模块均有 `src/test`(此前 `vd-server` / `protocol` 为零覆盖),JUnit4 + kotlinx-coroutines-test。当前源码静态计数:2190 个 `@Test` / 328 个测试文件,分模块 `protocol-core` 546/71、`protocol` 57/5、`vd-server` 458/68、`app-client` 318/54、`app-server` 566/95、`app-desktop` 245/35;**以 CI 门禁结果为准**。清单与锁定的跨模块不变量见 [IMPLEMENTATION_REPORT_TESTING.md](./IMPLEMENTATION_REPORT_TESTING.md)。
- **安全加固**:协议不再无条件信任对端(畸形帧不再杀进程、payload 上限 128MB → 16MB)、VD 通道每会话 256-bit 鉴权握手与 `CAR_HOST` 锁定、回环生命周期通道 256-bit 令牌鉴权、`vd-server.jar` shell 私有目录暂存与 SHA-256 校验、`VdDeploy` shell 引用、桌面端部署入参校验、ADB 私钥属主权限收紧、release keystore 移出仓库。
- **简体中文**:client 和 server 都加了 `values-zh-rCN` / `values-zh`。

## 已移除的功能

以下功能在本仓库已移除;上游历史文档(含 fork 前的旧版本)仍可能描述它们,一律以本仓库行为为准。

- 通知转发(手机通知 → 车机屏):导航栏通知按钮、通知列表、`NotificationService`、`FOCUSED_APP` / `APP_SHORTCUTS` / `NOTIFICATION_*` 协议消息全部删除。
- 最近任务栏、时钟、网络信息。

## 未实现

- 导航小部件（`NAVIGATION_STATE` 保留）；手机端 `MEDIA_METADATA` / `MEDIA_PLAYBACK_STATE` 采集上报仍为保留（音频流镜像已在 1.0.3 闭环，车机 `MediaSession`/`AudioFocus` + 可折叠迷你播放器 + 手机端 `MEDIA_ACTION` 派发已落地）。

## 已知隐患(测试/审计发现与已闭环项)

以下条目均已由测试或修复闭环记录现状,源码与报告一致:

| 编号 | 位置 | 现象 / 状态 |
|------|------|------|
| C-5 | `app-client` `Versioning` / `CarAppInstaller` | **已修复(#334)**:车机未安装时 `readInstalledVersion` / `parseInstalledVersion` 已改为返回 `null` 而非 `"0"` 哨兵,`CarInstallCoordinator` 仅对非空版本名做版本比较,避免与真实 `0` / `0.0` / `0.0.0` 版本碰撞导致跳过首装 |
| C-6 | `app-client` `InstallStatus` / `CarSetupInstallSection` | **已修复(#426)**:车机安装状态与进度已改为结构化 `InstallStatus` 枚举驱动（含粘滞错误态与内联手动 IP）,不再仅依赖英文子串分类 |
| S-02 | `vd-server` `CarCommandRouter.dispatch` | **已修复(#330/#414)**:`LAUNCH_APP` / `APP_UNINSTALL` / `APP_INFO` 解码与包名校验均已加 `try/catch` 保护并强制校验白名单;卸载请求不再以 shell UID 执行 `pm uninstall`,改为经生命周期通道 `MSG_APP_UNINSTALL_REQUEST` 转发给手机端弹系统确认框 |
| B-05 | `app-client` `embedServerApk`(`app-client/build.gradle.kts`) | 曾固定内嵌 `app-server-debug.apk`。引入正式签名后会出现车机自更新签名不匹配;**已修复(issue #37)**:按客户端变体内嵌 release / debug 车机包,`build-release.yml` 另有证书摘要比对门禁 |
| — | 解码器重启竞争 | 偶发花屏,下一个关键帧(~1s)恢复 |

## 下载

不提供具体版本号(代码版本与 Release tag 不一致,以 [Releases](https://github.com/ID-VerNe/dilink-auto-android/releases/latest) 为准)。当前已发布版本以 [Releases](https://github.com/ID-VerNe/dilink-auto-android/releases/latest) 最新 tag 为准(发版时由 CI 按 UTC+8 现算 `YYYYMMDD-HHMM`,`versionCode` 由它派生,见 [Release Guide](./release.md) §1);`gradle.properties` 的 `app.versionName` 只作本地默认值。
