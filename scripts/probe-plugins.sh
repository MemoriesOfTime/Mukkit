#!/usr/bin/env bash
#
# 单插件隔离探针：每个 phar 单独起一次真服务端，回答"它到底能不能启、卡在哪"。
#
# 为什么不一次装全部：PocketMine 的 Server::__construct() 在 loadPlugins()/enablePlugins()
# 任一步失败时直接抛出，宿主进程退出，JVM 只看到 "plugin host closed the connection"。
# 也就是说一个坏 phar 会把整台服带走 —— 混着装只能得到"起不来"，得不到"是谁"。
# 所以这里一个插件一个数据目录、一次启动、一份日志。
#
# 默认在 Docker 里跑（linux/amd64）：pmmp 的 PHP 只发 Linux-x86_64，Apple Silicon 上跑
# amd64 模拟才用得到 jar 里那份带 pmmpthread 的真 PHP，也才接近部署环境。
#
# 用法：
#   bash scripts/probe-plugins.sh                          # 探 run/plugins-catalog/*.phar
#   bash scripts/probe-plugins.sh run/plugins-catalog/PlayerVaults-3.5.3.phar
#   PROBE_HOST=1 bash scripts/probe-plugins.sh              # 在宿主机跑（调试用，用宿主的 PHP）
#   PROBE_EXTRA=EconomyAPI.phar:run/m2/plugins/EconomyAPI.phar bash scripts/probe-plugins.sh
#
# 判据（写进报告的 status 列）：
#   enabled   PM 的 onEnable 跑完，且出现在宿主统计的插件列表里
#   loaded    加载成功但没有出现在列表里（通常是 onEnable 被上游静默跳过）
#   boot-fail 服务端没起来：插件把宿主带崩了，或配置错误
#   load-fail PM 明确拒绝（API 不兼容、缺依赖、plugin.yml 坏）
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"

CATALOG="${PROBE_CATALOG:-$ROOT/run/plugins-catalog}"
OUT="${PROBE_OUT:-$ROOT/run/plugin-probe}"
IMAGE="${PROBE_IMAGE:-mukkit-server:latest}"
WAIT_TICKS="${PROBE_WAIT_TICKS:-240}"   # 240 × 0.5s = 120s 上限
HOST_MODE="${PROBE_HOST:-0}"
MUKKIT_JAR="${MUKKIT_JAR:-$ROOT/mukkit-nukkit/build/libs/Mukkit.jar}"

mkdir -p "$OUT/_server"

NUKKIT_JAR="$(bash scripts/nukkit-jar.sh)"
cp -f "$NUKKIT_JAR" "$OUT/_server/Nukkit.jar"
NUKKIT_BASENAME="$(basename "$NUKKIT_JAR")"

if [ ! -f "$MUKKIT_JAR" ]; then
    printf 'Mukkit.jar 不存在：%s\n先跑 ./gradlew :mukkit-nukkit:jar\n' "$MUKKIT_JAR" >&2
    exit 1
fi

# 目标清单：显式参数优先，否则目录里全部 phar。
TARGETS=()
if [ "$#" -gt 0 ]; then
    TARGETS=("$@")
