#!/usr/bin/env bash
# Created: 2026-09-18 13:10:00 UTC+8
#
# Home-screen scroll / memory / CPU baseline, collected with adb + on-device tools only
# (gfxinfo, meminfo, top, dumpsys). No Gradle test dependency is added and no app source is
# touched: this script only measures.
#
# Metric definitions and known approximations are written into the report itself, so two runs
# of the same protocol stay comparable. Re-run before and after any home performance change
# and keep both result files.

set -u -o pipefail

PKG='com.vplay.android'
ACTIVITY='.MainActivity'
ROUNDS=5
SWIPES_PER_ROUND=10
LONG_RUN_SWIPES=60
TOP_SAMPLES=6
BACKGROUND_WAIT_S=60
PLAYBACK_CYCLES=0
SERIAL=''
ADB_BIN=''
OUT_DIR=''

usage() {
    cat <<'EOF'
usage: measure-home.sh [--adb <path>] [--serial <sn>] [--rounds N]
                       [--swipes N] [--long-swipes N] [--playback-cycles N] [--out <dir>]

  --playback-cycles N   extra pass: tap the first continue-watching card, start playback,
                        play 15s, exit back to home, repeat; samples memory every 5 cycles.
                        Used to read the heap growth direction across play->home refreshes.
EOF
}

while [ $# -gt 0 ]; do
    case "$1" in
        --adb) ADB_BIN="$2"; shift 2 ;;
        --serial) SERIAL="$2"; shift 2 ;;
        --rounds) ROUNDS="$2"; shift 2 ;;
        --swipes) SWIPES_PER_ROUND="$2"; shift 2 ;;
        --long-swipes) LONG_RUN_SWIPES="$2"; shift 2 ;;
        --playback-cycles) PLAYBACK_CYCLES="$2"; shift 2 ;;
        --out) OUT_DIR="$2"; shift 2 ;;
        -h|--help) usage; exit 0 ;;
        *) echo "unknown option: $1" >&2; usage; exit 2 ;;
    esac
done

script_dir=$(cd "$(dirname "$0")" && pwd)
repo_root=$(cd "$script_dir/../.." && pwd)
[ -n "$OUT_DIR" ] || OUT_DIR="$script_dir/results"
tmp=$(mktemp -d) || { echo "mktemp failed" >&2; exit 1; }

# adb: explicit flag > $ADB > PATH > SDK env > common local path.
resolve_adb() {
    if [ -n "$ADB_BIN" ]; then printf '%s' "$ADB_BIN"; return 0; fi
    if [ -n "${ADB:-}" ]; then printf '%s' "$ADB"; return 0; fi
    if command -v adb >/dev/null 2>&1; then command -v adb; return 0; fi
    for candidate in "${ANDROID_HOME:-}/platform-tools/adb" "${ANDROID_SDK_ROOT:-}/platform-tools/adb" \
        "/c/Android/Sdk/platform-tools/adb.exe" "$HOME/AppData/Local/Android/Sdk/platform-tools/adb"; do
        if [ -x "$candidate" ]; then printf '%s' "$candidate"; return 0; fi
    done
    return 1
}
ADB_BIN=$(resolve_adb) || { echo "adb not found: pass --adb <path> or set ADB" >&2; exit 1; }

if [ -n "$SERIAL" ]; then
    adb_dev() { "$ADB_BIN" -s "$SERIAL" "$@"; }
else
    adb_dev() { "$ADB_BIN" "$@"; }
fi
sh_() { adb_dev shell "$@" 2>/dev/null | tr -d '\r'; }
die() { echo "ABORT: $*" >&2; exit 1; }

restore_device=0
cleanup() {
    if [ "$restore_device" = 1 ]; then
        sh_ settings put system accelerometer_rotation "$orig_auto_rotation" >/dev/null
        sh_ settings put system user_rotation "$orig_user_rotation" >/dev/null
        sh_ settings put global stay_on_while_plugged_in "$orig_stayon" >/dev/null
    fi
    rm -rf "$tmp"
}
trap cleanup EXIT

