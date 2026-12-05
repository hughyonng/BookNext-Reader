#!/usr/bin/env python3
"""
只跑 smoke.py 里的部分测试项（本机测试用，GitHub 上照旧整套跑 smoke.py）。

用法（由 local_run.py 调用，平时不用直接运行）：
    SMOKE_ONLY="72,124,127"  python smoke_select.py      # 按测试项编号，逗号或空格分隔
    SMOKE_ONLY="80-92"       python smoke_select.py      # 也可以写范围
    SMOKE_DRYRUN=1 ...                                    # 只打印会跑哪些段，不连手机

做法：把 smoke.py 按「# ====」「# ----」分成段，每段里出现的测试项编号（如 "84-点已有划线"）就是这段的编号。
  - 总是跑：基础工具、导航、导入示例书、模拟器准备、正式版（没打正式版时自动跳过）、装测试版并启动（01）、第 8 部分开头（启动假 AI 服务）
  - 选中的段照原顺序跑；没选中的段只保留里面定义的函数、import 和不调用函数的常量，测试动作不执行
  - 依赖会自动补上：
      11～25（阅读页工具栏、Aa、书签、翻页、搜索……）要先打开 EPUB → 自动加上 10「导入 EPUB」
      25、52（笔记里要有书签）会先自动加上 18「加书签」
      85～99（深色菜单、查词、整段翻译、朗读、AI 解读）要 EPUB 已打开 → 没选 80 时自动先打开 EPUB
      108～111、127（AI 读书、AI 高级选项）要 AI 已连上假服务 → 自动加上 92「AI 解读三步配置」
      140～149（双语正式功能）要在线 AI 已连上假服务 → 自动加上 92
  - 最后照常 finish()：写 summary.txt / summary.json / logcat.txt
"""
import ast
import os
import re
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
SMOKE = os.path.join(HERE, "smoke.py")
MARK = re.compile(r"^# (====|----)")
ITEM = re.compile(r"[\"'](\d{2,3}[a-z]?)-")


def parse_only(spec):
    nums = set()
    for part in re.split(r"[,\s，、]+", spec.strip()):
        if not part:
            continue
        m = re.fullmatch(r"(\d{1,3})[a-z]?(?:[-~～](\d{1,3})[a-z]?)?", part)
        if not m:
            raise SystemExit(f"看不懂的测试项编号：{part}（写成 72,124,127 或 80-92）")
        a = int(m.group(1))
        b = int(m.group(2)) if m.group(2) else a
        nums.update(range(min(a, b), max(a, b) + 1))
    return nums


def sections(lines):
    starts = [i for i, l in enumerate(lines, 1) if MARK.match(l)] + [len(lines) + 1]
    out = [{"start": 1, "end": starts[0] - 1, "title": "文件开头", "items": set()}]
    for a, b in zip(starts, starts[1:]):
        seg = "\n".join(lines[a - 1:b - 1])
        out.append({"start": a, "end": b - 1, "title": lines[a - 1].lstrip("#=- ").strip()[:40],
                    "items": {int(re.match(r"\d+", x).group()) for x in ITEM.findall(seg)}})
    return out


def find_sec(secs, first_item):
    for i, s in enumerate(secs):
        if first_item in s["items"]:
            return i
    return None


def plan(secs, want):
    always = set()
    sec10 = find_sec(secs, 10)
    for i, s in enumerate(secs):
        # 「3. 导入各种格式」之前的都要跑（工具、导航、导入、模拟器准备、正式版、装测试版并启动），02～08 那一段除外
        if sec10 is not None and i < sec10 and not s["items"] & set(range(2, 9)):
            always.add(i)
        if "长按菜单、阅读助手" in s["title"]:            # 第 8 部分开头：启动假 AI 服务、公共函数
            always.add(i)
    chosen = {i for i, s in enumerate(secs) if s["items"] & want}
    sec80, sec92 = find_sec(secs, 80), find_sec(secs, 92)
    sec18 = find_sec(secs, 18)
    for i in list(chosen):
        its = secs[i]["items"]
        if its & set(range(11, 26)) and sec10 is not None:
            chosen.add(sec10)
        # 25 和 52 都要求先真的加过一个书签；只选这两项时自动补上 18。
        if its & {25, 52} and sec18 is not None:
            chosen.add(sec18)
        if its & ({108, 109, 110, 111, 127}) and sec92 is not None:
            chosen.add(sec92)
        if its & set(range(140, 150)) and sec92 is not None:
            chosen.add(sec92)
    prep_epub_before = None
    if sec80 not in chosen:
        need = [i for i in sorted(chosen) if secs[i]["items"] & set(range(85, 100))]
        if need:
            prep_epub_before = need[0]
    return always, chosen, prep_epub_before


