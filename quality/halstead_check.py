#!/usr/bin/env python3
"""ЛР7 — простой статический анализ сложности по Холстеду для Kotlin-исходников.

detekt покрывает Cyclomatic Complexity, но не считает метрики Холстеда. Этот
скрипт — легковесный лексический анализатор: он разбивает исходник на токены,
относит их к операторам/операндам и считает метрики **для каждой функции**:

    n1 — число различных операторов,      N1 — всего операторов
    n2 — число различных операндов,        N2 — всего операндов
    V  = (N1 + N2) * log2(n1 + n2)         — volume (объём)
    D  = (n1 / 2) * (N2 / n2)              — difficulty
    E  = D * V                             — effort

Ограничение задаётся порогом `--max-volume` (по умолчанию 6200 — калибровка по текущему легаси-коду обоих проектов). Скрипт
возвращает ненулевой код, если какая-то функция превысила порог, — этого
достаточно, чтобы pre-commit hook и CI не пустили коммит/пайплайн дальше.

Это не замена компиляторному AST: комментарии и строковые литералы
пропускаются, но точность оценки по объёму/сложности Саффера достаточно,
чтобы ловить «раздутые» функции. Порог выставлен по текущему коду: легаси
проходит, но новые огромные функции ловятся.
"""
import argparse
import json
import math
import os
import re
import sys

# Ключевые слова Kotlin считаем операторами (управление, модификаторы, типы).
KEYWORDS = set("""
fun val var if else when for while do return break continue try catch finally
throw is as in object class interface enum annotation companion constructor init
override open abstract final sealed data inner suspend operator inline noinline
crossinline reified lateinit by where this super null true false import package
private public protected internal external actual expect override get set
""".split())

# Пунктуация и операторы (длинные строки первыми, чтобы не разбивать ?: на ? и :)
SYMBOLS = [
    "::", "?.", "?:", "!!", "->", "=>", "==", "!=", "<=", ">=", "&&", "||",
    "+=", "-=", "*=", "/=", "%=", "..", "<", ">", "+", "-", "*", "/", "%",
    "=", "!", "?", ":", ";", ",", ".", "{", "}", "(", ")", "[", "]", "@",
    "|", "&", "^", "~", "$",
]

TOKEN_RE = re.compile(
    r'"(?:\\.|[^"\\])*"|'
    r"'(?:\\.|[^'\\])*'|"
    r'`(?:\\.|[^`\\])*`|'
    r'//[^\n]*|/\*.*?\*/|'
    r'[A-Za-z_][A-Za-z_0-9]*|\d+(?:\.\d+)?|(?:' + "|".join(re.escape(s) for s in SYMBOLS) + r")",
    re.DOTALL,
)


def lex(text: str):
    """Возвращает список (token, kind), kind in {keyword, symbol, ident, number, string}."""
    out = []
    for m in TOKEN_RE.finditer(text):
        t = m.group(0)
        if t.startswith("//") or t.startswith("/*"):
            continue
        if t.startswith('"') or t.startswith("'") or t.startswith("`"):
            out.append((t, "string"))
        elif t in KEYWORDS:
            out.append((t, "keyword"))
        elif t in SYMBOLS:
            out.append((t, "symbol"))
        elif t[0].isdigit():
            out.append((t, "number"))
        else:
            out.append((t, "ident"))
    return out


def sanitized(text: str) -> str:
    """Заменяет комментарии и строки пробелами, сохраняя позиции символов."""
    out = list(text)
    i = 0
    n = len(text)
    while i < n:
        if text.startswith("//", i):
            j = text.find("\n", i)
            j = n if j < 0 else j
            for k in range(i, j):
                out[k] = " "
            i = j
        elif text.startswith("/*", i):
            j = text.find("*/", i + 2)
            j = n if j < 0 else j + 2
            for k in range(i, j):
                if out[k] != "\n":
                    out[k] = " "
            i = j
        elif text[i] in ('"', "'", "`"):
            quote = text[i]
            j = i + 1
            while j < n:
                if text[j] == "\\":
                    j += 2
                    continue
                if text[j] == quote:
                    j += 1
                    break
                j += 1
            for k in range(i, min(j, n)):
                if out[k] != "\n":
                    out[k] = " "
            i = j
        else:
            i += 1
    return "".join(out)


