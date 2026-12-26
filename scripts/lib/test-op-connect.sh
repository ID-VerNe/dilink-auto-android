#!/bin/bash
# op_connect 接缝单测（issue #173 PA 回归钉子）
#
# 缺陷形态：竖屏超高时 ManualConnectBox 被裁 → op_connect 的 ② 分支直接 return 1，
# S01 setup 必失败；仓库里明明已有 op_reconnect（重启 app）原语却从未被调用。
#
# 本单测用「注入 UI/设备 stub + 把两个等待窗口置 0」离线回放 op_connect 的三条分支：
#   ① 按钮不可达 → 必须发起 force-stop + monkey、不碰任何输入框、收敛后 rc=0；
#   ② 按钮可达   → 必须仍走 UI 输入、零重启（mock 回放 S01 靠这条主路径建流）；
#   ③ 收敛超时   → 必须仍 rc=1 且只用 log_err（不改 rc 语义、不进 bad() 记账）。
#   ④ 源码级记账纪律：op_connect 段不含 bad()，默认窗口仍是 30 / 180。
#
# 跑法：bash scripts/lib/test-op-connect.sh
# 挂进 run-mock-test.sh step 1/4 的接缝单测区。

set -uo pipefail
# 环境陷阱（同 run-mock-test.sh）：WorkBuddy 会话经 BASH_ENV 注入的 rm shim 会让
# 临时目录清理慢到十几秒；这里也剔除（干净环境是无害 no-op）。
unset -f rm rmdir unlink 2>/dev/null || true
unset BASH_ENV
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
TMPD=$(mktemp -d)
# 直调 /usr/bin/rm：WorkBuddy 的 safe-delete wrapper 会拦 MSYS 临时路径的盘符前缀。
trap '/usr/bin/rm -rf "$TMPD" 2>/dev/null || true' EXIT
. "$ROOT/scripts/lib/logging.sh"

# 同一份墓碑必须能在 pristine base（没有窗口环境变量、op_connect 内联）上跑红：
# 检测到缺失时生成「等待窗口=0」的内存副本，只改窗口不改任何判定逻辑，跑完即删。
# 否则 base 上会真空等 30×3 + 180×2 秒且 while 空转，既慢又会干扰并发的 mock 回放。
if grep -q 'E2E_CONNECT_AUTO_WAIT_S' "$ROOT/scripts/lib/ops.sh"; then
  . "$ROOT/scripts/lib/ops.sh"
  BASELINE_COPY=0
else
  python - "$ROOT/scripts/lib/ops.sh" "$TMPD/ops-baseline.sh" <<'PY'
import sys
s = open(sys.argv[1], encoding='utf-8').read()
s = s.replace('deadline=$((SECONDS + 30))', 'deadline=$((SECONDS + 0))')
s = s.replace('deadline2=$((SECONDS + 180))', 'deadline2=$((SECONDS + 0))')
s = s.replace('local st t0=', 'local st=UNKNOWN t0=')
open(sys.argv[2], 'w', encoding='utf-8', newline='\n').write(s)
PY
  # shellcheck source=/dev/null
  . "$TMPD/ops-baseline.sh"
  BASELINE_COPY=1
fi
TRACE="$TMPD/trace.txt"
STATE="$TMPD/state.txt"
OUT="$TMPD/out.txt"

pass=0; fail=0
ck() { if [ "$1" = "$2" ]; then echo "  ok: $3"; pass=$((pass+1)); else echo "  FAIL: $3 — got '$1' want '$2'"; fail=$((fail+1)); fi; }
has() { if grep -qE "$1" "$2"; then echo 1; else echo 0; fi; }
xcount() { grep -c '  ✗' "$1" || true; }

# ── 生产函数的离线替身（source ops.sh 之后覆盖，只改动作面不改判定逻辑）──
UI_HAS_BUTTON=0
UI_HAS_TILE=0
STATE_AFTER_RESTART=UNKNOWN
STATE_AFTER_UI=UNKNOWN
STATE_AFTER_TILE_TAP=""
# 可注入的下发失败（issue #242 第 1 项的回归钉子）：置 1 时对应命令返回非 0，
# 用来验证 op_reconnect 不再恒 return 0、失败分支不是死代码。
DCAR_FAIL_FORCE_STOP=0
DCAR_FAIL_MONKEY=0

