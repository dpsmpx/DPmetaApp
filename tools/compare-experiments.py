#!/usr/bin/env python3
"""Сопоставление замеров A–D (ТЗ автоматизации, §18), без запуска ИИ.

Вход: массив записей case/revision/environment/repeat/mode/usage.
usage — неизменённый JSON из карточки расхода задачи.
Выход: JSON с качеством всех прогонов и парными сравнениями A с B/C/D.
"""
import argparse
import json
from decimal import Decimal, InvalidOperation, localcontext
from pathlib import Path
import re
import sys

MODES = ("A", "B", "C", "D")
VERDICTS = ("PASS", "FAIL", "BLOCKED", "NEEDS_REVIEW", "INCOMPLETE")
MAX_BYTES = 8 * 1024 * 1024
MAX_RUNS = 10000
MAX_COUNTER = 2**63 - 1
RESOURCE_FIELDS = ("elapsedMs", "cpuMs", "peakRssKiB")


def counter(value):
    if type(value) is not int or not 0 <= value <= MAX_COUNTER:
        raise ValueError("счётчик должен быть целым неотрицательным числом")
    return value


def flag(value):
    if type(value) is not bool:
        raise ValueError("ожидалось логическое значение")
    return value


def money(value):
    if value is None:
        return None
    if not isinstance(value, str) or not re.fullmatch(r"[0-9]{1,20}(?:\.[0-9]{1,20})?", value):
        raise ValueError("стоимость — десятичная строка или null")
    return Decimal(value)


def label(value):
    if not isinstance(value, str) or not 1 <= len(value) <= 256 or any(ord(c) < 32 or ord(c) == 127 for c in value):
        raise ValueError("метка прогона должна содержать 1–256 знаков без управляющих символов")
    return value


def read_resources(raw):
    if raw is None:
        return {field: None for field in RESOURCE_FIELDS}
    if not isinstance(raw, dict) or set(raw) != {"format", "version", "scope", "exitCode", *RESOURCE_FIELDS}:
        raise ValueError("неверные поля замера ресурсов")
    if raw["format"] != "dpai.experiment-resources" or type(raw["version"]) is not int or raw["version"] != 1 or raw["scope"] != "linux-waited-children":
        raise ValueError("неподдерживаемая область замера ресурсов")
    if type(raw["exitCode"]) is not int or not -255 <= raw["exitCode"] <= 255:
        raise ValueError("неверный код выхода процесса")
    return {field: counter(raw[field]) for field in RESOURCE_FIELDS}


def read_run(row):
    required = {"case", "revision", "environment", "repeat", "mode", "usage"}
    if not isinstance(row, dict) or not required <= set(row) <= required | {"resources"}:
        raise ValueError("неверные поля прогона")
    key = (label(row["case"]), label(row["revision"]), label(row["environment"]), counter(row["repeat"]))
    mode = row["mode"]
    if mode not in MODES:
        raise ValueError("неизвестный режим")
    u = row["usage"]
    if not isinstance(u, dict) or set(u) != {
        "format", "version", "calls", "tokens", "durationMs", "costUsd", "observedUsd",
        "costPartial", "costEstimated", "acceptance", "retries", "reviewFindings"
    } or u["format"] != "dpai.experiment-usage" or type(u["version"]) is not int or u["version"] != 1:
        raise ValueError("неподдерживаемый снимок расхода")
    t = u["tokens"]
    if not isinstance(t, dict) or not set(t) <= {"known", "incomplete"}:
        raise ValueError("неверное поле tokens")
    tokens = counter(t["known"]) if "known" in t else None
    partial = flag(t.get("incomplete", False))
    cost = money(u["costUsd"])
    observed = money(u["observedUsd"])
    cost_partial = flag(u["costPartial"])
    estimated = flag(u["costEstimated"])
    if observed is not None and (cost is None or observed > cost):
        raise ValueError("наблюдаемая стоимость больше общей")
    verdict = u["acceptance"]
    if verdict not in VERDICTS:
        raise ValueError("неизвестный итог приёмки")
    return key, mode, {
        "tokens": None if partial else tokens, "cost": None if cost_partial else cost,
        "observed": observed, "estimated": estimated,
        "verdict": verdict, "calls": counter(u["calls"]), "durationMs": counter(u["durationMs"]),
        "retries": counter(u["retries"]), "reviewFindings": counter(u["reviewFindings"]),
        **read_resources(row.get("resources")),
    }


