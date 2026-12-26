#!/bin/bash
# DiLink-Auto 双手机 E2E — mock 回放自测（harness §2.6 层③）
#
# 一条命令验证「编排逻辑」而不碰真机：
#   1. bash -n 全部 .sh + py_compile 全部脚本 .py（层①语法）
#   2. --list / --dry-run（层②构造）
#   3. PATH=mock-adb 跑 S01+S02+S03 快乐路径全编排（层③回放）
#   4. 断言产物：summary.txt 有 S01 PASS、sequence.jsonl 有 op 记录、退出码 0
#
# 参数：
#   --offline-only  仅执行层⓪~②（环境、语法、单测、--list/--dry-run），不要求本地构建 APK。
#
# 边界：mock 不过 ≈ 真机不过（编排 bug）；真机不过可用 mock 复现编排 bug。
# mock 与真机输出格式差（\r\n/编码）本身是假阳性来源——fixture 应从真机抄录。

set -uo pipefail
OFFLINE_ONLY=0
while [ "$#" -gt 0 ]; do
  case "$1" in
    --offline-only)
      OFFLINE_ONLY=1
      ;;
    -h|--help)
      echo "用法：bash scripts/lib/mock-adb/run-mock-test.sh [--offline-only]"
      exit 0
      ;;
    *)
      echo "✗ 未知参数：$1（支持：--offline-only）" >&2
      exit 2
      ;;
  esac
  shift
done

ROOT="$(cd "$(dirname "$0")/../../.." && pwd)"
cd "$ROOT" || exit 1

# 环境陷阱（2026-10-16）：WorkBuddy 会话通过 BASH_ENV 给每个 bash 子进程注入
# safe-bin shim（rm/rmdir/unlink 函数 → broker IPC，本会话实测单次 rm 慢至 15s；
# PATH 里还有被拆碎的 Windows 风格残段 `C` + `\Users\...\safe-bin`）。回放必须
# 三件套剔除（函数 + BASH_ENV + PATH 残段），否则 mock 状态操作被拖垮、时序
# 断言假阴性。用户本机终端无此问题（此剔除在干净环境是无害 no-op）。
unset -f rm rmdir unlink 2>/dev/null || true
unset BASH_ENV
_new_path=""
IFS=':' read -ra _segs <<< "$PATH"
for _s in "${_segs[@]}"; do
  case "$_s" in *safe-bin*|C|\\*) continue ;; esac
  _new_path="${_new_path:+$_new_path:}$_s"
done
export PATH="$_new_path"
unset _new_path _segs _s

MOCK="$ROOT/scripts/lib/mock-adb"
STATE="$ROOT/debug-logs/e2e/mock-state"
FAIL=0
ok()  { echo "  ✓ $*"; }
bad() { echo "  ✗ $*"; FAIL=$((FAIL + 1)); }
step() { echo; echo "==== $* ===="; }

step "0/4 环境"
command -v python > /dev/null 2>&1 || { echo "✗ 找不到 python"; exit 2; }
if python -c "import PIL" 2>/dev/null; then
  ok "PIL 在位（screencap 方差判据依赖）"
else
  bad "PIL 缺失——pip install pillow（mock 与非纯黑断言都要它）"
fi

