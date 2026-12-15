#!/usr/bin/env python3
"""Проверки репозитория DPmetaApp — tools/check/run.sh [static|full [--strict]] [--verbose] [--write-status].

По идеям DP-Verify (`DP-Verify:docs/direction/TECHNICAL_TASK.md`), без его кода (D-16):
у каждой проверки — id, число просмотренных объектов и находки «путь:строка: что не так».
Пустая проверка — провал (`DP-Verify:V-07`): проверка, которой нечего проверять, только
выглядит защитой.

Уровни: static — структура, текст, секреты, ссылки, номера, процесс, единое ядро, wrapper,
                 реестр команд (секунды);
        full   — static, самотесты проверок (tests/), проверки подсистем (D-28) и сборка
                 Gradle из корня (`build.gradle`, ТЗ, §14); пропуск (нет JDK, нет
                 Android SDK) назван, а с --strict — ошибка.

Подсистема со своими проверками (SUBSYSTEMS) — каталог со своим процессом: её текст, ссылки
и номера проверяет её команда; здесь — секреты (второй, независимый поиск), раскладка корня
и единое ядро (D-28).
Ключ --write-status переписывает блок состояния README.md из ROADMAP и выходит.

Коды возврата: 0 — пройдено; 1 — есть находки; 2 — неверный вызов;
3 — сбой самой проверки (`DP-Verify:V-10`): исходник ради него не править.
"""
import os
import re
import xml.etree.ElementTree as ET
import shutil
import subprocess
import sys
import time
import traceback
import struct
import zipfile
import hashlib
import io
import tarfile

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
SHOW = 5

DECISIONS = "docs/direction/DECISIONS.md"
TZ = "docs/direction/TECHNICAL_TASK.md"
ROADMAP = "ROADMAP/ROADMAP.md"
README = "README.md"
TODO = "TODO.md"

# В корне — только точки входа (`DPmeta:E-06`) и мастер-ТЗ автора (D-25: на этот путь
# ссылаются другие репозитории); файлы Gradle и модули — с этапа 1 (ТЗ, §6.2); подсистемы (D-28).
ROOT_ALLOW = {
    "README.md", "CLAUDE.md", "TODO.md", "LICENSE", ".gitignore", ".gitattributes",
    "MESTER_TECHNICAL_TASK_ROADMAP.md",
    ".claude", ".github", "docs", "ROADMAP", "tools", "tests",
    "settings.gradle.kts", "build.gradle.kts", "gradle.properties", "gradlew", "gradlew.bat",
    "gradle", "build-logic", "app", "shell", "core", "cli", "config",
    "dpai",
}
# Пакетный файл Windows создан Gradle с CRLF — так и хранится (`.gitattributes`).
CRLF_ALLOWED = {"gradlew.bat"}
# Wrapper корня — копия wrapper подсистемы dpai/ (D-28): одна версия Gradle и одна сверка
# его суммы (`dpai/docs/PROVENANCE.md`).
WRAPPER = ("gradlew", "gradlew.bat", "gradle/wrapper/gradle-wrapper.jar", "gradle/wrapper/gradle-wrapper.properties")
WRAPPER_SOURCE = "dpai/"
# Подсистемы со своим процессом и командой проверок (D-28, D-43): каталог → команда быстрого уровня;
# строка — команда с аргументом `static`, кортеж — команда со своими аргументами.
SUBSYSTEMS = {
    "dpai": "dpai/tools/verify/run.sh",
}
# Строка шага в выводе команды подсистемы: «- ✓ шаг» (dpai), «  ✓ id  итог» (DP Verify),
# «✓ id — что проверено» (SocialMediaImage) или «✓ id (0.0 с)»;
# итог прогона («✓ static пройден», «✓ tools/check.sh: всё зелёное») — не шаг.
SUBSYSTEM_STEP = re.compile(r"^(?:(?:- |  )([✓✗]) (.+)|([✓✗]) (\S+ (?:— |\().+))$", re.M)
# Единое ядро (D-28): эти типы объявлены один раз — в ядре подсистемы dpai.
CORE_TYPES = ("Outcome", "OperationResult", "Diagnostic", "DiagCode", "Secret", "Clock", "ActionLevel", "RepoRef")
CORE_HOME = "dpai/core/src/main/"
CORE_DECL = re.compile(r"^[ \t]*(?:(?:public|internal|private|sealed|data|value|enum|abstract|open|fun|inline)\s+)*"
                       r"(?:class|interface|object|typealias)\s+(" + "|".join(CORE_TYPES) + r")\b", re.M)
# Имена в обратных кавычках, похожие на путь, но не пути: с переездом подсистемы её каталог
# стал первым сегментом таких имён (D-43); срезы docs/audits/ задним числом не правятся.
NOT_PATHS = {
    "dpmeta/docs-sync": "имя ветки DPmeta в срезе docs/audits/2026-10-10-ecosystem.md, не путь",
    "app/src/main/kotlin/com/dpsmpx/dpmeta/app/ui/StatsUi.kt":
        "экран графиков убран по D-112; срез docs/audits/2026-11-05-ui-ux.md задним числом не правится",
}
# Документы автора, которые он ведёт сам (через веб-интерфейс): форма текста не проверяется,
# чтобы не править их ради проверки (D-25).
AUTHOR_FILES = {"MESTER_TECHNICAL_TASK_ROADMAP.md"}
REQUIRED = [
    README, "CLAUDE.md", TODO, "LICENSE", ".gitignore", DECISIONS, TZ, ROADMAP,
    "docs/direction/REQUEST.md", "docs/PROCESS.md", "docs/PROVENANCE.md",
    ".claude/settings.json", ".claude/hooks/session-start.sh", ".github/pull_request_template.md",
]
# Пути, которые документы называют заранее: появятся на своих этапах. Путь появился —
# убрать отсюда (иначе находка): список не должен прятать опечатки.
PLANNED = {
    # Каталог config/ появился с панелями проектов (D-57); остальные файлы ТЗ — со своими этапами.
    "config/site.toml": "адреса и пробы сайта (F-27…F-30) — этап 6",
    "config/platforms.toml": "каталог возможностей площадок (F-67) — этап 6",
}

SECRETS = [
    ("github-token", re.compile(r"\bgh[pousr]_[A-Za-z0-9]{36,}\b")),
    ("github-token", re.compile(r"\bgithub_pat_[A-Za-z0-9_]{40,}\b")),
    ("anthropic-key", re.compile(r"\bsk-ant-[a-z]{3,5}\d{2}-[A-Za-z0-9_\-]{20,}")),
    ("llm-api-key", re.compile(r"\bsk-[A-Za-z0-9_\-]{40,}\b")),
    ("aws-key", re.compile(r"\b(?:AKIA|ASIA)[0-9A-Z]{16}\b")),
    ("google-api-key", re.compile(r"\bAIza[0-9A-Za-z_\-]{35}\b")),
    ("slack-token", re.compile(r"\bxox[abprs]-[0-9A-Za-z\-]{10,}\b")),
    ("telegram-bot-token", re.compile(r"\b\d{8,10}:[A-Za-z0-9_\-]{35}\b")),
    ("private-key", re.compile(r"-----BEGIN (?:RSA |EC |DSA |OPENSSH |PGP |ENCRYPTED )?PRIVATE KEY-----")),
]
KEY_FILES = re.compile(r"(\.jks|\.keystore|\.p12|\.pfx|\.key|(^|/)\.env(\.[^/]*)?|(^|/)\.git-credentials)$")

# Свои номера (ТЗ, §0): решения — в журнале, остальное — строками таблиц ТЗ.
OWN_REF = re.compile(r"(?<![\w:/.\-])([DGSFNITALRQ])-(\d{2})\b")
TZ_DEF = re.compile(r"^\| ([GSFNITALRQ]-\d{2}) \|")
DECISION_HEADING = re.compile(r"^### (D-(\d{2})) — \S")
DECISION_FIELDS = ("**Статус.**", "**Решение.**", "**Почему.**", "**Проверка.**")
# Чужой номер без имени проекта (`DPmeta:C-06`): номера DPmeta, DP-Verify, SocialMediaImage,
# Galdhold и DPlang, DP_game_market_analytic_system.
FOREIGN_BARE = re.compile(r"(?<![\w:/.\-])((?:C|RISK|SQ|E|M|V|ADR|IC|INV)-\d{2,}|ОР-\d+|Д\d+|Р\d+)\b")

TODO_ITEM = re.compile(r"^- `[МСТК]` ")
STAGE = re.compile(r'^### <a id="task-(\d+)"></a>\[([ +])\] Этап (\d+)\. (.+) — `([МСТК])`$')
STEP = re.compile(r"^- \[([ +])\] ")
STATUS_BEGIN = "<!-- status:begin -->"
STATUS_END = "<!-- status:end -->"
STATUS_NOTE = "<!-- Строит tools/check/run.sh --write-status из ROADMAP/ROADMAP.md — руками не править. -->"