def compare(rows):
    if not isinstance(rows, list) or not 1 <= len(rows) <= MAX_RUNS:
        raise ValueError("ожидался непустой массив до 10000 прогонов")
    groups = {}
    quality = {m: {"runs": 0, **{v: 0 for v in VERDICTS}, "retries": 0, "reviewFindings": 0} for m in MODES}
    for row in rows:
        key, mode, run = read_run(row)
        group = groups.setdefault(key, {})
        if mode in group:
            raise ValueError("повторная запись одного режима в той же паре")
        group[mode] = run
        q = quality[mode]
        q["runs"] += 1
        q[run["verdict"]] += 1
        q["retries"] += run["retries"]
        q["reviewFindings"] += run["reviewFindings"]

    def totals(pairs, field, eligible=lambda a, b: True):
        valid = [(a[field], b[field]) for a, b in pairs
                 if a[field] is not None and b[field] is not None and eligible(a, b)]
        if not valid:
            return {"pairs": 0, "baseline": None, "candidate": None, "difference": None}
        with localcontext() as ctx:
            ctx.prec = 64
            a = sum(x for x, _ in valid)
            b = sum(y for _, y in valid)
            return {"pairs": len(valid), "baseline": a, "candidate": b, "difference": b - a}

    comparisons = {}
    for mode in MODES[1:]:
        paired = [(g["A"], g[mode]) for g in groups.values() if "A" in g and mode in g]
        passed = [(a, b) for a, b in paired if a["verdict"] == b["verdict"] == "PASS"]
        comparisons[mode] = {
            "matched": len(paired), "bothPassed": len(passed),
            "baselineOnlyPassed": sum(a["verdict"] == "PASS" and b["verdict"] != "PASS" for a, b in paired),
            "candidateOnlyPassed": sum(a["verdict"] != "PASS" and b["verdict"] == "PASS" for a, b in paired),
            "unpairedGroups": sum(("A" in g) != (mode in g) for g in groups.values()),
            "allMatched": {field: totals(paired, field) for field in ("tokens", "calls", "durationMs", "retries", "reviewFindings")},
            "bothPassedMetrics": {field: totals(passed, field) for field in ("tokens", "calls", "durationMs")},
            "resourcesAllMatched": {field: totals(paired, field) for field in RESOURCE_FIELDS},
            "resourcesBothPassed": {field: totals(passed, field) for field in RESOURCE_FIELDS},
            "observedCost": totals(paired, "cost", lambda a, b: all(
                not x["estimated"] and x["observed"] == x["cost"] for x in (a, b))),
            "estimatedCost": totals(paired, "cost", lambda a, b: all(x["estimated"] and x["observed"] is None for x in (a, b))),
        }
    return {"format": "dpai.experiment-comparison", "version": 1, "quality": quality, "comparisons": comparisons}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("input", type=Path)
    args = parser.parse_args()
    try:
        with args.input.open("rb") as source:
            data = source.read(MAX_BYTES + 1)
        if len(data) > MAX_BYTES:
            raise ValueError("файл больше 8 МиБ")
        report = compare(json.loads(data))
        print(json.dumps(report, ensure_ascii=False, indent=2, default=str))
        return 0
    except (OSError, ValueError, InvalidOperation, RecursionError) as error:
        print(f"Сравнение не выполнено: {error}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main())
