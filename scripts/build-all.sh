#!/usr/bin/env bash
# 构建仓库内所有插件。
#
# 用法:
#   scripts/build-all.sh [gradle args...]
#
# 说明:
#   - 每个插件是独立 Gradle 工程（自带 gradlew）；
#   - GRADLE_USER_HOME 默认放到仓库内 .gradle-home/，避免写 ~/.gradle；
#   - 改了 shared/ 之后务必跑这个脚本，保证所有插件里内嵌的 shared 代码一致。
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
export GRADLE_USER_HOME="${GRADLE_USER_HOME:-$ROOT/.gradle-home}"

shopt -s nullglob
plugins=()
for dir in "$ROOT"/plugins-src/*/; do
    [ -x "$dir/gradlew" ] || continue
    plugins+=("$dir")
done

if [ ${#plugins[@]} -eq 0 ]; then
    echo "no plugin projects found under $ROOT" >&2
    exit 1
fi

failed=()
for dir in "${plugins[@]}"; do
    name="$(basename "$dir")"
    echo
    echo "==> building $name"
    if ! (cd "$dir" && ./gradlew build --no-daemon "$@"); then
        failed+=("$name")
    fi
done

echo
if [ ${#failed[@]} -ne 0 ]; then
    echo "FAILED: ${failed[*]}" >&2
    exit 1
fi

echo "all plugins built:"
for dir in "${plugins[@]}"; do
    name="$(basename "$dir")"
    for jar in "$dir"build/libs/*.jar; do
        [ -f "$jar" ] || continue
        printf '  %-16s %s\n' "$name" "${jar#"$ROOT"/}"
    done
done
