> 这是什么：仓库开关登记表，每个开关一行，六列固定（PIPE-FLAG-007）。表头以规范库模板为准，列名逐字不得改写。
> 谁写与何时更新：开关引入时由 Implementer 登记；到期转正或删除后更新 `status` 并写下关闭依据（PIPE-FLAG-008）。
> `status` 只取三者之一：`active`（在用）、`graduated`（已转正）、`removed`（已删除）。
> 当前登记的是代码内真实存在、默认可关闭的开关；密钥/环境变量（`AMAP_KEY`、`RELEASE_*`）不是开关，不登记。

| flag | owner | issue | due | default | status |
|---|---|---|---|---|---|
| ALLOW_DEBUG_SIGNED_RELEASE | ID-VerNe | - | 2027-02-02 | off | active |
| probe.force | ID-VerNe | #188 | 2027-02-02 | off | active |
| car_auto_update | ID-VerNe | #392 | 2027-02-23 | off | active |

## 归类口径（2026-12-26 复核）

PIPE-FLAG-001 登记表只收「可改变运行时 / 构建行为的真开关」；下列三类不登记。每条附代码 `文件:行号` 依据。

### 判定规则

一条配置项先依次回答三个问题，命中任一「不登记」类即不进登记表；都不命中、且默认可关闭并改变运行时 / 构建行为的特性闸门，才是必须登记的真开关：

1. **产品持久偏好**：是否由设置页 / 配置文件持久化的用户选择（功能偏好、诊断日志开关等）？→ 用户偏好，随产品交付，不做到期转正 / 删除跟踪，**不登记**。
2. **诊断 / 路由环境变量**：是否只在诊断、部署、测试通道使用的环境变量（数据目录、可执行文件路径覆盖、探针闸门等）？→ 部署路由，非交付控制面，**不登记**。
3. **密钥 / 签名材料**：是否密钥、口令、keystore 或签名别名等敏感材料？→ 安全材料，不是行为开关，**不登记**（也不入库）。

**真开关判据**：默认可关闭、改变运行时 / 构建行为、需要按到期日跟踪转正或删除的特性闸门 → 必须登记（PIPE-FLAG-001）。

### 反例

| 易误判为「真开关」（实际不登记） | 依据类别 | 代码锚点 |
|---|---|---|
| `dev_mode` | 产品持久偏好（车机/桌面端用户设置） | `protocol-core/.../AppPrefs.kt:42` |
| `log_enabled` | 产品持久偏好（诊断日志开关，用户选择） | `protocol-core/.../AppPrefs.kt:21`；消费点 `app-client/.../FileLog.kt:111-112` |
| `text_input_enabled` | 产品持久偏好（车机文本输入桥偏好，默认开） | `app-server/.../service/CarPrefs.kt:86-94`；键名 `protocol-core/.../AppPrefs.kt:60` |
| `DILINK_DIAG_PTS` / `/sdcard/DiLinkAuto/diag_pts` | 诊断 / 路由环境变量与标记文件（PTS 诊断采样开关，默认关） | `vd-server/.../PtsDiagFlag.kt:13,20-24`；`PipelineServer.kt:119-120,1537-1549`；`GlPipeline.kt:58-60,231,393` |
| `DILINK_DESKTOP_HOME` | 诊断 / 路由环境变量（数据目录覆盖） | `app-desktop/.../config/DesktopPaths.kt:20,23` |
| `DILINK_ADB` | 诊断 / 路由环境变量（adb 路径覆盖） | `app-desktop/.../deploy/ProcessAdbRunner.kt:141` |
| `DILINK_DEV_MODE=1` | 诊断 / 路由环境变量（探针部署闸门） | `app-desktop/.../ProbeRunner.kt:88` |
| `AMAP_KEY` / `amap.key` | 密钥 / 签名材料（地图密钥） | `app-server/build.gradle.kts:26-40` |
| `RELEASE_KEYSTORE_FILE` 等 `RELEASE_*` | 密钥 / 签名材料（正式签名材料） | `app-client/build.gradle.kts:37-54` |

