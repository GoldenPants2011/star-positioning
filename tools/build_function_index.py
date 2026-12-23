#!/usr/bin/env python3
"""Generate docs/function-index.md: exhaustive index of Kotlin fun/class/object declarations."""
from pathlib import Path
import re

ROOT = Path(__file__).resolve().parent.parent
SRC = ROOT / "app/src/main/kotlin/com/dsh/starpos"
OUT = ROOT / "docs/function-index.md"

pat = re.compile(
    r'^\s*(?:(?:public|internal|private|protected|suspend|inline|operator|infix|tailrec|abstract|open|override|data|sealed|enum|annotation|value|inner|companion)\s+)*'
    r'(fun|class|object|interface)\s+([A-Za-z_][A-Za-z0-9_]*)'
)

lines = ["# 全量函数/类型索引（自动生成）", "",
         "> 由 `tools/build_function_index.py` 从 `app/src/main/kotlin/com/dsh/starpos` 提取；",
         "> 覆盖所有匹配的 `fun` / `class` / `object` / `interface` 声明（含 private 辅助函数）。",
         "> 函数用途详表与术语解释见根目录 [README.md](../README.md) 文末词汇表。", ""]
total = 0
for module in ["astro", "field", "core", "android", "ui"]:
    lines += [f"## {module}", ""]
    for p in sorted((SRC / module).rglob("*.kt")):
        content = p.read_text(encoding="utf-8").splitlines()
        hits = []
        for i, l in enumerate(content, 1):
            m = pat.match(l)
            if m:
                hits.append((i, m.group(1), m.group(2), l.strip()))
        if not hits: continue
        lines += [f"### `{p.name}`", "", "| 行 | 类型 | 名称 | 声明 |", "|---:|---|---|---|"]
        for i, kind, name, decl in hits:
            total += 1
            decl = decl.replace("|", "\\|")
            lines.append(f"| {i} | {kind} | `{name}` | `{decl[:240]}` |")
        lines.append("")
lines += [f"\n共 {total} 个声明。", ""]
OUT.write_text("\n".join(lines), encoding="utf-8")
print("wrote", OUT, "symbols", total)