_a_dump() { echo '<hierarchy><node text="目标帧率" bounds="[0,0][100,100]"/></hierarchy>'; }
_bounds_of_text() { [ "$UI_HAS_BUTTON" = "1" ] && echo 'bounds="[10,1900][200,1960]"'; return 0; }
_bounds_of_ip_edittext() { [ "$UI_HAS_BUTTON" = "1" ] && echo 'bounds="[10,1800][200,1860]"'; return 0; }
# 磁贴候选由设备层 _grid_tile_bounds 产出；单测直接替身控制「有无磁贴」，
# 磁贴判据本身由 S02 真机路径覆盖，不在这里重测。
_grid_tile_bounds() { [ "$UI_HAS_TILE" = "1" ] && echo 'bounds="[100,100][191,203]"'; return 0; }
_tap_bounds() {
  echo "TAP $*" >> "$TRACE"
  [ -n "$STATE_AFTER_TILE_TAP" ] && echo "$STATE_AFTER_TILE_TAP" > "$STATE"
  return 0
}
dcar() {
  echo "CAR $*" >> "$TRACE"
  case "$*" in
    *monkey*) echo "$STATE_AFTER_RESTART" > "$STATE" ;;
    *'input text'*) echo "$STATE_AFTER_UI" > "$STATE" ;;
  esac
  case "$*" in
    *force-stop*) [ "$DCAR_FAIL_FORCE_STOP" = "1" ] && return 1 ;;
    *monkey*)     [ "$DCAR_FAIL_MONKEY" = "1" ] && return 1 ;;
  esac
  return 0
}
# shellcheck disable=SC2329 # 覆盖 devices.sh::dphone 供 ops.sh 间接调用
dphone() { echo "PHONE $*" >> "$TRACE"; }
accept_auth_dialog() { return 0; }
car_state_now() { cat "$STATE"; }
sleep() { :; }

# 两个窗口置 0 只为让单测瞬时完成；生产默认值由用例④单独钉住。
E2E_CONNECT_AUTO_WAIT_S=0
E2E_CONNECT_SETTLE_WAIT_S=0
PHONE_IP=192.168.3.20
CAR_SERIAL=mockA
PHONE_SERIAL=mockB

run_case() { # <has_button> <initial_state> <after_restart> <after_ui>
  UI_HAS_BUTTON=$1
  STATE_AFTER_RESTART=$3
  STATE_AFTER_UI=$4
  echo "$2" > "$STATE"
  : > "$TRACE"
  op_connect > "$OUT" 2>&1
  echo $? > "$TMPD/rc"
}

# ── 用例①：按钮不可达 → 走重启兜底 ───────────────────────────────────
run_case 0 UNKNOWN STREAMING UNKNOWN
ck "$(cat "$TMPD/rc")" "0" "按钮不可达 + 重启后建流 → op_connect rc=0（不再直接失败）"
ck "$(has 'am force-stop com\.dilinkauto\.server' "$TRACE")" "1" "兜底确实调用了 op_reconnect 的 force-stop"
ck "$(has 'monkey -p com\.dilinkauto\.server' "$TRACE")" "1" "兜底确实调用了 op_reconnect 的 monkey"
ck "$(has 'input text' "$TRACE")" "0" "按钮不可达时不向任何输入框写 IP（S19：不污染目标帧率框）"
ck "$(has '^TAP ' "$TRACE")" "0" "按钮不可达时不点任何 bounds"
ck "$(has 'keyevent' "$TRACE")" "0" "按钮不可达时不发 KEYCODE_DEL"
ck "$(xcount "$OUT")" "0" "降级成功不新增 ✗（记账不变量：log_err 才出 ✗）"
ck "$(has '重启 app.*原语' "$OUT")" "1" "输出如实交代走了重启兜底"

# ── 用例②：按钮可达 → UI 主路径必须保留 ──────────────────────────────
run_case 1 UNKNOWN UNKNOWN STREAMING
ck "$(cat "$TMPD/rc")" "0" "按钮可达 + UI 建流 → op_connect rc=0"
ck "$(has 'input text 192\.168\.3\.20' "$TRACE")" "1" "UI 主路径仍执行 input text"
ck "$(has '^TAP ' "$TRACE")" "1" "UI 主路径仍点击 bounds"
ck "$(has 'am force-stop|monkey -p' "$TRACE")" "0" "按钮可达时不触发重启兜底（mock 回放 S01 不受影响）"
ck "$(has '已点击「连接」' "$OUT")" "1" "UI 主路径日志保留"