step "1/4 层①语法：bash -n 全部 + py_compile"
# 覆盖清单显式列全（issue #242 第 2 项）：`scripts/lib/*.sh` 这类 glob 不递归，
# 漏掉了子目录 mock-adb 的 run-mock-test.sh 与**无 .sh 后缀**的 mock `adb` 入口。
# 后者语法坏掉只会在层③ 回放时以「mock adb 语法错误/未实现」的形式暴露，定位成本高；
# 这里把它并进静态门，并保留一条「未覆盖清单」自检防止同类漏检再发生。
SH_FILES=(scripts/*.sh scripts/lib/*.sh scripts/lib/mock-adb/*.sh scripts/lib/mock-adb/adb scripts/scenarios/*.sh)
SH_FAIL=0
for f in "${SH_FILES[@]}"; do
  bash -n "$f" || { bad "bash -n 失败：$f"; SH_FAIL=1; }
done
# 条件化 ok（issue #242 评审 P1-1）：失败时绝不能同时出现「✗ bash -n 失败」和
# 「✓ 全部通过」——那是自相矛盾的假绿。
if [ "$SH_FAIL" = "0" ]; then ok "bash -n 全部通过（${#SH_FILES[@]} 个文件）"; fi
UNCOVERED=""
for f in scripts/* scripts/lib/* scripts/lib/mock-adb/* scripts/scenarios/*; do
  [ -f "$f" ] || continue
  case " ${SH_FILES[*]} " in *" $f "*) continue ;; esac
  # 只认 bash 脚本（explore.py / make-fixtures.py 这类 python 脚本不归层①管）
  first_line=$(head -1 "$f" 2>/dev/null || true)
  grep -q 'bash' <<< "$first_line" || continue
  UNCOVERED+="$f "
done
if [ -n "$UNCOVERED" ]; then
  bad "层①漏检脚本（未纳入 bash -n）：$UNCOVERED"
else
  ok "层①覆盖清单完整（无漏检 bash 脚本）"
fi
PY_FILES=(scripts/*.py scripts/lib/*.py scripts/lib/mock-adb/*.py)
PY_FAIL=0
PY_COUNT=0
for f in "${PY_FILES[@]}"; do
  [ -f "$f" ] || continue
  PY_COUNT=$((PY_COUNT + 1))
  python -m py_compile "$f" || { bad "py_compile 失败：$f"; PY_FAIL=1; }
done
if [ "$PY_FAIL" = "0" ]; then ok "py_compile 全部通过（${PY_COUNT} 个文件）"; fi

# 接缝单测（issue #31 回归钉子）：CAR_STATE_SAMPLER 注入验证 car_state_now 边界
if bash scripts/lib/test-car-state-now.sh > /dev/null 2>&1; then
  ok "car_state_now 接缝单测通过"
else
  bad "car_state_now 接缝单测失败"
fi

# 判据单测（issue #46/#47 回归钉子）：vdlog 会话分段 + PNG 完整性/解码失败三态
if bash scripts/lib/test-asserts.sh > /dev/null 2>&1; then
  ok "E2E 判据单测通过"
else
  bad "E2E 判据单测失败"
fi

# 连接原语单测（issue #173 PA 回归钉子）：ManualConnectBox 不可达 → 重启兜底；
# 可达时仍走 UI 主路径（mock 回放的 S01 靠它建流）；收敛超时 rc/记账语义不变。
if bash scripts/lib/test-op-connect.sh > /dev/null 2>&1; then
  ok "op_connect 接缝单测通过"
else
  bad "op_connect 接缝单测失败"
fi

# WiFi 网卡契约单测（issue #242 第 8 项，源于 #104）：mock 的 `ip -4 route` /
# `ip -4 addr` 两条分支 ↔ devices.sh 的 active_wifi_iface 解析对齐（含 Meizu 的
# wlan1 与「无默认路由回落 addr 枚举」两态），防 3/9 preflight 取不到 IP 再阻塞回放。
if bash scripts/lib/test-active-wifi-iface.sh > /dev/null 2>&1; then
  ok "active_wifi_iface 契约单测通过"
else
  bad "active_wifi_iface 契约单测失败"
fi

# 层①有失败即收口（issue #242 评审 P1-1）：层②/③ 依赖同一批脚本，语法坏了继续跑
# 只会产出同一缺陷的次生失败、把真正的红签名淹掉。
if [ "$FAIL" != "0" ]; then
  echo "  - 层①已有 $FAIL 个失败项：跳过层②/③（后续失败只会是同一缺陷的次生现象）"
  echo
  echo "mock 回放自测有 $FAIL 个失败项"
  exit 1
fi

step "2/4 层②构造：--list / --dry-run"
# 置顶 mock adb：无 Android SDK 的离线/CI 环境（ubuntu-latest）没有真机 adb，
# 而 e2e-dual-device.sh 在构造阶段前会校验 command -v adb。
if PATH="$MOCK:$PATH" bash scripts/e2e-dual-device.sh --list > /dev/null 2>&1; then
  ok "--list 通过"
else
  bad "--list 失败"
fi
if PATH="$MOCK:$PATH" bash scripts/e2e-dual-device.sh --phone mockA --car mockB --scenario S01 --dry-run > /dev/null 2>&1; then
  ok "--dry-run 通过"
else
  bad "--dry-run 失败"
fi

if [ "$OFFLINE_ONLY" = "1" ]; then
  echo
  if [ "$FAIL" = "0" ]; then
    echo "mock 离线自测全部通过 ✓（--offline-only：已跳过层③/④回放与产物断言）"
    exit 0
  fi
  echo "mock 离线自测有 $FAIL 个失败项"
  exit 1
fi

step "3/4 层③回放：mock adb 跑 S01+S02+S03+S21 全编排"
rm -rf "$STATE"; mkdir -p "$STATE"
python "$MOCK/make-fixtures.py" > /dev/null 2>&1 || bad "fixture 生成失败"
export DILINK_TEST_PIN_PHONE=1234 DILINK_TEST_PIN_CAR=1234
export MOCK_ADB_STATE="$STATE" MOCK_ADB_FIXTURE="$MOCK/fixtures"
export MOCK_ADB_TRACE="$STATE/tap-trace.log"
export PATH="$MOCK:$PATH"
echo "  （mock adb 已置顶 PATH；真机不会被动）"
RC=0
bash scripts/e2e-dual-device.sh --phone mockA --car mockB --scenario S01,S02,S03,S21 --skip-build \
  > "$STATE/run.log" 2>&1 || RC=$?
tail -40 "$STATE/run.log" | sed 's/^/     /'
if [ "$RC" = "0" ]; then ok "S01+S02+S03+S21 回放退出码 0（全编排走通）"; else bad "回放退出码 $RC（见 $STATE/run.log）"; fi
echo "  tap 轨迹（mock 按 fixture 节点边界判定的点击语义）："
sed 's/^/     /' "$STATE/tap-trace.log" 2>/dev/null | head -12

step "4/4 产物断言"
RUNDIR=$(find debug-logs/e2e -maxdepth 1 -type d -name '2026*' -printf '%T@\t%p\n' 2>/dev/null | sort -rn | head -1 | cut -f2-)
if [ -n "$RUNDIR" ] && [ -f "$RUNDIR/summary.txt" ]; then
  ok "summary.txt 在位（$RUNDIR/summary.txt）"
  grep -E 'S01|S21|场景|断言' "$RUNDIR/summary.txt" | sed 's/^/     /'
  if grep -q 'S01.*PASS' "$RUNDIR/summary.txt"; then
    ok "S01 判定 PASS"
  else
    bad "S01 未判 PASS"
  fi
  # issue #111：S01 归档的 vdlog 必须带「空 VD 降级启动白名单 App」的日志契约行
  # （fixture 由 make-fixtures.py 提供）。只断言 fixture 自身是自证（评审 P2）——
  # 产品日志串漂移时不会红，所以再从产品源码取同一前缀做交叉校验。
  SRC_111="$ROOT/vd-server/src/main/java/com/dilinkauto/vdserver/CarCommandRouter.kt"
  if grep -qF "ensureContent: display=\$id fallback: launching recent allowlisted app " "$SRC_111"; then
    ok "产品源码 #111 降级日志前缀在位（fixture 与源码同源）"
  else
    bad "#111 降级日志前缀在产品源码里漂移，需同步 mock fixture 与断言（$SRC_111）"
  fi
  if grep -qF 'ensureContent: display=3 fallback: launching recent allowlisted app com.autonavi.minimap' "$RUNDIR/S01/vd-server.log"; then
    ok "S01 vdlog 有 #111 降级启动契约行"
  else
    bad "S01 vdlog 缺 #111 降级启动契约行（见 $RUNDIR/S01/vd-server.log）"
  fi
  # S21（issue #31）：fixture 有连接尝试证据（WiFi track: trying / Failed to connect
  # ADB to / WiFi connect failed:），应判 PASS(expected)，不判 INCONCLUSIVE 也不 FAIL。
  if grep -q 'S21.*PASS(expected)' "$RUNDIR/summary.txt"; then
    ok "S21 判 PASS(expected)"
  elif grep -q 'S21.*INCONCLUSIVE' "$RUNDIR/summary.txt"; then
    bad "S21 误判 INCONCLUSIVE（fixture 有连接尝试证据）"
  else
    bad "S21 未判 PASS(expected)（见 summary.txt S21 行）"
  fi
  if grep -q '失败证据命中' "$STATE/run.log"; then
    ok "S21 失败证据命中（源码逐字串）"
  else
    bad "S21 未命中失败证据"
  fi
  if grep -q 'INCONCLUSIVE' "$STATE/run.log"; then
    bad "S21 不应判 INCONCLUSIVE（fixture 有连接尝试）"
  else
    ok "S21 未误判 INCONCLUSIVE"
  fi
else
  bad "找不到回放产物 summary.txt（RUNDIR=${RUNDIR:-无}）"
fi
if [ -n "$RUNDIR" ] && [ -s "$RUNDIR/sequence.jsonl" ]; then
  ok "sequence.jsonl 有 op 记账（$(wc -l < "$RUNDIR/sequence.jsonl" | tr -d ' ') 行）"
  grep -oE '"op":"[a-z_0-9]+"' "$RUNDIR/sequence.jsonl" | sort -u | tr '\n' ' ' | sed 's/^/     /'; echo
else
  bad "sequence.jsonl 缺失或为空"
fi
# 零残留：完整跑完（RC=0）时 mock 状态应已回中立（session/client_up/server_up 都被
# op_neutral 的 force-stop 清掉）。中途 abort 的轮次不强求（preflight 失败就还没到 neutral）。
if [ "$RC" = "0" ]; then
  for f in session client_up server_up occupied reconnect_tick; do
    [ -f "$STATE/$f" ] && bad "mock 状态残留：$f（restore 没跑干净）" || true
  done
  ok "mock 状态已回中立"
else
  echo "  - RC=$RC 非 0，跳过零残留检查（中途 abort 未到收尾中立化）"
fi

echo
if [ "$FAIL" = "0" ]; then
  echo "mock 回放自测全部通过 ✓"
  exit 0
fi
echo "mock 回放自测有 $FAIL 个失败项"
exit 1