def function_spans(text: str):
    """Диапазоны текста для каждой функции: от `fun` до закрывающей `}`."""
    clean = sanitized(text)
    spans = []
    depth = 0
    for idx, ch in enumerate(clean):
        if ch == "{":
            depth += 1
        elif ch == "}":
            depth -= 1
        if depth > 1:
            continue
        m = re.match(r"fun\s+([A-Za-z_][A-Za-z_0-9]*)\b", clean[idx:])
        if not m:
            continue
        start = idx
        # Ищем границу тела: `{` означающий блок, либо `=` expression body.
        j = idx + m.end()
        paren = 0
        brace = -1
        eq = -1
        while j < len(clean):
            c = clean[j]
            if c == "(":
                paren += 1
            elif c == ")":
                paren -= 1
            elif paren == 0 and c == "{":
                brace = j
                break
            elif paren == 0 and c == "=" and clean[j - 1:j] not in "=!<>":
                eq = j
                break
            elif paren == 0 and c == "\n":
                break
            j += 1
        if brace < 0:
            # Expression body (`fun x() = ...`): measured до конца строки.
            nl = clean.find("\n", eq if eq >= 0 else idx)
            spans.append((m.group(1), start, nl if nl > 0 else len(text)))
            continue
        d = 0
        for j in range(brace, len(clean)):
            if clean[j] == "{":
                d += 1
            elif clean[j] == "}":
                d -= 1
                if d == 0:
                    spans.append((m.group(1), start, j + 1))
                    break
    return spans


def halstead(tokens):
    operators, operands = [], []
    for idx, (token, kind) in enumerate(tokens):
        if kind in ("keyword", "symbol"):
            operators.append(token)
        elif kind in ("ident", "number", "string"):
            # Имя, за которым сразу следует '(' — вызов, т.е. оператор.
            nxt = tokens[idx + 1] if idx + 1 < len(tokens) else None
            if kind == "ident" and nxt and nxt[0] == "(":
                operators.append(token + "()")
            elif kind == "ident" and nxt and nxt[0] == "." and token in ("this", "super"):
                operators.append(token)
            else:
                operands.append(token)
        # string literals не считаем операторами
    n1, n2 = len(set(operators)), len(set(operands))
    N1, N2 = len(operators), len(operands)
    volume = (N1 + N2) * math.log2(n1 + n2) if n1 + n2 > 1 else 0.0
    difficulty = (n1 / 2.0) * (N2 / n2) if n2 else 0.0
    return {
        "n1": n1, "N1": N1, "n2": n2, "N2": N2,
        "volume": round(volume, 1),
        "difficulty": round(difficulty, 1),
        "effort": round(volume * difficulty, 1),
    }


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--root", required=True, help="корень проекта с Kotlin-исходниками")
    ap.add_argument("--max-volume", type=float, default=6200.0)
    ap.add_argument("--json-out", default=None)
    args = ap.parse_args()

    rows = []
    for dirpath, dirnames, filenames in os.walk(args.root):
        dirnames[:] = [d for d in dirnames if d not in ("build", ".gradle", ".idea")]
        for name in filenames:
            if not name.endswith(".kt"):
                continue
            path = os.path.join(dirpath, name)
            text = open(path, encoding="utf-8").read()
            for fname, start, end in function_spans(text):
                metrics = halstead(lex(text[start:end]))
                metrics.update({
                    "file": os.path.relpath(path, args.root),
                    "function": fname,
                    "line": text[:start].count("\n") + 1,
                })
                rows.append(metrics)

    rows.sort(key=lambda r: r["volume"], reverse=True)
    violations = [r for r in rows if r["volume"] > args.max_volume]
    if args.json_out:
        # Каталог вывода может отсутствовать на чистом чекауте (CI):
        # создаём его, иначе open() падает с FileNotFoundError (exit 1).
        out_dir = os.path.dirname(args.json_out)
        if out_dir:
            os.makedirs(out_dir, exist_ok=True)
        with open(args.json_out, "w", encoding="utf-8") as fh:
            json.dump({"threshold": args.max_volume, "functions": rows}, fh,
                      ensure_ascii=False, indent=2)

    print(f"Halstead: проверено функций {len(rows)}, порог объёма V <= {args.max_volume:g}")
    for r in rows[:8]:
        print(f"  V={r['volume']:7.1f} D={r['difficulty']:6.1f} E={r['effort']:10.1f} "
              f"{r['file']}:{r['line']} {r['function']}")
    if violations:
        print(f"\nПРЕВЫШЕН ПОРОГ: {len(violations)} функций:", file=sys.stderr)
        for r in violations:
            print(f"  V={r['volume']:.1f} > {args.max_volume:g}: "
                  f"{r['file']}:{r['line']} {r['function']}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