# ── 用例③：收敛超时 → rc 语义与失败文案不变 ───────────────────────────
run_case 0 IDLE IDLE IDLE
ck "$(cat "$TMPD/rc")" "1" "收敛不到 STREAMING → op_connect 仍 rc=1"
ck "$(has 'op_connect 超时：car_state=IDLE' "$OUT")" "1" "超时文案保留（#173 原始失败形态）"
ck "$(xcount "$OUT")" "1" "超时只产生 1 条 ✗（不重复记账）"
ck "$(has 'am force-stop' "$TRACE")" "1" "rc=1 前兜底确实执行过（不是没走就直接失败）"

# ── 用例④：源码级记账纪律与生产默认值 ───────────────────────────────
# baseline 副本模式下跳过：副本已把窗口置 0、base 本就没有两个 helper，
# 让 base-red 的红签名集中在「按钮不可达时零兜底」这一条症状上。
if [ "$BASELINE_COPY" = "1" ]; then
  echo "  - baseline 副本模式：跳过源码级断言（见上）"
else
  # issue #242 第 5 项：BODY 从 `_connect_manual_ui` 起覆盖到 `op_reconnect` 之前，
  # 即「两个 helper + op_connect」整段（base 上 helper 不存在、范围不命中，故本段
  # 只在非 baseline 模式跑）。防止未来在 helper 里引入 bad()/改默认窗口而漏检。
  BODY=$(sed -n '/^_connect_manual_ui() {/,/^op_reconnect() {/p' "$ROOT/scripts/lib/ops.sh" | sed '$d')
  ck "$(printf '%s' "$BODY" | grep -c '^_connect_manual_ui() {' || true)" "1" "BODY 含 _connect_manual_ui 段（范围已扩到 helper）"
  ck "$(printf '%s' "$BODY" | grep -c '^_connect_restart_fallback() {' || true)" "1" "BODY 含 _connect_restart_fallback 段"
  ck "$(printf '%s' "$BODY" | grep -c '^op_connect() {' || true)" "1" "BODY 含 op_connect 段"
  ck "$(printf '%s' "$BODY" | grep -c '_a_dump soft' || true)" "2" "两处降级 dump 都走 soft 口径（P3-1：降级不记 ✗）"
  # issue #173 复核 P1：磁贴 helper 必须在 ops.sh 动作层。定义在 scenarios/_common.sh
  # 时，ops.sh 独立入口（explore.py 委派 run connect）拿不到 → command not found。
  ck "$(printf '%s' "$BODY" | grep -c '^_tap_home_app_tile() {' || true)" "1" "BODY 含 _tap_home_app_tile 段（在动作层）"
  ck "$(grep -c '^_tap_home_app_tile()' "$ROOT/scripts/scenarios/_common.sh" || true)" "0" "_common.sh 不重复定义磁贴 helper（避免覆盖动作层实现）"
  # 注意：shell 里调用 bad 写作 `bad "<msg>"`（没有括号）。旧断言 grep 'bad(' 实际
  # 只匹配注释文本、等于没测——issue #242 第 5 项基线验证注入 bad 调用时实证。
  # 这里改成「行首 bad + 空白/行尾」的命令形态，注释里的 bad() 不再误判，也不会漏。
  ck "$(printf '%s' "$BODY" | grep -cE '^[[:space:]]*bad([[:space:]]|$)' || true)" "0" "helper + op_connect 整段不得调用 bad（FAIL == bad 调用数不变量）"
  ck "$(printf '%s' "$BODY" | grep -c 'E2E_CONNECT_AUTO_WAIT_S:-30' || true)" "1" "生产自动连接窗口默认仍是 30s"
  ck "$(printf '%s' "$BODY" | grep -c 'E2E_CONNECT_SETTLE_WAIT_S:-180' || true)" "1" "生产收敛窗口默认仍是 180s"
  ck "$(printf '%s' "$BODY" | grep -c 'E2E_CONNECT_TAP_RETRY_S:-20' || true)" "1" "磁贴重试间隔默认仍是 20s"
  ck "$(grep -c '^_connect_manual_ui()' "$ROOT/scripts/lib/ops.sh" || true)" "1" "手动 UI 已抽成独立 helper"
  ck "$(grep -c '^_connect_restart_fallback()' "$ROOT/scripts/lib/ops.sh" || true)" "1" "重启兜底已抽成独立 helper"
