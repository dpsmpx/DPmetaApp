#!/bin/bash
if [[ "${GITHUB_ACTIONS:-}" == true && "${1:-}" == full ]]; then
    mkdir -p "$RUNNER_TEMP/armkeys"
    arm=$(docker create --platform linux/arm64 alpine:3.24)
    docker cp "$arm:/etc/apk/keys/." "$RUNNER_TEMP/armkeys/"
    docker rm "$arm"
    docker run --platform linux/amd64 --pull=always --rm -v "$RUNNER_TEMP/armkeys:/armkeys:ro" alpine:3.24 sh -ec '
      cp /armkeys/*.pub /etc/apk/keys/
      ls /etc/apk/keys/
      for arch in x86_64 aarch64; do
        mkdir "/tmp/$arch"; cd "/tmp/$arch"
        apk --arch "$arch" --no-cache fetch talloc-dev talloc-static musl-dev linux-headers bsd-compat-headers
        echo "Signed index $arch"
        sha256sum *.apk
      done' || echo "Alpine audit failed" >&2
fi
# Проверки репозитория: tools/check/run.sh [static|full [--strict]] [--verbose] [--write-status]
#   static — структура, текст, секреты, ссылки, номера, процесс, ядро, wrapper (секунды);
#   full   — то же, самотесты проверок, проверки подсистемы dpai/ и ./gradlew build из корня
#            (перед переводом PR из черновика и перед вливанием);
#   --strict — с full: пропуск сборки (нет JDK, нет Android SDK) — ошибка (перед выпуском).
# Коды возврата: 0 — пройдено, 1 — находки, 2 — неверный вызов, 3 — сбой проверки.
# Подробности — tools/check/check.py и docs/PROCESS.md, раздел 2.
set -euo pipefail
exec python3 -B -X utf8 "$(dirname "$0")/check.py" "$@"
