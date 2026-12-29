"""Wrap literal Android Compose UI labels with localized(), without touching data.

Dry run by default. --check exits 1 for pending edits. --apply writes only the
listed Kotlin source files. --verbose lists the proposed replacements.
"""
import argparse
from collections import Counter
from dataclasses import dataclass
import json
from pathlib import Path
import re

ROOT = Path(__file__).resolve().parent.parent
SRC = ROOT / "app/src/main/java/com/sonneto/naitoolandroid"
ASSETS = ROOT / "app/src/main/assets/i18n"
CJK = re.compile(r"[\u3400-\u9fff]")
# Only arguments whose value is displayed. Exclude Choice.value, editorKey,
# selected items, and any argument which doubles as an ID or dispatch key.
TARGETS = {
    "Text": {0: "text"}, "Hint": {0: "text"}, "Icon": {1: "contentDescription"},
    "Image": {1: "contentDescription"}, "AsyncImage": {1: "contentDescription"},
    "Heading": {1: "title"}, "Sheet": {0: "title"}, "Toggle": {0: "label"},
    "Choice": {0: "label"}, "Slide": {0: "label"}, "NumberSetting": {0: "label"},
    "ToolRow": {1: "title", 2: "summary"}, "MenuItem": {1: "label", 3: "detail"},
    "Meter": {1: "label"}, "PairControl": {0: "first", 1: "second"},
    "PromptField": {4: "label", 5: "placeholder"}, "VibeSlider": {0: "label"},
    "Bound": {0: "label"}, "Action": {1: "title"}, "RowPreview": {0: "label"},
}
# Audited built-in labels with no user content. Keep the original enum values
# intact, especially Side(label) where the string also selects width/height.
DISPLAY_ONLY = {
    ("SettingsSheet", "SettingsSheet", "mode.title"),
    ("RedrawScreen", "RedrawScreen", "choice.title"),
    ("RedrawScreen", "RedrawTools", "tool.title"),
    ("InspectorScreen", "ImportPanel", "part.title"),
    ("Prompts", "Prompts", "label"),
    ("Controls", "Side", "label"),
    ("EditMenu", "NormalizeSheet", "rule.label"),
}
USUAL = {
    "MainActivity", "Controls", "Prompts", "Accounts", "SettingsSheet",
    "Gallery", "ImageActions", "ExtraTools", "AutomationUi", "Album",
}
BRACKETS = {"(": ")", "[": "]", "{": "}"}
WORD = re.compile(r"[a-zA-Z_][a-zA-Z0-9_]*|->|\S")


@dataclass(frozen=True)
class Token:
    value: str
    start: int
    end: int


def scan_quoted(src, pos):
    """Return the end offset of an opaque string, char, or escaped identifier."""
    delim = '"""' if src.startswith('"""', pos) else src[pos]
    i = pos + len(delim)
    while i < len(src):
        if src.startswith(delim, i):
            return i + len(delim)
        if delim in ('"', "'") and src[i] == "\\":
            i += 2
        elif delim.startswith('"') and src.startswith("$" + "{", i):
            # Skip balanced template expressions, including inner string literals.
            level = 1
            for token in lex(src, i + 2):
                if token.value == "{":
                    level += 1
                elif token.value == "}":
                    level -= 1
                if level == 0:
                    i = token.end
                    break
            else:
                raise ValueError(f"Unterminated template at {i}")
        else:
            i += 1
    raise ValueError(f"Unterminated quote at {pos}")


def lex(src, pos=0):
    while pos < len(src):
        if src[pos].isspace() or src[pos] == "\ufeff":
            pos += 1
        elif src.startswith("//", pos):
            line = src.find("\n", pos + 2)
            pos = line if line >= 0 else len(src)
        elif src.startswith("/*", pos):
            depth, pos = 1, pos + 2
            while depth and pos < len(src):
                if src.startswith("/*", pos):
                    depth, pos = depth + 1, pos + 2
                elif src.startswith("*/", pos):
                    depth, pos = depth - 1, pos + 2
                else:
                    pos += 1
            if depth:
                raise ValueError("Unterminated comment")
        else:
            if src[pos] in "\"'\x60":
                end = scan_quoted(src, pos)
            else:
                end = WORD.match(src, pos).end()
            yield Token(src[pos:end], pos, end)
            pos = end


def pairs(ts):
    stack, result = [], {}
    for i, token in enumerate(ts):
        if token.value in BRACKETS:
            stack.append(i)
        elif token.value in BRACKETS.values():
            if not stack or BRACKETS[ts[stack[-1]].value] != token.value:
                raise ValueError(f"Unbalanced delimiter at {token.start}")
            start = stack.pop()
            result[start] = i
    if stack:
        raise ValueError("Unbalanced Kotlin source")
    return result