class Result:
    def __init__(self, cid):
        self.id = cid
        self.scanned = 0
        self.findings = []
        self.error = None
        self.seconds = 0.0
        # Чего проверка не сделала и почему (нет JDK, нет SDK): в --strict — находка (ТЗ, §14).
        self.skipped = []
        self.notes = []
        self.logs = []

    def add(self, where, msg):
        self.findings.append(f"{where}: {msg}")


class Repo:
    """Рабочее дерево: файлы под git (и новые, не игнорируемые) и их текст."""

    def __init__(self, root, planned=None):
        self.root = root
        self.planned = PLANNED if planned is None else planned
        out = subprocess.run(["git", "-C", root, "ls-files", "-z", "--cached", "--others", "--exclude-standard"],
                             capture_output=True, check=True)
        names = {f for f in out.stdout.decode("utf-8").split("\0") if f}
        self.files = sorted(f for f in names if os.path.isfile(os.path.join(root, f)))
        # Свои файлы — вне подсистем: текст, ссылки и номера подсистемы проверяет её команда (D-28).
        self.own = [f for f in self.files if f.split("/", 1)[0] not in SUBSYSTEMS]
        self.top_dirs = {f.split("/", 1)[0] for f in self.files if "/" in f}
        self._text = {}

    def path(self, rel):
        return os.path.join(self.root, rel)

    def exists(self, rel):
        return os.path.isfile(self.path(rel))

    def raw(self, rel):
        with open(self.path(rel), "rb") as f:
            return f.read()

    def text(self, rel):
        """Текст файла или None, если файл двоичный или не UTF-8."""
        if rel not in self._text:
            data = self.raw(rel)
            try:
                self._text[rel] = None if b"\0" in data[:8192] else data.decode("utf-8")
            except UnicodeDecodeError:
                self._text[rel] = None
        return self._text[rel]

    def texts(self, suffix=None):
        for rel in self.own:
            if suffix and not rel.endswith(suffix):
                continue
            t = self.text(rel)
            if t is not None:
                yield rel, t

    def is_dir(self, rel):
        prefix = rel.rstrip("/") + "/"
        return any(f.startswith(prefix) for f in self.files)


def prose_lines(text):
    """Строки Markdown вне блоков кода: (номер, строка)."""
    fence = False
    for n, line in enumerate(text.split("\n"), 1):
        if line.lstrip().startswith("```"):
            fence = not fence
            continue
        if not fence:
            yield n, line


def slug(heading):
    """Якорь заголовка, как его строит GitHub."""
    s = re.sub(r"<[^>]+>", "", heading).strip().lower()
    s = re.sub(r"[^\w\- ]", "", s)
    return s.replace(" ", "-")


def anchors(text):
    found, seen = set(), {}
    for _, line in prose_lines(text):
        found.update(re.findall(r'<a id="([^"]+)"', line))
        m = re.match(r"^#{1,6} (.+)$", line)
        if m:
            s = slug(m.group(1))
            n = seen.get(s, 0)
            seen[s] = n + 1
            found.add(s if n == 0 else f"{s}-{n}")
    return found


# ---- проверки ----

def check_layout(repo, r):
    """repo.layout — в корне только точки входа; для APK разрешён один workflow (D-187)."""
    entries = sorted({f.split("/", 1)[0] for f in repo.files})
    r.scanned = len(entries)
    for e in entries:
        if e not in ROOT_ALLOW:
            r.add(e, "в корне — только точки входа; перенести в свой каталог (CLAUDE.md, «Где что лежит»)")
    for f in repo.files:
        if f.startswith(".github/workflows/") and f != ".github/workflows/apk.yml":
            r.add(f, "Разрешён только проверенный workflow APK (D-187)")


def check_format(repo, r):
    """format.text — UTF-8, переводы строк LF, перевод строки в конце, без пробелов в конце строк.

    Документы автора (AUTHOR_FILES) не проверяются: их ведёт автор, сессия их не правит.
    """
    for rel in repo.own:
        if rel in AUTHOR_FILES:
            continue
        data = repo.raw(rel)
        if b"\0" in data[:8192]:
            continue
        r.scanned += 1
        try:
            text = data.decode("utf-8")
        except UnicodeDecodeError:
            r.add(rel, "не UTF-8")
            continue
        if "\r" in text and rel not in CRLF_ALLOWED:
            r.add(rel, "переводы строк CRLF или CR — нужен LF")
        if text and not text.endswith("\n"):
            r.add(rel, "нет перевода строки в конце файла")
        for n, line in enumerate(text.split("\n"), 1):
            if line != line.rstrip(" \t"):
                r.add(f"{rel}:{n}", "пробелы в конце строки")
                break


def check_scripts(repo, r):
    """format.scripts — у скриптов shell есть #! и право на исполнение; Python разбирается."""
    for rel in repo.own:
        if rel.endswith(".sh"):
            r.scanned += 1
            if not repo.raw(rel).startswith(b"#!"):
                r.add(rel, "нет строки #! в начале")
            if not os.access(repo.path(rel), os.X_OK):
                r.add(rel, "нет права на исполнение (chmod +x, git update-index --chmod=+x)")
        elif rel.endswith(".py"):
            r.scanned += 1
            try:
                compile(repo.raw(rel), rel, "exec")
            except SyntaxError as e:
                r.add(f"{rel}:{e.lineno}", f"Python не разбирается: {e.msg}")


def check_secrets(repo, r):
    """security.secrets — токены и ключи в тексте, файлы ключей (D-09, D-12). Значение не печатается."""
    for rel in repo.files:
        r.scanned += 1
        if KEY_FILES.search(rel):
            r.add(rel, "файл ключа или секретов — в репозитории запрещён (CLAUDE.md, «Секреты и подпись»)")
            continue
        text = repo.text(rel)
        if text is None:
            continue
        for n, line in enumerate(text.split("\n"), 1):
            for kind, rx in SECRETS:
                if rx.search(line):
                    r.add(f"{rel}:{n}", f"похоже на {kind} — значение не печатается; убрать и отозвать")
                    break


def path_candidate(s):
    """Путь из `обратных кавычек`, который можно сверить с деревом, или None."""
    if any(ch in s for ch in " :*<>{}…|=()$~\"',;\\"):
        return None
    if s.startswith(("/", "-", "./", "../")) or (s.startswith(".") and not s.startswith((".claude/", ".github/"))):
        return None
    if "/" not in s.split("#", 1)[0]:
        return None
    return s


def check_links(repo, r):
    """docs.links — ссылки Markdown и пути в `обратных кавычках` ведут на то, что есть.

    Путь сверяется, если его первый каталог есть в репозитории; путь другого проекта
    пишется `Проект:путь` (`DPmeta:C-06`) и не сверяется. Заранее названные пути —
    PLANNED, с причиной. Имя в обратных кавычках, похожее на путь, но не путь, —
    NOT_PATHS, с причиной; такой путь появился — находка (иначе список прятал бы его).
    """
    anchor_cache = {}

    def anchors_of(rel):
        if rel not in anchor_cache:
            anchor_cache[rel] = anchors(repo.text(rel) or "")
        return anchor_cache[rel]

    for rel, text in repo.texts(".md"):
        base = os.path.dirname(rel)
        for n, line in prose_lines(text):
            for target in re.findall(r"\[[^\]]*\]\(([^)\s]+)\)", line):
                if re.match(r"^[a-z]+:", target):
                    continue
                r.scanned += 1
                path, _, frag = target.partition("#")
                dest = os.path.normpath(os.path.join(base, path)) if path else rel
                if path and not (repo.exists(dest) or repo.is_dir(dest)):
                    r.add(f"{rel}:{n}", f"ссылка ведёт на несуществующий `{path}`")
                elif frag and dest.endswith(".md") and frag not in anchors_of(dest):
                    r.add(f"{rel}:{n}", f"нет якоря `#{frag}` в `{dest}`")
            for code in re.findall(r"`([^`\n]+)`", line):
                cand = path_candidate(code)
                if not cand:
                    continue
                path, _, frag = cand.partition("#")
                if path.split("/", 1)[0] not in repo.top_dirs:
                    continue
                r.scanned += 1
                if path in repo.planned:
                    continue
                if path in NOT_PATHS:
                    if repo.exists(path) or repo.is_dir(path):
                        r.add(f"{rel}:{n}", f"`{path}` в NOT_PATHS, а такой путь есть — убрать из NOT_PATHS")
                    continue
                if path.endswith("/"):
                    ok = repo.is_dir(path)
                else:
                    ok = repo.exists(path) or repo.is_dir(path)
                if not ok:
                    r.add(f"{rel}:{n}", f"нет пути `{path}` (заранее названный — в PLANNED tools/check/check.py с причиной)")
                elif frag and path.endswith(".md") and frag not in anchors_of(path):
                    r.add(f"{rel}:{n}", f"нет якоря `#{frag}` в `{path}`")
    for path in sorted(repo.planned):
        if repo.exists(path) or (path.endswith("/") and repo.is_dir(path)):
            r.add("tools/check/check.py", f"`{path}` уже есть — убрать из PLANNED")