def keep_definitions(stmts):
    """没选中的段：只留 def / class / import 和纯常量赋值，测试动作都不执行。
    12:30 第一次只测时出错：126 段里的 glued = [w for w in [...] if w in plain] 没有调用函数、被当成常量留下，
    但 plain 是前面跳过的语句算出来的 → NameError。所以赋值只留「右边不引用任何变量、不调用函数」的"""
    out = []
    for n in stmts:
        if isinstance(n, (ast.FunctionDef, ast.ClassDef, ast.Import, ast.ImportFrom)):
            out.append(n)
        elif isinstance(n, ast.Assign) and not any(isinstance(x, (ast.Call, ast.Name, ast.comprehension)) for x in ast.walk(n.value)):
            out.append(n)
    return out


def main():
    spec = os.environ.get("SMOKE_ONLY", "").strip()
    src = open(SMOKE, encoding="utf-8").read()
    lines = src.splitlines()
    tree = ast.parse(src, SMOKE)
    secs = sections(lines)
    if not spec:
        body = tree.body
        print("没有指定测试项，整套跑", flush=True)
    else:
        want = parse_only(spec)
        always, chosen, prep = plan(secs, want)
        print(f"只测：{spec}", flush=True)
        for i, s in enumerate(secs):
            tag = "跑" if i in chosen else ("必跑" if i in always else "跳过")
            if tag != "跳过" or s["items"]:
                its = ",".join(str(x) for x in sorted(s["items"])) or "-"
                print(f"  [{tag}] 第 {s['start']} 行 {s['title']}（{its}）", flush=True)
        if prep is not None:
            print(f"  [补] 没选 80：在「{secs[prep]['title']}」前先打开 EPUB", flush=True)
        have = set().union(*(s["items"] for s in secs))
        missing = sorted(want - have)
        if missing and len(missing) <= 20:
            print(f"  注意：smoke.py 里没有这些编号：{missing}（写错了？例如 77 应该是 72）", flush=True)
        if not chosen:
            raise SystemExit("smoke.py 里没有这些编号的测试项")
        last = tree.body[-1]
        body = []
        for i, s in enumerate(secs):
            stmts = [n for n in tree.body if s["start"] <= n.lineno <= s["end"] and n is not last]
            if i == prep:
                body += ast.parse('go_home()\nopen_book("00p-准备-打开EPUB", "sample.epub", ["测试电子书", "第一章", "开篇第一句话"], shoot=False)').body
            body += stmts if (i in chosen or i in always) else keep_definitions(stmts)
        body.append(last)  # finish()
    if os.environ.get("SMOKE_DRYRUN"):
        print(f"（只看计划）共 {len(body)} 条顶层语句", flush=True)
        return
    mod = ast.fix_missing_locations(ast.Module(body=body, type_ignores=[]))
    code = compile(mod, SMOKE, "exec")
    g = {"__name__": "__main__", "__file__": SMOKE}
    sys.argv = [SMOKE]
    try:
        exec(code, g)
    except SystemExit:
        raise
    except Exception:
        # 脚本本身出错（不是 App 的问题）：打印出来、记成失败，照样写 summary，免得已经测完的结果丢掉
        import traceback
        tb = traceback.format_exc()
        print(tb, flush=True)
        if "failures" in g and "finish" in g:
            g["failures"].append("测试脚本出错（不是 App 的问题）：" + tb.strip().splitlines()[-1])
            g["finish"]()
        raise


if __name__ == "__main__":
    main()