def scopes(ts, matches):
    """Map block-bodied function spans. Nested non-composable functions opt out."""
    functions = {}
    for i, token in enumerate(ts):
        if token.value != "fun":
            continue
        j = i - 1
        while j >= 0 and ts[j].value in ("private", "internal", "public", "inline", "override", "suspend"):
            j -= 1
        ui = j >= 1 and ts[j].value == "Composable" and ts[j - 1].value == "@"
        j = i + 1
        while j < len(ts) and ts[j].value not in ("(", "{", "=", "}", ";"):
            j += 1
        if j >= len(ts) or ts[j].value != "(":
            continue
        name = ts[j - 1].value
        body = matches[j] + 1
        if body < len(ts) and ts[body].value == ":":
            while body < len(ts) and ts[body].value not in ("{", "=", "}", ";", "fun"):
                body += 1
        if body < len(ts) and ts[body].value == "{":
            functions[body] = (matches[body], name if ui else None)
        elif body < len(ts) and ts[body].value == "=":
            # Expression-bodied helpers inside another function must not inherit
            # the outer composable annotation. No editing of these declarations.
            end = body + 1
            while end < len(ts) and ts[end].value not in ("}", "fun", ";"):
                end = matches.get(end, end) + 1
                if end < len(ts) and ts[end].value in ("val", "var", "if", "return", "@"):
                    break
                if end < len(ts) and ts[end].value in TARGETS and end > body + 2:
                    break
            functions[body] = (end, None)
    return functions


def arguments(ts, matches, opening):
    start = i = opening + 1
    while i <= matches[opening]:
        if i == matches[opening] or ts[i].value == ",":
            if start < i:
                yield start, i
            start = i + 1
        i = matches.get(i, i) + 1


def branches(ts, matches, left, right):
    """Yield only standalone literals. Never touch conditions or partial strings."""
    if left >= right:
        return
    if right == left + 1:
        yield left
    elif ts[left].value == "if" and ts[left + 1].value == "(":
        start = matches[left + 1] + 1
        if start + 2 < right and ts[start + 1].value == "else":
            yield start
            yield from branches(ts, matches, start + 2, right)
    elif ts[left].value == "when":
        start = left + 1
        if ts[start].value == "(":
            start = matches[start] + 1
        if start >= right or ts[start].value != "{" or matches[start] != right - 1:
            return
        j = start + 1
        while j < right - 1:
            if ts[j].value == "->" and j + 2 < right:
                literal = ts[j + 1]
                after = ts[j + 2]
                if after.value in (";", "}") or (
                    after.start > literal.end and after.value not in (".", "+", "?", "!", "as", "to")
                    and (after.value == "else" or after.value.isidentifier())
                ):
                    yield j + 1
            j = matches.get(j, j) + 1


@dataclass(frozen=True)
class Edit:
    start: int
    end: int
    call: str
    label: str
    static: bool = True


def edits(source, stem):
    ts = list(lex(source))
    matches = pairs(ts)
    functions = scopes(ts, matches)
    stack = []
    for i, token in enumerate(ts[:-1]):
        while stack and stack[-1][0] <= i:
            stack.pop()
        if i in functions:
            stack.append(functions[i])
        call = token.value
        if (not stack or not stack[-1][1] or call not in TARGETS or ts[i + 1].value != "("
                or (i and ts[i - 1].value in ("fun", ".", "::"))):
            continue
        if call == "Action" and stem != "Prompts":
            continue
        fields = TARGETS[call]
        for n, (a, b) in enumerate(arguments(ts, matches, i + 1)):
            if b - a > 2 and ts[a + 1].value == "=":
                if ts[a].value not in fields.values():
                    continue
                a += 2
            elif n not in fields:
                continue
            if call in ("Text", "Hint"):
                value = source[ts[a].start:ts[b - 1].end]
                if (stem, stack[-1][1], value) in DISPLAY_ONLY:
                    yield Edit(ts[a].start, ts[b - 1].end, call, value, False)
            for idx in branches(ts, matches, a, b):
                t = ts[idx]
                if (not t.value.startswith('"') or t.value.startswith('"""') or "$" in t.value
                        or "\\" in t.value or not CJK.search(t.value)):
                    continue
                yield Edit(t.start, t.end, call, t.value[1:-1].strip())


def transform(source, stem):
    pending = sorted(set(edits(source, stem)), key=lambda edit: edit.start)
    result = source
    for edit in reversed(pending):
        result = result[:edit.start] + "localized(" + result[edit.start:edit.end] + ")" + result[edit.end:]
    return result, pending


