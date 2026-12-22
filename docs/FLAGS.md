> 这是什么：仓库开关登记表，每个开关一行，六列固定（PIPE-FLAG-007）。表头以规范库模板为准，列名逐字不得改写。
> 谁写与何时更新：开关引入时由 Implementer 登记；到期转正或删除后更新 `status` 并写下关闭依据（PIPE-FLAG-008）。
> `status` 只取三者之一：`active`（在用）、`graduated`（已转正）、`removed`（已删除）。
> 当前登记的是代码内真实存在、默认可关闭的开关；密钥/环境变量（`AMAP_KEY`、`RELEASE_*`）不是开关，不登记。

| flag | owner | issue | due | default | status |
|---|---|---|---|---|---|
| ALLOW_DEBUG_SIGNED_RELEASE | ID-VerNe | - | 2027-02-02 | off | active |
| probe.force | ID-VerNe | #188 | 2027-02-02 | off | active |

## 归类口径（2026-12-05）

PIPE-FLAG-001 登记表只收「可改变运行时 / 构建行为的真开关」；下列三类不登记。每条附代码 `文件:行号` 依据。

### 必须登记（真开关）

| 类别 | 示例 | 代码依据 |
|---|---|---|
| 签名闸门 | `ALLOW_DEBUG_SIGNED_RELEASE` | `app-client/build.gradle.kts:50`（env 闸门，`== "1"` 才放行）；`app-server/build.gradle.kts:60` 同名闸门 |
| 构建期探针开关 | `probe.force`（`-Pprobe.force=true` → `BuildConfig.PROBE_FORCE`） | `app-server/build.gradle.kts:22-23`；消费点 `app-server/.../probe/BydVehicleProbe.kt:732`（`ENABLED = BuildConfig.DEBUG || BuildConfig.PROBE_FORCE`） |

### 不登记（产品持久偏好）

| 项 | 说明 | 代码依据 |
|---|---|---|
| `dev_mode` | 桌面端 `config.json` 持久化的用户设置（是否允许走本机 adb 部署），是产品偏好而非临时特性开关 | `protocol-core/.../AppPrefs.kt:33`（`DEV_MODE = "dev_mode"`） |
| `log_enabled` | 设置页持久化的诊断日志开关（用户偏好，经 `DataMsg.LOG_TOGGLE` 下发车机） | `protocol-core/.../AppPrefs.kt:21`（`LOG_ENABLED = "log_enabled"`）；消费点 `app-client/.../FileLog.kt:106` |
| `text_input_enabled` | 车机文本输入桥持久化偏好（默认开；关闭后握手不宣告 `FEATURE_TEXT_INPUT`、手机不切无 UI IME、车机不显示输入条入口）；当前暂无设置页 UI，消费点为握手 request 构造 | `app-server/.../CarPrefs.kt:81-88`（`textInputEnabledFlow` / `textInputEnabled`）；键名 `protocol-core/.../AppPrefs.kt:51`（`TEXT_INPUT_ENABLED = "text_input_enabled"`） |

### 不登记（诊断 / 路由环境变量）

| 项 | 说明 | 代码依据 |
|---|---|---|
| `DILINK_DESKTOP_HOME` | 数据目录覆盖（便携模式 / 测试），属路径路由而非行为开关 | `app-desktop/.../config/DesktopPaths.kt:20`（`HOME_ENV`）、`:23`（`System.getenv`） |
| `DILINK_ADB` | adb 可执行文件绝对路径覆盖（SDK 未进 PATH 时使用） | `app-desktop/.../deploy/ProcessAdbRunner.kt:141`（`System.getenv("DILINK_ADB")`） |
| `DILINK_DEV_MODE=1` | `--probe` 模式下的 adb 部署闸门，属诊断探针通道，非交付控制面 | `app-desktop/.../ProbeRunner.kt:87`（`System.getenv("DILINK_DEV_MODE") != "1"` 拒绝部署） |

### 不登记（密钥 / 签名材料）

| 项 | 说明 | 代码依据 |
|---|---|---|
| `AMAP_KEY` / `amap.key` | 地图密钥；优先级 `-P amap.key` > `local.properties` > 环境变量 `AMAP_KEY` | `app-server/build.gradle.kts:26-40` |
| `RELEASE_KEYSTORE_FILE` / `RELEASE_KEYSTORE_PASSWORD` / `RELEASE_KEY_PASSWORD` / `RELEASE_KEY_ALIAS` | 正式签名材料；按安全要求只在发布者本机与 CI secrets，不进仓库，不是行为开关 | `app-client/build.gradle.kts:42-56` |

### 取值约束（spec/00 §4.11，逐字抄录，不得改写）

| 列 | 含义 | 取值约束 |
|---|---|---|
| `flag` | 开关名 | 与代码内配置项 / build flag / 远程开关名一致 |
| `owner` | 负责人 | `<name>` |
| `issue` | 引入 issue | `#<N>` 或 `-` |
| `due` | 到期日 | `YYYY-MM-DD`，默认引入后 60 天（PIPE-FLAG-003） |
| `default` | 默认值 | `on` / `off` |
| `status` | 状态 | `active` / `graduated` / `removed` |