| 易误判为「不登记」（实际必须登记） | 依据类别 | 代码锚点 |
|---|---|---|
| `ALLOW_DEBUG_SIGNED_RELEASE` | 签名闸门（env 闸门，`== "1"` 才放行） | `app-client/build.gradle.kts:45`；`app-server/build.gradle.kts:60` |
| `probe.force` | 构建期探针开关（`-Pprobe.force=true` → `BuildConfig.PROBE_FORCE`） | `app-server/build.gradle.kts:22-23`；消费点 `app-server/.../probe/BydVehicleProbe.kt:732` |
| `car_auto_update` | 运行期特性闸门（握手发现车机版本落后时自动推送内嵌车机包，默认关） | `protocol-core/.../AppPrefs.kt:36`；消费点 `app-client/.../service/ConnectionService.kt:1054,1065`、`CarAutoUpdatePolicy.kt:10` |

### 必须登记（真开关）

| 类别 | 示例 | 代码依据 |
|---|---|---|
| 签名闸门 | `ALLOW_DEBUG_SIGNED_RELEASE` | `app-client/build.gradle.kts:45`（env 闸门，`== "1"` 才放行）；`app-server/build.gradle.kts:60` 同名闸门 |
| 构建期探针开关 | `probe.force`（`-Pprobe.force=true` → `BuildConfig.PROBE_FORCE`） | `app-server/build.gradle.kts:22-23`；消费点 `app-server/.../probe/BydVehicleProbe.kt:732`（`ENABLED = BuildConfig.DEBUG || BuildConfig.PROBE_FORCE`） |
| 运行期特性闸门 | `car_auto_update`（默认关） | `protocol-core/.../AppPrefs.kt:36`（`CAR_AUTO_UPDATE = "car_auto_update"`）；消费点 `app-client/.../service/ConnectionService.kt:1054,1065`、`CarAutoUpdatePolicy.kt:10` |

### 不登记（产品持久偏好）

| 项 | 说明 | 代码依据 |
|---|---|---|
| `dev_mode` | 车机/桌面端持久化的用户设置（是否走 TCP ADB / 本机 adb 部署），是产品偏好而非临时特性开关 | `protocol-core/.../AppPrefs.kt:42`（`DEV_MODE = "dev_mode"`）；`app-server/.../service/CarPrefs.kt:56-64` |
| `log_enabled` | 设置页持久化的诊断日志开关（用户偏好，经 `DataMsg.LOG_TOGGLE` 下发车机） | `protocol-core/.../AppPrefs.kt:21`（`LOG_ENABLED = "log_enabled"`）；消费点 `app-client/.../FileLog.kt:111-112` |
| `audio_enabled` | 车机音频镜像持久化偏好（默认开；握手构造与 9640 绑定门读取） | `protocol-core/.../AppPrefs.kt:56`（`AUDIO_ENABLED = "audio_enabled"`）；`app-server/.../service/CarPrefs.kt:72-80` |
| `text_input_enabled` | 车机文本输入桥持久化偏好（默认开；关闭后握手不宣告 `FEATURE_TEXT_INPUT`、手机不切无 UI IME、车机不显示输入条入口）；当前暂无设置页 UI，消费点为握手 request 构造 | `app-server/.../service/CarPrefs.kt:86-94`（`textInputEnabledFlow` / `textInputEnabled`）；键名 `protocol-core/.../AppPrefs.kt:60`（`TEXT_INPUT_ENABLED = "text_input_enabled"`） |
| `vd_area_tier` | 车机 VD 合成面积档位偏好（`AUTO` / `COMPAT_2560`，默认 `AUTO`；握手构造时读取） | `protocol-core/.../AppPrefs.kt:51`（`VD_AREA_TIER = "vd_area_tier"`）；`app-server/.../service/CarPrefs.kt:146-157` |
| `theme_mode` | 车机昼夜主题模式偏好（`AUTO` / `LIGHT` / `DARK`，默认 `AUTO`） | `protocol-core/.../AppPrefs.kt:63`（`THEME_MODE = "theme_mode"`）；`app-server/.../service/CarPrefs.kt:164-177` |
| `update_auto_check` | 手机端设置页「启动时自动检查更新」开关（产品持久偏好，默认开；每 6 小时最多检查一次，手动检查绕过） | 键名 `protocol-core/.../AppPrefs.kt:31`（`UPDATE_AUTO_CHECK`）；消费点 `app-client/.../service/UpdateManager.kt:171-176,205-210` |
| `update_auto_download` | 手机端设置页「发现新版本后自动下载」开关（产品持久偏好，默认开；只自动下载与校验，安装始终由用户点击触发） | 键名 `protocol-core/.../AppPrefs.kt:32`（`UPDATE_AUTO_DOWNLOAD`）；消费点 `app-client/.../service/UpdateManager.kt:178-183,234` |

