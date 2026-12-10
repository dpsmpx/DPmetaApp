#!/usr/bin/env python3
"""Сопоставление замеров A–D (ТЗ автоматизации, §18), без запуска ИИ.

Вход: массив записей case/revision/environment/repeat/mode/usage.
usage — неизменённый JSON из карточки расхода задачи.
Выход: JSON с качеством всех прогонов и парными сравнениями A с B/C/D.
"""
import argparse
import hashlib
import json
from decimal import Decimal, InvalidOperation, localcontext
from pathlib import Path
import re
import sys
import unicodedata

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
    if (not isinstance(value, str) or not 1 <= len(value) <= 256 or not value.strip()
            or any(unicodedata.category(c) in ("Cc", "Cs") for c in value)):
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


def identity(row):
    key = (label(row["case"]), label(row["revision"]), label(row["environment"]), counter(row["repeat"]))
    if key[3] == 0:
        raise ValueError("номер повтора начинается с 1")
    mode = row["mode"]
    if mode not in MODES:
        raise ValueError("неизвестный режим")
    return key, mode


def make_plan(spec):
    """Фиксируем состав эксперимента до измерений; порядок циклически меняется."""
    if not isinstance(spec, list) or not 1 <= len(spec) <= MAX_RUNS:
        raise ValueError("ожидался массив спецификаций задач")
    slots = []
    seen = set()
    for case in spec:
        if not isinstance(case, dict) or set(case) != {"case", "revision", "environment", "repeats", "modes"}:
            raise ValueError("неверная спецификация задачи")
        modes = case["modes"]
        if not isinstance(modes, list) or not modes or any(m not in MODES for m in modes) or len(modes) != len(set(modes)) or "A" not in modes:
            raise ValueError("нужны уникальные режимы, включая базовый A")
        repeats = counter(case["repeats"])
        if repeats < 1 or len(slots) + repeats * len(modes) > MAX_RUNS:
            raise ValueError("недопустимое количество запланированных прогонов")
        for repeat in range(1, repeats + 1):
            shift = (repeat - 1) % len(modes)
            for mode in modes[shift:] + modes[:shift]:
                row = {field: label(case[field]) for field in ("case", "revision", "environment")}
                row.update(repeat=repeat, mode=mode)
                key = identity(row)
                if key in seen:
                    raise ValueError("дублирующаяся задача в плане")
                seen.add(key)
                slots.append(dict(row, slot=f"{len(slots) + 1:05d}"))
    return {"format": "dpai.experiment-plan", "version": 1, "slots": slots}


def read_plan(plan):
    if not isinstance(plan, dict) or set(plan) != {"format", "version", "slots"} or plan["format"] != "dpai.experiment-plan" or type(plan["version"]) is not int or plan["version"] != 1:
        raise ValueError("неподдерживаемый план эксперимента")
    slots = plan["slots"]
    if not isinstance(slots, list) or not 1 <= len(slots) <= MAX_RUNS:
        raise ValueError("неверное количество слотов")
    seen = set()
    for i, row in enumerate(slots, 1):
        if not isinstance(row, dict) or set(row) != {"case", "revision", "environment", "repeat", "mode", "slot"} or row["slot"] != f"{i:05d}":
            raise ValueError("неверный слот плана")
        key = identity(row)
        if key in seen or row["repeat"] == 0:
            raise ValueError("повторный или неверный слот плана")
        seen.add(key)
    # Проверяем не только множество слотов, но и канонический порядок:
    # одинаковый набор режимов во всех повторах, без пропусков и перестановок.
    cases = {}
    for row in slots:
        key, mode = identity(row)
        entry = cases.setdefault(key[:3], {"case": key[0], "revision": key[1],
                                           "environment": key[2], "repeats": 0, "modes": []})
        entry["repeats"] = max(entry["repeats"], key[3])
        if key[3] == 1:
            entry["modes"].append(mode)
    if make_plan(list(cases.values()))["slots"] != slots:
        raise ValueError("план не соответствует непрерывным циклическим повторам")
    return slots


