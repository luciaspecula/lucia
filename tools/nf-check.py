#!/usr/bin/env python3
"""nf-check — свой детектор «дефектов, которые выглядят как работа».

Родился после разбора NERFAudit (nanogenomic) на нашем репозитории: их правила
ловят чужой импорт и пустые тесты, но не ловят наш главный класс ошибок —
«сделано, но недостижимо»: настройка есть, а ввести негде; фильтр есть, а путь
обходит его; волна правок есть, а до сборки не доехала.

Проверки:
  Z01  тест без проверок (нет assert/expect/fail/raises)         — слабый тест
  Z02  тест читает исходник прода по пути (source-grep-тест)     — хрупкий тест
  Z03  маршрут в Routes без `composable(` и наоборот             — сирота навигации
  Z04  лист настроек с route, которого нет в Routes              — недостижимая настройка
  Z05  ключ строки в Kotlin коде, которого нет в values(-ru)     — утечка/крэш ресурса
  Z06  публичный object/class прода без ссылок вне своего файла  — мёртвый код

Использование:
  python3 tools/nf-check.py --repo . [--json out.json] [--only Z01,Z03]

Код возврата: 0 — чисто, 1 — есть находки (для pre-commit).
"""
from __future__ import annotations

import argparse
import json
import os
import re
import sys
from pathlib import Path

KOTLIN = "src/android/app/src/main/java"
TESTS = "src/android/app/src/test/java"
RES = "src/android/app/src/main/res"

ASSERT_HINTS = re.compile(
    r"\b(assert\w*|assertEquals|assertTrue|assertFalse|assertNull|assertNotNull|"
    r"assertThrows|assertRaises|fail\s*\(|verify\s*\(|expect\w*|should\w*|"
    r"assertThat|Truth\.assertThat)\b"
)
# Тест «не должно бросить» — законный паттерн, проверок в нём нет по замыслу.
NO_RAISE_HINT = re.compile(r"must not raise|должен не бросать|не должен бросать|does not raise", re.I)
SOURCE_READ = re.compile(r"ProductionSources\.read|readText\(\)|File\([^)]*\.kt\"\)|sourceFor\(")


def rel(p: Path, root: Path) -> str:
    return str(p.relative_to(root))


def kotlin_files(root: Path, sub: str):
    base = root / sub
    if not base.exists():
        return []
    return sorted(base.rglob("*.kt"))


def _body_after(text: str, start: int) -> str:
    """Тело функции/блока: от первой '{' после start до парной '}'."""
    i = text.find("{", start)
    if i < 0:
        return ""
    depth = 0
    for j in range(i, min(len(text), i + 20000)):
        c = text[j]
        if c == "{":
            depth += 1
        elif c == "}":
            depth -= 1
            if depth == 0:
                return text[i:j + 1]
    return text[i:i + 20000]


def check_tests_without_asserts(root: Path):
    out = []
    for p in kotlin_files(root, TESTS):
        text = p.read_text(encoding="utf-8", errors="replace")
        if "@Test" not in text:
            continue
        # Только функции, непосредственно объявленные под @Test.
        for m in re.finditer(r"@Test\b([\s\S]{0,200}?)fun\s+`?([^`(\n]+)`?\s*\(", text):
            ann = m.group(1)
            # @Test(expected = X) — проверка живёт в аннотации, тело пустое законно.
            if "expected" in ann:
                continue
            body = _body_after(text, m.end())
            if not body:
                # Выражение-тело: `fun x() = check("case")` — проверки внутри хелпера.
                tail = text[m.end():m.end() + 200]
                expr = tail.split("\n", 1)[0]
                if re.search(r"=\s*(check|verify|assert\w*|run|expect\w*)\s*\(", expr):
                    continue
            if ASSERT_HINTS.search(body) or NO_RAISE_HINT.search(body):
                continue
            name = m.group(2).strip()
            line = text[:m.start()].count("\n") + 1
            out.append({
                "check": "Z01",
                "file": rel(p, root),
                "line": line,
                "detail": f"тест без проверок: {name}",
            })
    return out