def check_refs(repo, r):
    """docs.refs — свои номера (D-, G-, S-, F-, N-, I-, T-, A-, L-, R-, Q-) определены; чужие — с именем проекта."""
    defined = set()
    if repo.exists(DECISIONS):
        for line in repo.text(DECISIONS).split("\n"):
            m = DECISION_HEADING.match(line)
            if m:
                defined.add(m.group(1))
    if repo.exists(TZ):
        for line in repo.text(TZ).split("\n"):
            m = TZ_DEF.match(line)
            if m:
                defined.add(m.group(1))
    for rel, text in repo.texts():
        if rel.startswith("tests/"):
            continue
        lines = prose_lines(text) if rel.endswith(".md") else enumerate(text.split("\n"), 1)
        for n, line in lines:
            for m in OWN_REF.finditer(line):
                r.scanned += 1
                ref = f"{m.group(1)}-{m.group(2)}"
                if ref not in defined:
                    r.add(f"{rel}:{n}", f"номер {ref} нигде не определён ({DECISIONS} или таблицы {TZ})")
            if rel.endswith(".md"):
                for m in FOREIGN_BARE.finditer(line):
                    r.scanned += 1
                    r.add(f"{rel}:{n}", f"чужой номер {m.group(1)} без имени проекта — `Проект:{m.group(1)}` (`DPmeta:C-06`)")


def check_decisions(repo, r):
    """process.decisions — номера D-NN сплошные с 01; у решения поля «Статус», «Решение», «Почему», «Проверка»."""
    if not repo.exists(DECISIONS):
        r.add(DECISIONS, "нет журнала решений")
        return
    lines = repo.text(DECISIONS).split("\n")
    heads = [(i, DECISION_HEADING.match(l)) for i, l in enumerate(lines)]
    heads = [(i, m) for i, m in heads if m]
    r.scanned = len(heads)
    for k, (i, m) in enumerate(heads):
        num = int(m.group(2))
        if num != k + 1:
            r.add(f"{DECISIONS}:{i + 1}", f"{m.group(1)} — ожидался D-{k + 1:02d}: номера сплошные, не переиспользуются")
        end = heads[k + 1][0] if k + 1 < len(heads) else next(
            (j for j in range(i + 1, len(lines)) if lines[j].startswith("## ")), len(lines))
        body = "\n".join(lines[i:end])
        for field in DECISION_FIELDS:
            if field not in body:
                r.add(f"{DECISIONS}:{i + 1}", f"у {m.group(1)} нет поля {field}")


def check_todo(repo, r):
    """process.todo — пункт TODO.md начинается с метки `М`/`С`/`Т`/`К`; сделанное удаляется, а не отмечается."""
    if not repo.exists(TODO):
        r.add(TODO, "нет TODO.md")
        return
    for n, line in prose_lines(repo.text(TODO)):
        if not line.startswith("- "):
            continue
        r.scanned += 1
        if re.match(r"^- \[[xX+ ]\]", line):
            r.add(f"{TODO}:{n}", "флажок в TODO.md: сделанное удаляется, план — в ROADMAP")
        elif not TODO_ITEM.match(line):
            r.add(f"{TODO}:{n}", "пункт без метки сложности: - `М` | `С` | `Т` | `К`")


def roadmap_stages(text):
    """Этапы ROADMAP: [(номер, сделан, суть, метка, [флажки шагов], строка заголовка)]."""
    stages = []
    for n, line in prose_lines(text):
        m = STAGE.match(line)
        if m:
            stages.append([int(m.group(1)), m.group(2) == "+", m.group(4), m.group(5), [], n, int(m.group(3))])
            continue
        if line.startswith("### ") and "Этап" in line:
            stages.append([None, False, line, "", [], n, None])
            continue
        s = STEP.match(line)
        if s and stages:
            stages[-1][4].append(s.group(1) == "+")
    return stages


def check_roadmap(repo, r):
    """process.roadmap — заголовки этапов по образцу, номера сплошные с 0; сделанный этап — все шаги сделаны."""
    if not repo.exists(ROADMAP):
        r.add(ROADMAP, "нет ROADMAP")
        return
    stages = roadmap_stages(repo.text(ROADMAP))
    r.scanned = len(stages)
    for k, (anchor, done, title, label, steps, n, num) in enumerate(stages):
        where = f"{ROADMAP}:{n}"
        if anchor is None:
            r.add(where, 'заголовок этапа не по образцу: ### <a id="task-N"></a>[ ] Этап N. Суть — `М`')
            continue
        if anchor != num or num != k:
            r.add(where, f"номер этапа и якорь должны быть {k}")
        if not steps:
            r.add(where, "у этапа нет шагов - [ ] …")
        if done and not all(steps):
            r.add(where, "этап отмечен сделанным, а не все шаги сделаны")
        if not done and steps and all(steps):
            r.add(where, "все шаги сделаны — отметить этап [+]")


def status_block(roadmap_text):
    stages = [s for s in roadmap_stages(roadmap_text) if s[0] is not None]
    done = sum(1 for s in stages if s[1])
    current = next((s for s in stages if not s[1]), None)
    out = [STATUS_BEGIN, STATUS_NOTE, ""]
    if current:
        out.append(f"Сделано этапов: **{done} из {len(stages)}**; текущий — **{current[0]}. {current[2]}** "
                   f"(шагов: {sum(current[4])} из {len(current[4])}).")
    else:
        out.append(f"Сделано этапов: **{done} из {len(stages)}** — все.")
    out += ["", "| Этап | Суть | Сложность | Шаги |", "|---|---|---|---|"]
    for num, _, title, label, steps, _, _ in stages:
        out.append(f"| {num} | {title} | {label} | {sum(steps)} из {len(steps)} |")
    out.append(STATUS_END)
    return "\n".join(out)


def readme_with_status(repo):
    text = repo.text(README)
    a, b = text.find(STATUS_BEGIN), text.find(STATUS_END)
    if a < 0 or b < a:
        return None
    return text[:a] + status_block(repo.text(ROADMAP)) + text[b + len(STATUS_END):]


def check_status(repo, r):
    """readme.status — блок состояния README.md совпадает с ROADMAP (`DPmeta:E-13`)."""
    if not (repo.exists(README) and repo.exists(ROADMAP)):
        r.add(README, "нет README.md или ROADMAP")
        return
    r.scanned = 1
    want = readme_with_status(repo)
    if want is None:
        r.add(README, f"нет блока {STATUS_BEGIN} … {STATUS_END}")
    elif want != repo.text(README):
        r.add(README, "блок состояния устарел — tools/check/run.sh --write-status")


def check_core_single(repo, r):
    """core.single — типы ядра объявлены один раз и только в ядре dpai (D-28): второго ядра нет."""
    seen = {}
    for rel in repo.files:
        if not rel.endswith(".kt"):
            continue
        r.scanned += 1
        text = repo.text(rel) or ""
        for m in CORE_DECL.finditer(text):
            seen.setdefault(m.group(1), []).append((rel, text.count("\n", 0, m.start()) + 1))
    for name in CORE_TYPES:
        places = seen.get(name, [])
        home = [p for p in places if p[0].startswith(CORE_HOME)]
        for rel, line in places:
            if not rel.startswith(CORE_HOME):
                r.add(f"{rel}:{line}", f"{name} объявлен вне {CORE_HOME}: ядро одно — тип берётся оттуда (D-28)")
        if len(home) > 1:
            r.add(f"{home[1][0]}:{home[1][1]}", f"{name} объявлен в ядре {len(home)} раз — тип один (D-28)")
        if r.scanned and not home:
            r.add(CORE_HOME, f"нет объявления {name} в ядре — проверка устарела или ядро сломано (D-28)")


