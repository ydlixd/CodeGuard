#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"

JAR="CodeGuard.jar"
if [ ! -f "$JAR" ] && [ -d "backend/target" ]; then
  JAR="$(find backend/target -maxdepth 1 -type f -name 'code-review-backend-*.jar' \
    ! -name '*-sources.jar' ! -name '*-javadoc.jar' | sort | tail -n 1 || true)"
fi

if [ -z "${JAR:-}" ] || [ ! -f "$JAR" ]; then
  echo "未找到可执行 JAR。请先按 README 构建前后端。" >&2
  exit 1
fi

export CPCM_LICENSE_MODE="${CPCM_LICENSE_MODE:-community}"

# shellcheck disable=SC2086
exec java ${JAVA_OPTS:-} -jar "$JAR" "$@"