def check_source_grep_tests(root: Path):
    out = []
    for p in kotlin_files(root, TESTS):
        text = p.read_text(encoding="utf-8", errors="replace")
        for i, line in enumerate(text.splitlines(), 1):
            # Только реальное чтение ИСХОДНИКА прода: наш хелпер или .kt по пути.
            if "ProductionSources.read" in line or re.search(r"(?:File|Path)\([^)]*\.kt\"", line):
                out.append({
                    "check": "Z02",
                    "file": rel(p, root),
                    "line": i,
                    "detail": "тест читает исходник прода — закрепляет текст, не поведение",
                })
    return out


def check_routes(root: Path):
    # Routes: const val NAME = "path"; destinations: composable("path") { ... }
    routes_file = None
    for p in kotlin_files(root, KOTLIN):
        if p.name.endswith("AppNavigation.kt"):
            routes_file = p
            break
    if not routes_file:
        return []
    nav = routes_file.read_text(encoding="utf-8", errors="replace")
    declared = dict()
    for m in re.finditer(r"const val (\w+)\s*=\s*\"([^\"]+)\"", nav):
        declared[m.group(2)] = m.group(1)
    used = set(re.findall(r"composable\(\s*\"([^\"]+)\"", nav))
    # Основной стиль проекта — константы: composable(Routes.SESSION_LIST) { }
    for name in re.findall(r"composable\(\s*(?:route\s*=\s*)?Routes\.(\w+)", nav):
        for path, const in declared.items():
            if const == name:
                used.add(path)
    # Проект часто пишет composable(\n  route = Routes.X, ...) — тогда ищем сам
    # факт использования константы в файле навигации, а не литерал.
    referenced = set(re.findall(r"Routes\.(\w+)", nav))
    for path, const in declared.items():
        if const in referenced:
            used.add(path)
    # маршруты с параметрами: "chat/{sessionId}" в composable тоже строка
    out = []
    for path, name in declared.items():
        if path in used:
            continue
        if path in ("root", "__root__"):
            continue
        out.append({
            "check": "Z03",
            "file": rel(routes_file, root),
            "line": 0,
            "detail": f"маршрут {name} = \"{path}\" без composable(...) — сирота",
        })
    for path in used:
        if path not in declared and "{" not in path and path != "":
            out.append({
                "check": "Z03",
                "file": rel(routes_file, root),
                "line": 0,
                "detail": f"composable(\"{path}\") без константы в Routes",
            })
    return out


def check_settings_routes(root: Path):
    tree = root / KOTLIN / "com/openminis/app/ui/settings/SettingsTree.kt"
    routes = root / KOTLIN / "com/openminis/app/ui/navigation/AppNavigation.kt"
    if not tree.exists() or not routes.exists():
        return []
    t = tree.read_text(encoding="utf-8", errors="replace")
    nav = routes.read_text(encoding="utf-8", errors="replace")
    declared = set(re.findall(r"const val \w+\s*=\s*\"([^\"]+)\"", nav))
    out = []
    for m in re.finditer(r"route\s*=\s*\"([^\"]+)\"", t):
        path = m.group(1)
        if path not in declared:
            out.append({
                "check": "Z04",
                "file": rel(tree, root),
                "line": t[:m.start()].count("\n") + 1,
                "detail": f"лист настроек ведёт на \"{path}\", которого нет в Routes",
            })
    return out


def check_string_keys(root: Path):
    en = root / RES / "values/strings.xml"
    ru = root / RES / "values-ru/strings.xml"
    if not en.exists() or not ru.exists():
        return []
    en_keys = set(re.findall(r"<string name=\"([^\"]+)\"", en.read_text(encoding="utf-8", errors="replace")))
    ru_keys = set(re.findall(r"<string name=\"([^\"]+)\"", ru.read_text(encoding="utf-8", errors="replace")))
    used = set()
    for p in kotlin_files(root, KOTLIN):
        text = p.read_text(encoding="utf-8", errors="replace")
        used |= set(re.findall(r"R\.string\.(\w+)", text))
    out = []
    for key in sorted(used - en_keys):
        out.append({
            "check": "Z05",
            "file": "src/android/app/src/main/res/values/strings.xml",
            "line": 0,
            "detail": f"R.string.{key} используется в коде, но ключа нет в values",
        })
    for key in sorted(en_keys - ru_keys):
        out.append({
            "check": "Z05",
            "file": "src/android/app/src/main/res/values-ru/strings.xml",
            "line": 0,
            "detail": f"ключ {key} есть в en, но не в ru",
        })
    return out


