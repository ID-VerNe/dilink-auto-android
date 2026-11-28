#!/bin/bash
# active_wifi_iface / active_wifi_ip 与 mock-adb 的契约接缝单测（issue #242 第 8 项）
#
# 缺陷形态（#104 起、#173 PA 期间反复出现）：mock 的 `ip -4 route show table all`
# 与 `ip -4 addr show` 输出格式和 devices.sh 的解析长期靠「谁后改谁对齐」维持，
# 一旦漂移，层③ 回放会在 3/9 preflight「取不到活动 WiFi IP」直接 abort——表现像
# 编排 bug，实际是 mock 契约漂移。本单测把两侧钉在一起：
#   ① 默认路由分支：`default ... dev wlan0` → wlan0（MI9 形态）
#   ② 网卡名可配：MOCK_WIFI_IFACE=wlan1 → route / per-iface addr 两侧都按 wlan1
#      （Meizu 20 Inf 实测是 wlan1，写死 wlan0 就会取不到 IP）
#   ③ 无默认路由回落：MOCK_NO_DEFAULT_ROUTE=1 → devices.sh 枚举 `ip -4 addr show`
#   ④ 隔离开关自身：MOCK_NO_ADDR=1 对 wlan0 的 per-iface 分支同样生效
#      （只关通用分支时隔离失效，评审 P2-3）
# 再核对 active_wifi_ip 取到的是该网卡的 IPv4（解析链不被改坏）。
#
# 跑法：bash scripts/lib/test-active-wifi-iface.sh
# 挂进 run-mock-test.sh step 1/4 的接缝单测区。

set -uo pipefail
# 环境陷阱（同 run-mock-test.sh）：WorkBuddy 会话经 BASH_ENV 注入的 rm shim。
unset -f rm rmdir unlink 2>/dev/null || true
unset BASH_ENV
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
TMPD=$(mktemp -d)
trap '/usr/bin/rm -rf "$TMPD" 2>/dev/null || true' EXIT

# mock adb 置顶 PATH；mock 状态目录用临时目录，不污染 debug-logs/e2e/mock-state
export PATH="$ROOT/scripts/lib/mock-adb:$PATH"
export MOCK_ADB_STATE="$TMPD/mock-state"
export MOCK_ADB_FIXTURE="$ROOT/scripts/lib/mock-adb/fixtures"
. "$ROOT/scripts/lib/logging.sh"
. "$ROOT/scripts/lib/devices.sh"

pass=0; fail=0
ck() { if [ "$1" = "$2" ]; then echo "  ok: $3"; pass=$((pass+1)); else echo "  FAIL: $3 — got '$1' want '$2'"; fail=$((fail+1)); fi; }

# ── ① 默认路由（mock 默认口径 = MI9 的 wlan0）──────────────────────────
ck "$(active_wifi_iface mockA)" "wlan0" "route 分支：mock 默认路由 dev wlan0 → 解析 wlan0"
ck "$(active_wifi_ip mockA)" "192.168.3.12" "active_wifi_ip 取到 mockA（B 侧）的 IPv4"
ck "$(active_wifi_iface mockB)" "wlan0" "route 分支：mockB 同样解析 wlan0"
ck "$(active_wifi_ip mockB)" "192.168.3.20" "active_wifi_ip 取到 mockB（A 侧）的 IPv4"

# ── ② 网卡名可配（Meizu 20 Inf 实测 wlan1）────────────────────────────
# 先关掉 addr 分支（MOCK_NO_ADDR=1），让 route 解析单独暴露——否则 devices.sh 的
# addr 回落会把 route 侧漂移掩盖成假绿（本单测首版就踩过，故显式隔离）。
export MOCK_WIFI_IFACE=wlan1 MOCK_NO_ADDR=1
ck "$(active_wifi_iface mockA)" "wlan1" "route 分支单独可见：MOCK_WIFI_IFACE=wlan1 → 解析 wlan1"
unset MOCK_NO_ADDR
ck "$(active_wifi_ip mockA)" "192.168.3.12" "per-iface addr 查询按 wlan1 取 IP（不写死 wlan0）"

# ── ③ 无默认路由 → devices.sh 回落枚举 addr（mock 的第二条 ip 分支）────
export MOCK_NO_DEFAULT_ROUTE=1
ck "$(active_wifi_iface mockA)" "wlan1" "addr 回落：无默认路由时枚举 wlan1 → 解析 wlan1"
ck "$(active_wifi_ip mockA)" "192.168.3.12" "addr 回落链路的 IP 解析仍可用"
unset MOCK_NO_DEFAULT_ROUTE MOCK_WIFI_IFACE

# ── ④ MOCK_NO_ADDR 对 wlan0 的 per-iface 分支同样生效（评审 P2-3）──────
# 只关「通用」分支时 `ip -4 addr show wlan0` 仍返回内容，② 的 route 隔离就形同虚设
# （网卡是 wlan0 的机器上隔离完全失效）。这里直接钉 mock 侧行为与生产侧结果。
export MOCK_NO_ADDR=1
ck "$(adb -s mockA shell 'ip -4 addr show wlan0' | tr -d '\r\n ')" "" "MOCK_NO_ADDR=1：per-iface addr 分支（wlan0）也不返回内容"
ck "$(active_wifi_ip mockA)" "" "隔离生效后 active_wifi_ip 取不到 IP（证明走的是被关掉的分支）"
unset MOCK_NO_ADDR

echo
if [ "$fail" = "0" ]; then
  echo "active_wifi_iface 契约单测全过（$pass）"
  exit 0
fi
echo "active_wifi_iface 契约单测失败 $fail/$((pass+fail))"
exit 1