# Модули DPmetaApp в корне (ТЗ, §6.2; D-03, D-28): кому от кого можно зависеть.
# Ключ — модуль, значение — разрешённые зависимости: проекты корня и модули ядра dpai/.
ROOT_MODULES = {
    ":core:model": set(),
    ":core:formats": {":core:model"},
    ":core:net": set(),
    ":core:github": {":core:net", ":core:model", ":core:formats"},
    ":core:site": {":core:net", ":core:model", ":core:formats"},
    ":core:social": {":core:net", ":core:model", ":core:formats"},
    ":core:metrics": {":core:model"},
    # Клоны репозиториев (D-65): JGit; сеть — через пропуск списка :core:net.
    ":core:git": {":core:model", ":core:net"},
    ":core:notify": {":core:model"},
    ":core:actions": {":core:model"},
    ":core:sync": {":core:model", ":core:formats", ":core:net", ":core:github", ":core:git", ":core:site", ":core:social"},
}
# Оболочки и тесты зависят от всех (ТЗ, §6.2); :shell — приложение из корня (D-35, D-53).
ROOT_SHELLS = (":app", ":shell", ":tests:")
DPAI_CORE = {"core", "storage", "security", "notifications"}
MODULE_DEP = re.compile(r'project\(\s*"(:[\w:-]+)"\s*\)|"com\.dpsmpx\.dpai:([\w-]+)"')
# Код модулей корня (не оболочек): правила кода CLAUDE.md — Android только в оболочке,
# время — Clock, вывод — Diagnostic, секрет раскрывается в одном месте сети.
MODULE_CODE_RULES = (
    (re.compile(r"^\s*import\s+(?:android|androidx)\."), "Android-типы — только в оболочке (D-03)"),
    (re.compile(r"System\.currentTimeMillis|Instant\.now\(|LocalDateTime\.now\("), "время — через Clock ядра"),
    (re.compile(r"Thread\.sleep|GlobalScope|runBlocking"), "без сна и глобальных корутин в модулях ядра"),
    (re.compile(r"(?<![\w.])println\(|System\.out|System\.err"), "печать — в оболочке; здесь — Diagnostic"),
)
REVEAL = re.compile(r"\.reveal\s*\(\s*\)")
REVEAL_HOME = "core/net/src/main/kotlin/com/dpsmpx/dpmeta/net/Auth.kt"


def module_of(rel):
    """`core/net/build.gradle.kts` → `:core:net`."""
    return ":" + rel[: -len("/build.gradle.kts")].replace("/", ":")


def check_modules(repo, r):
    """modules.root — направления зависимостей модулей корня и правила их кода (ТЗ, §6.2; D-03, D-28)."""
    builds = [rel for rel in repo.files
              if rel.endswith("/build.gradle.kts") and rel.split("/")[0] in ("core", "cli", "app", "shell", "tests")]
    for rel in builds:
        r.scanned += 1
        mod = module_of(rel)
        if mod.startswith(ROOT_SHELLS):
            continue
        if mod not in ROOT_MODULES:
            r.add(rel, f"модуль {mod} не описан в ТЗ, §6.2 — сначала решение и ROOT_MODULES")
            continue
        text = repo.text(rel) or ""
        for m in MODULE_DEP.finditer(text):
            line = text.count("\n", 0, m.start()) + 1
            dep, dpai = m.group(1), m.group(2)
            if dep is not None and dep not in ROOT_MODULES[mod]:
                r.add(f"{rel}:{line}", f"{mod} не может зависеть от {dep} (ТЗ, §6.2)")
            if dpai is not None and dpai not in DPAI_CORE:
                r.add(f"{rel}:{line}", f"{mod} зависит от подсистемы dpai:{dpai} — только от ядра {sorted(DPAI_CORE)}")
    for rel in repo.files:
        if not rel.endswith(".kt") or "/src/main/" not in rel or not rel.startswith("core/"):
            continue
        text = repo.text(rel) or ""
        for i, line in enumerate(text.splitlines(), 1):
            if line.lstrip().startswith(("//", "*", "/*")):
                continue
            for rx, why in MODULE_CODE_RULES:
                if rx.search(line):
                    r.add(f"{rel}:{i}", why)
            if REVEAL.search(line) and rel != REVEAL_HOME:
                r.add(f"{rel}:{i}", f"reveal() — только в {REVEAL_HOME} (секрет раскрывается в одном месте)")


# Запрещённое по решениям (ТЗ, §6.5; A-06, A-07): признаки в коде приложения — Kotlin и Java
# основных исходников всего репозитория, подсистемы тоже (второй, независимый поиск).
# Выгрузку сайта держит только SocialMediaImage в своём репозитории (D-40, D-48, D-154) —
# здесь её нет нигде. Автоответы и массовые действия (D-21, D-42) признаков в
# тексте не имеют — их ловят тесты :core:actions (этап 5).
FORBIDDEN_CODE = (
    (re.compile(r"\bbeget\b|\brsync\b", re.I), (),
     "выгрузка сайта — только в репозитории SocialMediaImage, не в DPmetaApp (D-40, A-07, D-154)"),
    # Пути чтения — список D-81: аналитика расхода и стоимости, лимиты скорости организации,
    # прежние отчёты Usage и Cost. Остальное (участники, ключи, workspace и их лимиты) — нет.
    (re.compile(r"v1/organizations/(?!analytics/(?:usage|cost)\b|rate_limits\b|usage_report\b|cost_report\b)"), (),
     "Admin API — только GET отчётов расхода, стоимости и лимитов; изменяющих вызовов нет (D-08, D-44, D-81)"),
    (re.compile(r"\b(?:org\.jsoup|org\.openqa\.selenium|com\.microsoft\.playwright|org\.htmlunit|com\.gargoylesoftware\.htmlunit)\b"
                r"|\.(?:evaluateJavascript|addJavascriptInterface)\s*\("), (),
     "без скрейпинга и автоматизации браузера — только официальные API (D-20)"),
)
CODE_EXT = (".kt", ".kts", ".java")
TRAILING_COMMENT = re.compile(r"\s//\s.*$")


def check_forbidden(repo, r):
    """code.forbidden — в коде приложения нет запрещённого ТЗ, §6.5: выгрузки сайта мимо
    SocialMediaImage, изменяющих вызовов Admin API, скрейпинга и автоматизации браузера (A-06, A-07)."""
    for rel in repo.files:
        if not rel.endswith(CODE_EXT) or "/src/test/" in rel or rel.startswith("tests/") or "/tests/" in rel:
            continue
        text = repo.text(rel)
        if text is None:
            continue
        r.scanned += 1
        for i, line in enumerate(text.splitlines(), 1):
            if line.lstrip().startswith(("//", "*", "/*")):
                continue
            # Хвостовой комментарий « // …» — не код; «://» адреса им не считается.
            line = TRAILING_COMMENT.sub("", line)
            for rx, allowed, why in FORBIDDEN_CODE:
                if rx.search(line) and not rel.startswith(allowed):
                    r.add(f"{rel}:{i}", why)


# Номер решения на экране — ссылка для разработчика, а не слово для человека (аудит UI/UX
# 5 ноября 2026: UX-13, AI:A-10; DP_AI_Orcestrator:D-88). В строках экранов пульта, оболочки и
# «AI» его нет; в KDoc и комментариях он остаётся. Строка вне экрана (журнал, диагностика для
# разработчика) — тоже без номера: её показывают «Журнал» и «Подробнее».
UI_ROOTS = ("app/src/main/", "shell/src/main/", "dpai/android/src/main/", "dpai/ui/src/main/")
STRING_LITERAL = re.compile(r'"(?:[^"\\]|\\.)*"')
DECISION_REF = re.compile(r"\b(?:[A-Za-z_]+:)?D-\d{2,3}\b")


def check_ui_words(repo, r):
    """ui.words — в строках экранов (пульт, оболочка, «AI») нет номеров решений `D-NN`: человеку —
    слово, номер — в KDoc (UX-13, AI:A-10)."""
    for rel in repo.files:
        if not rel.endswith((".kt", ".java")) or not rel.startswith(UI_ROOTS):
            continue
        text = repo.text(rel)
        if text is None:
            continue
        r.scanned += 1
        for i, line in enumerate(text.splitlines(), 1):
            if line.lstrip().startswith(("//", "*", "/*")):
                continue
            line = TRAILING_COMMENT.sub("", line)
            if any(DECISION_REF.search(m.group(0)) for m in STRING_LITERAL.finditer(line)):
                r.add(f"{rel}:{i}", "номер решения в строке экрана — человеку слово, номер — в KDoc (UX-13, AI:A-10)")


def check_verification(repo, r):
    """N-14/B-01: контрольные суммы обязательны и в корне, и для отдельной сборки dpai."""
    for rel in ("gradle/verification-metadata.xml", "dpai/gradle/verification-metadata.xml"):
        r.scanned += 1
        if not repo.exists(rel):
            r.add(rel, "нет обязательных контрольных сумм зависимостей")
            continue
        try:
            root = ET.fromstring(repo.text(rel))
        except ET.ParseError:
            r.add(rel, "повреждён XML контрольных сумм")
            continue
        for node in root.iter():
            node.tag = node.tag.rsplit("}", 1)[-1]
        if root.tag != "verification-metadata" or root.findtext("configuration/verify-metadata") != "true":
            r.add(rel, "сверка метаданных должна быть включена")
        if list(root.findall("configuration/trusted-artifacts/*")):
            r.add(rel, "обход сверки через trusted-artifacts не допускается")
        artifacts = root.findall("components/component/artifact")
        if not artifacts:
            r.add(rel, "нет артефактов с контрольными суммами")
        for artifact in artifacts:
            hashes = artifact.findall("sha256")
            if not hashes or any(not re.fullmatch(r"[0-9a-f]{64}", item.get("value", "")) for item in hashes):
                r.add(rel, "у артефакта нет корректного SHA-256")
                break