# --- preflight -----------------------------------------------------------------------------
devices=$(adb_dev devices | tail -n +2 | grep -c '[[:space:]]device$')
[ "$devices" -ge 1 ] || die "no device online (check 'adb devices')"
[ -n "$SERIAL" ] || [ "$devices" -eq 1 ] || die "$devices devices online: pass --serial <sn>"

sh_ pm list packages | grep -qx "package:$PKG" \
    || die "$PKG is not installed; install the verified signed APK from release/ (see docs/spec/ci.md)"

pkg_version=$(sh_ dumpsys package "$PKG" | grep -m1 -oE 'versionCode=[0-9]+' | cut -d= -f2)
pkg_name=$(sh_ dumpsys package "$PKG" | grep -m1 -oE 'versionName=[0-9.]+' | cut -d= -f2)

# A landscape layout silently changes the whole gesture, so pin portrait and verify it.
orig_auto_rotation=$(sh_ settings get system accelerometer_rotation)
orig_user_rotation=$(sh_ settings get system user_rotation)
[ "$orig_auto_rotation" = "null" ] && orig_auto_rotation=1
[ "$orig_user_rotation" = "null" ] && orig_user_rotation=0
orig_stayon=$(sh_ settings get global stay_on_while_plugged_in)
[ "$orig_stayon" = "null" ] && orig_stayon=0
restore_device=1
sh_ settings put system accelerometer_rotation 0
sh_ settings put system user_rotation 0
sh_ svc power stayon true
# 先把被测应用带到前台再校验方向：前台若是横屏锁定的其他应用（游戏），
# 改系统旋转不会生效，cur= 会一直报横屏。冷启动测量在其后 force-stop 重开，不受影响。
sh_ am start -n "$PKG/$PKG$ACTIVITY" >/dev/null
sleep 2