else
    while IFS= read -r f; do TARGETS+=("$f"); done < <(ls -1 "$CATALOG"/*.phar 2>/dev/null | sort)
fi
if [ "${#TARGETS[@]}" -eq 0 ]; then
    printf '没有可探的 phar（%s）。先跑 scripts/fetch-plugins.sh 或手工放进去。\n' "$CATALOG" >&2
    exit 1
fi

# 可选附加件（如 EconomyAPI），形如 宿文件名:源路径，逗号分隔。
EXTRA_NAME="${PROBE_EXTRA_NAME:-}"
EXTRA_SRC="${PROBE_EXTRA_SRC:-}"
if [ -n "${PROBE_EXTRA:-}" ]; then
    EXTRA_NAME="${PROBE_EXTRA%%:*}"
    EXTRA_SRC="${PROBE_EXTRA#*:}"
fi

# 宿主机模式与 Docker 模式的路径换算：容器里仓库挂在 /work，工作目录用相对路径。
REL_OUT="${OUT#"$ROOT"/}"

run_server() {
    local dir="$1" log="$2"
    local rel_dir="$REL_OUT/$(basename "$dir")"
    {
        if [ "$HOST_MODE" = "1" ]; then
            ( cd "$dir" && java -jar "$OUT/_server/Nukkit.jar" )
        else
            docker run --rm -i --platform linux/amd64 \
                -v "$ROOT":/work \
                -w "/work/$rel_dir" \
                "$IMAGE" \
                java -jar "/work/$REL_OUT/_server/Nukkit.jar"
        fi
    } > "$log" 2>&1
}

printf '== 探针：%d 个插件，模式=%s\n' "${#TARGETS[@]}" \
    "$([ "$HOST_MODE" = "1" ] && echo 宿主机 || echo docker)"

PASS=0
FAIL=0
REPORT="$OUT/report.tsv"
: > "$REPORT"

# ---------------------------------------------------------------------------
# COMBO 模式：全部装进同一个服务端，验证"能不能共存"。
# 隔离模式回答"是谁坏了"，这个回答"一起跑还活不活"——两者缺一不可：
# 真部署里装的就是一堆插件，而 PM 的 enablePlugins 是按依赖图排序的，
# 两个各自能启的插件可能因为加载顺序互相踩（BankGUI 与 EconomyAPI 就是这样）。
# ---------------------------------------------------------------------------
if [ "${PROBE_COMBO:-0}" = "1" ]; then
    dir="$OUT/combo"
    log="$dir/probe.log"
    mkdir -p "$dir/plugins"
    rm -f "$dir/plugins"/*.jar "$dir/plugins"/*.phar "$log"
    cp -f "$MUKKIT_JAR" "$dir/plugins/"
    for phar in "${TARGETS[@]}"; do
        [ -f "$phar" ] || continue
        cp -f "$phar" "$dir/plugins/"
    done
    if [ -n "$EXTRA_NAME" ] && [ -f "$EXTRA_SRC" ]; then
        cp -f "$EXTRA_SRC" "$dir/plugins/$EXTRA_NAME"
    fi
    cat > "$dir/server.properties" <<'EOF'
server-port=0
enable-query=off
level-type=flat
spawn-protection=0
white-list=off
xbox-auth=off
EOF
    cat > "$dir/nukkit-mot.yml" <<'EOF'
performance-settings:
  thread-watchdog: false
network-settings:
  nethernet:
    enabled: false
EOF
    printf 'combo ... '
    set +e
    (
        for _ in $(seq 1 "$WAIT_TICKS"); do
            if [ -f "$log" ] && grep -q "Done (" "$log" 2>/dev/null; then break; fi
            sleep 0.5
        done
        sleep 3
        echo "mukkit status"
        sleep 2
        echo "stop"
        sleep 3
    ) | run_server "$dir" "$log"
    set -e

    listed="$(grep -o "个 PM 插件 ([^)]*)" "$log" 2>/dev/null | head -1 || true)"
    printf '\n宿主统计：%s\n' "${listed:-（无）}"
    printf '宿主就绪行：\n'
    grep -E "^\[mukkit\] host ready|profile=|个 PM 插件" "$log" 2>/dev/null | tail -3 || true
    printf '\n逐插件：\n'
    for phar in "${TARGETS[@]}"; do
        [ -f "$phar" ] || continue
        slug="$(basename "$phar" .phar)"
        short="$(printf '%s' "$slug" | sed 's/-.*//')"
        if printf '%s' "$listed" | grep -qi "$short"; then
            printf '  %-10s %s\n' "OK" "$slug"
            PASS=$((PASS + 1))
        else
            printf '  %-10s %s\n' "MISSING" "$slug"
            FAIL=$((FAIL + 1))
        fi
        printf '%s\t%s\n' "$slug" "$(printf '%s' "$listed" | grep -qi "$short" && echo enabled || echo missing)" >> "$REPORT"
    done
    printf '\n桥的能力信号（packet.unsupported 等）：\n'
    grep -oE "packet\.unsupported: [A-Za-z]+|unknown sound name: '[^']*'|not a container" "$log" 2>/dev/null \
        | sort | uniq -c | sort -rn | head -12 || printf '  （无）\n'
    printf '\n== 汇总：%d 在册 / %d 缺席\n' "$PASS" "$FAIL"
    printf '日志：%s\n' "$log"
    exit $([ "$FAIL" -eq 0 ] && echo 0 || echo 1)
fi

for phar in "${TARGETS[@]}"; do
    [ -f "$phar" ] || { printf '跳过（不存在）：%s\n' "$phar"; continue; }
    slug="$(basename "$phar" .phar)"
    dir="$OUT/$slug"
    log="$dir/probe.log"
    mkdir -p "$dir/plugins"
    rm -f "$dir/plugins"/*.jar "$dir/plugins"/*.phar "$log"

    cp -f "$MUKKIT_JAR" "$dir/plugins/"
    cp -f "$phar" "$dir/plugins/"
    if [ -n "$EXTRA_NAME" ] && [ -f "$EXTRA_SRC" ]; then
        cp -f "$EXTRA_SRC" "$dir/plugins/$EXTRA_NAME"
    fi

    # port=0：不监听，避免并行/残留端口冲突。level-type=flat：世界生成不拖时间。
    cat > "$dir/server.properties" <<'EOF'
server-port=0
enable-query=off
level-type=flat
spawn-protection=0
white-list=off
xbox-auth=off
EOF
    cat > "$dir/nukkit-mot.yml" <<'EOF'
performance-settings:
  thread-watchdog: false
network-settings:
  nethernet:
    enabled: false
EOF

    printf '%s ... ' "$slug"
    set +e
    (
        for _ in $(seq 1 "$WAIT_TICKS"); do
            if [ -f "$log" ] && grep -q "Done (" "$log" 2>/dev/null; then
                break
            fi
            sleep 0.5
        done
        sleep 3
        echo "mukkit status"
        sleep 2
        echo "stop"
        sleep 3
    ) | run_server "$dir" "$log"
    set -e

    # ---- 归类 ----------------------------------------------------------------
    status="unknown"
    detail=""
    if grep -q "Done (" "$log"; then
        # 宿主统计里的插件列表是"真的启了"的证据；PM 自己的 Enabled 行只说明它试过。
        if grep -q "个 PM 插件" "$log"; then
            listed="$(grep -o "个 PM 插件 ([^)]*)" "$log" | head -1)"
            short="$(printf '%s' "$slug" | sed 's/-.*//')"
            if printf '%s' "$listed" | grep -qi "$short"; then
                status="enabled"
            else
                status="loaded"
                detail="不在宿主列表：$listed"
            fi
        else
            status="boot-ok"
            detail="服务端起来了，但没有插件统计行"
        fi
    elif grep -qiE "Could not load plugin|Failed to load plugin|requires API|API version" "$log"; then
        status="load-fail"
        detail="$(grep -iE "Could not load plugin|Failed to load plugin|requires API|API version" "$log" | head -1 | cut -c1-160)"
    elif grep -qiE "plugin host closed the connection|Fatal error|Uncaught|Stack trace" "$log"; then
        status="boot-fail"
        detail="$(grep -iE "plugin host closed|Fatal error|Uncaught" "$log" | head -1 | cut -c1-160)"
    else
        status="boot-fail"
        detail="120s 内没到 Done ("
    fi

    # 桥的能力缺口信号：这些行是"插件想做的事桥还不会"。
    # pipefail 下 grep 无匹配会让整条赋值失败，所以显式兜底 —— 没信号正是好消息。
    gaps="$(grep -oE "packet\.unsupported: [A-Za-z]+|unknown sound name: '[^']*'|player\.state: [^|]{0,40}|entity\.state: [^|]{0,40}|not a container|main\.class\.missing" "$log" 2>/dev/null | sort | uniq -c | sort -rn | head -6 | tr '\n' ';' | tr -d '\t' || true)"

    if [ "$status" = "enabled" ] || [ "$status" = "loaded" ]; then
        PASS=$((PASS + 1))
        printf '%-10s %s\n' "OK" "$status"
    else
        FAIL=$((FAIL + 1))
        printf '%-10s %s\n' "FAIL" "$status  ${detail:0:90}"
    fi

    printf '%s\t%s\t%s\t%s\n' "$slug" "$status" "$detail" "$gaps" >> "$REPORT"
done

printf '\n== 汇总：%d 通过 / %d 未通过\n' "$PASS" "$FAIL"
printf '报告：%s\n' "$REPORT"
column -t -s $'\t' "$REPORT" 2>/dev/null | sed 's/  */ /g' | cut -c1-200 || cat "$REPORT"

[ "$FAIL" -eq 0 ]
