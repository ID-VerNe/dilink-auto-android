# 车况助手 V1.5.6 反编译分析：BYD 车辆数据读取与写入

> 来源：[issue #277](https://github.com/ID-VerNe/dilink-auto-android/issues/277)（2026-11-21）。
> 纯静态反编译结论，APK 未执行；用于佐证 #188（读权限）、指导 #189 / #280（转速 chip）选型、约束 #278（空调写链路）参数。
> 过程方案与被推翻的早期推演见本地 `.plan/issue-188-189-vehicle-data.md`（`.plan/` 不入库），本文件只保留稳定结论。

## 1. 分析对象与口径

| 项 | 值 |
|---|---|
| APK | `车况助手 - vV1.5.6.apk`（本地 `.reference/` 目录，不入库） |
| SHA-256 | `e5f13ac1726207730122c1eac008cc75a5e6ba3e9ff10f24934be0a30673c1f9` |
| 包 | `com.huawei.carstatushelper` V1.5.6（versionCode 53），minSdk 25 / targetSdk 33 |
| 工具 | rea 6.10.1 CLI + jadx-headless-mcp 0.7.1（`inspect-android-package/class/method`），1305 类 / 1122 资源 |
| 限制 | APK 未执行；方法名经 R8 混淆（`o/p/q/r/s`、`b2.c.W` 等），定位用 `类#方法`，证据链以 APK 摘要钉死 |

## 2. 权限与签名层

- manifest 声明 52 个权限，其中约 45 个 `BYDAUTO_*`：POWER / AC / BODYWORK / CHARGING / DOOR_LOCK / ENGINE / GEARBOX / INSTRUMENT / LIGHT / RADAR / TYRE / ADAS / COLLISION / SPEED / STATISTIC / ENERGY 等的 COMMON / GET / SET 全套，含大量写权限。
- `MainActivity.onCreate` 启动门禁检查 7 个权限（静态数组 `SplashActivity.<clinit>`），任一未授予则 Toast「车辆权限不足，无法获取车辆数据」后 return：
  `BYDAUTO_BODYWORK_COMMON` / `BYDAUTO_AC_COMMON` / `BYDAUTO_PANORAMA_COMMON` / `BYDAUTO_PANORAMA_GET` / `BYDAUTO_SETTING_COMMON` / `BYDAUTO_INSTRUMENT_COMMON` / `BYDAUTO_DOOR_LOCK_COMMON`。
- 实际授权来自 BYD 自家证书（与 `/system/framework/AutoPermission/AutoPermission.apk` 同指纹 `0c9b0917…`），不是 AOSP 平台签名；详见 #188 的 2026-11-20 实车结论。

## 3. 设备初始化与生命周期（MainActivity）

- `onCreate`：11 个设备 `BYDAutoXXXDevice.getInstance(this)`（bodywork / statistic / speed / energy / engine / ac / gearbox / charging / tyre / setting / instrument），每个设备 `registerListener(...)`。
- `<init>`：11 个监听器字段集中构造（混淆类 `com.huawei.carstatushelper.b~k` + `MainActivity$9`）。
- `onDestroy`：11 个设备逐一 `unregisterListener(...)`，生命周期管理完整。

## 4. 读值主路：反射 raw FID，绕过 typed getter（`b2.c#W`）

```java
public static int W(BYDAutoEngineDevice dev, int fid) {
    if (dev == null) return 0;
    try {
        Class<?> cls = Class.forName("android.hardware.bydauto.AbsBYDAutoDevice");
        Method m = cls.getDeclaredMethod("get", int.class, int.class);
        m.setAccessible(true);
        return (Integer) m.invoke(dev, 1012, fid);   // deviceType=1012 硬编码
    } catch (...) { return 0; }
}
```

- 生产代码**不走 `getEngineSpeed()` typed getter**，全部转速 / 电机转速读值走反射 `AbsBYDAutoDevice.get(1012, fid)`。
- typed getter 首行的 `mContext.enforceCallingOrSelfPermission(ENGINE_GET_PERM)` 应用侧检查在这条路径上不生效。
- 动机无法从字节码证实（该 App 有 BYD 签名，并不缺权限）；可观察事实是：**GB FID（282066952）没有 typed getter 封装，要读它只能走 raw 通道**。

## 5. 转速取值策略：GB FID 优先 + `(0, 8000]` 钳制

`MainActivity#s` 与 `floating.e#a` 两处实现一字不差：

```java
int rpm   = W(dev, 339738642);   // ENGINE_SPEED      0x14400012
int rpmGb = W(dev, 282066952);   // ENGINE_SPEED_GB   0x10D00008
int warn  = W(dev, 339738655);   // ENGINE_SPEED_WARNING 0x1440001F

if (rpmGb > 0 && rpmGb <= 8000) rpm = rpmGb;   // ① GB 优先
else if (rpm <= 0 || rpm > 8000) rpm = 0;      // ② 哨兵/越界归零：8191、65535 等
```

结论：无效值判定应吸收「`<= 0`、`> 8000` 一律视为无效」；`8191`、`65535` 属于被该分支归零的取值。发动机通道读到 `1` 时**不会**被这个分支归零（`1` 落在 `(0, 8000]` 内）；`== 1 → 0` 只出现在前电机 FID（见 §6），是否也适用于发动机通道尚无实车证据，列入 §12 待验证。

## 6. FID 语义表（devType = 1012）

| FID | 含义 |
|---|---|
| 339738642 (0x14400012) | ENGINE_SPEED（非 GB） |
| 282066952 (0x10D00008) | ENGINE_SPEED_GB（国标，**取值优先**） |
| 339738655 (0x1440001F) | ENGINE_SPEED_WARNING（报警值；参考 App 语义。发动机转速 typed getter 通道 `getEngineSpeed()`（读 0x14400012）仍在采集，本仓探针未单独 raw 读取此 warning FID） |
| 1141899272 (0x44100008) | 前电机转速（`==1` 归零，`abs` 后展示；探针 `FID_MOTOR_FRONT`，`BydVehicleProbe.kt:767`） |
| 1141899288 (0x44100018) | 前电机备用位（参考 App 语义，当前探针未采集） |
| 621805576 (0x25100008) | 后电机转速（`abs` 后展示；探针 `FID_MOTOR_REAR`，`BydVehicleProbe.kt:770`） |
| 621805592 (0x25100018) | 后电机备用位（`>0 && <65535` 才认；参考 App 语义，当前探针未采集） |

## 7. 刷新机制：车速回调驱动

- engine 监听器 `j#onEngineSpeedChanged` 的 MainActivity 分支只调空 `super`——**注册了，但主界面不靠它更新转速**。
- 真正的持续刷新源是车速监听器 `b#onSpeedChanged(double)`：每次车速回调顺带：
  1. `s()` 重拉转速（双 FID）；
  2. `r()` 拉功率；
  3. raw FID `1141899272` 前电机转速；
  4. raw FID `621805576` 后电机转速。
- 悬浮窗同款：`floating.d#onSpeedChanged` → `e.a()` 重拉转速。
- 初始数据 `MainActivity#o`（= initAutoData）：一次性同步 getter 全量拉取（里程/能耗/档位/空调/胎压/充电…），转速例外走 raw FID。

## 8. 其他功能矩阵

| 功能 | 实现 |
|---|---|
| 悬浮窗（`service.FloatingService`，SYSTEM_ALERT_WINDOW） | 自持 5 个设备实例（speed/engine/energy/tyre/statistic）+ 各自监听器，车速回调驱动刷新 |
| 油耗统计（`FuelConsumptionStatisticsActivity`） | statistic 设备 + `SharedPreferences("init_driver_data")` 持久化基线 JSON（总里程/电耗/油耗），onResume 重读 |
| 开机自启 | `BootCompleteReceiver(BOOT_COMPLETED)` → `BootCompleteService` |
| FID 试验台（`test.ReflectTestActivity`，未导出） | 4 个 EditText 输 devType/FID 反射读值，挂 ADAS/bodywork/setting 设备——作者的 FID 语义活文档 |

## 9. 空调写操作矩阵（`floating.a`，未混淆版 `CarControlPage`）

### 9.1 结构与生命周期

- 位置：悬浮窗 ViewPager 第 2 页（`layout_floating_viewpager_item2`），5 个模式按钮 + 温度/风量 ± 4 个按钮。
- 权限门槛：初始化只查 `BYDAUTO_AC_GET`（`FloatingService.onCreate` 内 `f.a(context, BydManifest.permission.BYDAUTO_AC_GET)`）；manifest 另声明 `AC_COMMON / AC_GET / AC_SET`，写权限由 SDK / 服务端 enforce。
- 初始化：`BYDAutoAcDevice.getInstance(context)` → 全量读 8 项（控制模式/开关/压缩机/除霜/循环/通风/温度/风量）→ AC 监听器（混淆类 `i`）回调灌 UI → `acDevice.registerListener(i)`；`onDestroy` 注销。
- **写后不回读，靠 listener 回调刷 UI**。

### 9.2 写矩阵（`floating.a#onClick`）

| 操作 | 调用 | 参数语义 |
|---|---|---|
| 手动/自动 | `setAcControlMode(0, 1)` ↔ `(0, 0)` | setSource=0，AUTO=0 / MANUAL=1 |
| 开/关机 | `start(0)` / `stop(0)` | 按 `getAcStartState()`（1=on/0=off）翻转 |
| A/C 压缩机 | `f.f(dev).j(1)` ↔ `.j(0)` | **全 APK 唯一走反射包装的写方法**，见 9.3 |
| 内/外循环 | `setAcCycleMode(0, 1)` ↔ `(0, 0)` | INLOOP=1 / OUTLOOP=0 |
| 通风 | `setAcVentilationState(0, 1)` ↔ `(0, 0)` | |
| 温度 ± | `setAcTemperature(1, t±1, 0, 1)` | area=主驾=1、unit=℃=1；**边界 [17,33]℃ 硬保护**，越界直接 return |
| 风量 ± | `setAcWindLevel(0, l±1)` | 上界 7 档封顶；**减到 0 = `stopRearAc(0)` + `stop(0)` 整机停**——「风量 0」的产品语义是关机 |

所有写操作**第一个参数恒为 `setSource=0`（`AC_CTRL_SOURCE_UI_KEY`）**——BYD 要求调用方声明控制来源（SDK 另有 `AC_CTRL_SOURCE_VOICE=1`），该约定不可省略。

### 9.3 `setAcCompressorMode` 是唯一走反射的写方法

- rea reference 反查（V1.5.6，1305 类）原文：`No direct DEX invoke references android.hardware.bydauto.ac.BYDAutoAcDevice.setAcCompressorMode`——零 DEX 直接调用，只存在于反射字符串常量中。
- 包装实现（`BYDAutoAcDeviceHelper#setAcCompressorMode`，混淆版 `f.f(dev).j(mode)`）：`Class.forName(...) → getDeclaredMethod("setAcCompressorMode", int, int) → setAccessible(true) → invoke`，与读转速的 `b2.c#W` 同套路；其余 8 个写方法全部 DEX 直调。
- 推断动机（**标注为推断**，字节码无法证实）：直接 invoke 一个运行时不存在的方法抛 `NoSuchMethodError`（Error 级，`catch(Exception)` 接不住 → 进程崩）；反射找不到方法抛 `NoSuchMethodException`（Exception 级，可捕获返回 0）。`setAccessible(true)` 同时兜住「方法存在但非 public」的情形。
- 副发现：除霜按钮（`defrost_mode_btn`）绑定了监听器，但 `onClick` 无对应分支（SDK 有 `setAcDefrostState(setSource, area, state)` 未接）——未完成功能，本地未混淆版与 V1.5.6 一致。

## 10. 对本仓库的影响

- **#188（读权限 spike）**：`b2.c#W` 证明反射 raw 通道是第三方生产代码的实际取值路径，与 `raw[1012]` 同型，「wrapper 可读」结论多了第二来源佐证。
- **#189 / #280（转速 chip；#189 OPEN、#280 CLOSED，2026-12-05 核对）**：
  - 数据源可选「车速回调搭车重拉」或「低频轮询 + raw FID 双读」，不必强依赖 engine 事件通道；
  - 无效值口径吸收 `<= 0 / > 8000 / 65535 → --` 规则；前电机 FID 的 `== 1 → 0` 是独立规则，发动机通道读到 `1` 是否按无效处理待实车确认（§12）；
  - 前/后电机转速与发动机转速可用不同 FID，前电机 FID 读回 `1` 时按 0 处理。
- **#278（空调写链路）**：
  - 参数约定：`setSource` 恒传 `UI_KEY(0)`；温度 `area=1, unit=1(℃)`，边界 `[17,33]`；风量 `0-7`；
  - 车况助手不检查写返回值（反例），本仓库需做写失败可见反馈；
  - **写操作的服务端校验仍是未测区域**：`BydPermissionContext` 只验证过「读」的客户端绕行，写操作是否被服务端按 uid 二次校验没有实车证据。
- **#223（已 CLOSED，2026-12-05 核对）**：探针已按建议补上 GB FID（282066952）对照同拍读取——`BydVehicleProbe.kt:193` 同拍组合 `gb=rawGetInt(..., FID_ENGINE_SPEED_GB)`，常量 `:764`（`0x10D00008`）；与非 GB 339738642 并列采集，对照行只记数据、不进 verdict 判定。#188 的读权限结论本身仍待实车（OPEN）。
- **#195（已 CLOSED）**：双 FID 兜底是第三方踩坑后的生产结论；但 2026-11-20 实车 typed getter（内部读 339738642）能读到 1111，说明「只有 GB FID 出值」不能完全解释 8191，仅作为候选解释。

## 11. 复现方式（PowerShell）

一次性环境（rea 指定版本 + 固定 SHA-256）：

```powershell
$jar = Join-Path $HOME '.local\share\rea\android\jadx-headless-mcp-0.7.1-all.jar'
Invoke-WebRequest -Uri 'https://github.com/1013503897/jadx-headless-mcp/releases/download/v0.7.1/jadx-headless-mcp-0.7.1-all.jar' -OutFile $jar
if ((Get-FileHash -Algorithm SHA256 $jar).Hash.ToLowerInvariant() -ne '6e5eacf500b64292bfb73c49797c1958f6ee44646e43e868039ae7feb573ff75') { throw 'JAR SHA-256 mismatch' }
$env:REA_JADX_MCP_JAR = $jar

# 抽查任一条结论（示例：转速取值方法）
$apk = '<repo-root>\.reference\车况助手 - vV1.5.6.apk'
npx -y rea-agents@latest inspect-android-method $apk com.huawei.carstatushelper.MainActivity s
npx -y rea-agents@latest inspect-android-method $apk b2.c W

# 空调写方法零直接调用证据（预期返回 No direct DEX invoke references …setAcCompressorMode）
npx -y rea-agents@latest trace-android-references $apk android.hardware.bydauto.ac.BYDAutoAcDevice --method-name setAcCompressorMode
```

## 12. 局限与待验证

- 纯静态分析、方法名混淆，类名/方法名会随版本变化；结论以 APK 摘要钉死，换版本需重跑。
- 「熄火时发动机 FID 返回 `0` 还是哨兵」**尚无实车证据**（#188 未决）；#280 的三态设计依赖该分叉。
- 发动机通道读到 `1` 的含义未验证：它落在 `(0, 8000]` 内，车况助手的归零分支不会处理；`== 1 → 0` 只存在于前电机 FID。实现 #189 / #280 前需实车确认发动机 `1` 是否应显示为 `--`。
- 空调写操作的服务端 uid 校验未测；首次上实车按 #278-PA 的温度档最小写操作验证。
- #195 那次同会话连续 6 次 `8191` 的状态无法复算，现有证据不足以完全解释。