fi

# ── 用例⑤：op_reconnect 返回真实 rc（issue #242 第 1 项）────────────────
# 背景：base 上 op_reconnect 恒 `return 0`，_connect_restart_fallback 的失败行是
# 死代码——原语下发失败既不出 ✗，也无法把失败交给编排层（ops_failed → bad()）。
# 这里钉住两路下发：任一非 0 → rc=1；全成功 → rc=0。
DCAR_FAIL_FORCE_STOP=0; DCAR_FAIL_MONKEY=0
op_reconnect > /dev/null 2>&1
ck "$?" "0" "两路下发成功 → op_reconnect rc=0"
DCAR_FAIL_FORCE_STOP=1
op_reconnect > /dev/null 2>&1
ck "$?" "1" "am force-stop 失败 → op_reconnect rc=1（不再恒 0）"
DCAR_FAIL_FORCE_STOP=0; DCAR_FAIL_MONKEY=1
op_reconnect > /dev/null 2>&1
ck "$?" "1" "monkey 拉起失败 → op_reconnect rc=1"
DCAR_FAIL_MONKEY=0

# ── 用例⑥：重启原语失败 → op_connect rc=1 且恰好 1 条 ✗ ───────────────
# 死代码转活：原语失败必须立刻以 ✗ + rc=1 收口，而不是继续空等 180s 收敛窗口。
DCAR_FAIL_FORCE_STOP=1
run_case 0 UNKNOWN STREAMING UNKNOWN
ck "$(cat "$TMPD/rc")" "1" "原语失败 → op_connect rc=1（不再静默继续收敛）"
ck "$(has '「重启 app」原语失败' "$OUT")" "1" "失败文案由 _connect_restart_fallback 给出（死代码已转活）"
ck "$(xcount "$OUT")" "1" "原语失败只产生 1 条 ✗（不重复记账）"
DCAR_FAIL_FORCE_STOP=0

# ── 用例⑦：_a_dump 的诊断通道与降级口径（issue #242 P3-1 / 评审 P2-2）──
# 生产 _a_dump 的调用点是 `ui=$(_a_dump …)`：只捕获 stdout、丢弃后仅用 UI XML。
# 所以诊断必须走 stderr 才能在控制台可见（评审指出的「无可观测效果」）：
#   · stdout：失败时为空（不得把诊断文本混进 UI XML 返回值）；
#   · stderr：soft 打 1 条 ▶、非 soft 打 1 条 ✗。
# 这里用 PATH 桩让 dump 恒空，直接测生产实现（不受上面的 _a_dump 替身影响）。
DUMP_BIN="$TMPD/dump-bin"; mkdir -p "$DUMP_BIN"
printf '#!/bin/sh\nexit 0\n' > "$DUMP_BIN/adb"
chmod +x "$DUMP_BIN/adb"
(
  PATH="$DUMP_BIN:$PATH"; export PATH
  . "$ROOT/scripts/lib/ops.sh"
  out=$(_a_dump soft 2>"$TMPD/dump-soft.err"); echo "$?" > "$TMPD/dump-soft.rc"; printf '%s' "$out" > "$TMPD/dump-soft.out"
  out=$(_a_dump 2>"$TMPD/dump-hard.err");      echo "$?" > "$TMPD/dump-hard.rc"; printf '%s' "$out" > "$TMPD/dump-hard.out"
)
ck "$(cat "$TMPD/dump-soft.rc")" "1" "soft 模式：dump 失败仍返回 1（调用方照常降级）"
ck "$(wc -c < "$TMPD/dump-soft.out" | tr -d ' ')" "0" "soft 模式：stdout 为空（诊断不混进 UI XML 返回值）"
ck "$(xcount "$TMPD/dump-soft.err")" "0" "soft 模式：stderr 不打 ✗ 行（降级不是最终失败）"
ck "$(grep -c '▶' "$TMPD/dump-soft.err" || true)" "1" "soft 模式：stderr 打 1 条 ▶（控制台可见）"
ck "$(cat "$TMPD/dump-hard.rc")" "1" "非 soft 模式：dump 失败返回 1"
ck "$(wc -c < "$TMPD/dump-hard.out" | tr -d ' ')" "0" "非 soft 模式：stdout 同样为空（诊断只走 stderr）"
ck "$(xcount "$TMPD/dump-hard.err")" "1" "非 soft 模式：stderr 保留 1 条 ✗（现场定位可见）"