def check_wrapper(repo, r):
    """build.wrapper — wrapper Gradle корня совпадает с wrapper подсистемы dpai/ байт в байт (D-28)."""
    for rel in WRAPPER:
        src = WRAPPER_SOURCE + rel
        if not repo.exists(src):
            r.add(src, "нет wrapper подсистемы — источника копии")
            continue
        r.scanned += 1
        if not repo.exists(rel):
            r.add(rel, f"нет копии {src} в корне — сборка из корня не запустится")
        elif repo.raw(rel) != repo.raw(src):
            r.add(rel, f"отличается от {src}: wrapper один — скопировать заново (cp {src} {rel})")


def check_subsystems(root, subsystems=None):
    """subsystem.* — команда проверок каждой подсистемы на уровне static проходит (D-28)."""
    results = []
    for name, spec in sorted((SUBSYSTEMS if subsystems is None else subsystems).items()):
        cmd, *args = (spec, "static") if isinstance(spec, str) else spec
        r = Result(f"subsystem.{name}")
        t0 = time.monotonic()
        path = os.path.join(root, cmd)
        if not os.path.isfile(path):
            r.add(cmd, "нет команды проверок подсистемы")
        else:
            p = subprocess.run(["bash", path, *args], cwd=root, capture_output=True, text=True)
            found = SUBSYSTEM_STEP.findall(p.stdout)
            steps = [(m[0] or m[2], m[1] or m[3]) if len(m) == 4 else m for m in found]
            r.scanned = len(steps)
            r.findings.extend(f"{cmd}: {what}" for mark, what in steps if mark == "✗")
            # run.sh выводит конкретные находки с четырьмя пробелами, а итоговые
            # шаги — без них. Сохраняем обе части, не меняя число шагов.
            details = re.findall(r"^ {4}✗ (.+)$", p.stdout, re.M)
            r.findings.extend(f"{cmd}: {detail}" for detail in dict.fromkeys(details))
            if p.returncode != 0 and not r.findings:
                tail = [l for l in (p.stdout + p.stderr).strip().split("\n") if l][-SHOW:]
                r.findings.extend(tail or [f"{cmd}: код {p.returncode}"])
        r.seconds = time.monotonic() - t0
        results.append(r)
    return results


# Отказ загрузки зависимостей — окружение (прокси, сеть), а не код: сбой проверки, код 3.
TRANSIENT = re.compile(r"status code (?:429|5\d\d)|Could not GET|Connection reset|Read timed out|connect timed out")
TASKS_DONE = re.compile(r"^(\d+) actionable tasks?", re.M)


def android_sdk(root):
    """Android SDK, как его ищут settings.gradle.kts корня и dpai/: local.properties одного из них
    или переменные окружения."""
    candidates = []
    for local in (os.path.join(root, "local.properties"), os.path.join(root, "dpai", "local.properties")):
        if os.path.isfile(local):
            for line in open(local, encoding="utf-8"):
                if line.startswith("sdk.dir="):
                    candidates.append(line.split("=", 1)[1].strip().replace("\\:", ":").replace("\\\\", "/"))
    candidates += [os.environ.get("ANDROID_HOME"), os.environ.get("ANDROID_SDK_ROOT")]
    return next((c for c in candidates if c and os.path.isdir(c)), None)


def gradle_run(cmd, cwd):
    # На одноразовом Linux runner дождаться сброса записей большой сборки
    # до старта измерительной JVM. Не синхронизировать диски локального разработчика.
    if (":tests:integration:performanceTest" in cmd and os.environ.get("GITHUB_ACTIONS") == "true"
            and os.environ.get("RUNNER_ENVIRONMENT") == "github-hosted" and sys.platform == "linux"):
        sync = subprocess.run(["sync", "-f", "."], cwd=cwd, capture_output=True, text=True, timeout=120)
        if sync.returncode:
            return sync.returncode, "Не удалось синхронизировать файловую систему до замеров: " + sync.stderr
    p = subprocess.run(cmd, cwd=cwd, capture_output=True, text=True, timeout=3600)
    return p.returncode, p.stdout + p.stderr


def gradle_failure_summary(out):
    """Сохранить причины и упавшие задачи, даже если stacktrace длиннее хвоста."""
    lines = [line for line in out.splitlines() if line.strip()]
    anchors = [line for line in lines if re.search(
        r"^\s*(?:Caused by:|Execution failed for task|> Task .* FAILED|> A failure occurred|> .*Exception|.*tests completed, .*failed)", line)]
    # Ошибка конфигурации (например, недоступный plugin marker) бывает без Caused by.
    # Сохраняем Where/What went wrong, включая названия репозиториев и координаты.
    sections = []
    remaining = 0
    for line in lines:
        if line.strip() in ("* Where:", "* What went wrong:"):
            remaining = SHOW * 2
        elif line.lstrip().startswith("* ") or line.lstrip().startswith("at "):
            remaining = 0
        if remaining:
            sections.append(line)
            remaining -= 1
    # Kotlin выводит точное место ошибки отдельно, до stacktrace.
    compiler = [line for line in lines if re.search(r"^\s*[ew]:\s+(?:file:|/|[A-Za-z]:|warnings found)", line)]
    # Не раздуваем вывод длинным стеком и повторяющимися причинами.
    return list(dict.fromkeys(compiler[:SHOW * 2] + sections[:SHOW * 4] + anchors[:SHOW] + anchors[-SHOW:] + lines[-SHOW:]))


# Известный повторяющийся отказ разрешения маркера convention-сборки.
# Не считаем его доказанной сетевой ошибкой и не повторяем компиляцию/тесты.
KOTLIN_DSL_MARKER = re.compile(
    r"Plugin \[id: 'org\.gradle\.kotlin\.kotlin-dsl', version: '[0-9.]+'] was not found")
KOTLIN_DSL_ARTIFACTS = (
    "could not resolve plugin artifact 'org.gradle.kotlin.kotlin-dsl:org.gradle.kotlin.kotlin-dsl.gradle.plugin:",
    "could not resolve plugin artifact 'org.gradle.kotlin:gradle-kotlin-dsl-plugins:",
)
GRADLE_TASK_FAILURE = re.compile(r"^\s*(?:> Task .* FAILED|Execution failed for task|e: file:|.*tests completed, .*failed)", re.M)
GRADLE_INTEGRITY_FAILURE = re.compile(
    r"dependency verification failed|checksum verification failed|checksum mismatch|verification of gradle distribution failed",
    re.I,
)


def gradle_with_marker_retry(cmd, cwd, run, enabled, notes):
    rc, out = run(cmd, cwd)
    if (rc == 0 or not enabled or not KOTLIN_DSL_MARKER.search(out)
            or not any(artifact in out for artifact in KOTLIN_DSL_ARTIFACTS)
            or GRADLE_TASK_FAILURE.search(out) or GRADLE_INTEGRITY_FAILURE.search(out)):
        return rc, out
    notes.append("Первый запуск: " + KOTLIN_DSL_MARKER.search(out).group(0))
    notes.append("Один повтор с --refresh-dependencies; версии и проверка SHA-256 не изменены.")
    rc, out = run(cmd + ["--refresh-dependencies", "--info"], cwd)
    notes.append(f"Повтор разрешения зависимостей: код {rc}")
    if rc != 0:
        # Только факты о публичных адресах Gradle/Maven, без query, userinfo,
        # заголовков, произвольных URL и полного --info журнала.
        pattern = re.compile(
            r"(?:https://(?:plugins\.gradle\.org|repo\.maven\.apache\.org|plugins-artifacts\.gradle\.org))"
            r"/m2/org/gradle/kotlin/[A-Za-z0-9._/-]*"
            r"(?:gradle-kotlin-dsl-plugins|org\.gradle\.kotlin\.kotlin-dsl\.gradle\.plugin)[A-Za-z0-9._/-]*"
            r"|https://repo\.maven\.apache\.org/maven2/org/gradle/kotlin/[A-Za-z0-9._/-]*"
            r"(?:gradle-kotlin-dsl-plugins|org\.gradle\.kotlin\.kotlin-dsl\.gradle\.plugin)[A-Za-z0-9._/-]*")
        seen = set()
        for line in out.splitlines():
            if not any(marker in line for marker in ("Resource missing", "Failed to get resource", "Could not GET", "Could not HEAD")):
                continue
            for match in pattern.finditer(line):
                url = match.group(0)
                status = re.search(r"(?:HTTP |status code )(\d{3})\b", line)
                detail = "HTTP " + status.group(1) if status else "ресурс не получен"
                entry = f"{detail}: {url}"
                if entry not in seen and len(seen) < 8:
                    notes.append(entry)
                    seen.add(entry)
    return rc, out