def audit_source(source):
    """Undo wrappers on an in-memory copy only to count already applied text."""
    if "localized(" not in source:
        return source
    ts = list(lex(source))
    raw = source
    for i in reversed(range(len(ts) - 3)):
        if (ts[i].value == "localized" and ts[i + 1].value == "("
                and ts[i + 2].value.startswith('"') and ts[i + 3].value == ")"):
            raw = raw[:ts[i].start] + ts[i + 2].value + raw[ts[i + 3].end:]
    return raw


def self_test():
    # Regression test for interpolation, calls in comments, callback data, and
    # a nested non-composable function. Ensure a second run is a no-op.
    sample = '''
fun helper() { Text("原文") }
@Composable private fun Demo() {
    /* Text("无") /* Text("无") */ */
    Text("标题") // Text("无")
    val message = "Text(\\"原文\\")"
    Text("跳过$\x7bif (a) "插值" else "值"}")
    Choice("类型", "选择", listOf("内容")) { result = "选择" }
    Icon(icon, contentDescription = "返回")
    Text(if (page == "载入") "工具" else "生成")
    Text(when { ready -> "保存"; else -> "取消" })
    Text("保留" + value)
    Text(localized("已完成"))
    fun inner() { Text("原文") }
}
'''
    output, pending = transform(sample, "Demo")
    assert [x.label for x in pending] == ["标题", "类型", "返回", "工具", "生成", "保存", "取消"]
    assert not transform(output, "Demo")[1]
    assert [x.label for x in edits(audit_source(output), "Demo")] == [
        "标题", "类型", "返回", "工具", "生成", "保存", "取消", "已完成"
    ]
    assert 'result = "选择"' in output and 'page == "载入"' in output


def run():
    parser = argparse.ArgumentParser(description=__doc__)
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--dry-run", action="store_true", help="only report changes (default)")
    mode.add_argument("--apply", action="store_true", help="write the inspected Kotlin sources")
    mode.add_argument("--check", action="store_true", help="fail if untranslated call sites remain")
    parser.add_argument("--verbose", action="store_true", help="list file, line, and replacement")
    parser.add_argument("--missing-short", action="store_true", help="show all untranslated short controls by file")
    args = parser.parse_args()
    self_test()
    dictionaries = [json.loads(p.read_text("utf-8")) for p in ASSETS.glob("*.json")]
    if len(dictionaries) != 10:
        raise SystemExit("Build the ten UI dictionaries first")
    available = set.intersection(*(set(d) for d in dictionaries))
    jobs, all_labels, short, usual = [], Counter(), Counter(), Counter()
    for path in sorted(SRC.glob("*.kt")):
        if path.name.startswith("Locale"):
            continue
        raw = path.read_bytes()
        source = raw.decode("utf-8")
        if "@Composable" not in source:
            continue
        try:
            result, pending = transform(source, path.stem)
            if pending and transform(result, path.stem)[1]:
                raise ValueError("not idempotent")
        except Exception as exc:
            raise SystemExit(f"{path.name}: {exc}") from exc
        if pending:
            jobs.append((path, raw, result.encode("utf-8"), len(pending)))
        for edit in pending:
            if args.verbose:
                line = source.count("\n", 0, edit.start) + 1
                print(f"{path.name}:{line} {edit.call} {edit.label}")
        missing = set()
        for edit in edits(audit_source(result), path.stem):
            if edit.static:
                all_labels[edit.label] += 1
                if edit.call != "Hint" and len(edit.label) <= 16:
                    short[edit.label] += 1
                    if edit.label not in available:
                        missing.add(edit.label)
                    if path.stem in USUAL:
                        usual[edit.label] += 1
        if missing and args.missing_short:
            print(path.stem, " | ".join(sorted(missing)))
    if args.apply:
        for path, raw, result, _ in jobs:
            if path.read_bytes() != raw:
                raise SystemExit(f"{path.name} changed during scan. Rerun to preserve concurrent edits.")
            path.write_bytes(result)
    print("Applied" if args.apply else "Pending", sum(n for _, _, _, n in jobs), "sites in", len(jobs), "files.")
    for category, labels in [("All static labels", all_labels), ("All short controls (up to 16 characters)", short),
                             ("Common controls (up to 16 characters)", usual)]:
        if not labels:
            continue
        found = sum(labels[item] for item in labels if item in available)
        total = sum(labels.values())
        print(f"{category}: {found}/{total} sites ({found / total:.1%}), "
              f"{len(set(labels) & available)}/{len(labels)} distinct labels in all languages.")
    if usual:
        print("Unmatched common labels:", " | ".join(sorted(set(usual) - available)))
    return 1 if args.check and jobs else 0


if __name__ == "__main__":
    raise SystemExit(run())
