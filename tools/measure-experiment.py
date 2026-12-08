#!/usr/bin/env python3
"""Измерить один явно заданный локальный прогон на Linux, без оболочки.

Снимок не содержит команду, аргументы, окружение или вывод процесса.
"""
import argparse
import json
from pathlib import Path
import subprocess
import sys
import time


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", required=True, type=Path)
    parser.add_argument("command", nargs=argparse.REMAINDER)
    args = parser.parse_args()
    command = args.command
    if command[:1] == ["--"]:
        command = command[1:]
    if not command:
        parser.error("нужна команда после --")
    if sys.platform != "linux":
        parser.error("замер RSS определён только для Linux")
    import resource

    # Отдельный процесс измерителя на каждый запуск: RUSAGE_CHILDREN не
    # должен включать предыдущие прогоны. Существующий снимок не заменяем.
    try:
        with args.output.open("x", encoding="utf-8") as output:
            before = resource.getrusage(resource.RUSAGE_CHILDREN)
            started = time.monotonic_ns()
            try:
                result = subprocess.run(command, check=False)
            except OSError as error:
                print(f"Не удалось запустить команду: {error}", file=sys.stderr)
                return 1
            elapsed = (time.monotonic_ns() - started) // 1_000_000
            after = resource.getrusage(resource.RUSAGE_CHILDREN)
            cpu = round((after.ru_utime + after.ru_stime - before.ru_utime - before.ru_stime) * 1000)
            report = {
                "format": "dpai.experiment-resources", "version": 1,
                "scope": "linux-waited-children",
                "elapsedMs": elapsed, "cpuMs": max(0, cpu),
                "peakRssKiB": after.ru_maxrss,
                "exitCode": result.returncode,
            }
            json.dump(report, output, ensure_ascii=False, indent=2)
            output.write("\n")
    except OSError as error:
        print(f"Не удалось записать замер: {error}", file=sys.stderr)
        return 1
    return result.returncode if result.returncode >= 0 else 128 - result.returncode


if __name__ == "__main__":
    sys.exit(main())