def check_gradle(root, java=None, sdk=None, run=gradle_run, retry_marker=None):
    """build.gradle — `./gradlew build` из корня: ядро, подсистема dpai/ и, при Android SDK, приложение (ТЗ, §14).

    Нет JDK — сборка не выполнена, и это **находка**, а не зелёный: без Kotlin-компиляции
    `full` не значит ничего (аудит 30 октября 2026, DPmetaApp:D-51). Нет Android SDK —
    собрано всё, кроме оболочки: это законный пропуск, он назван и в `--strict` становится
    находкой. Отказ загрузки зависимостей — сбой проверки (код 3), а не код.
    """
    r = Result("build.gradle")
    t0 = time.monotonic()
    java = shutil.which("java") if java is None else java
    if not java:
        # Сборка не проверена вовсе: не «пропуск», а провал уровня full (D-51).
        r.findings.append("нет JDK — сборка Gradle не проверена: `full` без сборки не значит ничего (установите JDK 21)")
        return r
    found = android_sdk(root) if sdk is None else sdk
    if not found:
        r.skipped.append("нет Android SDK — приложение :shell и оболочка dpai/android не собраны")
    elif sdk is None and not os.environ.get("ANDROID_HOME"):
        # Корень и включённая сборка dpai/ ищут SDK каждая в своём local.properties: один SDK — обеим
        # (иначе :shell ждёт библиотеку dpai/android, которой во включённой сборке нет).
        os.environ["ANDROID_HOME"] = found
    def logged_run(name):
        # Сохраняем обычный полный вывод; --info повтора может раскрыть
        # дополнительные данные окружения, его полный вывод не публикуем.
        def invoke(cmd, cwd):
            rc, output = run(cmd, cwd)
            if "--refresh-dependencies" in cmd:
                return rc, output
            relative = f"build/check/gradle-{name}.log"
            try:
                path = os.path.join(root, relative)
                os.makedirs(os.path.dirname(path), exist_ok=True)
                with open(path, "w", encoding="utf-8", errors="backslashreplace") as stream:
                    stream.write(output)
                r.logs.append(relative)
            except OSError as error:
                r.error = f"полный журнал Gradle не сохранён: {error}"
            return rc, output
        return invoke

    if retry_marker is None:
        retry_marker = os.environ.get("DPMETA_GRADLE_MARKER_RETRY") == "1"
    rc, out = gradle_with_marker_retry(
        [os.path.join(root, "gradlew"), "build", "--console=plain", "--stacktrace"],
        root, logged_run("build"), retry_marker, r.notes)
    if r.error:
        return r
    m = TASKS_DONE.search(out)
    r.scanned = int(m.group(1)) if m else 0
    if rc == 0:
        # Замеры после всей включающей сборки: mustRunAfter внутри dpai
        # не упорядочивает задачи корня (DP_AI_Orcestrator:D-121).
        dpai = os.path.join(root, "dpai")
        rc, out = gradle_with_marker_retry(
            [os.path.join(dpai, "gradlew"), ":tests:integration:performanceTest",
             "--no-parallel", "--max-workers=1", "--console=plain", "--stacktrace"],
            dpai, logged_run("performance"), retry_marker, r.notes)
        if r.error:
            return r
        if rc != 0:
            out = "Замеры производительности dpai после сборки:\n" + out
    if rc != 0:
        tail = gradle_failure_summary(out)
        if TRANSIENT.search(out):
            r.error = "загрузка зависимостей не удалась (сеть, прокси) — сбой окружения, не кода; повторить\n" + next((line for line in reversed(out.splitlines()) if TRANSIENT.search(line)), "gradlew: ошибка загрузки")
        else:
            r.findings.extend(tail or [f"gradlew: код {rc}"])
    r.seconds = time.monotonic() - t0
    return r


COMMANDS = "config/commands.toml"
COMMAND_KEYS = {"id", "title", "project", "workdir", "path", "args", "plan", "level", "packages", "expect", "timeout"}
COMMAND_ID = re.compile(r"[a-z0-9][a-z0-9_-]*(\.[a-z0-9][a-z0-9_-]*)*")
COMMAND_PART = re.compile(r"[A-Za-z0-9._+-]+")
ALPINE_PACKAGE = re.compile(r"[a-z0-9][a-z0-9+._-]{0,63}")
GUEST_BIN = ("/bin/", "/usr/bin/", "/usr/local/bin/")


def _relative(p):
    return bool(p) and not p.startswith("/") and all(x and x not in (".", "..") and COMMAND_PART.fullmatch(x) for x in p.split("/"))


def _command_problems(c):
    """Поставляемая команда — для выбранного проекта пользователя (D-176), без привязки к реестру."""
    out = []
    unknown = sorted(set(c) - COMMAND_KEYS)
    if unknown:
        out.append(f"неизвестный ключ «{unknown[0]}»")
    for key in ("id", "title", "project", "path", "plan", "level"):
        if key not in c:
            out.append(f"нет ключа {key}")
    if out:
        return out
    if not isinstance(c["id"], str) or not COMMAND_ID.fullmatch(c["id"]):
        out.append("id — строчные латинские буквы, цифры, «_-», части через точку")
    level = c["level"]
    if not isinstance(level, int) or isinstance(level, bool) or level not in (0, 1):
        out.append("уровень — 0 или 1: уровней 2 и 3 в реестре нет (D-82)")
    if c["plan"] not in ("foreground", "background"):
        out.append("план — foreground или background")
    timeout = c.get("timeout", 10)
    if not isinstance(timeout, int) or isinstance(timeout, bool) or not 1 <= timeout <= 30:
        out.append("предел времени — 1…30 минут")
    packages = c.get("packages", [])
    if not isinstance(packages, list) or not all(isinstance(x, str) and ALPINE_PACKAGE.fullmatch(x) for x in packages):
        out.append("packages — имена пакетов Alpine")
    args = c.get("args", [])
    if not isinstance(args, list) or not all(isinstance(x, str) for x in args):
        out.append("args — строки")
        args = []
    workdir = c.get("workdir")
    if workdir is not None and not (isinstance(workdir, str) and _relative(workdir)):
        out.append("workdir — каталог внутри проекта, без «..»")
        workdir = None
    path = c["path"]
    if not isinstance(path, str):
        return out + ["path — строка"]
    if path.startswith("/"):
        if not path.startswith(GUEST_BIN) or not _relative(path[1:]):
            out.append("программа гостя — из /bin, /usr/bin, /usr/local/bin, без «..»")
    elif not _relative(path):
        out.append("path — путь от workdir без «..» или абсолютный путь гостя")
    if c["project"] != "*":
        out.append("project — только *: поставляемая команда работает с выбранным проектом пользователя (D-176)")
    return out


def check_commands(repo, r):
    """config.commands — реестр команд `config/commands.toml` разбирается (схема 1, ключи, уровни 0–1,
    пути без «..»), id не повторяются, только выбранный проект пользователя (F-43, D-82, D-176)."""
    import tomllib
    if not repo.exists(COMMANDS):
        r.add(COMMANDS, "нет реестра команд (ТЗ, F-40)")
        return
    try:
        doc = tomllib.loads(repo.text(COMMANDS) or "")
    except tomllib.TOMLDecodeError as e:
        r.add(COMMANDS, f"не TOML: {e}")
        return
    if set(doc) - {"schema", "command"}:
        r.add(COMMANDS, f"неизвестный ключ «{sorted(set(doc) - {'schema', 'command'})[0]}»")
    if doc.get("schema") != 1:
        r.add(COMMANDS, "схема — 1")
        return
    commands = doc.get("command")
    if not isinstance(commands, list) or not commands:
        r.add(COMMANDS, "нет команд [[command]]")
        return
    seen = set()
    for i, c in enumerate(commands):
        r.scanned += 1
        where = f"{COMMANDS}: command[{i}]"
        if not isinstance(c, dict):
            r.add(where, "команда — не таблица")
            continue
        for problem in _command_problems(c):
            r.add(where, problem)
        if c.get("id") in seen:
            r.add(where, f"id «{c.get('id')}» — уже был")
        seen.add(c.get("id"))


PROVENANCE_DOCS = ("docs/PROVENANCE.md", "dpai/docs/PROVENANCE.md", "docs/THIRD_PARTY.md")
APP_BUILD = "app/build.gradle.kts"