# ── 用例⑧：CONNECTED + 首页磁贴 → ③ 收敛窗口内点一次磁贴（复核 P1）───────
# 背景：磁贴 helper 曾定义在 scenarios/_common.sh，ops.sh 独立入口（explore.py
# 委派 `bash ops.sh run connect`）调用 op_connect 时 command not found，issue #173
# 的 CONNECTED 卡死分支完全失效。这里把 settle 窗口置非 0，真实执行 ③ 循环。
UI_HAS_TILE=1; STATE_AFTER_TILE_TAP=STREAMING
E2E_CONNECT_AUTO_WAIT_S=2; E2E_CONNECT_SETTLE_WAIT_S=5
run_case 0 CONNECTED UNKNOWN UNKNOWN
ck "$(cat "$TMPD/rc")" "0" "CONNECTED + 点磁贴后 STREAMING → op_connect rc=0"
ck "$(grep -c '^TAP ' "$TRACE" || true)" "1" "磁贴只点一次（进入 STREAMING 后不再点）"
ck "$(has '已点车机首页磁贴' "$OUT")" "1" "点磁贴有可观测日志（不是静默动作）"
ck "$(xcount "$OUT")" "0" "成功路径不产生 ✗"

# ── 用例⑨：点了磁贴仍 CONNECTED（重试间隔未到）→ 只点一次、超时 rc=1 ──────
UI_HAS_TILE=1; STATE_AFTER_TILE_TAP=CONNECTED
E2E_CONNECT_AUTO_WAIT_S=2; E2E_CONNECT_SETTLE_WAIT_S=3
run_case 0 CONNECTED UNKNOWN UNKNOWN
ck "$(cat "$TMPD/rc")" "1" "点击后仍 CONNECTED → op_connect rc=1"
ck "$(grep -c '^TAP ' "$TRACE" || true)" "1" "重试间隔（20s）未到时仍只点一次"
ck "$(has 'op_connect 超时：car_state=CONNECTED' "$OUT")" "1" "超时文案保留"
ck "$(xcount "$OUT")" "1" "超时只产生 1 条 ✗"

# ── 用例⑩：首点被吞 → 按重试间隔自动补点（2026-11-29 真机实证）────────────
# 真机：第一次磁贴点击落在黑屏风暴重建窗口被吞，车机仍 CONNECTED，op_connect
# 白等满 180s 后 rc=1，靠 reach_streaming 第二次点击才救回。这里把重试间隔缩到
# 1s（生产默认 20s 由用例④钉住），证明窗口内会补点而不是一次失败就躺平。
E2E_CONNECT_TAP_RETRY_S=1; E2E_CONNECT_AUTO_WAIT_S=2; E2E_CONNECT_SETTLE_WAIT_S=4
run_case 0 CONNECTED UNKNOWN UNKNOWN
ck "$(cat "$TMPD/rc")" "1" "持续 CONNECTED → 重试后仍超时 rc=1"
tapn=$(grep -c '^TAP ' "$TRACE" || true)
ck "$([ "${tapn:-0}" -ge 2 ] && echo 1 || echo 0)" "1" "磁贴按重试间隔重复点击（首点被吞可自愈，实测 $tapn 次）"
E2E_CONNECT_TAP_RETRY_S=""; E2E_CONNECT_AUTO_WAIT_S=0; E2E_CONNECT_SETTLE_WAIT_S=0; STATE_AFTER_TILE_TAP=""

echo
if [ "$fail" = "0" ]; then
  echo "op_connect 接缝单测全过（$pass）"
  exit 0
fi
echo "op_connect 接缝单测失败 $fail/$((pass+fail))"
exit 1