def check_dead_objects(root: Path):
    prod = kotlin_files(root, KOTLIN)
    names = {}
    texts = {}
    for p in prod:
        t = p.read_text(encoding="utf-8", errors="replace")
        texts[p] = t
        for m in re.finditer(r"^(?:internal |private )?(?:object|class)\s+(\w+)", t, re.M):
            if m.group(0).strip().startswith("private"):
                continue
            names[m.group(1)] = p
    out = []
    # Ссылки ищем по всему исходнику, включая тесты и другие модули (iOS/shared):
    # класс может использоваться только из теста или через импорт в другой папке.
    others = []
    for base in ("src/android/app/src", "src/shared", "src/ios"):
        b = root / base
        if b.exists():
            others.extend(b.rglob("*.kt"))
    corpus = []
    for p in others:
        try:
            corpus.append((p, p.read_text(encoding="utf-8", errors="replace")))
        except Exception:
            pass
    # [Z06-ServiceLoader] Класс может вызываться не по имени в коде, а по
    # регистрации: META-INF/services/*, AndroidManifest (provider/service/receiver).
    # Без этой проверки CrashFileSenderFactory выглядел мёртвым, хотя ACRA его зовёт.
    registered = ""
    for svc in (root / KOTLIN).parent.rglob("META-INF/services/*"):
        if svc.is_file():
            registered += svc.read_text(encoding="utf-8", errors="replace")
    for mf in (root / "src/android/app/src/main").rglob("AndroidManifest.xml"):
        if mf.is_file():
            registered += mf.read_text(encoding="utf-8", errors="replace")
    for name, owner in names.items():
        if len(name) < 6:
            continue
        if name in registered:
            continue
        hit = False
        for p, t in corpus:
            if p == owner:
                continue
            if re.search(r"\b" + re.escape(name) + r"\b", t):
                hit = True
                break
        if not hit:
            out.append({
                "check": "Z06",
                "file": rel(owner, root),
                "line": 0,
                "detail": f"{name} не упоминается вне своего файла — возможно, мёртвый код",
            })
    return out


CHECKS = {
    "Z01": check_tests_without_asserts,
    "Z02": check_source_grep_tests,
    "Z03": check_routes,
    "Z04": check_settings_routes,
    "Z05": check_string_keys,
    "Z06": check_dead_objects,
}


def main(argv):
    ap = argparse.ArgumentParser(description="Дефекты, которые выглядят как работа.")
    ap.add_argument("--repo", default=".")
    ap.add_argument("--json", default=None)
    ap.add_argument("--only", default=None, help="через запятую: Z01,Z03")
    args = ap.parse_args(argv)

    root = Path(args.repo).resolve()
    wanted = [c.strip() for c in args.only.split(",")] if args.only else list(CHECKS)
    findings = []
    for code in wanted:
        fn = CHECKS.get(code)
        if not fn:
            print(f"неизвестная проверка {code}", file=sys.stderr)
            continue
        findings.extend(fn(root))

    soft = {"Z02", "Z05"}
    for f in findings:
        f["severity"] = "info" if f["check"] in soft else "warn"
    findings.sort(key=lambda f: (f["check"], f["file"], f["line"]))
    by_check = {}
    for f in findings:
        by_check.setdefault(f["check"], []).append(f)

    for code in wanted:
        items = by_check.get(code, [])
        print(f"\n{code}: {len(items)}")
        for f in items[:20]:
            loc = f"{f['file']}:{f['line']}" if f["line"] else f["file"]
            print(f"  {loc}\n      {f['detail']}")
        if len(items) > 20:
            print(f"  ... ещё {len(items) - 20}")

    if args.json:
        Path(args.json).write_text(
            json.dumps({"repo": str(root), "findings": findings}, ensure_ascii=False, indent=1),
            encoding="utf-8",
        )
        print(f"\nJSON: {args.json}")
    return 1 if findings else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