def check_about(repo, r):
    """about.licenses — лицензии «О программе» совпадают с происхождением (F-50, A-12): APK несёт
    документы происхождения и уведомления как есть, и у каждой строки их таблиц с колонкой «Лицензия»
    (кроме таблиц идей) лицензия указана — экран показывает её, а не пустое место."""
    build = repo.text(APP_BUILD) if repo.exists(APP_BUILD) else ""
    for doc in PROVENANCE_DOCS:
        if f'"{doc}"' not in (build or ""):
            r.add(APP_BUILD, f"{doc} не попадает в APK — «О программе» не покажет его лицензии (A-12)")
        if not repo.exists(doc):
            r.add(doc, "нет документа происхождения")
            continue
        header = None
        for n, raw in enumerate((repo.text(doc) or "").splitlines(), 1):
            line = raw.strip()
            if not line.startswith("|"):
                header = None
                continue
            cells = [c.strip() for c in line.strip("|").split("|")]
            if header is None:
                header = cells if any(c.startswith("Лицензия") for c in cells) and cells[0] != "Идея" else []
                continue
            if not header or all(re.fullmatch(r":?-{3,}:?", c) for c in cells):
                continue
            r.scanned += 1
            i = next(k for k, c in enumerate(header) if c.startswith("Лицензия"))
            value = cells[i].replace("`", "").replace("*", "").strip() if i < len(cells) else ""
            if not value or value in {"—", "-", "?"}:
                r.add(f"{doc}:{n}", f"у «{cells[0][:60]}» не указана лицензия")


def check_files(repo, r):
    """process.files — обязательные документы процесса на месте."""
    r.scanned = len(REQUIRED)
    for rel in REQUIRED:
        if not repo.exists(rel):
            r.add(rel, "обязательный файл процесса отсутствует")


# D-176: имена пакетов/applicationId и ключи старых данных сохраняются;
# адреса автора, предметные шаблоны и его соглашения о ветках не поставляются.
PERSONAL_PULT = re.compile(
    r"(?<![A-Za-z0-9_./])(?:https?://(?:api\.)?github\.com/(?:repos/)?)?dpsmpx/[A-Za-z0-9_.-]+|"
    r"(?:www\.)?dpsmpx\.com|"
    r"(?<![A-Za-z0-9_])(?:DPmeta|DPpass|DPvisualisation|Galdhold|DPlang|SocialMediaImage|DPprofile)(?![A-Za-z0-9_])|"
    r"windows-debug-build|win_debug_builds|apk-builds|linux-debug"
)
RETIRED_PULT_CLASSES = (
    "model/Registry", "model/ProjectEntry", "model/Place", "model/IdSource",
    "formats/RegistryFormat", "formats/DecisionLog", "formats/TodoList", "formats/Roadmap", "metrics/Readiness",
)


def personal_pult(text):
    return sorted({m.group() for m in PERSONAL_PULT.finditer(text)})


def check_pult_universal(repo, r):
    """pult.universal — поставляемые настройки и литералы пульта без проектов автора."""
    for rel, text in repo.texts():
        config = rel.startswith("config/")
        source = rel.split("/", 1)[0] in {"app", "core", "shell"} and "/src/main/" in rel
        if not (config or source):
            continue
        r.scanned += 1
        if config or not rel.endswith((".kt", ".java")):
            values = [rel, text]
        else:
            # Комментарии и пространства имён не являются настройками приложения.
            values = re.findall(r'"""[\s\S]*?"""|"(?:\\.|[^"\\\n])*"', text)
        for value in values:
            for found in personal_pult(value):
                r.add(rel, f"личная привязка в поставляемом пульте: {found}")
        if rel.startswith("config/briefs/dpmeta-") or rel.startswith("config/projects/"):
            r.add(rel, "предметные настройки проектов автора не поставляются")


def dex_strings(data):
    """Таблица строк DEX; дескрипторы классов не принимаются за адрес репозитория."""
    if len(data) < 112 or not re.fullmatch(rb"dex\n0[0-9]{2}\x00", data[:8]):
        raise ValueError("неверный заголовок DEX")
    size, offset = struct.unpack_from("<II", data, 56)
    if offset < 112 or offset + size * 4 > len(data):
        raise ValueError("таблица строк за границами DEX")
    for i in range(size):
        start = struct.unpack_from("<I", data, offset + i * 4)[0]
        if start >= len(data):
            raise ValueError("адрес строки за границами DEX")
        for _ in range(5):
            if start >= len(data):
                raise ValueError("обрезанная длина строки DEX")
            byte = data[start]
            start += 1
            if byte < 128:
                break
        else:
            raise ValueError("неверная длина строки DEX")
        end = data.find(b"\0", start)
        if end < 0:
            raise ValueError("обрезанная строка DEX")
        # Ищутся ASCII-маркеры; MUTF-8 прочих символов не влияет на них.
        yield data[start:end].decode("utf-8", errors="replace")


def check_pult_apk(path, r):
    """Проверяется реальная упаковка, включая устаревшие generated assets."""
    with zipfile.ZipFile(path) as apk:
        names = apk.namelist()
        dex = [n for n in names if re.fullmatch(r"classes[0-9]*\.dex", n)]
        if not dex:
            r.add(str(path), "в APK нет DEX")
        for name in dex:
            r.scanned += 1
            for value in dex_strings(apk.read(name)):
                for found in personal_pult(value):
                    r.add(f"{path}:{name}", f"личная привязка: {found}")
                for old in RETIRED_PULT_CLASSES:
                    if re.search(re.escape("Lcom/dpsmpx/dpmeta/" + old) + r"[;$]", value):
                        r.add(f"{path}:{name}", f"снятый runtime-класс: {old}")
        for name in names:
            if name.startswith(("assets/briefs/", "assets/projects/")) or name in {
                "assets/commands.toml", "assets/events.toml", "assets/alerts.toml",
            }:
                r.scanned += 1
                for found in personal_pult(apk.read(name).decode("utf-8")):
                    r.add(f"{path}:{name}", f"личная привязка: {found}")
                if name.startswith(("assets/projects/", "assets/briefs/dpmeta-")):
                    r.add(f"{path}:{name}", "предметные настройки проектов автора не поставляются")


def check_native_notices(apk, path, notice, r):
    """Каждой фактически упакованной нативной библиотеке нужна строка аудита."""
    section = re.search(r"^### Native library inventory[^\n]*\n([\s\S]*?)(?=^#{1,3} |\Z)", notice, flags=re.MULTILINE)
    listed = set()
    if section:
        for line in section.group(1).splitlines():
            if not line.startswith("|"):
                continue
            cells = [cell.strip() for cell in line.strip("|").split("|")]
            if len(cells) == 4 and cells[0].endswith(".so"):
                if not re.fullmatch(r"[A-Za-z0-9._+-]+\.so", cells[0]) or cells[0] in listed or not all(cells):
                    r.add(f"{path}:assets/about/THIRD_PARTY.md", "некорректная или повторная строка нативной библиотеки")
                listed.add(cells[0])
    actual = {name.rsplit("/", 1)[-1] for name in apk.namelist() if name.startswith("lib/") and name.endswith(".so")}
    if not actual or not listed or actual != listed:
        r.add(f"{path}:assets/about/THIRD_PARTY.md",
              f"перечень нативных библиотек не совпал: без уведомления {sorted(actual - listed)}, лишние {sorted(listed - actual)}")
    r.scanned += len(actual)


def check_upstream_notices(apk, path, notice, r, source_root=None):
    """Указанный в документе полный текст должен присутствовать в APK без изменения."""
    prefix = "assets/licenses/upstream/"
    listed = set(re.findall(r"^- ([A-Za-z0-9][A-Za-z0-9._-]*\.txt): https://", notice, flags=re.MULTILINE))
    actual = {name[len(prefix):] for name in apk.namelist() if name.startswith(prefix) and not name.endswith("/")}
    if not listed or listed != actual:
        r.add(f"{path}:assets/about/THIRD_PARTY.md",
              f"перечень полных текстов не совпал: нет {sorted(listed - actual)}, лишние {sorted(actual - listed)}")
    for name in sorted(listed & actual):
        data = apk.read(prefix + name)
        if not data.strip():
            r.add(f"{path}:{prefix + name}", "пустой текст лицензии")
        elif source_root is not None:
            original = os.path.join(source_root, "app", "src", "main", prefix, name)
            if not os.path.isfile(original) or data != open(original, "rb").read():
                r.add(f"{path}:{prefix + name}", "текст лицензии отличается от исходного файла")
        r.scanned += 1


