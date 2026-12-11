#!/usr/bin/env python3
"""Подготовка образа, компиляции и runtime classpath Robolectric до запуска тестов."""
import argparse
from pathlib import Path
import re
import subprocess
import sys
import time


ROOT = Path(__file__).resolve().parents[1]
COMMAND = ("./gradlew", "--console=plain", ":shell:prepareRobolectricImage",
           ":shell:prepareScreenshotDependencies", "-Pdpmeta.screenshots")
OFFLINE_MISS = re.compile(r"No cached version.*available for offline mode|"
                          r"No cached resource.*available for offline mode|"
                          r"not available for offline mode", re.IGNORECASE)
# Только явно временные ответы сервера; ошибки сборки, сумм и TLS не исправляет повтор.
TRANSIENT = re.compile(r"Received status code (?:429|502|503|504) from server:")
PERMANENT = re.compile(
    r"Dependency verification failed|verification failed|checksum.*(?:failed|mismatch)|"
    r"Script compilation error|Compilation error|^e:|"
    r"Configuration with name .* not found|"
    r"PKIX path building failed|SSLHandshakeException|No space left on device|"
    r"Received status code (?!429\b|502\b|503\b|504\b)\d+ from server:",
    re.IGNORECASE | re.MULTILINE,
)


def attempt_preparation(root: Path, path: Path, offline=False) -> tuple[int, str]:
    command = COMMAND + (("--offline",) if offline else ())
    with path.open("w", encoding="utf-8") as log:
        with subprocess.Popen(command, cwd=root, stdout=subprocess.PIPE,
                              stderr=subprocess.STDOUT, text=True,
                              encoding="utf-8", errors="replace") as process:
            for line in process.stdout:
                log.write(line)
                print(line, end="", flush=True)
            code = process.wait()
    return code, path.read_text(encoding="utf-8")


def prepare(root: Path, logs: Path, sleep=time.sleep, offline_first=False) -> int:
    logs.mkdir(parents=True, exist_ok=True)
    if offline_first:
        print("Robolectric: checking verified local dependencies", flush=True)
        code, output = attempt_preparation(root, logs / "prepare-0-offline.log", offline=True)
        if code == 0:
            return 0
        if PERMANENT.search(output) or not OFFLINE_MISS.search(output):
            return code if code > 0 else 1
        print("Robolectric: cache miss; resolving missing dependencies online", flush=True)
    for attempt in range(1, 4):
        print(f"Robolectric: preparation {attempt}/3", flush=True)
        code, output = attempt_preparation(root, logs / f"prepare-{attempt}.log")
        if code == 0:
            if not offline_first:
                return 0
            # Verify that the complete preparation is reproducible without a
            # network before handing control to the actual test processes.
            print("Robolectric: confirming prepared dependencies offline", flush=True)
            verified, _ = attempt_preparation(root, logs / "prepare-verified-offline.log", offline=True)
            return verified if verified >= 0 else 1
        if attempt == 3 or not TRANSIENT.search(output) or PERMANENT.search(output):
            return code if code > 0 else 1
        delay = 15 * attempt
        print(f"Robolectric: temporary HTTP failure; retry in {delay} s. Tests have not run.", flush=True)
        sleep(delay)
    return 1


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--log-dir", type=Path, default=ROOT / "build/reports/robolectric-preparation")
    parser.add_argument("--offline-first", action="store_true", help="use network only for a confirmed local cache miss")
    args = parser.parse_args()
    try:
        return prepare(ROOT, args.log_dir, offline_first=args.offline_first)
    except OSError as error:
        print(f"Robolectric: preparation could not run: {error}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main())
