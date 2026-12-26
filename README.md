# DiLink-Auto

**把手机上的应用投到 BYD DiLink 车机屏幕上，完整触摸交互。开源，不依赖 Google 服务。**

这个仓库早就不是「upstream 的一个小改分支」了。2026-05 从 [andersonlucasg3/dilink-auto-android](https://github.com/andersonlucasg3/dilink-auto-android) fork，2026-11-01 主动**脱离 GitHub fork 网络**（`isFork=false`、`parent=null`），现在是独立仓库；六个模块全部重写或重构，累计 **340+ 个提交、700+ 个文件变更**。上游在 2026-11 把本仓库 252 个提交合回过一次 `develop`，之后两边各自演进 —— **同源，但已是两个项目**。

实测车型：**比亚迪 秦PLUS DM-i 2023 款 冠军版 55KM 领先型** —— DiLink 4.0 低配（骁龙 439 / Adreno 505 / 4GB RAM / 16GB eMMC / 1280x800 / 仅 2.4GHz WiFi / Android 9，H.264 硬解上限 1080p）。所有性能取舍围绕这套硬件，高配车机同样可跑。

> 版本号由 CI 在发版时按 UTC+8 现算（`YYYYMMDD-HHMM`，`versionCode` 由它派生），以最新 [Release](https://github.com/ID-VerNe/dilink-auto-android/releases/latest) 为准；`gradle.properties` 的 `app.versionName` 只作本地默认值。上游 2026-11 起回到语义化版本，两边的版本串不可互比。

原本要解决的矛盾仍然没变：国行手机装不了 Android Auto，而不少车机只认 Android Auto —— 中间没有桥。DiLink-Auto 用手机热点 + ADB 把这个桥搭起来，Android 10+ 手机通用，有没有 Google 服务都行。

## 核心能力

| 方向 | 能力 |
|---|---|
| 视频 | H.264 Main profile，默认 20 fps / 4 Mbps CBR（设置页 10–60 fps、1–12 Mbps 可调）；VD 尺寸与编码尺寸解耦，编码尺寸 clamp 到 1920x1080；自适应码率（下限 1.5 Mbps）；静止画面 500 ms 保活合成 |
| 输入 | 多点触控（含双指缩放）；车机屏与桌面鼠标走同一套注入路径 |
| 音频与媒体 | 独立 9640 通道；AAC-LC 48 kHz 立体声 128 kbps；150 ms 抖动缓冲；46.875 fps 恒定静音补帧；`FEATURE_AUDIO` 双向能力位协商；车机端 `MediaSession` 与 `AudioFocus` 管理 + 可折叠迷你播放器浮层（`NowPlayingBar`，紧凑/展开/收起三态）；手机端 `MediaActionDispatcher` 接收 `MEDIA_ACTION` 并派发媒体键事件 |
| 应用与显示 | 车机 `CarShell` 界面刷新（日夜语义主题含跟随系统与手动切换、WCAG 对比度配色与焦点指示、启动页设置抽屉、紧凑顶栏）；常驻导航栏内嵌自适应应用快捷入口与断开二次确认；车机启动器（搜索 / 字母排序 / 长按卸载·应用信息·置顶）+ 纯内存图标缓存；手机端允许列表（支持搜索过滤与异步图标加载）决定哪些应用推送到车机；横竖屏跟随重建 VD；动态 DPI + 车机端 DPI 覆盖（120–480，越界回退自动值） |
| 车控 | 信息栏（时间 / 天气 / 电量）+ 紧凑横屏空调面板（含激活态与 48dp 触控热区）：温度 17–33 ℃、风量 0–7、出风模式、内外循环、通风、压缩机；反射 BYDAUTO 写入并回读确认，轮询跟随车机原生面板 |
| 接收端 | 车机 APK 与 Windows 桌面端说同一套协议；桌面端提供引导式连接设置、分阶段加载与断线恢复视图、三缓冲镜像渲染、键盘桥接与焦点环无障碍支持、应用启动器、D3D11VA 硬解（失败自动回退软解）与 `--probe` 链路探针 |
| 稳定性与安全 | VD 租约与建屏复用、停止哨兵优雅停机、清理幂等、持续黑屏自愈（3 s 判据）、IDR 请求闸门、无车机连接时按超时自动停服；`vd-server.jar` 暂存至 shell 私有目录（`/data/local/tmp/dilink-auto/`）并做 SHA-256 校验（无 Shizuku 时车机经 ADB stdin 暂存）；9638/9639/9640 每会话 256-bit 密钥握手 + `CAR_HOST` IP 锁定；19647 回环生命周期通道每会话令牌鉴权；ADB 私钥仅限属主权限且移除 `/sdcard` 迁移；卸载请求经白名单校验后转回手机系统卸载确认框 |
| 诊断 | 诊断日志开关（release 默认关）、Share Logs 打包 `vd-server.log`、轮转日志统一补齐 `.log` 后缀、CarLog 跨端时钟基准（回传延迟可换算）、车机崩溃报告延迟至握手后无条件回传、天气/城市日志 HTTP URL 查询参数脱敏 |
| 手机端引导与自更新 | 手机端引导页支持返回导航、通知权限引导、枚举驱动的车机安装阶段进度与内联手动 IP；手机 App 自动检查最新 [Release](https://github.com/ID-VerNe/dilink-auto-android/releases/latest) 的 `update.json`（默认启动检查 + 6 小时冷却，可关），校验 SHA-256 与签名后自动下载（可关），安装走 Shizuku → 本机 dadb → 系统安装器三级降级，全程手动确认安装；开启手机端 `car_auto_update` 开关（默认关）后，首次握手时对比车机 `appVersionName`，若车机版本落后则由手机自动通过 ADB 推送内嵌 `app-server.apk` 更新 |

## 与 upstream 的关系

同源，但两条线已经分开。可核对的事实：

| 项 | 事实 |
|---|---|
| fork 点 | `84df5cb`（2026-05-06，upstream/main） |
| 脱离 fork 网络 | 2026-11-01，GitHub 侧 `isFork=false`、`parent=null` |
| 本仓库累计（2026-12-05，#321 合并前） | 343 个提交、713 个文件变更（`+87,306 / −25,171`） |
| 上游回灌 | 2026-11 把本仓库 252 个提交合回 `develop`（upstream README 自述） |
| 最近分叉点 | `62341007`（2026-11-17，日期版本号落地） |
| 此后（2026-12-05） | 本仓库领先 59 个提交（车控、VD 租约、收尾搬迁、CarLog 时钟、空闲停服、L2 管线…）；上游独有 17 个（版本号回到 semver、英文文档主线、CI 托管） |

由此带来的实际区别：

- **版本号不同**：本仓库 `YYYYMMDD-HHMM`；上游 2026-11 回到语义化版本与多语言文档树。
- **分支模型不同**：本仓库只在 `main` 上走 issue → worktree → PR → 回签；上游仍是 `develop` + `main`。
- **能力面不同**：上面的车控、信息栏、VD 租约、空闲停服、推进管线只在本仓库有；通知转发、最近任务栏、时钟、网络信息已移除（upstream 文档仍描述它们）。
- **文档口径不同**：本仓库中文优先，行为以本仓库 `docs/` 为准。

结论：把本仓库当**独立项目**用。上游的 issue、文档、发布说明不能直接对照；两边代码不保证互通，也不建议互相 cherry-pick。逐项演进史见 [docs/progress.md](./docs/progress.md)。

## 工作原理

1. **开热点** —— 手机开 WiFi 热点，车机连上。无需配对码、无需 Google 账号。
2. **插 USB** —— 手机插车机 USB 口，用于首次部署车机应用。
3. **自动安装** —— 手机通过 WiFi ADB 把车机应用装到车机；车机 APK 与 VD server JAR 都内嵌在手机 APK 里。
4. **直连四通道** —— 控制 9637、视频 9638、触摸 9639、音频 9640（协商后开启）。手机只做编排，不转发视频 / 触摸 / 音频。
5. **用应用** —— 车机启动器点应用，应用在手机的 VirtualDisplay 里跑，编码成 H.264 推到车机；车机触摸回传注入。

串流期间手机物理屏默认关闭省电，断连后自动恢复。完整架构与设计决策见 [docs/architecture.md](./docs/architecture.md)，线格式与消息类型见 [docs/protocol.md](./docs/protocol.md)。

## 系统要求

**手机**
- Android 10+（`minSdk 29`），USB 调试已开
- All Files Access、电池优化豁免、无障碍服务（首次启动引导授权）
- 可选：Shizuku（免 USB ADB 部署 VD server）

**车机**
- BYD DiLink 3.0+，Android 8.0+（`minSdk 26`）
- 实测：秦PLUS DM-i 2023 冠军版（DiLink 4.0 低配，骁龙 439 / Android 9 / 1280x800）
- 一个空闲 USB-A 口，或与手机同一 WiFi

**桌面接收端**
- Windows 10/11 + JDK 17，或直接用 jpackage 出的免安装 app-image
- ADB 部署路径需要本机 `adb.exe`，并在 `config.json` 里 `"dev_mode": true` 显式同意

镜像链路本身不需要互联网：走手机热点局域网。信息栏天气要联网拉取，离线显示 `—`；手机上跑的应用需要联网时用手机的数据。

## Windows 接收端

同一套协议也能把手机画面镜像到 PC，鼠标即触摸（模块 `app-desktop/`，Kotlin/JVM + Compose Desktop，JDK 17）。

- **链路**：直连手机 9637 / 9638 / 9639 / 9640，与车机端一致，不经中继。
- **部署分流**：手机有 Shizuku 就手机起 VD；没有则由桌面端用本机 `adb.exe` 部署，需 `config.json` 里 `"dev_mode": true` 显式同意。
- **界面与无障碍**：启动引导式连接设置 + 镜像 / 应用 / 显示三页 —— 分阶段加载与断线恢复视图、三缓冲镜像渲染、键盘桥接与焦点环、`liveRegion` 语义播报、DPI 覆盖、D3D11VA 硬解开关、「应用并重连」、本机常亮、手机物理屏开关。
- **自愈**：持续 10 秒黑屏自动重连，每进程最多 2 次。
- **配置与日志**：`%APPDATA%\DiLinkAuto`（`config.json` / `desktop.log`）；`DILINK_DESKTOP_HOME` 覆盖目录，`DILINK_ADB` 指定 adb 绝对路径。
- **打包与探针**：`.\gradlew.bat :app-desktop:createDistributable` 出免安装 app-image；`app-desktop --probe` 只验链路（握手 / VD / 帧率），不解码不渲染。

## 安装

下载 [Releases](https://github.com/ID-VerNe/dilink-auto-android/releases/latest) 的 APK，或自行构建：

1. `.\gradlew.bat :app-client:assembleDebug`
2. 装手机：`app-client/build/outputs/apk/debug/app-client-debug.apk`
3. 开 USB 调试，打开 DiLink-Auto，按引导授权
4. 开热点、插车机 USB —— 首次连车时车机应用自动安装

> 从 debug 签名的旧包换成本仓库正式签名包时证书不同，**必须先卸载旧版再安装**。发布与签名规则见 [docs/release.md](./docs/release.md)。

## 项目结构

手机 APK 内嵌车机 APK 与 VD server JAR；接收端可替换。

```
DiLink-Auto/
├── protocol-core/  纯 JVM 共享库（帧 / 消息 / 常量 / VD 部署序列，三端共用）
├── protocol/       Android 共享库（USB·TCP ADB、VideoConfig、连接工厂）
├── app-client/     手机 APK —— 编排、VD 部署、车机自更新、允许列表
├── app-server/     车机 APK —— UI、会话状态机、解码器、音频、车控
├── app-desktop/    Windows 接收端 —— 镜像窗口、FFmpeg 解码、adb 部署、jpackage
├── vd-server/      shell 权限进程（编译成 JAR）—— GLES 渲染、编码、触摸注入
├── scripts/        实机回归与日志验证脚本
├── docs/           架构、协议、端侧与流程文档
└── evidence/       实测证据台账（PIPE-EVID-003）
```

| 模块 | 角色 | minSdk |
|---|---|---|
| `protocol-core` | 纯 JVM 协议、部署与健康判据 | — |
| `protocol` | Android 共享协议、ADB、视频参数 | 26 |
| `app-client` | 手机端编排器 | 29 |
| `app-server` | 车机端 UI 与解码 | 26 |
| `app-desktop` | Windows 接收端（JDK 17） | — |
| `vd-server` | shell 权限编码管线 | 29 |

## 构建与测试

```powershell
# 手机 APK（自动 buildVdServer + embedServerApk，把车机 APK 与 vd-server.jar 塞进 client assets；vd-server.jar 由 :vd-server:packageVdServerJar 单源生成）
.\gradlew.bat :app-client:assembleDebug

# 与 CI 对齐的六模块构建与单测门禁（五模块 Android/JVM + Windows 桌面端）
.\gradlew.bat :app-client:assembleDebug :app-client:testDebugUnitTest :vd-server:testDebugUnitTest :app-server:testDebugUnitTest :protocol-core:test :protocol:testDebugUnitTest :app-desktop:test

# 与 CI lint job 对齐（四模块 Android Lint + 全 6 模块 Detekt + Spotless ktlint）
.\gradlew.bat :app-client:lintDebug :app-server:lintDebug :vd-server:lintDebug :protocol:lintDebug detekt spotlessCheck

# Windows 接收端免安装 app-image（自带运行时）
.\gradlew.bat :app-desktop:createDistributable
```

要求 JDK 17、Android SDK 34。CI（`.github/workflows/build.yml`）并行运行 `lint`（四模块 Android Lint + 全 6 模块 Detekt + Spotless ktlint）、`build-and-test`、`script-tests` 与 `test-desktop`（`windows-latest`）并由 `ci-gate` 汇总；发布流水线（`.github/workflows/build-release.yml`）按 `verify` → `build` → `publish` 分阶段执行。release 构建需要 `RELEASE_KEYSTORE_PASSWORD` / `RELEASE_KEY_PASSWORD`（`RELEASE_KEYSTORE_FILE` / `RELEASE_KEY_ALIAS` 可选），缺任一必需变量会在配置阶段直接失败；keystore 与口令不入库。

单测现状：6 个模块均有 `src/test`，静态计数 **2,190 个 `@Test` / 328 个文件**（未在本机全量执行，不代表全绿；以 CI 门禁为准）。清单与锁定的跨模块不变量见 [docs/IMPLEMENTATION_REPORT_TESTING.md](./docs/IMPLEMENTATION_REPORT_TESTING.md)。

## 文档

开发者索引在 [docs/README.md](./docs/README.md)：Setup / Architecture / Protocol / Client / Server / Progress，测试实施报告、Issue / PR / Release 指南、BYD 车辆数据反编译笔记。核心六篇沿用英文，其余与根 README 为中文。

## 贡献

仓库改动强制走 **issue → plan 追评 → worktree → PR → 对账 / 回签**，红线与检查命令见 [AGENTS.md](./AGENTS.md) 与 [docs/PIPELINE.md](./docs/PIPELINE.md)。提交前至少跑一遍上面的最小门禁；行为类改动需要实机证据，纯文档 PR 用 `Closes` 并由独立 Reviewer 判定无行为变更。

## License

MIT，见 [LICENSE](./LICENSE)。本项目 fork 自 [andersonlucasg3/dilink-auto-android](https://github.com/andersonlucasg3/dilink-auto-android)，原始版权归 Anderson Lucas；感谢 upstream 与所有贡献者。
