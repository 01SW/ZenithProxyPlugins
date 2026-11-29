#!/usr/bin/env bash
# 从仓库根启动 ZenithProxy（工作目录 = 本脚本目录）。
# 前置条件：ZenithProxy.jar、plugins/ 下的插件 jar、config/ 下的配置都存在。
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")"

if [ ! -f ZenithProxy.jar ]; then
    echo "ZenithProxy.jar not found in $(pwd)" >&2
    echo "Download the java release jar and place it here first." >&2
    exit 1
fi

# 没有配置 Discord 时，默认关闭 Discord，避免启动时卡在交互输入。
if [ -z "${ZENITH_DISCORD_DISABLED:-}" ] && [ -z "${ZENITH_DISCORD_TOKEN:-}" ]; then
    export ZENITH_DISCORD_DISABLED=true
fi

exec java -jar ZenithProxy.jar "$@"