size_line=$(sh_ wm size | grep -m1 -oE '[0-9]+x[0-9]+')
[ -n "$size_line" ] || die "cannot read screen size from 'wm size'"
SCR_W=${size_line%x*}
SCR_H=${size_line#*x}
cur_line=$(sh_ dumpsys window displays | grep -m1 -oE 'cur=[0-9]+x[0-9]+' | cut -d= -f2)
[ "$cur_line" = "${SCR_W}x${SCR_H}" ] \
    || die "screen is not portrait (cur=${cur_line:-unknown}, size=$size_line): unlock the device and retry"

sh_ dumpsys power | grep -q 'mWakefulness=Awake' || sh_ input keyevent KEYCODE_WAKEUP
sleep 1
if sh_ dumpsys window | grep -q 'mDreamingLockscreen=true'; then
    die "keyguard is showing; unlock the device manually and re-run (adb cannot bypass a PIN)"
fi

refresh_rate=$(sh_ dumpsys display | grep -m1 -oE 'renderFrameRate [0-9.]+' | cut -d' ' -f2)
supported_rates=$(sh_ dumpsys display | grep -m1 -oE 'supportedRefreshRates \[[^]]*\]')
android_version=$(sh_ getprop ro.build.version.release)
model=$(sh_ getprop ro.product.model)
soc=$(sh_ getprop ro.board.platform)
anim_scales="$(sh_ settings get global window_animation_scale)/$(sh_ settings get global transition_animation_scale)/$(sh_ settings get global animator_duration_scale)"
git_commit=$(git -C "$repo_root" rev-parse --short HEAD 2>/dev/null || echo unknown)
if [ -n "$(git -C "$repo_root" status --porcelain 2>/dev/null | head -1)" ]; then
    git_commit="$git_commit (dirty worktree)"
fi

# Gesture constants, derived from panel size so the protocol transfers to other devices.
# The band stays inside the list body (below the app bar, above the bottom tabs) so a
# measured swipe never turns into pull-to-refresh.
SWIPE_X=$((SCR_W / 2))
SWIPE_FROM=$((SCR_H * 79 / 100))
SWIPE_TO=$((SCR_H * 42 / 100))
REPOS_FROM=$((SCR_H * 29 / 100))
REPOS_TO=$((SCR_H * 79 / 100))
deadline_ms=$(awk -v r="${refresh_rate:-0}" 'BEGIN { rr = r + 0; if (rr <= 0) rr = 60; printf "%.1f", 1000 / rr }')
# 播放回路的落点按 1080x2400 面板实测比例推导：首页第一张「继续观看」卡片、详情页主按钮。
# 布局漂移时靠 PlaybackService 是否出现来判定「真起播」，不靠坐标本身。
RESUME_X=$((SCR_W * 229 / 1000))
RESUME_Y=$((SCR_H * 542 / 1000))
PLAY_X=$((SCR_W * 367 / 1000))
PLAY_Y=$((SCR_H * 717 / 1000))
PLAY_SECONDS=15

mkdir -p "$OUT_DIR" || die "cannot write to $OUT_DIR"
stamp=$(date +%Y%m%d-%H%M)
version_code=$pkg_version
report="$OUT_DIR/${version_code}-${stamp}.md"

echo "preflight ok: $model / Android $android_version / $PKG ${pkg_name:-?} ${pkg_version:-?} / ${SCR_W}x${SCR_H} @ ${refresh_rate}Hz"

# --- collectors ----------------------------------------------------------------------------
pid_of() { sh_ pidof "$PKG" | tr ' ' '\n' | grep -E '^[0-9]+$' | head -1; }

gfx_reset() { sh_ dumpsys gfxinfo "$PKG" reset >/dev/null; }

swipe_down() {
    sh_ input swipe "$SWIPE_X" "$SWIPE_FROM" "$SWIPE_X" "$SWIPE_TO" 400
}

# Measured window: reset stats, scroll, dump gfxinfo once.
scroll_round() {
    local outfile=$1 count=${2:-$SWIPES_PER_ROUND} i=1
    gfx_reset
    while [ "$i" -le "$count" ]; do swipe_down; i=$((i + 1)); done
    sh_ dumpsys gfxinfo "$PKG" > "$outfile"
}

# Repositioning happens outside every measured window; the settle lets a possible
# pull-to-refresh finish before the next reset.
reposition_top() {
    local i=1
    while [ "$i" -le 14 ]; do
        sh_ input swipe "$SWIPE_X" "$REPOS_FROM" "$SWIPE_X" "$REPOS_TO" 150
        i=$((i + 1))
    done
    sleep 4
}

# Device-reported summary numbers. Percentiles print as "4950ms" while no frame was drawn.
summary_metrics() {
    awk '
        /^Total frames rendered:/ { frames = $4 + 0 }
        /^Janky frames: / { jank = $3 + 0; pct = $4; gsub(/[^0-9.]/, "", pct); jankpct = pct + 0 }
        /^50th percentile:/ { p50 = $3 + 0 }
        /^90th percentile:/ { p90 = $3 + 0 }
        /^95th percentile:/ { p95 = $3 + 0 }
        /^99th percentile:/ { p99 = $3 + 0 }
        /^Number Missed Vsync:/ { missed = $4 + 0 }
        /^Number Slow UI thread:/ { slow_ui = $5 + 0 }
        /^Number Slow issue draw commands:/ { slow_draw = $6 + 0 }
        END { printf "%d %d %.2f %d %d %d %d %d %d %d\n", frames, jank, jankpct, p50, p90, p95, \
            p99, missed, slow_ui, slow_draw }
    ' "$1"
}

# HISTOGRAM line only (GPU HISTOGRAM would pollute the same token shape): percentiles as a
# cross-check, the >2x deadline ratio, and 1%/0.1% Low as the mean instantaneous fps of the
# slowest tail. Bucket width grows above ~133ms, which is why 0.1% Low is only meaningful
# on the long run.
hist_metrics() {
    awk -v rate="$refresh_rate" '
        /^HISTOGRAM:/ {
            for (i = 1; i <= NF; i++) {
                if (split($i, a, "=") == 2 && a[1] ~ /^[0-9]+ms$/ && a[2] + 0 > 0) {
                    n++; ms[n] = a[1] + 0; cnt[n] = a[2] + 0; total += cnt[n]
                }
            }
        }
        END {
            if (total == 0) { print "0 0 0 0 0 0 0 0 0"; exit }
            r = rate + 0; if (r <= 0) r = 60
            deadline = 1000 / r
            acc = 0
            for (i = 1; i <= n; i++) { acc += cnt[i]; cum[i] = acc }
            over2 = 0
            for (i = 1; i <= n; i++) if (ms[i] > 2 * deadline) over2 += cnt[i]
            printf "%d %d %d %d %d %d %.2f %.1f %.1f\n", total, bucket(0.50), bucket(0.90), \
                bucket(0.95), bucket(0.99), over2, over2 * 100 / total, low(0.01), low(0.001)
        }
        function bucket(p,   want, i) {
            want = p * total
            for (i = 1; i <= n; i++) if (cum[i] >= want) return ms[i]
            return ms[n]
        }
        function low(p,   want, i, sum, taken, need) {
            want = int(total * p); if (want < 1) want = 1
            sum = 0; taken = 0
            for (i = n; i >= 1 && taken < want; i--) {
                need = cnt[i]; if (taken + need > want) need = want - taken
                if (ms[i] <= 0) continue
                sum += need * (1000 / ms[i]); taken += need
            }
            return taken > 0 ? sum / taken : 0
        }
    ' "$1"
}

# meminfo labels contain spaces, so split each row into "label -> first number (Pss column)"
# instead of relying on fixed field indexes. Rows are appended to $2 so the sampling moment
# stays independent of where the report section is emitted.
mem_sample() {
    local label=$1 file=$2
    sh_ dumpsys meminfo "$PKG" | awk -v label="$label" '
        /TOTAL PSS:/ {
            for (i = 1; i < NF; i++) {
                # 同一行还有 "TOTAL SWAP PSS:"，每个标签只认第一次命中
                if (!("TOTAL PSS:" in pss) && $i == "PSS:") pss["TOTAL PSS:"] = $(i + 1)
                if (!("TOTAL RSS:" in pss) && $i == "RSS:") pss["TOTAL RSS:"] = $(i + 1)
            }
            next
        }
        {
            if (match($0, /[0-9]/)) {
                lab = substr($0, 1, RSTART - 1)
                gsub(/^[ \t]+|[ \t]+$/, "", lab)
                rest = substr($0, RSTART)
                split(rest, num, /[ \t]+/)
                if (lab != "") pss[lab] = num[1]
            }
        }
        END {
            printf "| %s | %s | %s | %s | %s | %s | %s | %s | %s | %s | %s |\n", label, \
                at(pss, "TOTAL PSS:"), at(pss, "TOTAL RSS:"), at(pss, "Native Heap"), \
                at(pss, "Dalvik Heap"), at(pss, "Dalvik Other"), at(pss, "Stack"), \
                at(pss, "Gfx dev"), at(pss, "EGL mtrack"), at(pss, ".so mmap"), \
                at(pss, ".dex mmap")
        }
        function at(a, k) { return (k in a) ? a[k] : "-" }
    ' >> "$file"
}

# top -H emits one cumulative sample first, so only samples 2..N are interval based.
# Data rows keep the thread state in its own column (S), so %CPU is field 9 and a name that
# contains spaces spans fields 12..NF-1.
cpu_metrics() {
    awk '
        /^ *TID/ { sample++; next }
        sample < 2 { next }
        NF >= 13 && $1 ~ /^[0-9]+$/ {
            name = $12
            for (i = 13; i < NF; i++) name = name " " $i
            cpu[name] += $9 + 0
            rows++
        }
        END {
            samples = sample - 1
            for (name in cpu) printf "%.1f|%s\n", cpu[name] / samples, name
            printf "0|采样区间数 %d（首个累计样本已丢弃，表内只列 %CPU 前 15 名）\n", samples
        }
    ' "$1" | sort -t'|' -k1,1 -gr
}

# PlaybackService 在播时才有 ServiceRecord：用它判定「真起播」，比坐标本身可靠。
service_running() {
    [ "$(sh_ dumpsys activity services "$PKG" | grep -c 'ServiceRecord')" -gt 0 ]
}

# 一次 播放->退出->返回首页 闭环；返回 1 表示没观察到播放服务（布局漂移或无续看内容）。
playback_cycle() {
    local i=1
    sh_ input tap "$RESUME_X" "$RESUME_Y"
    sleep 3
    sh_ input tap "$PLAY_X" "$PLAY_Y"
    while [ "$i" -le 12 ]; do
        service_running && break
        sleep 1
        i=$((i + 1))
    done
    if [ "$i" -gt 12 ]; then
        sh_ input keyevent KEYCODE_BACK
        sleep 1
        sh_ input keyevent KEYCODE_BACK
        sleep 2
        return 1
    fi
    sleep "$PLAY_SECONDS"
    sh_ input keyevent KEYCODE_BACK   # 播放器 -> 详情：Stop 上报发生在这里
    sleep 2
    sh_ input keyevent KEYCODE_BACK   # 详情 -> 首页：定向失效刷新发生在这里
    sleep 4
    return 0
}

# --- run -----------------------------------------------------------------------------------
{
    echo "# 首页性能基线 ${version_code} (${stamp})"
    echo
    echo "## 环境"
    echo
    echo "| 项 | 值 |"
    echo "| --- | --- |"
    echo "| 设备 | $model (Android $android_version, $soc) |"
    echo "| 包 | $PKG ${pkg_name:-?} (versionCode ${version_code:-?})（本地 release 产物，R8 已混淆，非 debuggable） |"
    echo "| Git | $git_commit |"
    echo "| 屏幕 | ${SCR_W}x${SCR_H} @ ${refresh_rate}Hz（$supported_rates） |"
    echo "| 动画缩放 | $anim_scales |"
    echo "| 手势 | x=$SWIPE_X, y ${SWIPE_FROM}->${SWIPE_TO}, 400ms/次, 每轮 $SWIPES_PER_ROUND 次 × $ROUNDS 轮 + 长轮 $LONG_RUN_SWIPES 次 |"
    echo
    echo "## 冷启动"
    echo
    echo "| 状态 | TotalTime(ms) | WaitTime(ms) |"
    echo "| --- | --- | --- |"
} > "$report"

sh_ am force-stop "$PKG"
sleep 2
launch=$(sh_ am start -W -n "$PKG/$PKG$ACTIVITY")
cold_total=$(printf '%s' "$launch" | grep -m1 -oE 'TotalTime: [0-9]+' | cut -d' ' -f2)
cold_wait=$(printf '%s' "$launch" | grep -m1 -oE 'WaitTime: [0-9]+' | cut -d' ' -f2)
# 锁屏时 am start 会把 Activity 启动在 keyguard 之后：缺 TotalTime、首轮滑动 0 帧，整份报告作废。
# ColorOS 的 mDreamingLockscreen 预检检不出这种状态（2026-10-03 两次坏数据），这里用实际返回兜底。
[ -n "$cold_total" ] || die "冷启动未返回 TotalTime（设备可能处于锁屏）：解锁并保持亮屏后重跑"
echo "| 冷启动（force-stop 后） | ${cold_total:-n/a} | ${cold_wait:-n/a} |" >> "$report"
sleep 8
: > "$tmp/mem.md"
mem_sample "冷启动稳定" "$tmp/mem.md"
# 热启动要先 HOME：Activity 处于 stopped 时 am start -W 才给出真实 TotalTime，
# 否则对已在前台的实例直接返回 0。
sh_ input keyevent KEYCODE_HOME
sleep 2
warm_total=$(sh_ am start -W -n "$PKG/$PKG$ACTIVITY" | grep -m1 -oE 'TotalTime: [0-9]+' | cut -d' ' -f2)
echo "| 热启动（HOME 后重新拉起） | ${warm_total:-n/a} | - |" >> "$report"
reposition_top

{
    echo
    echo "## 滑动帧时"
    echo
    echo "| 轮次 | 帧数 | Janky% | P50 | P90 | P95 | P99 | >2×deadline | 1% Low(fps) | 0.1% Low(fps) | MissedVsync | SlowUI | SlowDraw |"
    echo "| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |"
} >> "$report"

emit_round() {
    local name=$1 file=$2
    local summ hist
    summ=$(summary_metrics "$file")
    hist=$(hist_metrics "$file")
    # shellcheck disable=SC2086
    set -- $summ
    local frames=$1 jankpct=$3 dp50=$4 dp90=$5 dp95=$6 dp99=$7 missed=$8 slowui=$9 slowdraw=${10}
    # shellcheck disable=SC2086
    set -- $hist
    local htotal=$1 hp50=$2 hp90=$3 hp95=$4 hp99=$5 hover2=$6 hover2pct=$7 low1=$8 low01=$9
    if [ "$frames" -eq 0 ]; then
        echo "| $name | 0 | - | - | - | - | - | - | - | - | - | - | - |" >> "$report"
        return
    fi
    echo "| $name | $htotal | ${jankpct}% | ${dp50}ms | ${dp90}ms | ${dp95}ms | ${dp99}ms | ${hover2}/${htotal} (${hover2pct}%) | ${low1} | ${low01} | $missed | $slowui | $slowdraw |" >> "$report"
    # Cross-check: the histogram-derived percentiles must sit next to the device-reported ones.
    echo "| ↳ 直方图核对 | 帧数 $htotal | - | ${hp50}ms | ${hp90}ms | ${hp95}ms | ${hp99}ms | deadline ${deadline_ms}ms | - | - | - | - | - |" >> "$report"
}

round=1
while [ "$round" -le "$ROUNDS" ]; do
    scroll_round "$tmp/gfx$round.txt" "$SWIPES_PER_ROUND"
    emit_round "第 $round 轮" "$tmp/gfx$round.txt"
    round=$((round + 1))
    [ "$round" -le "$ROUNDS" ] && reposition_top
done

# Only the long run carries enough frames for 0.1% Low to mean anything.
reposition_top
scroll_round "$tmp/gfxlong.txt" "$LONG_RUN_SWIPES"
emit_round "长轮（${LONG_RUN_SWIPES} 次滑动）" "$tmp/gfxlong.txt"

{
    echo
    echo "## CPU（滚动期间 \`top -H\` 线程均值，单位 = 单核 %CPU）"
    echo
    echo "| 平均 %CPU | 线程 |"
    echo "| --- | --- |"
} >> "$report"

gfx_reset
(
    i=1
    while [ "$i" -le 12 ]; do swipe_down; i=$((i + 1)); done
) &
swipe_job=$!
pid=$(pid_of)
if [ -n "$pid" ]; then
    sh_ top -b -n "$TOP_SAMPLES" -d 1 -H -p "$pid" > "$tmp/top.txt"
else
    : > "$tmp/top.txt"
    echo "| 进程未运行，跳过 | - |" >> "$report"
fi
wait "$swipe_job" 2>/dev/null
cpu_metrics "$tmp/top.txt" > "$tmp/cpu.txt"
awk -F'|' 'NF == 2 && $2 !~ /采样区间数/ { c++; if (c <= 15) printf "| %s | %s |\n", $1, $2 }' "$tmp/cpu.txt" >> "$report"
cpu_total=$(awk -F'|' 'NF == 2 && $2 !~ /采样区间数/ { sum += $1 } END { printf "%.1f", sum }' "$tmp/cpu.txt")
echo "| **$cpu_total（进程合计，含未列出的线程）** | 所有线程均值求和 |" >> "$report"
awk -F'|' '$2 ~ /采样区间数/ { printf "| - | %s |\n", $2 }' "$tmp/cpu.txt" >> "$report"
reposition_top

gfx_reset
(
    i=1
    while [ "$i" -le 6 ]; do swipe_down; i=$((i + 1)); done
) &
mem_sample "滚动中" "$tmp/mem.md"
wait

sh_ input keyevent KEYCODE_HOME
sleep "$BACKGROUND_WAIT_S"
mem_sample "后台 ${BACKGROUND_WAIT_S}s" "$tmp/mem.md"
{
    echo
    echo "## 内存（kB，\`dumpsys meminfo\`）"
    echo
    echo "| 状态 | TOTAL PSS | TOTAL RSS | Native Heap | Dalvik Heap | Dalvik Other | Stack | Gfx dev | EGL mtrack | .so mmap | .dex mmap |"
    echo "| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |"
    cat "$tmp/mem.md"
    echo
    echo "## 后台占用（HOME 后 ${BACKGROUND_WAIT_S}s）"
    echo
    echo "| 项 | 值 |"
    echo "| --- | --- |"
    echo "| 前台服务 ServiceRecord 数 | $(sh_ dumpsys activity services "$PKG" | grep -c 'ServiceRecord') |"
    bpid=$(pid_of)
    echo "| 进程是否存活 | ${bpid:-已回收} |"
    if [ -n "$bpid" ]; then
        echo "| oom_score_adj | $(sh_ cat /proc/$bpid/oom_score_adj) |"
    fi
    echo "| ps RSS(kB) | $(sh_ ps -A -o PID,RSS,NAME | grep "$PKG" | awk '{print $2}' | head -1) |"
} >> "$report"

{
    echo
    echo "## 播放相关内存"
    echo
} >> "$report"
if [ "$PLAYBACK_CYCLES" -gt 0 ]; then
    sh_ am start -n "$PKG/$PKG$ACTIVITY" >/dev/null
    sleep 3
    reposition_top
    : > "$tmp/mem-playback.md"
    echo "| 状态 | TOTAL PSS | TOTAL RSS | Native Heap | Dalvik Heap | Dalvik Other | Stack | Gfx dev | EGL mtrack | .so mmap | .dex mmap |" >> "$report"
    echo "| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |" >> "$report"
    ok=0
    miss=0
    i=1
    while [ "$i" -le "$PLAYBACK_CYCLES" ]; do
        if playback_cycle; then ok=$((ok + 1)); else miss=$((miss + 1)); fi
        if [ $((i % 5)) -eq 0 ] || [ "$i" = "$PLAYBACK_CYCLES" ]; then
            mem_sample "播放->返回首页 x$i" "$tmp/mem-playback.md"
        fi
        i=$((i + 1))
    done
    cat "$tmp/mem-playback.md" >> "$report"
    echo >> "$report"
    echo "闭环成功 $ok 次，未起播 $miss 次（未起播 >0 说明首页续看卡片或详情主按钮落点漂移，本表不可用）。" >> "$report"
    echo >> "$report"
else
    echo "SKIPPED：内存增长方向需要真实播放回路，用 \`--playback-cycles 20\` 补测（自动点首页首张续看卡片起播）。" >> "$report"
    echo >> "$report"
fi

{
    echo "## 指标口径"
    echo
    echo "- 帧时来源：\`dumpsys gfxinfo $PKG\`（每轮 \`reset\` 后累计）。Janky%、P50/P90/P95/P99 取设备自报值，并由 HISTOGRAM 独立复算做交叉核对（表内 ↳ 行）。"
    echo "- 1% Low / 0.1% Low：最慢 1%/0.1% 帧的瞬时 fps（1000/帧时）算术平均；帧数不足时至少取 1 帧，因此短轮的 0.1% Low 无统计意义，只看长轮。"
    echo "- 直方图在 ~133ms 以上桶长约 50ms，长尾帧时被低估；口径固定，只做同法前后对比。"
    echo "- >2×deadline：帧时 > ${deadline_ms}ms×2 的帧占比；刷新率每次现采（本机 $supported_rates，本次 ${refresh_rate}Hz）。"
    echo "- CPU：\`top -b -n $TOP_SAMPLES -d 1 -H\` 丢弃首个累计样本，取区间样本按线程名求均值；单位是单核百分比。"
    echo
    echo "## 已知限制"
    echo
    echo "- \`input swipe\` 不是手指 fling，绝对值有偏，只用于同法前后对比。"
    echo "- 冷图片缓存无法构造：release 包非 debuggable，\`run-as\` 与 su 均不可用，force-stop 只清掉内存缓存（磁盘缓存保留）。本表口径是「进程冷 / 磁盘热」。"
    echo "- 回到顶部的位移在计时窗口之外，但可能触发一次下拉刷新，故每轮 reset 前额外 settle 4s。"
    echo "- 未使用 perfetto：本机无 trace-processor/traceconv，帧时精度受 gfxinfo 分桶限制。"
    echo "- 环境表 Git 一栏带 (dirty worktree) 时，这份基线无法对应到确切 commit；跨版本比较前先确认装机 APK 与 commit 的对应关系（必要时记录 APK 的 SHA-256）。"
    echo
    echo "复现：\`bash scripts/perf/measure-home.sh --rounds $ROUNDS --swipes $SWIPES_PER_ROUND --long-swipes $LONG_RUN_SWIPES\`"
} >> "$report"

echo "report written: $report"