def coverage(plan, rows):
    slots = read_plan(plan)
    if not isinstance(rows, list) or len(rows) > MAX_RUNS:
        raise ValueError("неверный массив результатов")
    actual = set()
    for row in rows:
        key, mode, _ = read_run(row)
        if (key, mode) in actual:
            raise ValueError("повторная запись результата")
        actual.add((key, mode))
    planned = {identity(row) for row in slots}
    if actual - planned:
        raise ValueError("результаты содержат незапланированные прогоны")
    missing = [row for row in slots if identity(row) not in actual]
    digest = hashlib.sha256(json.dumps(plan, ensure_ascii=True, sort_keys=True, separators=(",", ":")).encode("ascii")).hexdigest()
    return {"planSha256": digest, "planned": len(slots), "recorded": len(actual), "complete": not missing, "missing": missing}


def unique_object(pairs):
    result = {}
    for key, value in pairs:
        if key in result:
            raise ValueError("повторный ключ JSON")
        result[key] = value
    return result


def reject_constant(value):
    raise ValueError(f"недопустимая константа JSON: {value}")


def read_json(path):
    if not path.is_file():
        raise ValueError("ожидался обычный файл JSON")
    with path.open("rb") as source:
        data = source.read(MAX_BYTES + 1)
    if len(data) > MAX_BYTES:
        raise ValueError("файл больше 8 МиБ")
    return json.loads(data, object_pairs_hook=unique_object, parse_constant=reject_constant)


def collect(plan, directory):
    """Копируем метки только из плана, не угадываем режим по содержимому."""
    if not directory.is_dir():
        raise ValueError("нет каталога снимков")
    slots = read_plan(plan)
    expected = {row["slot"] + suffix for row in slots for suffix in (".json", ".resources.json")}
    for path in directory.iterdir():
        if not path.name.endswith(".json"):
            continue
        if path.name not in expected:
            raise ValueError("каталог содержит незапланированный JSON")
        if path.is_symlink() or not path.is_file():
            raise ValueError("снимок должен быть обычным файлом, не ссылкой")
    rows = []
    for slot in slots:
        usage = directory / (slot["slot"] + ".json")
        resources = directory / (slot["slot"] + ".resources.json")
        if not usage.exists():
            if resources.exists():
                raise ValueError("замер ресурсов без снимка расхода")
            continue
        row = {key: value for key, value in slot.items() if key != "slot"}
        row["usage"] = read_json(usage)
        if resources.exists():
            row["resources"] = read_json(resources)
            if row["resources"] is None:
                raise ValueError("файл замера ресурсов не содержит снимок")
        read_run(row)
        rows.append(row)
    return rows


def read_run(row):
    required = {"case", "revision", "environment", "repeat", "mode", "usage"}
    if not isinstance(row, dict) or not required <= set(row) <= required | {"resources"}:
        raise ValueError("неверные поля прогона")
    key, mode = identity(row)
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


def compare(rows, *, allow_empty=False):
    if not isinstance(rows, list) or len(rows) > MAX_RUNS or (not rows and not allow_empty):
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
    modes = parser.add_mutually_exclusive_group()
    modes.add_argument("--prepare-plan", action="store_true", help="составить план из спецификаций задач")
    modes.add_argument("--collect", type=Path, help="собрать снимки из каталога по входному плану")
    modes.add_argument("--plan", type=Path, help="сверить сравнение с заранее составленным планом")
    parser.add_argument("--require-complete", action="store_true",
                        help="вернуть код 2 для неполного плана, сохранив отчёт")
    args = parser.parse_args()
    if args.require_complete and args.plan is None:
        parser.error("--require-complete требует --plan")
    try:
        data = read_json(args.input)
        if args.prepare_plan:
            report = make_plan(data)
        elif args.collect is not None:
            report = collect(data, args.collect)
        elif args.plan is not None:
            checked = coverage(read_json(args.plan), data)
            report = compare(data, allow_empty=True)
            report["coverage"] = checked
        else:
            report = compare(data)
        print(json.dumps(report, ensure_ascii=False, indent=2, default=str))
        return 2 if args.require_complete and not report["coverage"]["complete"] else 0
    except (OSError, ValueError, InvalidOperation, RecursionError) as error:
        print(f"Сравнение не выполнено: {error}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main())