### 不登记（诊断 / 路由环境变量）

| 项 | 说明 | 代码依据 |
|---|---|---|
| `DILINK_DIAG_PTS` / `/sdcard/DiLinkAuto/diag_pts` | `vd-server` 一次性 PTS 单调性诊断采样开关（默认关）；`GlPipeline` 按周期节拍缓存 `flagCheck()` 结果，且 `evaluateDiagFlag` 在 `DILINK_DIAG_PTS` 非空白时短路跳过标记文件 I/O（#448），属纯诊断通道 | `vd-server/.../PtsDiagFlag.kt:13,20-24`；`PipelineServer.kt:119-120,383-386,1537-1549`；`GlPipeline.kt:58-60,231,393` |
| `DILINK_TEARDOWN_TRACE` | `vd-server` 退出清理阶段诊断日志开关（默认开，`=0` 关闭），属诊断通道 | `vd-server/.../PipelineServer.kt:377` |
| `DILINK_DUMP_FRAME` / `DILINK_DUMP_FRAME_AT` | 桌面端解码帧转储诊断路径与目标帧序号（未设则关闭） | `app-desktop/.../video/FrameDumper.kt:16-17` |
| `DILINK_DESKTOP_HOME` | 数据目录覆盖（便携模式 / 测试），属路径路由而非行为开关 | `app-desktop/.../config/DesktopPaths.kt:20`（`HOME_ENV`）、`:23`（`System.getenv`） |
| `DILINK_ADB` | adb 可执行文件绝对路径覆盖（SDK 未进 PATH 时使用） | `app-desktop/.../deploy/ProcessAdbRunner.kt:141`（`System.getenv("DILINK_ADB")`） |
| `DILINK_DEV_MODE=1` | `--probe` 模式下的 adb 部署闸门，属诊断探针通道，非交付控制面 | `app-desktop/.../ProbeRunner.kt:88`（`System.getenv("DILINK_DEV_MODE") != "1"` 拒绝部署） |

### 不登记（密钥 / 签名材料）

| 项 | 说明 | 代码依据 |
|---|---|---|
| `AMAP_KEY` / `amap.key` | 地图密钥；优先级 `-P amap.key` > `local.properties` > 环境变量 `AMAP_KEY` | `app-server/build.gradle.kts:26-40` |
| `RELEASE_KEYSTORE_FILE` / `RELEASE_KEYSTORE_PASSWORD` / `RELEASE_KEY_PASSWORD` / `RELEASE_KEY_ALIAS` | 正式签名材料；按安全要求只在发布者本机与 CI secrets，不进仓库，不是行为开关 | `app-client/build.gradle.kts:37-54`；`app-server/build.gradle.kts:53-68` |
| `DILINK_AUTH_TOKEN` / `DILINK_LIFECYCLE_TOKEN` | `vd-server` 每会话运行时认证令牌（`VdSessionAuth.ENV_AUTH_TOKEN` / `VdLifecycle.ENV_LIFECYCLE_TOKEN`），由部署方按会话生成并注入，属安全材料而非开关 | `protocol-core/.../VdSessionAuth.kt:29`、`VdLifecycle.kt:25`；`vd-server/.../PipelineServer.kt:416,778` |

### 取值约束（spec/00 §4.11，逐字抄录，不得改写）

| 列 | 含义 | 取值约束 |
|---|---|---|
| `flag` | 开关名 | 与代码内配置项 / build flag / 远程开关名一致 |
| `owner` | 负责人 | `<name>` |
| `issue` | 引入 issue | `#<N>` 或 `-` |
| `due` | 到期日 | `YYYY-MM-DD`，默认引入后 60 天（PIPE-FLAG-003） |
| `default` | 默认值 | `on` / `off` |
| `status` | 状态 | `active` / `graduated` / `removed` |
