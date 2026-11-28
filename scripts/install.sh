#!/usr/bin/env bash
# 构建并安装所有插件到 ZenithProxy 工作目录的 plugins/。
#
# 用法:
#   scripts/install.sh <zenithproxy-workdir> [gradle args...]
#
# 例:
#   scripts/install.sh /opt/ZenithProxy
#
# 说明:
#   - 只复制 jar，不碰目标目录里的 config.json / config/ / 日志；
#   - 同名插件的旧版本 jar 会先被删除，避免同一 id 多个 jar 竞争；
#   - 如果插件还没构建过，会先构建。
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
TARGET="${1:-}"
if [ -z "$TARGET" ]; then
    echo "usage: $0 <zenithproxy-workdir> [gradle args...]" >&2
    exit 64
fi
shift || true

mkdir -p "$TARGET/plugins"
TARGET="$(cd "$TARGET" && pwd)"

shopt -s nullglob
installed=0
for dir in "$ROOT"/plugins-src/*/; do
    [ -x "$dir/gradlew" ] || continue
    name="$(basename "$dir")"
    jar_glob="$dir"build/libs/*.jar
    jars=($jar_glob)
    if [ ${#jars[@]} -eq 0 ]; then
        echo "==> $name: no jar, building"
        (cd "$dir" && GRADLE_USER_HOME="${GRADLE_USER_HOME:-$ROOT/.gradle-home}" ./gradlew build --no-daemon "$@")
        jars=($jar_glob)
    fi
    [ ${#jars[@]} -gt 0 ] || { echo "==> $name: still no jar, skipped" >&2; continue; }

    plugin_name="$(sed -n 's/^plugin_name=//p' "$dir"gradle.properties | head -n1)"
    if [ -n "$plugin_name" ]; then
        rm -f "$TARGET/plugins/$plugin_name"-*.jar
    fi
    for jar in "${jars[@]}"; do
        cp -f "$jar" "$TARGET/plugins/"
        echo "==> $name: installed $(basename "$jar")"
        installed=$((installed + 1))
    done
done

if [ "$installed" -eq 0 ]; then
    echo "nothing installed" >&2
    exit 1
fi

echo
echo "installed $installed jar(s) into $TARGET/plugins"
echo "plugin configs live in $TARGET/config/<plugin-id>/config.json"