def check_about_apk(path, r, source_root=None):
    """Проверка фактического APK, а не только деклараций сборки."""
    with zipfile.ZipFile(path) as apk:
        required = ("assets/about/PROVENANCE.md", "assets/about/PROVENANCE-ai.md",
                    "assets/about/THIRD_PARTY.md", "assets/about/runtime-components.txt",
                    "assets/linux/rootfs.tgz")
        missing = [name for name in required if name not in apk.namelist()]
        for name in missing:
            r.add(f"{path}:{name}", "нет файла перечня лицензий или rootfs")
        if missing:
            return
        r.scanned += len(required)
        for name in required[:2]:
            if not apk.read(name).strip():
                r.add(f"{path}:{name}", "пустой документ происхождения")
        index_path = "assets/about/notices/index.tsv"
        if index_path not in apk.namelist():
            r.add(f"{path}:{index_path}", "нет индекса исходных уведомлений")
        else:
            index = apk.read(index_path).decode("utf-8").splitlines()
            if not index:
                r.add(f"{path}:{index_path}", "пустой индекс исходных уведомлений")
            checked = set()
            for row in index:
                fields = row.split("\t", 1)
                if len(fields) != 2 or not re.fullmatch(r"[a-f0-9]{64}\.txt", fields[0]) or not fields[1].strip():
                    r.add(f"{path}:{index_path}", "неверная строка индекса")
                    continue
                asset = "assets/about/notices/" + fields[0]
                if asset in checked:
                    continue
                checked.add(asset)
                if asset not in apk.namelist() or hashlib.sha256(apk.read(asset)).hexdigest() != fields[0][:-4]:
                    r.add(f"{path}:{asset}", "исходное уведомление отсутствует или повреждено")
            r.scanned += len(checked)
        graph = apk.read(required[3]).decode("utf-8").splitlines()
        if not graph or graph != sorted(set(graph)) or any(not re.fullmatch(r"[^:\s]+:[^:\s]+:[^:\s]+", row) for row in graph):
            r.add(f"{path}:{required[3]}", "пустой или некорректный runtime-граф")
        notice = apk.read(required[2]).decode("utf-8")
        check_native_notices(apk, path, notice, r)
        check_upstream_notices(apk, path, notice, r, source_root)
        rootfs = apk.read(required[4])
        if hashlib.sha256(rootfs).hexdigest() not in notice:
            r.add(f"{path}:{required[2]}", "перечень Alpine не привязан к фактическому rootfs")
        # Читаем только метаданные пакетов, никогда не распаковываем архив на диск.
        with tarfile.open(fileobj=io.BytesIO(rootfs), mode="r:gz") as archive:
            members = [m for m in archive if m.isfile() and m.name.removeprefix("./") == "lib/apk/db/installed"]
            if len(members) != 1 or members[0].size > 4 * 1024 * 1024:
                r.add(f"{path}:{required[4]}", "нет однозначной базы пакетов Alpine")
                return
            installed = archive.extractfile(members[0]).read().decode("utf-8")
        actual = set()
        for block in installed.split("\n\n"):
            fields = {line[0]: line[2:] for line in block.splitlines() if len(line) > 2 and line[1] == ":"}
            if "P" in fields:
                actual.add((fields["P"], fields.get("V", ""), fields.get("L", "")))
        section = re.search(r"^## Alpine rootfs[^\n]*\n([\s\S]*?)(?=^## |\Z)", notice, flags=re.MULTILINE)
        listed = set()
        if section:
            for line in section.group(1).splitlines():
                cells = tuple(cell.strip() for cell in line.strip("|").split("|"))
                if line.startswith("|") and len(cells) == 3 and cells[0] != "Компонент" and not cells[0].startswith("---"):
                    listed.add(cells)
        if not actual or any(not all(row) for row in actual) or actual != listed:
            r.add(f"{path}:{required[2]}", f"перечень Alpine не совпал: отсутствует {sorted(actual - listed)}, лишнее {sorted(listed - actual)}")


def check_pult_packages(root, sdk=None):
    r = Result("pult.apk")
    if not (android_sdk(root) if sdk is None else sdk):
        r.skipped.append("нет Android SDK — состав APK не проверен")
        return r
    import glob
    for variant in ("debug", "release"):
        directory = os.path.join(root, "shell/build/outputs/apk", variant)
        paths = glob.glob(os.path.join(directory, "*.apk"))
        if len(paths) != 1:
            r.add(directory, "ожидался один APK для проверки состава")
            continue
        path = paths[0]
        try:
            check_pult_apk(path, r)
            check_about_apk(path, r, root)
        except (OSError, ValueError, zipfile.BadZipFile, struct.error, tarfile.TarError) as e:
            r.add(path, f"не удалось проверить APK: {e}")
    return r


CHECKS = [
    ("repo.layout", check_layout),
    ("format.text", check_format),
    ("format.scripts", check_scripts),
    ("security.secrets", check_secrets),
    ("docs.links", check_links),
    ("docs.refs", check_refs),
    ("process.decisions", check_decisions),
    ("process.todo", check_todo),
    ("process.roadmap", check_roadmap),
    ("process.files", check_files),
    ("readme.status", check_status),
    ("core.single", check_core_single),
    ("modules.root", check_modules),
    ("code.forbidden", check_forbidden),
    ("ui.words", check_ui_words),
    ("build.wrapper", check_wrapper),
    ("build.verification", check_verification),
    ("config.commands", check_commands),
    ("pult.universal", check_pult_universal),
    ("about.licenses", check_about),
]


def run_one(cid, repo):
    fn = dict(CHECKS)[cid]
    r = Result(cid)
    t0 = time.monotonic()
    try:
        fn(repo, r)
    except Exception:
        r.error = traceback.format_exc()
    r.seconds = time.monotonic() - t0
    return r


def selftest(root):
    r = Result("project.selftest")
    t0 = time.monotonic()
    p = subprocess.run([sys.executable, "-B", "-X", "utf8", "-m", "unittest", "discover", "-s", "tests"],
                       cwd=root, capture_output=True, text=True)
    r.seconds = time.monotonic() - t0
    m = re.search(r"^Ran (\d+) tests?", p.stderr, re.M)
    r.scanned = int(m.group(1)) if m else 0
    if p.returncode != 0:
        tail = [l for l in p.stderr.strip().split("\n") if l][-SHOW * 2:]
        r.findings.extend(tail or [f"unittest: код {p.returncode}"])
    return r


def report(results, level, verbose, seconds, strict=False):
    failed = 0
    errors = 0
    for r in results:
        for note in r.notes:
            print(f"    {r.id}: {note}")
        if r.error:
            errors += 1
            print(f"! {r.id} — сбой проверки")
            print("    " + r.error.strip().split("\n")[-1])
            for log in r.logs:
                print(f"    журнал: {log}")
            continue
        if strict:
            r.findings.extend(f"пропуск в --strict — ошибка: {why}" for why in r.skipped)
        elif r.skipped and not r.findings:
            print(f"○ {r.id} — просмотрено: {r.scanned}; пропуск: {'; '.join(r.skipped)}")
            continue
        if r.scanned == 0 and not r.findings:
            r.findings.append("пустая проверка: нечего проверять — это провал, а не зелёный (`DP-Verify:V-07`)")
        if r.findings:
            failed += 1
            print(f"✗ {r.id} — находок: {len(r.findings)}; просмотрено: {r.scanned}")
            for f in (r.findings if verbose else r.findings[:SHOW]):
                print(f"    {f}")
            if not verbose and len(r.findings) > SHOW:
                print(f"    … ещё {len(r.findings) - SHOW} (--verbose)")
        else:
            print(f"✓ {r.id} — просмотрено: {r.scanned}")
        if verbose or r.findings:
            for log in r.logs:
                print(f"    журнал: {log}")
    ok = len(results) - failed - errors
    print(f"Итог ({level}, {seconds:.1f} с): пройдено {ok} из {len(results)}"
          + (f", с находками {failed}" if failed else "") + (f", сбоев {errors}" if errors else ""))
    return 3 if errors else (1 if failed else 0)


def main(argv):
    level, verbose, write, strict = "static", False, False, False
    for a in argv:
        if a in ("static", "full"):
            level = a
        elif a == "--strict":
            strict = True
        elif a == "--verbose":
            verbose = True
        elif a == "--write-status":
            write = True
        elif a in ("-h", "--help"):
            print(__doc__)
            return 0
        else:
            print(f"неизвестный параметр: {a} (есть static, full, --strict, --verbose, --write-status)")
            return 2
    if strict and level != "full":
        print("--strict — только с full: пропуски бывают у сборки (ТЗ, §14)")
        return 2
    try:
        repo = Repo(ROOT)
    except (OSError, subprocess.CalledProcessError) as e:
        print(f"! не удалось прочитать репозиторий: {e}")
        return 3
    if write:
        new = readme_with_status(repo)
        if new is None:
            print(f"! в {README} нет блока {STATUS_BEGIN} … {STATUS_END}")
            return 2
        with open(repo.path(README), "w", encoding="utf-8") as f:
            f.write(new)
        print(f"✓ блок состояния {README} переписан из {ROADMAP}")
        return 0
    t0 = time.monotonic()
    results = [run_one(cid, repo) for cid, _ in CHECKS]
    if level == "full":
        results.append(selftest(ROOT))
        results.extend(check_subsystems(ROOT))
        results.append(check_gradle(ROOT))
        results.append(check_pult_packages(ROOT))
    return report(results, level, verbose, time.monotonic() - t0, strict)


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
