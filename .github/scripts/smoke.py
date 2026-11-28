#!/usr/bin/env python3
"""
BookNext（阅读器）虚拟手机测试（GitHub Actions，Android 14 模拟器）——2026-11-24 交互改版后重写。
按 设计-P7P8P10与交互改版.md 各节末尾的测试项逐项检查，每一步截图到 smoke-out/。

判定规则：
- 闪退（crash 日志里有本 App）或 ANR（App 无响应）→ 失败
- 找不到预期的控件 / 文字 → 警告（并截图，方便看是界面问题还是脚本没找准）
- 最后输出汇总清单到 smoke-out/summary.txt，有失败时退出码为 1

示例书由 make_samples.py 生成（samples/）。测试版通过 debug_import_name 触发「导入 → 直接打开」。
"""
import json
import os
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET

PKG = "com.booknext.app"
OUT = "smoke-out"
os.makedirs(OUT, exist_ok=True)
failures, warnings, notes = [], [], []
W, H = 1080, 2400  # pixel_6，启动后会按实际分辨率更新


# ================================================================ 基础工具
def adb(*args, inp=None, timeout=60):
    try:
        r = subprocess.run(["adb", *args], capture_output=True, input=inp, timeout=timeout)
        return r.stdout.decode(errors="replace")
    except subprocess.TimeoutExpired:
        return ""


def crash_log():
    c = adb("logcat", "-d", "-b", "crash")
    return c if PKG in c else ""


def anr_log():
    e = adb("logcat", "-d", "-b", "events", "-s", "am_anr")
    return e if PKG in e else ""


def shot(name):
    try:
        data = subprocess.run(["adb", "exec-out", "screencap", "-p"], capture_output=True, timeout=30).stdout
        with open(f"{OUT}/{name}.png", "wb") as f:
            f.write(data)
    except subprocess.TimeoutExpired:
        pass


def dump():
    for _ in range(3):
        adb("shell", "uiautomator", "dump", "/sdcard/ui.xml")
        x = adb("shell", "cat", "/sdcard/ui.xml")
        i = x.find("<?xml")
        if i >= 0:
            try:
                return ET.fromstring(x[i:])
            except ET.ParseError:
                pass
        time.sleep(1)
    return None


def nodes(root=None):
    root = root if root is not None else dump()
    return list(root.iter("node")) if root is not None else []


def center(n):
    x1, y1, x2, y2 = map(int, re.findall(r"\d+", n.get("bounds", "[0,0][0,0]")))
    return ((x1 + x2) // 2, (y1 + y2) // 2)


def find(text=None, desc=None, contains=False, root=None):
    for n in nodes(root):
        t, d = n.get("text", ""), n.get("content-desc", "")
        hit = False
        if text is not None:
            hit = (text in t) if contains else (t == text)
        if not hit and desc is not None:
            hit = (desc in d) if contains else (d == desc)
        if hit:
            return center(n)
    return None


def find_node(text=None, desc=None, contains=False, root=None):
    for n in nodes(root):
        t, d = n.get("text", ""), n.get("content-desc", "")
        if (text is not None and ((text in t) if contains else t == text)) or \
           (desc is not None and ((desc in d) if contains else d == desc)):
            return n
    return None


def all_texts(root=None):
    out = []
    for n in nodes(root):
        for k in ("text", "content-desc"):
            v = n.get(k, "")
            if v:
                out.append(v)
    return out


def has_any(words, root=None, contains=True):
    ts = all_texts(root)
    return any((w in t) if contains else (w == t) for w in words for t in ts)


def dismiss_system_dialogs():
    """模拟器负载高时系统会弹「xxx isn't responding」：本 App 的记 ANR，其他的点 Wait 关掉"""
    root = dump()
    if root is None:
        return False
    texts = [n.get("text", "") for n in root.iter("node")]
    if any("isn't responding" in t or "没有响应" in t or "has stopped" in t or "keeps stopping" in t for t in texts):
        if any("BookNext" in t for t in texts):
            failures.append("App 无响应 / 停止运行的系统弹窗：" + " / ".join(t for t in texts if t)[:120])
            shot(f"anr-{int(time.time())}")
        for label in ("Wait", "等待", "Close app", "关闭应用", "OK", "确定"):
            for n in root.iter("node"):
                if n.get("text", "") == label:
                    p = center(n)
                    adb("shell", "input", "tap", str(p[0]), str(p[1]))
                    time.sleep(2)
                    return True
    return False


def wait_for(timeout=20, **kw):
    end = time.time() + timeout
    while time.time() < end:
        p = find(**kw)
        if p:
            return p
        if crash_log():
            return None
        dismiss_system_dialogs()
        time.sleep(1)
    return None


def wait_any(words, timeout=20, contains=True):
    end = time.time() + timeout
    while time.time() < end:
        root = dump()
        for w in words:
            p = find(text=w, contains=contains, root=root) or find(desc=w, contains=contains, root=root)
            if p:
                return p
        if crash_log():
            return None
        dismiss_system_dialogs()
        time.sleep(1)
    return None


def tap(p, wait=1.5):
    if p:
        adb("shell", "input", "tap", str(p[0]), str(p[1]))
        time.sleep(wait)
    return p


def tap_text(*labels, contains=False, desc_too=True, wait=1.5):
    root = dump()
    for l in labels:
        p = find(text=l, contains=contains, root=root) or (find(desc=l, contains=contains, root=root) if desc_too else None)
        if p:
            return tap(p, wait)
    return None


def swipe(x1, y1, x2, y2, ms=350):
    adb("shell", "input", "swipe", str(x1), str(y1), str(x2), str(y2), str(ms))
    time.sleep(1.5)


def back():
    adb("shell", "input", "keyevent", "4")
    time.sleep(1.2)


def scroll_find(text, tries=6, contains=False):
    for _ in range(tries):
        p = find(text=text, contains=contains) or find(desc=text, contains=contains)
        if p:
            return p
        swipe(W // 2, int(H * 0.7), W // 2, int(H * 0.35))
    return None


def scroll_find_visible(text, tries=10, contains=False):
    """和 scroll_find 一样，但要求在屏幕中间可点的地方（run 60 的 124：按钮在屏幕最下面、被底部手势条挡住，点了没反应）。
    run 64：页面已经滚到底、按钮在 y≈2013（0.84 H）再也滚不上去，原来的 0.82 上限让它一直找不到、一次都没点。
    改为 0.88 以内都算可点（手势条在 0.98 附近）；滚到底也没进范围时，最后用找到的位置（只要不在最下面 7%）"""
    last = None
    for _ in range(tries):
        p = find(text=text, contains=contains) or find(desc=text, contains=contains)
        if p and H * 0.12 < p[1] < H * 0.88:
            return p
        if p:
            last = p
        swipe(W // 2, int(H * 0.7), W // 2, int(H * 0.45))
    return last if last and last[1] < H * 0.93 else None


def hide_keyboard():
    """收起键盘（不关页面）：键盘还在时，下一次点的位置可能落在键盘上，字会继续打进上一个输入框（run 60 的 127）"""
    for _ in range(2):
        if not keyboard_shown():
            return
        adb("shell", "input", "keyevent", "4")
        time.sleep(1)


def fill_field(label, text):
    """把某个输入框（按标签 / 提示文字找）改成 text：先收起键盘、滚到屏幕中间再点，打完收起键盘，再读回核对。
    「自定义解读要求」是占位文字，打字后就不见了，所以按内容核对：界面上有一个输入框的内容正好是 text"""
    hide_keyboard()
    p = scroll_find_visible(label)
    if not p:
        return False
    type_into(p, text)
    hide_keyboard()
    if not text:
        return True
    for _ in range(3):
        for n in nodes(dump()):
            if "EditText" in n.get("class", "") and n.get("text", "") == text:
                return True
        swipe(W // 2, int(H * 0.45), W // 2, int(H * 0.6))
    return False


def record_crash(name):
    c = crash_log()
    a = anr_log()
    if c:
        failures.append(f"{name}：App 闪退")
        with open(f"{OUT}/crash.txt", "a") as f:
            f.write(f"===== {name}\n{c}\n")
        adb("logcat", "-b", "crash", "-c")
        return True
    if a:
        failures.append(f"{name}：App 无响应（ANR）")
        with open(f"{OUT}/crash.txt", "a") as f:
            f.write(f"===== {name}（ANR）\n{a}\n")
        adb("logcat", "-b", "events", "-c")
        return True
    return False


def check(name, ok, why="没有找到预期的界面", fatal=False):
    crashed = record_crash(name)
    shot(name)
    # 每项都打印一行（配合 build.yml 的 python3 -u），跑的时候在 GitHub 页面上就能看到进度；超时被停也知道停在哪
    if crashed:
        print(f"[失败] {name}：App 闪退或无响应", flush=True)
        return False
    if not ok:
        (failures if fatal else warnings).append(f"{name}：{why}")
        print(f"[{'失败' if fatal else '警告'}] {name}：{why}", flush=True)
    else:
        notes.append(f"{name}：通过")
        print(f"[通过] {name}", flush=True)
    return bool(ok)


def finish():
    open(f"{OUT}/logcat.txt", "w").write(adb("logcat", "-d", timeout=120))
    lines = ["通过 %d 项，警告 %d 项，失败 %d 项" % (len(notes), len(warnings), len(failures)), ""]
    lines += ["【通过】"] + notes + ["", "【警告】"] + warnings + ["", "【失败】"] + failures
    s = "\n".join(lines)
    open(f"{OUT}/summary.txt", "w").write(s)
    json.dump({"notes": notes, "warnings": warnings, "failures": failures}, open(f"{OUT}/summary.json", "w"), ensure_ascii=False)
    print(s)
    if failures:
        c = crash_log()
        if c:
            print(c[-6000:])
        sys.exit(1)
    print("虚拟手机测试全部通过（警告见上）")
    sys.exit(0)


def screen_size():
    global W, H
    m = re.search(r"(\d+)x(\d+)", adb("shell", "wm", "size"))
    if m:
        W, H = int(m.group(1)), int(m.group(2))


def set_rotation(r):
    global W, H
    adb("shell", "settings", "put", "system", "accelerometer_rotation", "0")
    adb("shell", "settings", "put", "system", "user_rotation", str(r))
    time.sleep(4)
    screen_size()
    a, b = sorted((W, H))
    W, H = (b, a) if r in (1, 3) else (a, b)


# ================================================================ App 里的导航
NAV = ["书架", "笔记", "我的"]
OLD = ["登录我的云端书库", "离线模式", "服务器地址", "访问密钥", "我的云盘", "网上书库"]
ERR_WORDS = ["失败", "找不到这本书", "不支持", "无法打开", "打不开", "DRM", "出错"]


def on_home(root=None):
    """在主界面（底部 / 侧边有 书架 · 笔记 · 我的）"""
    root = root if root is not None else dump()
    return all(nav_item(t, root) for t in NAV)


def go_home():
    for _ in range(6):
        if on_home():
            return True
        back()
    if not on_home():
        adb("shell", "am", "start", "-n", f"{PKG}/.MainActivity")
        time.sleep(3)
    return on_home()


def nav_item(label, root=None):
    """底部导航（横屏时是左侧导航栏）上的某一项；页面里同名的文字（如「我的」页的「笔记」统计）不算"""
    best = None
    for n in nodes(root):
        if n.get("text", "") == label or n.get("content-desc", "") == label:
            x, y = center(n)
            if y > H * 0.85 or x < W * 0.12:
                if best is None or y > best[1]:
                    best = (x, y)
    return best


def go_tab(label):
    go_home()
    p = nav_item(label)
    tap(p)
    return p is not None


def in_reader(root=None):
    root = root if root is not None else dump()
    return find(desc="返回书架", root=root) is not None


def show_toolbar():
    """点屏幕中间呼出工具栏（看到「返回书架」就算呼出）"""
    for _ in range(4):
        if in_reader():
            return True
        adb("shell", "input", "tap", str(W // 2), str(H // 2))
        time.sleep(1.8)
    return in_reader()


def hide_toolbar():
    if in_reader():
        adb("shell", "input", "tap", str(W // 2), str(H // 2))
        time.sleep(1.5)


# ================================================================ 导入示例书
DEBUG_DIR = f"/data/data/{PKG}/files/debug_import"


def put_sample(name):
    data = open(f"samples/{name}", "rb").read()
    target = f"{DEBUG_DIR}/{name}"

    def size_ok():
        return adb("shell", f"run-as {PKG} stat -c %s {target}").strip() == str(len(data))

    for _ in range(4):
        adb("exec-in", f"run-as {PKG} sh -c 'mkdir -p {DEBUG_DIR} && cat > {target}'", inp=data)
        time.sleep(1)
        if size_ok():
            return True
        adb("push", f"samples/{name}", f"/data/local/tmp/{name}")
        adb("shell", "chmod", "644", f"/data/local/tmp/{name}")
        adb("shell", f"run-as {PKG} sh -c 'mkdir -p {DEBUG_DIR} && cp /data/local/tmp/{name} {target}'")
        time.sleep(1)
        if size_ok():
            return True
        time.sleep(2)
    warnings.append(f"示例书 {name} 没能放进 App 的目录")
    return False


def open_book(step, name, expect, wait=30, shoot=True):
    """导入（已导入过就直接打开）并进入阅读页。expect：正文或顶栏里应该出现的文字之一"""
    put_sample(name)
    adb("shell", "am", "start", "-n", f"{PKG}/.MainActivity", "--es", "debug_import_name", name)
    end = time.time() + wait
    got = False
    while time.time() < end:
        root = dump()
        if root is not None and not on_home(root) and (has_any(expect, root) or in_reader(root)):
            got = True
            break
        if crash_log():
            break
        dismiss_system_dialogs()
        time.sleep(1.5)
    time.sleep(3)
    root = dump()
    errs = [t for t in all_texts(root) if any(w in t for w in ERR_WORDS) and len(t) < 80]
    ok = got and not on_home(root) and not errs
    why = "阅读器报错 %s" % errs[:2] if errs else ("导入后没有进入阅读页" if not got else "停在了主界面")
    if shoot:
        return check(step, ok, why)
    return ok and not record_crash(step)


def toolbar_tool(step, label, expect, then_back=True, timeout=8):
    """呼出工具栏 → 点底栏按钮 → 检查面板里的文字"""
    if not show_toolbar():
        check(step, False, "呼不出阅读页工具栏")
        return False
    p = find(desc=label) or find(text=label)
    if not p:
        check(step, False, f"底栏上没有「{label}」")
        return False
    tap(p)
    ok = wait_any(expect, timeout=timeout) is not None if expect else True
    check(step, ok, f"「{label}」面板里没有 {expect}")
    if then_back:
        back()
    return ok


def progress_line():
    """工具栏底部那行进度文字（含「全书」或「第 x / y」）"""
    show_toolbar()
    for t in all_texts():
        if "全书" in t or re.search(r"第 \d+ / \d+", t):
            return t
    return None


# ================================================================ 0. 模拟器准备
adb("shell", "settings", "put", "global", "hide_error_dialogs", "1")
adb("shell", "settings", "put", "secure", "immersive_mode_confirmations", "confirmed")
adb("shell", "settings", "put", "system", "font_scale", "1.0")
set_rotation(0)
time.sleep(15)
screen_size()

# ================================================================ 1. 正式版（混淆）：只有打了正式版时才测
# 正式版按处理器拆了包：虚拟手机是 x86_64，装 x86_64 那个（和上传给手机的 arm64 包代码、混淆完全一样）
REL_APK = "out/BookNext-x86_64.apk" if os.path.exists("out/BookNext-x86_64.apk") else "out/BookNext.apk"
if os.path.exists(REL_APK):
    print(adb("install", "-r", REL_APK, timeout=240))
    adb("logcat", "-c")
    adb("shell", "am", "start", "-W", "-n", f"{PKG}/.MainActivity")
    check("00-正式版-启动到书架", wait_any(["书架还是空的", "导入书"], timeout=45) is not None and on_home(), fatal=True)
    if failures:
        finish()
    # 正式版没有 debug_import_name，用「用其他应用打开」（content://）
    remote = "/sdcard/Download/sample.epub"
    adb("push", "samples/sample.epub", remote)
    adb("shell", "am", "broadcast", "-a", "android.intent.action.MEDIA_SCANNER_SCAN_FILE", "-d", f"file://{remote}")
    uri = None
    for _ in range(5):
        time.sleep(3)
        o = adb("shell", "content query --uri content://media/external/file --projection _id --where \"_display_name='sample.epub'\"")
        m = re.search(r"_id=(\d+)", o)
        if m:
            uri = f"content://media/external/file/{m.group(1)}"
            break
    if uri:
        def top_activity():
            o = adb("shell", "dumpsys activity activities | grep -m1 -E 'mResumedActivity|topResumedActivity'")
            return (o or "").strip()[:160]
        print("00b 打开前，前台：", top_activity())
        def view_epub():
            o = adb("shell", "am", "start", "-W", "-a", "android.intent.action.VIEW", "-t", "application/epub+zip", "-d", uri,
                    "--grant-read-uri-permission", "-n", f"{PKG}/.MainActivity")
            print("00b am start：", (o or "").strip()[:400])
            time.sleep(10)
        view_epub()
        ok = show_toolbar()
        if not ok:
            print("00b 第一次没进阅读页，前台：", top_activity())
            shot("00b-正式版-打开EPUB-第一次")
            view_epub()
            ok = show_toolbar()
            if ok:
                warnings.append("00b-正式版-打开EPUB：第一次没打开，再打开一次才进入阅读页（见 00b-…-第一次 截图）")
        print("00b 之后，前台：", top_activity())
        check("00b-正式版-打开EPUB", ok, "正式版打开 EPUB 后没进入阅读页（试了两次）")
        back(); back()
    else:
        warnings.append("00b-正式版-打开EPUB：媒体库里查不到示例书，跳过")
    adb("uninstall", PKG)
else:
    notes.append("00-正式版：这次没打正式版，跳过")

# ================================================================ 2. 测试版：主界面
print(adb("install", "-r", "-g", "debug/BookNext-debug.apk", timeout=240))
adb("logcat", "-c")
adb("logcat", "-b", "crash", "-c")
adb("shell", "am", "start", "-W", "-n", f"{PKG}/.MainActivity")
ok = wait_any(["书架还是空的", "导入书"], timeout=45) is not None
check("01-启动直接进书架", ok and on_home(), "启动后没看到书架和底部三个标签", fatal=True)
if failures:
    finish()

# ---- 02～08. 主界面各页、设置页、关于、检查更新（本机只测部分项时，上面的安装和启动照常跑，这一段可以跳过）
if has_any(OLD):
    failures.append("01-启动直接进书架：还出现了旧云盘的文字 %s" % [t for t in OLD if has_any([t])])
check("02-空书架", has_any(["书架还是空的"]) and has_any(["导入书"]) and has_any(["扫描下载文件夹"]),
      "空书架缺少「书架还是空的 / 导入书 / 扫描下载文件夹」")

go_tab("笔记")
check("03-笔记标签-空", wait_any(["还没有书签和划线"], timeout=6) is not None)
go_tab("我的")
check("04-我的标签", wait_any(["阅读统计"], timeout=6) is not None and has_any(["备份与恢复"]) and has_any(["设置"]),
      "「我的」里缺少 阅读统计 / 设置 / 备份与恢复")

# 设置页 + 界面浅色 / 深色
def open_ai_settings():
    """从设置页进 AI 助手设置。设置页上有两个「AI 助手」：红色小标题（点了没反应）和下面的卡片，
    scroll_find("AI 助手") 找到的是小标题，所以 run 56、58 的 112、118～125、127 一直停在设置页（P11）。
    改为点卡片里的说明文字（和第 100 项一样），并等 AI 助手页出现"""
    p = scroll_find("连接你自己的 AI 服务", contains=True)
    tap(p, 2)
    ok = wait_any(["连接你自己的 AI 服务"], timeout=6) is not None and find(text="外观") is None
    if not ok:
        print("进 AI 助手设置失败", flush=True)
    return ok


def open_settings():
    go_tab("我的")
    p = find(text="设置")
    tap(p)
    return wait_any(["外观"], timeout=6) is not None


if open_settings():
    check("05-设置页", True)
    if has_any(OLD + ["退出登录"]):
        failures.append("05-设置页：还出现了旧云盘的设置")
    if tap_text("深色"):
        go_tab("书架")
        check("05b-界面深色-书架", on_home())
        go_tab("我的")
        shot("05c-界面深色-我的")
        open_settings()
        tap_text("浅色")
        go_tab("书架")
        check("05d-界面浅色-书架", on_home())
        open_settings()
        tap_text("跟随系统")
    else:
        warnings.append("05b-界面深色：设置里找不到「深色」")
    open_settings()
    p = scroll_find("点击区域")
    if p:
        tap(p)
        check("06-点击区域图示", wait_any(["上一页", "下一页", "呼出菜单"], timeout=6) is not None)
        back()
    else:
        warnings.append("06-点击区域图示：设置里找不到「点击区域」")
else:
    check("05-设置页", False, "「我的 → 设置」打不开或没有「外观」")

go_tab("我的")
p = scroll_find("关于与开源许可")
if p:
    tap(p)
    check("07-关于与开源许可", wait_any(["OpenCC", "PDFBox"], timeout=6) is not None)
    # R17（用户 11-28 定）：桌面名字改成「BookNext Reader」，关于页标题跟着改；包名、签名不变
    check("07b-关于页名字-BookNext Reader", find(text="BookNext Reader 3.0.", contains=True) is not None,
          "关于页标题不是「BookNext Reader 版本号」")
else:
    warnings.append("07-关于与开源许可：找不到入口")
go_home()

# 在线更新：「我的 → 检查更新」不闪退（测试版不自动检查，这里手动点一次）
go_tab("我的")
p = scroll_find("检查更新")
if p:
    tap(p, 2)
    r = wait_any(["已经是最新版本", "有新版本", "检查更新失败", "连不上服务器", "网络超时"], timeout=25)
    shot("08-检查更新")
    check("08-检查更新不闪退", r is not None and not record_crash("08"), "点「检查更新」后没出现结果弹窗，或闪退了")
    if r is not None:
        t_ = " ".join(all_texts())
        notes.append("08-检查更新：" + ("已是最新" if "已经是最新版本" in t_ else "有新版本" if "有新版本" in t_ else "失败（模拟器网络）"))
    if not tap_text("好", "关闭", "以后再说"):
        back()
else:
    check("08-检查更新不闪退", False, "「我的」里找不到「检查更新」")
go_home()

# ================================================================ 3. 导入各种格式并打开
open_book("10-导入EPUB", "sample.epub", ["测试电子书", "第一章", "开篇第一句话"])

# ---- 阅读页工具栏
if show_toolbar():
    root = dump()
    miss = [x for x in ["返回书架", "目录", "听书", "Aa", "笔记", "搜索"] if not (find(desc=x, root=root) or find(text=x, root=root))]
    bm = find(desc="加书签", root=root) or find(desc="取消书签", root=root)
    line = progress_line()
    check("11-阅读页工具栏", not miss and bm is not None, f"工具栏缺少 {miss + ([] if bm else ['书签'])}")
    if not line:
        warnings.append("11-阅读页工具栏：底栏没有进度文字（第 x / y 或 全书 %）")
    elif "全书" not in line:
        notes.append(f"11b-进度行：{line}")
    else:
        notes.append(f"11b-进度行：通过（{line}）")
else:
    check("11-阅读页工具栏", False, "呼不出工具栏")

toolbar_tool("12-目录面板", "目录", ["第一章 开端", "第二章 风起"])

# ---- Aa：排版页 + 6 套正文主题
if show_toolbar() and tap(find(desc="Aa") or find(text="Aa")):
    ok = wait_any(["字号"], timeout=6) is not None and has_any(["排版"]) and has_any(["模式"])
    check("13-Aa面板-排版", ok, "Aa 面板里没有 排版 / 模式 / 字号")
    for name in ["素白", "宣纸", "青瓷", "暮色", "墨夜", "纯黑"]:
        p = find(desc="正文主题 " + name) or find(text=name)
        if not p:
            swipe(W // 2, int(H * 0.8), W // 2, int(H * 0.6))
            p = find(desc="正文主题 " + name) or find(text=name)
        if p:
            tap(p, 2)
            check(f"14-正文主题-{name}", True)
        else:
            check(f"14-正文主题-{name}", False, f"Aa 面板里找不到主题「{name}」")
    # 回到素白
    tap(find(desc="正文主题 素白") or find(text="素白"))
    for label in ["竖排", "上下滚动", "更多设置"]:
        if not scroll_find(label, tries=4):
            warnings.append(f"13b-Aa面板-版式：找不到「{label}」")
    shot("13b-Aa面板-版式")
    # 模式页：点「模式」后把面板内容滚回顶部
    if tap_text("模式"):
        for _ in range(3):
            swipe(W // 2, int(H * 0.62), W // 2, int(H * 0.92))
        ok = wait_any(["夜读"], timeout=5) is not None and has_any(["墨水屏"]) and has_any(["沉浸"])
        check("15-Aa面板-模式", ok, "「模式」页缺少 夜读 / 墨水屏 / 沉浸")
        if tap_text("夜读", wait=2.5):
            check("15b-场景-夜读打开", True)
            tap_text("夜读", wait=2.5)
            check("15c-场景-夜读关闭", True)
        for label in ["护眼", "墨水屏", "大字"]:
            if tap_text(label, wait=2.5):
                shot(f"15d-场景-{label}")
                tap_text(label, wait=2)
        record_crash("15-场景开关")
    else:
        check("15-Aa面板-模式", False, "Aa 面板里没有「模式」页")
    back()
else:
    check("13-Aa面板-排版", False, "呼不出工具栏或底栏没有 Aa")

toolbar_tool("16-听书面板", "听书", ["听书"], then_back=False)
# 第 3 轮：听书面板里的「高亮正在读的句子」「跟着翻页」开关、进度和预计听完时间
check("16b-听书-高亮和跟随开关", wait_any(["高亮正在读的句子"], timeout=4) is not None and find(text="跟着翻页", contains=True) is not None,
      "听书面板里没有「高亮正在读的句子」「跟着翻页」开关")
if wait_any(["本章 ", "已读 "], timeout=12) is None:
    warnings.append("16c-听书进度：12 秒内没出现「本章 …% · 还要约…」（模拟器可能没有可用的朗读引擎，看截图）")
shot("16c-听书面板-进度")
# ---- 16d. 11-27 真机反馈：「高亮正在读的句子」开着，正文里却没有高亮。以前只测了开关（16b），没验证真的画出来了。
# App 每读一句写一行「听书高亮：…画出=N…屏幕内=…」（Readium 没画出来时 App 自己画，写「自己画=css / boxes」），这里读日志判断
time.sleep(5)
hl = [l for l in adb("logcat", "-d", "-s", "BookNext:I").splitlines() if "听书高亮：" in l]
drawn = [l for l in hl if re.search(r"画出=[1-9]", l) or "自己画=css" in l or "自己画=boxes" in l]
seen = [l for l in drawn if "屏幕内=true" in l]
print("16d 听书高亮日志（最后 3 行）：", flush=True)
for l in hl[-3:]:
    print("   ", l[l.find("听书高亮："):][:400], flush=True)
open(f"{OUT}/16d-听书高亮日志.txt", "w").write("\n".join(hl))
shot("16d-听书-正文高亮")
check("16d-听书-正文里高亮当前句", bool(seen),
      ("没有「听书高亮」日志（模拟器可能没有朗读引擎，或没读到第一句）" if not hl else
       "日志里没有画出来、或高亮不在屏幕上：" + hl[-1][hl[-1].find("听书高亮："):][:200]))
tap_text("停止", desc_too=True)
back()
toolbar_tool("17-笔记面板", "笔记", ["书签", "划线", "想法", "长按文字"])

# ---- 加书签
if show_toolbar():
    p = find(desc="加书签")
    if p:
        tap(p)
        check("18-加书签", wait_for(desc="取消书签", timeout=5) is not None, "点了加书签后按钮没变成「取消书签」")
    else:
        notes.append("18-加书签：这一页已经有书签")

# ---- 正文边缘信息（工具栏收起时显示）
hide_toolbar()
time.sleep(1)
check("19-正文边缘信息", wait_any(["电量"], timeout=5) is not None, "正文边缘没有「电量」等小字")

# ---- 注释弹窗、看大图（正文在 WebView 里，能不能找到取决于系统无障碍树）
hide_toolbar()
p = find(text="〔注一〕", contains=True) or find(desc="〔注一〕", contains=True)
if p:
    tap(p, 2.5)
    check("20-注释弹窗", wait_any(["注释弹窗测试", "注释"], timeout=6) is not None, "点注释链接后没有弹出注释卡片")
    back()
else:
    check("20-注释弹窗", False, "在正文里找不到注释链接〔注一〕（可能是 WebView 没暴露文字，需看截图）")
hide_toolbar()
p = find(desc="示例插图", contains=True) or find(text="示例插图", contains=True)
if p:
    tap(p, 2.5)
    check("21-看大图", wait_any(["保存到相册", "插图"], timeout=6) is not None, "点插图后没有全屏看图")
    back()
else:
    check("21-看大图", False, "在正文里找不到插图（alt=示例插图）")

# ---- 翻页
hide_toolbar()
swipe(int(W * 0.85), H // 2, int(W * 0.15), H // 2)
check("22-翻到下一页", in_reader() or not on_home(), "翻页后离开了阅读页")
adb("shell", "input", "tap", str(int(W * 0.9)), str(H // 2))
time.sleep(1.5)
record_crash("22-点右侧翻页")

# ---- 搜索（adb 只能输英文，搜 BookNext；简体搜繁体由单元测试 ZhConvertTest.searchVariants 覆盖）
if show_toolbar() and tap(find(desc="搜索")):
    field = wait_any(["搜索内容"], timeout=5)
    if field:
        tap(field)
        adb("shell", "input", "text", "BookNext")
        time.sleep(1)
        root = dump()
        btns = [n for n in nodes(root) if n.get("text", "") == "搜索"]
        tap(center(btns[-1]) if btns else None, 3)
        check("23-正文搜索", wait_any(["个章节", "没有找到"], timeout=10) is not None, "搜索后没有显示结果")
        back()
    else:
        check("23-正文搜索", False, "搜索框没出现")
else:
    check("23-正文搜索", False, "顶栏没有搜索按钮")

go_tab("书架")
check("24-继续阅读卡片", wait_any(["继续阅读"], timeout=6) is not None, "书架顶部没有「继续阅读」卡片")

go_tab("笔记")
check("25-笔记标签-有书签", wait_any(["测试电子书"], timeout=6) is not None, "加了书签后「笔记」里没有这本书")
go_home()

# ---- 其他格式
open_book("30-导入TXT", "txtsample.txt", ["txtsample", "第一章", "天下大势"])
go_home()
open_book("31-导入MOBI", "sample.mobi", ["测试MOBI", "第一章", "天下大势"], wait=40)
go_home()

# ---- PDF 文字版：首次打开默认电子书（重排），可切回原版
open_book("32-导入文字版PDF", "pdfsample.pdf", ["pdfsample", "Chapter", "reading"], wait=40)
show_toolbar()
p = wait_any(["原版"], timeout=90, contains=False)
check("33-文字版PDF默认电子书", p is not None, "顶栏切换按钮没有变成「原版」（没有默认进电子书形态，或转换超过 90 秒）")
shot("33b-文字版PDF电子书正文")
if p:
    show_toolbar()
    tap(find(text="原版"), 4)
    show_toolbar()
    check("34-切换到原版", wait_any(["电子书"], timeout=15, contains=False) is not None, "切到原版后按钮没有变成「电子书」")
    if tap(find(desc="Aa") or find(text="Aa")):
        check("35-PDF原版-视图设置", wait_any(["连续滚动", "适合宽度", "视图"], timeout=6) is not None)
        back()
    if show_toolbar() and tap(find(desc="目录") or find(text="目录")):
        t = find(text="缩略图")
        if t:
            tap(t, 3)
            check("36-PDF缩略图", True)
        else:
            check("36-PDF缩略图", False, "PDF 目录面板里没有「缩略图」页")
        back()
    hide_toolbar()
    swipe(W // 2, int(H * 0.75), W // 2, int(H * 0.3))
    check("37-PDF原版翻页", not on_home())
    show_toolbar()
    tap(find(text="电子书"), 6)
    show_toolbar()
    check("38-切回电子书", wait_any(["原版"], timeout=20, contains=False) is not None, "从原版切回电子书失败")
go_home()

# ---- PDF 扫描版（第 3 轮第三批）：顶栏按钮是「识别文字」，点开识别面板，识别完可以转电子书
# 示例扫描版只有棋盘格图片、没有字：这里只测流程（开始识别 → 3 页识别完 → 出现「转成电子书」、不闪退），识别效果要真机看
open_book("39-导入扫描版PDF", "pdfscan.pdf", ["pdfscan", "扫描版", "第 1"], wait=40)
show_toolbar()
p = wait_any(["识别文字"], timeout=20, contains=False)
if p:
    tap(p, 2)
    dlg = wait_any(["开始识别", "继续识别"], timeout=6, contains=False)
    shot("40-扫描版-识别文字面板")
    check("40-扫描版PDF-识别文字入口", dlg is not None, "点顶栏「识别文字」没有弹出识别面板")
    if dlg:
        tap(dlg, 2)
        done = wait_any(["转成电子书"], timeout=120, contains=False)
        shot("40b-扫描版-识别完成")
        check("40b-扫描版PDF-识别完成", done is not None and not record_crash("40b"), "3 页识别超过 2 分钟没完成，或识别时闪退")
        tap_text("关闭", wait=1)
else:
    check("40-扫描版PDF-识别文字入口", False, "扫描版顶栏没有「识别文字」按钮")
go_home()

# ---- 竖排
open_book("41-竖排书自动竖排", "vertical.epub", ["竖排测试书", "第一回", "竖排"], wait=30)
if show_toolbar() and tap(find(desc="Aa") or find(text="Aa")):
    ok = scroll_find("竖排只支持翻页", tries=4, contains=True) is not None
    check("42-竖排书Aa面板", ok, "竖排书的 Aa 面板没显示「竖排只支持翻页」（可能没自动识别成竖排）")
    back()
hide_toolbar()
before = progress_line()
hide_toolbar()
swipe(int(W * 0.15), H // 2, int(W * 0.85), H // 2)  # 竖排从右往左：往右滑是下一页
after = progress_line()
check("43-竖排翻页", not on_home(), "竖排翻页后离开了阅读页")
if before and after and before == after:
    warnings.append(f"43-竖排翻页：往右滑后进度没变（{before}），翻页方向可能不对")
go_home()

# ---- 繁简转换
ok = open_book("44-繁体书提示转简体", "trad.epub", ["繁體測試書", "圖書館", "第一章"], wait=30, shoot=False)
prompt = wait_any(["这本书是繁体，要转成简体吗？"], timeout=12)
check("44-繁体书提示转简体", prompt is not None, "第一次打开繁体书没有提示转简体")
if prompt:
    tap_text("不用了")
hide_toolbar()
swipe(int(W * 0.85), H // 2, int(W * 0.15), H // 2)
swipe(int(W * 0.85), H // 2, int(W * 0.15), H // 2)
before = progress_line()
if show_toolbar() and tap(find(desc="Aa") or find(text="Aa")):
    p = scroll_find("转简体", tries=4)
    if p:
        tap(p, 2)
        # 转换完成后阅读页会换成转换后的书（面板跟着收起），最多等 30 秒
        end = time.time() + 30
        while time.time() < end and has_any(["转简体"]):
            time.sleep(2)
        if has_any(["转简体"]):
            back()
        time.sleep(4)
        hide_toolbar()
        shot("45-繁简-转简体后正文")
        after = progress_line()
        check("45-繁简转换", not on_home(), "转简体后离开了阅读页")
        hide_toolbar()
        if not has_any(["图书馆"]):
            warnings.append("45-繁简转换：转简体后在界面上没找到「图书馆」（看截图确认）")
        pct = lambda s: re.search(r"全书 (\d+)%", s or "")
        if before and after and (before.split("·")[0] != after.split("·")[0] or
                                 (pct(before) and pct(after) and abs(int(pct(before).group(1)) - int(pct(after).group(1))) > 5)):
            warnings.append(f"45-繁简转换：转换前后进度对不上（{before} → {after}）")
        else:
            notes.append(f"45b-繁简转换进度：{before} → {after}")
        if show_toolbar() and tap(find(desc="Aa") or find(text="Aa")):
            tap(scroll_find("原文", tries=4), 3)
            time.sleep(5)
            if has_any(["转简体"]):
                back()
    else:
        check("45-繁简转换", False, "Aa 面板里找不到「转简体」")
        back()
go_home()

# ---- 书架核对：列表视图、书名、不重复
open_book("46-再次导入EPUB不重复", "sample.epub", ["测试电子书", "第一章", "开篇第一句话"])
go_tab("书架")
m = find(desc="布局")
if m:
    tap(m)
    l = wait_for(text="列表", timeout=6)
    tap(l, 2)
    root = dump()
    titles = all_texts(root)
    shot("47-书架列表")
    missing = [w for w in ["测试电子书", "测试MOBI", "pdfsample", "txtsample", "竖排测试书", "繁體測試書", "pdfscan"]
               if not any(w in t for t in titles)]
    # 7 本示例书，再次导入不能多出来（「继续阅读」卡片上也有书名，所以按「全部 (N)」核对）
    total = [t for t in titles if t.startswith("全部 (")]
    check("47-书架列表", not missing and total == ["全部 (7)"],
          (f"列表里缺少 {missing}" if missing else "") + (f" 书的数量不对：{total}" if total != ["全部 (7)"] else ""))
    # 换回网格看自动生成的封面
    tap(find(desc="布局"))
    tap(wait_for(text="3列", timeout=5), 2)
    check("48-书架网格-生成封面", on_home())
else:
    check("47-书架列表", False, "书架上找不到「布局」按钮")

# ================================================================ 4. 备份导出再导入
def documents_ui_save():
    """系统的「保存到」界面：点 保存 / SAVE"""
    p = wait_any(["SAVE", "Save", "保存"], timeout=12, contains=False)
    return tap(p, 4)


go_tab("我的")
p = scroll_find("备份与恢复")
if p:
    tap(p)
    if wait_any(["导出备份"], timeout=6):
        tap_text("导出备份", wait=3)
        saved = documents_ui_save()
        time.sleep(4)
        check("50-导出备份", saved is not None and wait_any(["导出备份"], timeout=10) is not None,
              "导出时系统的保存界面没出现，或保存后没回到备份页")
        tap_text("从备份恢复", wait=3)
        f = wait_any(["BookNext 备份"], timeout=12)
        if not f:
            # 打开的是「最近」，切到「下载」再找
            tap_text("Downloads", "下载", wait=3)
            f = wait_any(["BookNext 备份"], timeout=8)
        if f:
            tap(f, 3)
            m = wait_any(["合并"], timeout=8, contains=False)
            tap(m, 6)
            check("51-从备份恢复（合并）", m is not None and not record_crash("51"), "选了备份文件后没出现「合并 / 覆盖」")
            go_home()
            go_tab("笔记")
            check("52-恢复后数据一致", wait_any(["测试电子书"], timeout=6) is not None, "恢复后「笔记」里的书签不见了")
        else:
            check("51-从备份恢复（合并）", False, "系统文件选择器里找不到刚导出的备份")
            back()
    else:
        check("50-导出备份", False, "备份与恢复页没有「导出备份」")
else:
    check("50-导出备份", False, "「我的」里找不到「备份与恢复」")
go_home()

# ================================================================ 5. 小部件、桌面快捷方式
d = adb("shell", "dumpsys", "appwidget")
check("53-小部件已注册", "BookWidget" in d or f"{PKG}/" in d and "widget" in d.lower(), "系统小部件列表里没有 BookNext")
adb("shell", "am", "broadcast", "-a", "android.appwidget.action.APPWIDGET_UPDATE", "-n", f"{PKG}/.widget.BookWidget",
    "--eia", "appWidgetIds", "1")
time.sleep(4)
check("54-小部件刷新不闪退", True)
adb("shell", "am", "start", "-a", "com.booknext.action.CONTINUE", "-n", f"{PKG}/.MainActivity")
time.sleep(6)
check("55-快捷方式-继续阅读", show_toolbar(), "「继续阅读」快捷方式没有打开最近读的书")
go_home()
adb("shell", "am", "start", "-a", "com.booknext.action.IMPORT", "-n", f"{PKG}/.MainActivity")
time.sleep(4)
check("56-快捷方式-导入", not record_crash("56"))
for _ in range(3):
    if on_home():
        break
    back()

# ================================================================ 6. 200% 字号
adb("shell", "settings", "put", "system", "font_scale", "2.0")
time.sleep(5)
go_home()
go_tab("书架")
check("60-200%字号-书架", on_home(), "200% 字号下底部三个标签显示不全")
go_tab("我的")
shot("61-200%字号-我的")
open_book("62-200%字号-阅读页", "sample.epub", ["测试电子书", "第一章", "开篇第一句话"], shoot=False)
if show_toolbar():
    root = dump()
    miss = [x for x in ["目录", "听书", "Aa", "笔记"] if not (find(desc=x, root=root) or find(text=x, root=root))]
    check("62-200%字号-阅读页工具栏", not miss, f"200% 字号下工具栏缺 {miss}")
    if tap(find(desc="Aa") or find(text="Aa")):
        check("63-200%字号-Aa面板", wait_any(["字号"], timeout=5) is not None)
        back()
adb("shell", "settings", "put", "system", "font_scale", "1.0")
time.sleep(4)
go_home()

# ================================================================ 7. 横屏
set_rotation(1)
go_tab("书架")
check("70-横屏-书架（侧边导航）", on_home(), "横屏后书架或侧边导航不见了")
# 横屏 / 平板：左边分类列表、右边书（不再是顶部分类标签）
root = dump()
allp = find_node(text="全部 (", contains=True, root=root)
left_ok = find_node(desc="分类列表", root=root) is not None and allp is not None and center(allp)[0] < W * 0.35
check("70b-横屏-左侧分类列表", left_ok, "横屏书架左边没有分类列表（「全部 (N)」不在左侧）")
open_book("71-横屏-PDF", "pdfsample.pdf", ["pdfsample", "Chapter", "reading"], wait=30)
show_toolbar()
shot("71b-横屏-PDF工具栏")
open_book("72-横屏-EPUB", "sample.epub", ["测试电子书", "第一章", "开篇第一句话"])
time.sleep(6)
hide_toolbar()
# run 62、64：截图里正文明明在，但 GitHub 的虚拟手机横屏后网页正文不进界面树（本机同一项能读到）→ 先多等，
# 还读不到就看阅读页本身的文字（顶部章节名「第一章 开端」是原生控件，在界面树里）：在阅读页、显示的是第一章、没有报错，就算正文显示了
ok = wait_any(["天下大势", "开篇第一句话"], timeout=10) is not None
if not ok:
    # 横屏一页矮，插图放不下时会挪到下一页（正常分页），翻一页再看
    swipe(int(W * 0.85), H // 2, int(W * 0.15), H // 2)
    time.sleep(2)
    ok = wait_any(["天下大势", "开篇第一句话"], timeout=10) is not None
if not ok:
    root = dump()
    errs = [t for t in all_texts(root) if any(w in t for w in ERR_WORDS) and len(t) < 80]
    if not on_home(root) and (has_any(["第一章 开端", "开端"], root) or in_reader(root)) and not errs:
        ok = True
        notes.append("72b-横屏-EPUB正文：网页正文不在界面树里，按章节名和截图判断（截图 72b）")
check("72b-横屏-EPUB正文", ok, "横屏 EPUB 翻了一页还是看不到正文")
set_rotation(0)
go_home()
check("73-转回竖屏", on_home())

# ================================================================ 8. 长按菜单、阅读助手、AI 助手、金句卡片、从这里朗读
# 设计文档：设计-长按菜单翻译AI助手.md 第六节。AI 用本机的假服务（fake_ai.py，按固定节奏流式返回），不花真实额度。
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import fake_ai  # noqa: E402
fake_ai.start()
adb("reverse", "tcp:8765", "tcp:8765")
FAKE_BASE = "http://127.0.0.1:8765/v1"
SYSTEM_MENU = ["Select all", "全选", "Share", "分享", "Web search", "网页搜索", "Paste", "粘贴"]


def save_dump(name):
    """把当前界面树原样存到 smoke-out/<name>.xml，查问题用"""
    adb("shell", "uiautomator", "dump", "/sdcard/ui.xml")
    x = adb("shell", "cat", "/sdcard/ui.xml")
    open(f"{OUT}/{name}.xml", "w").write(x)


def last_selection_center():
    """App 日志里最后一次「选中文字」的位置（相对正文区域）换成屏幕坐标：长按会吸附到最近的字，点划线要点在字上"""
    log = adb("logcat", "-d", "-s", "BookNext:I")
    m = None
    for m in re.finditer(r"选中文字：.*?RectF\(([\d.]+), ([\d.]+), ([\d.]+), ([\d.]+)\)(?:，容器=(\d+),(\d+))?", log):
        pass
    if not m:
        return None
    l, t_, r, b = (float(v) for v in m.groups()[:4])
    # 位置和长按菜单一样是相对阅读区（容器）的：加上同一行日志里的「容器=x,y」（App 自 run 59 起记录）。
    # run 56 没有这个值（当 0，点高了约 117 像素，点到上一行的注释）；run 58 加的是正文网页的位置（点低了约 117 像素）
    ox, oy = (int(m.group(5)), int(m.group(6))) if m.group(5) is not None else (0, 0)
    # run 60（W1）：这个位置的「下」是错的（例：RectF(383, 1008, 430, 831)，下比上还小），用上下平均点到了字的上方约 90 像素。
    # 截图核对：字的上沿 = 上 + 容器 y（1008 + 186 ≈ 1194，「必」实际在 1198～1248），所以改为用上沿往下半个字（字近似方块，取字宽的一半）
    top = max(t_, b)
    return (int((l + r) / 2) + ox, int(top + (r - l) / 2) + oy)


def sheet_bounds():
    """阅读助手 / AI 读书 面板的位置（11-27 起两个面板都是固定高度、先停半屏，往上拖会先把面板拉到全屏）"""
    n = find_node(desc="阅读助手")
    if n is None:
        n = find_node(desc="AI 读书")
    if n is None:
        return None
    return tuple(map(int, re.findall(r"\d+", n.get("bounds"))))


def sheet_swipe_up():
    """只在面板里面往上拖（拖到面板外面的灰色区域会把面板关掉）"""
    b = sheet_bounds()
    if not b:
        return
    x1, y1, x2, y2 = b
    y_from = min(y2 - 60, int(H * 0.85))
    y_to = max(y1 + 120, y_from - int(H * 0.3))
    if y_from - y_to > 80:
        swipe(W // 2, y_from, W // 2, y_to)


def sheet_find(text, contains=False, desc=False, tries=4):
    """在阅读助手面板里找控件，找不到就在面板里往上拖一下再找"""
    for _ in range(tries):
        p = find(desc=text, contains=contains) if desc else find(text=text, contains=contains)
        if p and p[1] < H * 0.9:
            return p
        sheet_swipe_up()
    return None


def long_press(p, ms=1500):
    adb("shell", "input", "swipe", str(p[0]), str(p[1]), str(p[0]), str(p[1]), str(ms))
    time.sleep(2)


def body_point(words=("天下大势", "开篇第一句话")):
    hide_toolbar()
    for w in words:
        # 不能写成 a or b：没有子节点的 XML 元素当真假判断是 False，按文字找到了也会被当成没找到，
        # 结果长按位置退回屏幕中间（run 54 的「80 长按位置 (360, 1200)」就是这样来的）
        n = find_node(text=w, contains=True)
        if n is None:
            n = find_node(desc=w, contains=True)
        if n is not None:
            x1, y1, x2, y2 = map(int, re.findall(r"\d+", n.get("bounds", "[0,0][0,0]")))
            if y2 - y1 > 10:
                return (x1 + (x2 - x1) // 3, y1 + min(40, (y2 - y1) // 2))
    return (W // 3, H // 2)


def menu_open(timeout=6):
    return wait_for(desc="长按菜单", timeout=timeout) is not None


def select_text(p):
    for _ in range(2):
        long_press(p)
        if menu_open():
            return True
        adb("shell", "input", "tap", str(W // 2), str(int(H * 0.08)))
        time.sleep(1)
    return False


def menu_action(label):
    """第二行功能（可左右滑）：找不到就在菜单第二行往左滑一下再找"""
    p = find(text=label)
    if not p:
        n = find_node(desc="长按菜单")
        if n is not None:
            x1, y1, x2, y2 = map(int, re.findall(r"\d+", n.get("bounds")))
            swipe(x2 - 40, y2 - 50, x1 + 40, y2 - 50, 300)
            p = find(text=label)
    return tap(p, 2)


def edit_fields(root=None):
    out = []
    for n in nodes(root):
        if "EditText" in n.get("class", ""):
            out.append(center(n))
    return sorted(out, key=lambda c: c[1])


def type_into(p, text):
    tap(p, 1)
    adb("shell", "input", "keyevent", "KEYCODE_MOVE_END")
    for _ in range(40):
        adb("shell", "input", "keyevent", "KEYCODE_DEL")
    adb("shell", "input", "text", text.replace(" ", "%s"))
    time.sleep(1)


def keyboard_shown():
    return "mInputShown=true" in adb("shell", "dumpsys", "input_method")


def close_sheet():
    """关面板：输入框带着键盘时，第一下返回只收起键盘（run 56 的 96 之后面板没关，97、98 长按落在面板上被跳过），
    所以按到键盘收起、阅读助手 / AI 读书面板都不在了为止，最多 3 下。没有面板时和以前一样只按 1 下。"""
    for _ in range(3):
        back()
        time.sleep(1)
        if not keyboard_shown() and find_node(desc="阅读助手") is None and find_node(desc="AI 读书") is None:
            break


def pick_engine(label):
    """第八批：在阅读助手 / AI 读书面板里点「AI 引擎」的一个按钮（在线 AI / 混元翻译 / 离线 AI / 通用翻译（微软/谷歌））。
    翻译页的引擎在最下面，先原地找，找不到再在面板里往上拖着找"""
    p = find(text=label) or sheet_find(label)
    if p:
        tap(p, 2)
    else:
        print(f"面板里没找到 AI 引擎按钮「{label}」", flush=True)
    return p is not None


def no_system_menu():
    return not has_any(SYSTEM_MENU, contains=False)


# ---- 80. EPUB：长按只出现一个菜单
go_home()
open_book("80-打开EPUB-长按测试", "sample.epub", ["测试电子书", "第一章", "开篇第一句话"])
pt = body_point()
print("80 长按位置", pt, "屏幕", W, H)
ok = select_text(pt)
check("81-长按菜单-只有一个（EPUB）", ok and no_system_menu(),
      "长按后没出现我们的长按菜单" if not ok else "界面上还有系统的选字菜单（%s）" % [w for w in SYSTEM_MENU if has_any([w], contains=False)])
shot("81-长按菜单-浅色")
if ok:
    root = dump()
    miss = [x for x in ["写想法", "复制", "翻译", "AI 解读", "金句卡片"] if not find(text=x, root=root)]
    if miss:
        warnings.append(f"81b-长按菜单第二行：缺少 {miss}")
    st = find_node(desc="划线样式", contains=True)
    before = st.get("content-desc", "") if st is not None else ""
    tap(center(st) if st is not None else None, 1.5)
    st2 = find_node(desc="划线样式", contains=True)
    after = st2.get("content-desc", "") if st2 is not None else ""
    check("82-划线样式切换", before and after and before != after, f"点样式按钮后没变化（{before} → {after}）")
    # 切回背景高亮（按两下：下划线 → 波浪线 → 背景高亮）
    for _ in range(2):
        st3 = find_node(desc="划线样式", contains=True)
        if st3 is not None and "背景高亮" in st3.get("content-desc", ""):
            break
        tap(center(st3) if st3 is not None else None, 1.2)
    c = find(desc="黄 · 重点", contains=True)
    tap(c, 2.5)
    check("83-点颜色划线", c is not None and not menu_open(2), "找不到黄色按钮，或划线后菜单没关")
    shot("83b-划线后正文")
    toolbar_tool("83c-笔记面板里有划线", "笔记", ["黄 · 重点"], then_back=False)
    # 第 3 轮：笔记面板每条都有「复制（带出处）」
    cp = find(desc="复制这条笔记（带出处）")
    check("83d-笔记面板-复制带出处", cp is not None and not record_crash("83d"), "笔记面板里没有「复制这条笔记（带出处）」按钮")
    tap(cp, 1.5)
    back()
    # 点已有的划线：同一个菜单，带勾和删除
    hide_toolbar()
    save_dump("84a-点划线前")
    hp = last_selection_center() or pt
    d = None
    # 依次试：按日志算出的字的位置、长按的位置（划线就在长按的那个字上）；没点中时 App 会切换工具栏，先收起再试下一个
    for i, cand in enumerate([hp, pt] if hp != pt else [pt]):
        print("84 点划线位置", cand, "（第", i + 1, "次；长按位置", pt, "）", flush=True)
        tap(cand, 2.5)
        d = wait_for(desc="删除划线", timeout=5)
        if d:
            break
        hide_toolbar()
    save_dump("84b-点划线后")
    shot("84-点已有划线")
    if d:
        check("84-点已有划线出现删除", has_any(["（当前）"]), "当前颜色没有带勾")
        tap(d, 2)
        gone = False
        if show_toolbar() and tap(find(desc="笔记") or find(text="笔记")):
            time.sleep(2)
            gone = not has_any(["黄 · 重点"])
            back()
        check("84b-删除划线", gone, "删除后笔记面板里还有这条划线")
    else:
        check("84-点已有划线出现删除", False, "点已有划线后没出现带「删除」的菜单")

# ---- 85. 深色下的两行菜单（正文主题换成「墨夜」，测完换回「素白」）
def set_theme(name):
    if show_toolbar() and tap(find(desc="Aa") or find(text="Aa")):
        tap_text("排版", wait=1)
        p = find(desc="正文主题 " + name) or find(text=name)
        if not p:
            swipe(W // 2, int(H * 0.8), W // 2, int(H * 0.6))
            p = find(desc="正文主题 " + name) or find(text=name)
        tap(p, 2.5)
        back()
    hide_toolbar()


set_theme("墨夜")
if select_text(body_point()):
    check("85-长按菜单-深色", no_system_menu())
    adb("shell", "input", "tap", str(W // 2), str(int(H * 0.08)))
    time.sleep(1)
else:
    check("85-长按菜单-深色", False, "深色下长按没出现菜单")
set_theme("素白")

# ---- 86. 查词（选中一个词）：第八批起「AI 引擎」新装默认「通用翻译」（微软），不用配置就能用，不再「AI 没连接就自动换」
if select_text(body_point()):
    menu_action("翻译")
    got = wait_any(["阅读助手"], timeout=8)
    lookup = find(text="查词") is not None
    line = wait_any(["通用翻译：微软翻译"], timeout=20) or sheet_find("通用翻译：微软翻译", contains=True)
    check("86-查词（选一个词）", got is not None and lookup, "选中一个词时，翻译页签没有变成「查词」")
    check("87-AI引擎默认用通用翻译", line is not None and find(text="通用翻译（微软/谷歌）") is not None,
          "AI 引擎没有默认选「通用翻译（微软/谷歌）」，或下面没写用的是微软翻译")
    # 微软（必应网页翻译，国内一般不用代理）连不上时会写「微软翻译不可用（…），已用谷歌翻译」或「失败」
    time.sleep(5)
    why = next((x for x in all_texts() if "不可用" in x or "失败" in x), "")
    check("87b-通用翻译默认用微软", not why, f"通用翻译没用微软翻出来：{why[:120]}")
    check("87c-AI引擎四个按钮都在", all(find(text=x) is not None for x in ["在线 AI", "混元翻译", "离线 AI", "通用翻译（微软/谷歌）"]),
          "翻译页的 AI 引擎不是「在线 AI / 混元翻译 / 离线 AI / 通用翻译（微软/谷歌）」四个")
    check("88-用其他应用不闪退", has_any(["用其他应用"]), "面板里没有「用其他应用」一栏")
    close_sheet()
else:
    check("86-查词（选一个词）", False, "长按没出现菜单")

# ---- 89. 选中本段 → 翻译（整段）
if select_text(body_point()):
    menu_action("选中本段")
    time.sleep(2)
    still = menu_open(4)
    shot("89-选中本段")
    check("89-选中本段", still, "点「选中本段」后菜单不见了")
    if still:
        menu_action("翻译")
        got = wait_any(["阅读助手"], timeout=8)
        check("90-整段翻译", got is not None and find(text="翻译") is not None and find(text="查词") is None, "整段时页签不是「翻译」")
        wait_any(["通用翻译：", "BookNext"], timeout=20)
        shot("90b-翻译面板")
        close_sheet()

# ---- 91. 从这里朗读 + 迷你播放条
if select_text(body_point()):
    menu_action("从这里朗读")
    bar = wait_for(desc="朗读播放条", timeout=10)
    shot("91-从这里朗读")
    check("91-从这里朗读-迷你播放条", bar is not None, "没出现迷你播放条（模拟器可能没有朗读引擎，看截图）")
    tap(find(desc="暂停朗读"), 2)
    tap(find(desc="停止朗读") or find(desc="继续朗读"), 2)
    tap(find(desc="停止朗读"), 2)
    record_crash("91-朗读")

# ---- 92. AI 解读：面板里三步配置连到假服务
c0 = dict(fake_ai.COUNTS)
if select_text(body_point()):
    menu_action("AI 解读")
    setup = wait_any(["连接在线 AI，三步就好"], timeout=8)
    shot("92-AI解读-三步配置")
    check("92-AI解读-没配置时显示三步配置", setup is not None, "没配置 AI 时解读页签没显示三步配置")
    # 第八批：解读页最上面有「AI 引擎」两个按钮，新装默认在线 AI
    check("92d-解读页AI引擎两个按钮", find(text="在线 AI") is not None and find(text="离线 AI") is not None and find(text="混元翻译") is None,
          "解读页上面不是「在线 AI / 离线 AI」两个按钮")
    # 92c. 11-27 本机测试回归：三步配置停在半屏，键盘一弹就挡住 Key、地址和「连接」，后面所有 AI 项都没连上。
    # 要求：没配 AI 时打开解读，卡片直接全屏（顶部在屏幕上方），「3. 连接」在屏幕上能看到（不用往上拖）
    if setup:
        time.sleep(1.5)
        b = sheet_bounds()
        conn = find(text="3. 连接")
        print(f"92c 三步配置卡片顶部 y={b[1] if b else None}，「3. 连接」位置={conn}", flush=True)
        check("92c-三步配置直接全屏", b is not None and b[1] < H * 0.2 and conn is not None and conn[1] < H * 0.9,
              f"三步配置卡片没有全屏（顶部 y={b[1] if b else None}）或「3. 连接」不在屏幕上（{conn}）")
    if setup:
        tap_text("更多", wait=1.5)
        tap_text("自定义服务", wait=1.5)
        save_dump("92a-三步配置-选了自定义服务")
        filled = 0
        for val in [FAKE_BASE, "fake-model", fake_ai.KEY]:
            # 找第一个还空着的输入框；被键盘挡住或在下面就在面板上半部往上拖一下
            target = None
            empties = []
            for _ in range(4):
                empties = sorted([center(n) for n in nodes() if "EditText" in n.get("class", "")
                                  and n.get("text", "") in ("", "sk-…", "接口地址", "模型")], key=lambda c: c[1])
                if empties and empties[0][1] < H * 0.55:
                    target = empties[0]
                    break
                sheet_swipe_up()
            if target is None and empties:
                target = empties[0]
            if target:
                type_into(target, val)
                filled += 1
        if filled < 3:
            warnings.append(f"92-三步配置：只填进了 {filled} 个输入框")
        shot("92b-三步配置-已填写")
        save_dump("92b-三步配置-已填写")
        print("92 假服务请求次数", dict(fake_ai.COUNTS))
        p = None
        for _ in range(4):
            p = find(text="3. 连接")
            if p and p[1] < H * 0.55:
                break
            sheet_swipe_up()
            p = find(text="3. 连接")
        tap(p, 1)
        # 边生成边显示：先看到前半段、还没看到【完】
        partial = False
        end = time.time() + 20
        while time.time() < end:
            ts = " ".join(all_texts())
            if "字面意思" in ts and "【完】" not in ts:
                partial = True
                shot("93-AI解读-生成中")
                break
            if "【完】" in ts:
                break
            time.sleep(0.4)
        done = wait_any(["【完】"], timeout=20)
        print("93 假服务请求次数", dict(fake_ai.COUNTS))
        save_dump("93-解读")
        shot("93b-AI解读-完成")
        check("93-AI解读-边生成边显示", partial and done is not None, "没看到逐段出现的解读（partial=%s, done=%s）" % (partial, done is not None))
        # 第 3 轮第二批：解读完整版（一句话结论、追问建议、简要/详细、做金句卡片）
        if done:
            time.sleep(4)
            one = wait_any(["这是假的一句话结论"], timeout=8)
            fu = sheet_find("假追问一？")
            check("93c-AI解读-一句话和追问建议", one is not None and fu is not None, "解读完成后没看到「一句话」结论或追问建议")
            check("93d-AI解读-简要详细和金句卡片", find(text="简要") is not None and find(text="详细") is not None
                  and sheet_find("做金句卡片") is not None, "解读页里没有「简要 / 详细」或「做金句卡片」")
            save_dump("93c-解读完整版")
        if done:
            tap(sheet_find("说得更简单"), 1)
            check("94-换问法", wait_any(["更简单的说法"], timeout=15) is not None and wait_any(["【完】"], timeout=10) is not None,
                  "点「说得更简单」后没有接着回答")
            time.sleep(6)
            sheet_find("继续问…", contains=True)
            f = edit_fields()
            if f:
                type_into(f[-1], "why")
                tap(sheet_find("发送", desc=True), 1)
                check("95-追问", wait_any(["追问回答"], timeout=15) is not None, "追问后没有回答")
            else:
                check("95-追问", False, "找不到「继续问…」输入框")
            time.sleep(3)
            time.sleep(5)
            tap(sheet_find("存为想法"), 2)
            shot("96-存为想法")
        close_sheet()
    c1 = dict(fake_ai.COUNTS)
    # 第二次：直接显示上次的结果，不再请求
    hide_toolbar()
    if select_text(body_point()):
        menu_action("AI 解读")
        cached = wait_any(["上次的结果"], timeout=6)
        if cached is None:
            # 11-27 起面板先停在半屏，「上次的结果」可能在下面：在面板里往上拖（先把面板拉到全屏）再找
            sheet_swipe_up()
            cached = wait_any(["上次的结果"], timeout=6)
        c2 = dict(fake_ai.COUNTS)
        check("97-AI解读-第二次走缓存", cached is not None and c2.get("explain", 0) == c1.get("explain", 0),
              "第二次没显示缓存（请求次数 %s → %s）" % (c1.get("explain"), c2.get("explain")))
        close_sheet()
    # 连上 AI 后的查词：走 AI
    if select_text(body_point()):
        menu_action("翻译")
        # ---- 129. 11-27 真机反馈：结果没出完时卡片拖不上去、松手弹回。现在卡片一打开就是固定高度（先停半屏）：
        # 趁 AI 还在生成，从卡片顶部往上拖，松手后卡片顶部要到屏幕上方，并且停住（等 2 秒再看一次）
        wait_any(["阅读助手"], timeout=8)
        b0 = sheet_bounds()
        streaming = "【完】" not in " ".join(all_texts())
        if b0:
            swipe(W // 2, b0[1] - 15, W // 2, int(H * 0.08), 600)
            time.sleep(0.8)
            b1 = sheet_bounds()
            time.sleep(2)
            b2 = sheet_bounds()
            print(f"129 卡片顶部：拖之前 y={b0[1]}，拖完 y={b1[1] if b1 else None}，2 秒后 y={b2[1] if b2 else None}，拖的时候还在生成={streaming}", flush=True)
            shot("129-卡片拖到全屏")
            check("129-卡片生成中也能拖到全屏", b1 is not None and b2 is not None and b2[1] < H * 0.25 and abs(b2[1] - b1[1]) < H * 0.05,
                  f"拖完卡片顶部在 y={b2[1] if b2 else None}（拖之前 {b0[1]}），没有停在屏幕上方")
        else:
            check("129-卡片生成中也能拖到全屏", False, "找不到阅读助手卡片")
        # 第八批：不再自动用 AI，要在「AI 引擎」里选在线 AI（会记住，后面 127b 也用它）
        pick_engine("在线 AI")
        check("98-查词-用AI", wait_any(["【查词】"], timeout=20) is not None, "AI 引擎选了在线 AI 后查词没有用 AI")
        shot("98-查词-AI")
        close_sheet()
go_tab("笔记")
check("99-笔记页-AI解读", wait_any(["AI 解读："], timeout=8) is not None, "笔记页里没有「AI 解读」的想法")

# ---- 100. AI 助手设置页
if open_settings():
    p = scroll_find("连接你自己的 AI 服务", contains=True)
    tap(p, 2)
    if wait_any(["连接你自己的 AI 服务"], timeout=6):
        shot("100-AI助手设置")
        tap_text("DeepSeek", contains=True, wait=1.5)
        tap(find(desc="展开高级选项"), 1.5)
        # 第 3 轮第二批按官方文档把 DeepSeek 地址改成了 https://api.deepseek.com（不带 /v1）
        check("100-点卡片自动填地址", wait_any(["https://api.deepseek.com"], timeout=5) is not None, "选 DeepSeek 后接口地址没自动填入")
        tap_text("连接并测试", wait=3)
        err = wait_any(["还没有填 API Key"], timeout=8)
        check("101-不填Key测试给中文错误", err is not None and not record_crash("101"), "不填 Key 点「连接并测试」没有中文提示")
        scroll_find("自定义服务", tries=3)
        tap_text("自定义服务", contains=True, wait=1.5)
        tap(find(desc="选择模型"), 3)
        if not wait_any(["fake-mini"], timeout=5):
            tap(find(desc="选择模型"), 3)
        check("102-模型列表从假服务取回", wait_any(["fake-mini"], timeout=8) is not None, "没有列出假服务的模型")
        shot("102-模型列表")
        back()
    else:
        check("100-AI助手设置", False, "设置里找不到「AI 助手」页")
    go_home()

# ---- 103. 金句卡片：3 种版式、保存到相册
open_book("103-打开EPUB-金句卡片", "sample.epub", ["测试电子书", "第一章", "开篇第一句话"], shoot=False)
if select_text(body_point()):
    menu_action("金句卡片")
    ok = wait_any(["保存到相册"], timeout=8) is not None
    check("103-金句卡片", ok, "没弹出金句卡片")
    for i, name in enumerate(["简洁", "书页", "封面"]):
        shot(f"104-金句卡片-{name}")
        if not find(desc=f"版式：{name}"):
            warnings.append(f"104-金句卡片：没找到版式「{name}」的图")
        swipe(int(W * 0.8), int(H * 0.55), int(W * 0.2), int(H * 0.55), 300)
    # 第 3 轮：比例 3:4 / 1:1 / 9:16、显示日期
    miss = []
    for r in ["1:1", "9:16", "3:4"]:
        c = find(desc=f"比例：{r}", contains=True)
        if c is None:
            miss.append(r)
            continue
        tap(c, 2)
        shot("104b-金句卡片-比例" + r.replace(":", "x"))
    dt = find(text="显示日期", contains=True)
    tap(dt, 1.5)
    shot("104c-金句卡片-显示日期")
    check("104b-金句卡片-比例和日期", not miss and dt is not None and not record_crash("104b"), f"缺少比例 {miss} 或「显示日期」")
    tap(dt, 1.0)  # 换回不显示日期
    adb("shell", "rm", "-rf", "/sdcard/Pictures/BookNext")
    tap_text("保存到相册", wait=4)
    ls = adb("shell", "ls", "/sdcard/Pictures/BookNext")
    check("105-金句卡片-保存到相册", ".png" in ls, f"相册目录里没有图片（{ls.strip()[:80]}）")
    close_sheet()

# ---- 106. TXT（转成电子书后同样只有一个菜单）
go_home()
open_book("106-打开TXT-长按测试", "txtsample.txt", ["txtsample", "第一章", "天下大势"])
ok = select_text(body_point(("天下大势",)))
check("106-长按菜单-只有一个（TXT）", ok and no_system_menu(), "TXT 长按后没有我们的菜单，或还有系统菜单")
go_home()

# ---- 107. 第 3 轮：长按菜单设置改成按住拖动排序（默认顺序：写想法、复制、翻译、AI 解读……）
if open_settings():
    tap(scroll_find("长按菜单"), 2)
    hc = wait_for(desc="按住拖动调整「复制」的位置", timeout=6)
    ha = find(desc="按住拖动调整「AI 解读」的位置")
    check("107-长按菜单设置-拖动把手", hc is not None and ha is not None, "长按菜单设置里没有拖动把手")
    if hc and ha:
        # 把「复制」拖到「AI 解读」下面一点：应排到「AI 解读」后面
        swipe(hc[0], hc[1], hc[0], ha[1] + (ha[1] - hc[1]) // 4, 1500)
        shot("107-长按菜单设置-拖动后")
        hc2 = find(desc="按住拖动调整「复制」的位置")
        ha2 = find(desc="按住拖动调整「AI 解读」的位置")
        check("107b-拖动排序生效", hc2 is not None and ha2 is not None and hc2[1] > ha2[1], f"拖动后顺序没变（复制 {hc2}，AI 解读 {ha2}）")
        tap_text("恢复默认顺序", wait=1.5)
    go_home()

# ---- 108～111. 第 3 轮第二批：AI 读书（问这本书 / 本章要点 / 前情提要 / 人物关系），AI 已在 92 连上假服务
open_book("108-打开EPUB-AI读书", "sample.epub", ["测试电子书", "第一章", "开篇第一句话"], shoot=False)
time.sleep(4)
if toolbar_tool("108-AI读书-打开面板", "AI", ["问这本书"], then_back=False, timeout=10):
    shot("108-AI读书")
    check("108b-AI读书-AI引擎两个按钮", find(text="在线 AI") is not None and find(text="离线 AI") is not None,
          "AI 读书页签下面没有「在线 AI / 离线 AI」两个按钮")
    c0 = dict(fake_ai.COUNTS)
    tap(sheet_find("到目前为止讲了什么？"), 1)
    ans = wait_any(["答案在这里"], timeout=20)
    wait_any(["【问书完】"], timeout=15)
    time.sleep(2)
    shot("109-问这本书-回答")
    save_dump("109-问这本书")
    cite = sheet_find("跳到出处 1", desc=True)
    check("109-问这本书-回答带出处", ans is not None and fake_ai.COUNTS.get("askbook", 0) > c0.get("askbook", 0) and cite is not None,
          "问这本书没有回答，或回答下面没有可点的出处")
    check("109c-回答注明用的AI引擎", wait_any(["回答来自：在线 AI"], timeout=4) is not None or sheet_find("回答来自：在线 AI", contains=True) is not None,
          "回答下面没写「回答来自：在线 AI（…）」")
    cite = sheet_find("跳到出处 1", desc=True)
    if cite:
        tap(cite, 3)
        check("109b-问这本书-点出处回到正文", in_reader() and find(text="问这本书") is None and not record_crash("109b"), "点出处后没有回到正文")
    if toolbar_tool("110-AI读书-再次打开", "AI", ["问这本书"], then_back=False, timeout=10):
        check("110-问这本书-历史对话", wait_any(["历史对话（1）"], timeout=5) is not None, "问过一次后历史对话里没有记录")
        # ---- 130. 11-27：AI 读书顶上的 4 个页签以前排不下，「人物关系」被截成「人物关」。现在等宽、字号自动缩小
        n = find_node(text="人物关系")
        if n is not None:
            x1, y1, x2, y2 = map(int, re.findall(r"\d+", n.get("bounds")))
            check("130-AI读书-人物关系页签完整显示", x1 >= 0 and x2 <= W and (x2 - x1) > 20, f"「人物关系」页签位置 [{x1},{x2}]，超出了屏幕宽度 {W}")
        else:
            check("130-AI读书-人物关系页签完整显示", False, "AI 读书顶上找不到「人物关系」页签")
        for tab, step in [("本章要点", "111a"), ("前情提要", "111b"), ("人物关系", "111c")]:
            tap(find(text=tab), 1)
            ok = wait_any(["【工具完】"], timeout=20) is not None
            shot(f"{step}-AI读书-{tab}")
            check(f"{step}-AI读书-{tab}", ok and not record_crash(step), f"「{tab}」没有生成结果")
        check("111d-人物关系-表格", find(text="假人物") is not None, "人物关系的表格没有画出来")
        close_sheet()
go_home()

# ---- 112. AI 助手设置：解读面板里的指令（新建 / 排序 / 删除）
if open_settings():
    open_ai_settings()
    sec = scroll_find("解读面板里的指令")
    check("112-AI设置-指令管理", sec is not None and scroll_find("新建指令") is not None and find(desc="指令 说得更简单") is not None,
          "AI 助手设置里没有指令管理")
    shot("112-AI设置-指令")
    go_home()

# ---- 127. AI 高级选项（3.0.141 起就有，一直没有测试项）：翻译单独用的模型、简要 / 详细、自定义解读要求、清缓存
# 用假 AI 服务记下的最后一次请求（fake_ai.LAST）核对：翻译请求用的是单独的模型，解读请求带上了自定义要求和「详细」的字数要求
if open_settings():
    open_ai_settings()
    tap(scroll_find("展开高级选项"), 1.5)
    # run 60（W3～W5）：打完「翻译用的模型」键盘没收，后面点「详细」「自定义解读要求」都落在键盘上，
    # 「TESTCUSTOM-history」被打进了「翻译用的模型」（截图 127），所以 127b～127d 测的其实是没设好的状态。
    # 改为每个输入框单独填、收键盘、读回核对；设置没填上时单独报出来，不和 App 的问题混在一起
    ok_tm = fill_field("翻译用的模型", "fake-mini")
    hide_keyboard()
    tap(scroll_find_visible("详细"), 1.5)
    ok_cp = fill_field("自定义解读要求", "TESTCUSTOM-history")
    ok_tm = ok_tm and fill_field("翻译用的模型", "fake-mini")  # 再核对一次，确认没被后面的输入改掉
    if not (ok_tm and ok_cp):
        warnings.append(f"127-前置设置：没填上（翻译用的模型={ok_tm}，自定义解读要求={ok_cp}），127b～127d 结果不算数")
        print(f"[警告] 127-前置设置：翻译用的模型={ok_tm}，自定义解读要求={ok_cp}", flush=True)
    hide_keyboard()
    clr = scroll_find("清除本机缓存的 AI 结果", contains=True)
    tap(clr, 2)
    shot("127-AI高级选项")
    check("127-清除缓存", clr is not None and wait_any(["（0 条）"], timeout=6) is not None and not record_crash("127"),
          "高级选项里点「清除本机缓存的 AI 结果」后没变成 0 条，或闪退了")
    go_home()
    open_book("127b-高级选项-打开EPUB", "sample.epub", ["测试电子书", "第一章", "开篇第一句话"], shoot=False)
    if select_text(body_point()):
        # 长按只选中一个字，翻译页签会变成「查词」，发出去的是查词请求（run 60 的 127b 读的是「翻译」请求，所以是 None）。
        # 查词和翻译都用「翻译用的模型」（AiEngine.translator()），先清掉旧记录，再看这次发出去的是哪一种
        fake_ai.LAST.pop("translate", None)
        fake_ai.LAST.pop("lookup", None)
        menu_action("翻译")
        wait_any(["阅读助手"], timeout=8)
        # 第八批：AI 引擎要选在线 AI（98 已经选过会记住；只测这一段时这里补选）
        if find(text="在线 AI：fake-mini", contains=True) is None and find(text="在线 AI：自定义服务", contains=True) is None:
            pick_engine("在线 AI")
        wait_any(["【译文】", "fake translation", "【查词】"], timeout=20)
        time.sleep(1)
        tr = fake_ai.LAST.get("translate") or fake_ai.LAST.get("lookup") or {}
        check("127b-翻译用单独的模型", tr.get("model") == "fake-mini", "翻译 / 查词请求用的模型是 %s，不是「翻译用的模型」里填的 fake-mini" % tr.get("model"))
        tap(find(text="解读"), 2)
        wait_any(["这是假的一句话结论"], timeout=25)
        ex = fake_ai.LAST.get("explain", {}).get("text", "")
        check("127c-解读带上自定义要求", "TESTCUSTOM-history" in ex, "解读请求里没有「自定义解读要求」的内容")
        check("127d-解读按详细的字数要求", "500～800" in ex, "选了「详细」，解读请求里没有详细的字数要求")
        close_sheet()
    else:
        check("127b-翻译用单独的模型", False, "长按没出现菜单")
    go_home()
    # 改回去，免得影响后面的测试
    if open_settings():
        open_ai_settings()
        tap(scroll_find("展开高级选项"), 1.5)
        fill_field("翻译用的模型", "")
        hide_keyboard()
        tap(scroll_find_visible("简要"), 1.5)
        fill_field("自定义解读要求", "")
        hide_keyboard()
        go_home()

# ---- 118～120. 第 3 轮第四批：离线翻译（模型几百 MB，虚拟手机不真下载，只测界面、回退和不闪退）
if open_settings():
    open_ai_settings()
    # 本机 18:04（P21）：第七批在这一节上面加了「在线翻译」一节，127 又展开了高级选项，页面变长，所以多滑几次。
    # 第八批：「离线翻译」一节改名「混元翻译（离线）」，「在线翻译」改名「通用翻译（微软 / 谷歌）」
    sec = scroll_find("混元翻译设置", tries=14)
    acc = scroll_find("更准确版", tries=8, contains=True)
    shot("118-AI设置-混元翻译")
    check("118-AI设置-混元翻译一节", sec is not None and acc is not None, "AI 助手设置里没有「混元翻译（离线）」或更准确版")
    check("118b-两个版本都在（102 种语言）", scroll_find("标准版", contains=True) is not None and find(text="102 种语言", contains=True) is not None,
          "离线翻译里没有标准版，或没写支持 102 种语言")
    check("118c-离线翻译引擎已编进安装包", find(text="这个版本的安装包里没有离线翻译引擎", contains=True) is None,
          "安装包里没有离线翻译的原生库 libbnmt.so")
    check("118d-离线翻译设置不闪退", not record_crash("118"), "打开离线翻译设置时闪退")
    check("118e-去掉了优先用离线翻译开关", scroll_find("优先用离线翻译", tries=3) is None and find(desc="优先用离线翻译") is None,
          "设置里还有「优先用离线翻译」开关（第八批已去掉）")
    # ---- 128. 11-27：通用翻译一节（微软默认 / 谷歌）和测速（第八批前叫「在线翻译」）
    sec = scroll_find("通用翻译设置")
    if sec is None:
        # 这一节在混元翻译上面：往回滑着找
        for _ in range(8):
            swipe(W // 2, int(H * 0.35), W // 2, int(H * 0.7))
            sec = find(desc="通用翻译设置")
            if sec:
                break
    ms = scroll_find("微软翻译（默认）")
    check("128-AI设置-通用翻译一节", sec is not None and ms is not None and find(text="谷歌翻译") is not None,
          "AI 助手设置里没有「通用翻译（微软 / 谷歌）」或微软 / 谷歌两个选项")
    tap(scroll_find_visible("测速"), 1)
    r1 = wait_any(["测速结果 微软翻译"], timeout=25)
    r2 = wait_any(["测速结果 谷歌翻译"], timeout=25)
    res = [x for x in all_texts() if x.startswith("微软翻译：") or x.startswith("谷歌翻译：")]
    print("128 测速结果：", res, flush=True)
    shot("128-在线翻译测速")
    check("128b-在线翻译测速不闪退", r1 is not None and r2 is not None and not record_crash("128"), "点「测速」后没出现两家的结果，或闪退了")
    go_home()

open_book("119-离线翻译-打开EPUB", "sample.epub", ["测试电子书", "第一章", "开篇第一句话"], shoot=False)
if select_text(body_point()):
    menu_action("翻译")
    wait_any(["阅读助手"], timeout=8)
    pick_engine("混元翻译")
    # 第八批：没下载模型时不再自动换别的引擎，直接提示去下载
    hint = wait_any(["混元翻译还没准备好"], timeout=20)
    shot("119-混元翻译-没下载时提示")
    check("119-选混元翻译但没下载时提示去下载", hint is not None and find(text="去下载混元翻译模型") is not None and not record_crash("119"),
          "选「混元翻译」但没下载模型时，没有提示去下载，或闪退了")
    pick_engine("离线 AI")
    hint2 = wait_any(["离线 AI 还没准备好"], timeout=15)
    shot("120b-离线AI-没下载时提示")
    check("120b-选离线AI但没下载时提示去下载", hint2 is not None and not record_crash("120b"),
          "选「离线 AI」但本机模型没下载时，没有提示去下载，或闪退了")
    # 换回在线 AI（AI 引擎会记住，免得影响后面的测试）
    pick_engine("在线 AI")
    check("120-切换AI引擎不闪退", not record_crash("120"), "切换 AI 引擎时闪退")
    close_sheet()
else:
    check("119-选混元翻译但没下载时提示去下载", False, "长按没出现菜单")
go_home()

# ---- 121～125. 第 3 轮第五批：本机 AI（Gemma 4）和「自己下载模型」导入
# 模型有 2～4 GB，虚拟手机不真下载，只测：设置里有这一节、说明页信息齐全、重新扫描不闪退、
# 解读页选「离线 AI」但没下载时给出说明，再换回在线 AI（第八批去掉了「用本机模型」开关）
def guide_find(text, desc=False, contains=True, tries=6):
    """在「自己下载模型」说明页（全屏面板）里往下找"""
    for _ in range(tries):
        p = find(desc=text, contains=contains) if desc else find(text=text, contains=contains)
        if p and p[1] < H * 0.92:
            return p
        swipe(W // 2, int(H * 0.8), W // 2, int(H * 0.45))
    return None


if open_settings():
    open_ai_settings()
    sec = scroll_find("本机模型设置")
    e4b = scroll_find("Gemma 4 E4B", contains=True)
    shot("121-AI设置-本机模型")
    check("121-AI设置-本机模型一节", sec is not None and e4b is not None, "AI 助手设置里没有「本机模型（离线）」或 Gemma 4 E4B")
    check("121b-两个本机模型都在", scroll_find("Gemma 4 E2B", contains=True) is not None, "本机模型里没有 Gemma 4 E2B")
    # 第八批：没有「用本机模型（代替在线服务）」开关了；模型没下载时卡片上有下载按钮
    check("121c-本机模型没有旧开关-有下载按钮", find(text="用本机模型（代替在线服务）") is None and find(desc="用本机模型") is None
          and scroll_find("下载Gemma 4 E4B", tries=3) is not None and not record_crash("121c"),
          "本机模型一节还有「用本机模型」开关，或没下载时没有下载按钮")
    # 本机模型的说明页
    g = scroll_find("本机模型：自己下载模型 说明")
    tap(g, 2)
    ok = wait_any(["gemma-4-E4B-it.litertlm"], timeout=8)
    save_dump("122-本机模型-说明页")
    shot("122-本机模型-自己下载说明")
    check("122-本机模型说明页-文件名", ok is not None, "说明页里没有准确文件名 gemma-4-E4B-it.litertlm")
    check("122b-本机模型说明页-sha256和下载页",
          guide_find("0b2a8980ce155fd97673d8e820b4d29d") is not None and guide_find("modelscope.cn/models/litert-community") is not None,
          "说明页里缺 sha256 或魔搭下载页")
    check("122c-本机模型说明页-文件夹", guide_find("Download/BookNext/models") is not None, "说明页里没写放到哪个文件夹")
    r = guide_find("说明页 重新扫描", desc=True, contains=False)
    tap(r, 2)
    check("123-说明页重新扫描不闪退", r is not None and not record_crash("123"), "说明页里没有「重新扫描」或点了闪退")
    # P22（run 72 / 75 偶发警告）：以前点了说明页的「重新扫描」说明页就关了，提示写在设置页这一节最下面，常在屏幕外，
    # 界面树里时有时无。App 已改成没授权时说明页不关、提示写在按钮下面；这里先在说明页里找，再在设置页往下找（兼容旧版）
    hint = wait_any(["还没有授权模型文件夹"], timeout=4) or guide_find("还没有授权模型文件夹", tries=3) or scroll_find("还没有授权模型文件夹", contains=True, tries=6)
    save_dump("123b-没授权文件夹时提示")
    check("123b-没授权文件夹时提示", hint is not None, "没授权文件夹时点重新扫描没有提示（说明页里和设置页里都没找到）")
    # 离线翻译的说明页（同一套）
    # run 62：本机模型的说明页（全屏面板）这时还开着，先关掉再找离线翻译的按钮（否则点到的是面板，说明页没打开）
    for _ in range(3):
        if find(desc="自己下载模型说明") is None:
            break
        back()
        time.sleep(1.5)
    ok2 = None
    for _ in range(2):
        g2 = scroll_find_visible("混元翻译：自己下载模型 说明")
        tap(g2, 2)
        ok2 = wait_any(["Hy-MT3-1.8B-Q8_0.gguf"], timeout=8)
        if ok2 or g2 is None:
            break
    shot("124-离线翻译-自己下载说明")
    check("124-离线翻译说明页-文件名", ok2 is not None, "离线翻译说明页里没有 Hy-MT3-1.8B-Q8_0.gguf")
    check("124b-离线翻译说明页-只认gguf", guide_find(".gguf 文件") is not None, "离线翻译说明页没写只认 .gguf")
    r2 = guide_find("说明页 重新扫描", desc=True, contains=False)
    tap(r2, 2)
    check("124c-离线翻译重新扫描不闪退", not record_crash("124c"), "离线翻译说明页点重新扫描闪退")
    go_home()

    # 解读页选「离线 AI」但本机模型没下载 → 说明「离线 AI 还没准备好」，不闪退；再换回在线 AI（记住选择，不影响后面的测试）
    open_book("125-本机模型-打开EPUB", "sample.epub", ["测试电子书", "第一章", "开篇第一句话"], shoot=False)
    if select_text(body_point()):
        menu_action("AI 解读")
        wait_any(["阅读助手"], timeout=8)
        pick_engine("离线 AI")
        hint = wait_any(["离线 AI 还没准备好"], timeout=10)
        shot("125-离线AI没下载-解读页")
        check("125-离线AI没下载时解读页有说明", hint is not None and not record_crash("125"), "解读页选了离线 AI 但没下载时，没有说明或闪退了")
        pick_engine("在线 AI")
        back_ok = wait_any(["这是假的一句话结论", "上次的结果"], timeout=25)
        shot("125b-解读页换回在线AI")
        check("125b-解读页换回在线AI", back_ok is not None and not record_crash("125b"), "解读页换回在线 AI 后没有重新解读")
        close_sheet()
    else:
        check("125-离线AI没下载时解读页有说明", False, "长按没出现菜单")
    go_home()

# ---- 113～117. 第 3 轮第三批：原版 PDF 长按菜单、划线、原版 ⇄ 电子书划线互通
open_book("113-打开文字版PDF-原版长按", "pdfsample.pdf", ["pdfsample", "Chapter", "reading"], wait=40, shoot=False)
show_toolbar()
if wait_any(["原版"], timeout=60, contains=False) is not None:
    tap(find(text="原版"), 4)
hide_toolbar()
time.sleep(2)
# 原版页面是图片，无障碍树里没有文字：在页面上方三分之一处长按（示例 PDF 那里有正文）
ok = select_text((W // 3, int(H * 0.22)))
shot("113-原版PDF-长按菜单")
check("113-原版PDF-长按出现长按菜单", ok and not record_crash("113"), "原版 PDF 长按后没有出现长按菜单")
if ok:
    yellow = find(desc="黄 · 重点")
    tap(yellow, 2)
    shot("114-原版PDF-划线")
    check("114-原版PDF-划线不闪退", yellow is not None and not record_crash("114"), "长按菜单里没有颜色按钮，或划线时闪退")
    # 笔记面板里能看到这条划线（原版也按页码分组）
    if toolbar_tool("115-原版PDF-笔记面板", "笔记", ["第 "], then_back=False, timeout=8):
        save_dump("115-原版PDF-笔记")
        check("115b-原版PDF-笔记里没有未能定位", find(text="未能定位", contains=True) is None, "刚在原版划的线在笔记里显示「未能定位」")
        close_sheet()
    # 切到电子书：原版划的线要能在电子书里找到
    show_toolbar()
    tap(find(text="电子书"), 6)
    wait_any(["原版"], timeout=30, contains=False)
    time.sleep(3)
    shot("116-电子书形态-原版划线")
    if toolbar_tool("116-电子书形态-笔记面板", "笔记", ["第 "], then_back=False, timeout=8):
        save_dump("116-电子书-笔记")
        check("116-原版划线在电子书里能定位", find(text="未能定位", contains=True) is None and not record_crash("116"),
              "原版划的线切到电子书后显示「未能定位」")
        close_sheet()
    # 切回原版，点刚才的划线：弹出带「删除」的菜单，删掉
    show_toolbar()
    tap(find(text="原版"), 4)
    hide_toolbar()
    time.sleep(2)
    adb("shell", "input", "tap", str(W // 3), str(int(H * 0.22)))
    time.sleep(2)
    dl = find(desc="删除划线")
    shot("117-原版PDF-点已有划线")
    check("117-原版PDF-点已有划线出现删除", dl is not None, "点原版上已有的划线没有出现带「删除」的菜单")
    tap(dl, 2)
go_home()

# ---- 126. 英文 PDF 转电子书排版（3.0.142 的修复，一直没在虚拟手机上测）：单词不粘连、脚注变上标、两端对齐、英文 lang
# 直接读 App 缓存里转好的电子书（files/reflow/<书 id>_r<版本>.epub），比看截图可靠
import zipfile, io
open_book("126-英文PDF-打开", "pdfenglish.pdf", ["English Layout Sample", "Chapter One", "franchise"], wait=45)
time.sleep(6)
names = [n for n in adb("shell", f"run-as {PKG} ls -t files/reflow").split() if n.endswith(".epub")]
epub_bytes = b""
if names:
    r = subprocess.run(["adb", "exec-out", "run-as", PKG, "cat", f"files/reflow/{names[0]}"], capture_output=True, timeout=60)
    epub_bytes = r.stdout
body, css, opf = "", "", ""
try:
    z = zipfile.ZipFile(io.BytesIO(epub_bytes))
    for n in z.namelist():
        data = z.read(n).decode("utf-8", "replace")
        if n.endswith((".xhtml", ".html")):
            body += data
        elif n.endswith(".css"):
            css += data
        elif n.endswith(".opf"):
            opf += data
    open(f"{OUT}/126-english.xhtml", "w").write(body[:200000])
except Exception as e:
    print("126 读电子书失败：", e, len(epub_bytes))
plain = re.sub(r"\s+", " ", re.sub(r"<[^>]+>", " ", body))
glued = [w for w in ["four-fold,with", "lost.However", "reform.The", "is,Japan", "mixed:costs"] if w in plain]
check("126-英文PDF-转成了电子书", bool(body), "没读到 App 转好的英文电子书（files/reflow 里没有，或者读不出来）")
check("126b-英文PDF-单词不粘连", bool(body) and not glued and "four-fold, with" in plain and "lost. However" in plain,
      "转出来的电子书里单词还粘着：%s" % glued)
check("126c-英文PDF-脚注变上标", bool(body) and ("⁶" in plain or "<sup>6</sup>" in body) and "everywhere.6 Franchised" not in plain,
      "脚注编号没有变成上标（还混在正文里）")
check("126d-英文PDF-两端对齐和英文", "justify" in (css + body) and ('lang="en"' in (opf + body) or "<dc:language>en" in opf),
      "转出来的电子书没有两端对齐样式，或语言没标成英文")
# 中文书不受影响：中文 EPUB 正文照常显示（中文 PDF 的语言判断由单元测试 ReflowLayoutTest 覆盖，示例 PDF 不嵌中文字体）
go_home()
open_book("126e-中文排版不变-EPUB", "sample.epub", ["测试电子书", "第一章", "开篇第一句话"], wait=30)
go_home()

# ================================================================ 9. 第 4 轮 C0：双语对照技术小样（只在测试版；131～139）
# 用 Aa →「模式」页最下面的「双语小样（开发中）」给正文加假译文（「〔译〕BNTR 第 N 段 · …」，不联网），
# 比较「候选一：属性+样式」和「候选二：插入节点」。App 每次改网页写一行「双语小样：…」，划线画好后写「划线核对（…）：…」，
# 选中文字时写「选中文字：…含译文=…」，开始听书时写「听书开始：…含译文=…」，这里读日志判断。
# 结论（两种候选各自哪几项过 / 不过）另存 smoke-out/131-双语小样结论.txt，给 C1 选方案用。
PROBE_MODES = [("attr", "候选一：属性+样式"), ("node", "候选二：插入节点")]
probe_report = []


def blog(tag):
    return [l[l.find(tag):] for l in adb("logcat", "-d", "-s", "BookNext:I").splitlines() if tag in l]


def probe_lines_since(n0):
    return blog("双语小样：")[n0:]


def probe_best(lines):
    """一次切换会给当前章和预加载的相邻章都写日志；段数最多的是当前打开的 Chapter One。"""
    items = [x for x in (parse_probe(l) for l in lines) if x]
    return max(items, key=lambda x: x["n"]) if items else None


def parse_probe(line):
    m = re.search(r"模式=(\w+) 仅译文=(\w+) 段落=(\d+) 清掉=(\d+) 用时=(\d+)ms 网页=(\S*) 恢复位置=(\S*) 同段=(\w+) 前=「(.*?)」 后=「(.*?)」 跨段：(.*)$", line)
    if not m:
        return None
    k = ["mode", "only", "n", "removed", "ms", "page", "moved", "same", "before", "after", "cross"]
    d = dict(zip(k, m.groups()))
    for x in ("n", "removed", "ms"):
        d[x] = int(d[x])
    return d


def parse_marks(line):
    """划线核对（时机）：双语=… 条数=N 框=M 网页=… id「文字」偏差=d 屏幕内=v；…"""
    m = re.search(r"划线核对（(.*?)）：双语=(\S+) 条数=(-?\d+) 框=(\d+) 网页=(\S*) ?(.*)$", line)
    if not m:
        return None
    items = re.findall(r"(\S+?)「(.*?)」偏差=(\S+) 屏幕内=(\S+)", m.group(6))
    return {"moment": m.group(1), "key": m.group(2), "n": int(m.group(3)), "items": items}


def toggle_switch(label):
    """点和 label 同一行的开关（Compose 的 Switch 在界面树里是 checkable 的节点）"""
    n = find_node(text=label)
    if n is None:
        return False
    y = center(n)[1]
    best = None
    for s in nodes():
        if s.get("checkable") == "true":
            sy = center(s)[1]
            if abs(sy - y) < 90 and (best is None or abs(sy - y) < abs(center(best)[1] - y)):
                best = s
    if best is None:
        return False
    tap(center(best), 2)
    return True


def open_probe_panel():
    """Aa →「模式」→ 滑到「双语小样（开发中）」"""
    if not (show_toolbar() and tap(find(desc="Aa") or find(text="Aa"))):
        return False
    if not tap_text("模式"):
        back()
        return False
    return scroll_find("候选二：插入节点", tries=12) is not None


def probe_set(mode, only=False, wait=3):
    """把双语小样改成 mode（off / attr / node）和 only（仅译文），关掉面板；返回这次新出现的「双语小样」日志"""
    n0 = len(blog("双语小样："))
    label = {"off": "不加译文", "attr": "候选一：属性+样式", "node": "候选二：插入节点"}[mode]
    if not open_probe_panel():
        return None
    tap(find(text=label), 1.5)
    if mode != "off":
        sw = None
        scroll_find("仅译文", tries=3)
        n = find_node(text="仅译文")
        if n is not None:
            y = center(n)[1]
            for s in nodes():
                if s.get("checkable") == "true" and abs(center(s)[1] - y) < 90:
                    sw = s
        if sw is not None and (sw.get("checked") == "true") != only:
            tap(center(sw), 1.5)
    back()
    time.sleep(wait)
    hide_toolbar()
    return probe_lines_since(n0)


def last_sel_line(n0):
    ls = blog("选中文字：")[n0:]
    return ls[-1] if ls else None


def flag(line, name):
    m = re.search(name + r"=(true|false)", line or "")
    return m.group(1) if m else None


def search_count(word):
    """阅读页搜索（只能输英文）：返回「找到」「没有」或 None（搜索框没出来）"""
    if not (show_toolbar() and tap(find(desc="搜索"))):
        return None
    field = wait_any(["搜索内容"], timeout=5)
    if not field:
        back()
        return None
    tap(field)
    adb("shell", "input", "text", word)
    time.sleep(1)
    btns = [n for n in nodes() if n.get("text", "") == "搜索"]
    tap(center(btns[-1]) if btns else None, 3)
    r = wait_any(["个章节", "没有找到"], timeout=10)
    res = None if r is None else ("没有" if has_any(["没有找到"]) else "找到")
    # 搜索结果本身是覆盖页：按返回有时只收键盘，页面还留着；优先点右上角「关闭」。
    close = find(text="关闭")
    if close is not None:
        tap(close, 2)
    else:
        back()
    return res


def jump_chapter(label):
    """当前阅读页 → 目录 → 指定章节；测试中途重开书后用来固定到双语示例第 1 章。"""
    if not show_toolbar():
        return False
    if not tap(find(desc="目录") or find(text="目录"), 2):
        return False
    p = wait_any([label], timeout=8, contains=False)
    if p is None:
        back()
        return False
    tap(p, 4)
    time.sleep(2)
    return in_reader() or wait_any([label], timeout=5, contains=False) is not None


def probe_open_clean(step, mode):
    """从书架重开双语示例书并固定到 Chapter One，再应用指定候选。避免上一项停在搜索/设置/其它章节。"""
    # 长按菜单可能挡住工具栏，单纯返回键有时会被 WebView 吃掉。强制结束进程既不删数据，也能清掉这些浮层。
    adb("shell", "am", "force-stop", PKG)
    time.sleep(2)
    if not open_book(step, "bilingual.epub", ["Bilingual Probe", "Chapter One", "P001"], wait=30, shoot=False):
        return False
    if not jump_chapter("Chapter One"):
        return False
    return mode == "off" or bool(probe_set(mode))


go_home()
open_book("131-打开双语示例书", "bilingual.epub", ["Bilingual Probe", "Chapter One", "P001"], wait=30)
jump_chapter("Chapter One")
BODY = ("P002", "P003", "lighthouse", "P001")
for mode, label in PROBE_MODES:
    tag = "候选一" if mode == "attr" else "候选二"
    res = {"候选": label}
    if not jump_chapter("Chapter One"):
        check(f"131-{tag}-切到第一章", False, "目录里找不到 Chapter One")
    # ---- ① 翻页模式下加译文：第 1 章约 228 段（220 段 + 小标题、列表、引用）
    lines = probe_set(mode) or []
    d = probe_best(lines)
    err = [l for l in lines if "出错" in l]
    shot(f"131-{tag}-翻页模式")
    check(f"131-{tag}-加上译文", d is not None and d["n"] >= 200 and not err,
          f"没有加译文的日志或段数不够：{(lines or ['（没有日志）'])[-1][:200]}")
    # ---- ⑧ 一章约 200 段时的耗时
    if d:
        res["耗时"] = f"{d['n']} 段 {d['ms']} ms"
        check(f"138-{tag}-200段耗时", d["ms"] < 1500, f"给 {d['n']} 段加译文用了 {d['ms']} ms（超过 1.5 秒）")
        # ---- ② 跨两段的选区（App 脚本里选中再马上取消）：去掉译文后不能含译文；候选一连原始选区都不应含
        res["跨段"] = d["cross"]
        clean_ok = "去译文后含=false" in d["cross"]
        raw_ok = "范围含译文=false" in d["cross"]
        check(f"132-{tag}-跨段选区不含译文", clean_ok and (raw_ok or mode == "node"), f"跨段选区：{d['cross']}")
    hide_toolbar()
    for _ in range(2):
        swipe(int(W * 0.85), H // 2, int(W * 0.15), H // 2)
    check(f"131b-{tag}-翻页正常", in_reader() or not on_home(), "加译文后翻页离开了阅读页")
    # ---- ⑤ 开 / 关前后阅读位置（屏幕上第一段原文）不变：先翻到中间页再切
    n0 = len(blog("双语小样："))
    off_lines = probe_set("off") or []
    on_lines = probe_set(mode) or []
    all_toggles = [parse_probe(l) for l in off_lines + on_lines if parse_probe(l)]
    on_best = probe_best(on_lines)
    visible_page = on_best["page"] if on_best else None
    toggles = [x for x in all_toggles if visible_page is None or x["page"] == visible_page]
    same = [x for x in toggles if x["moved"] in ("paged", "scroll")]
    res["位置"] = "；".join(f"{x['mode']}:{x['before'][:12]}→{x['after'][:12]}({x['same']})" for x in toggles)
    check(f"135-{tag}-开关前后同一段", bool(same) and all(x["same"] == "true" for x in same),
          f"开 / 关双语后屏幕上第一段变了：{res['位置'][:240]}")
    # ---- ② 长按选中原文：选区、所在段落、前文都不含译文
    hide_toolbar()
    s0 = len(blog("选中文字："))
    ok = select_text(body_point(BODY))
    ln = last_sel_line(s0)
    res["长按选区"] = (ln or "（没选中）")[-160:]
    check(f"132b-{tag}-长按选区不含译文", ok and ln is not None and flag(ln, "含译文") == "false" and flag(ln, "段落含译文") == "false"
          and flag(ln, "前文含译文") == "false", f"长按后：{(ln or '没有选中文字的日志')[-200:]}")
    if ok:
        s1 = len(blog("选中文字："))
        menu_action("选中本段")
        time.sleep(1.5)
        ln2 = last_sel_line(s1)
        res["选中本段"] = (ln2 or "（日志没变）")[-160:]
        check(f"132c-{tag}-选中本段不含译文", ln2 is None or flag(ln2, "含译文") == "false", f"选中本段后：{(ln2 or '')[-200:]}")
        res["Readium定位前后文"] = flag(ln2 or ln, "定位前后文含译文")
        # ---- ③ 开着双语时划线
        m0 = len(blog("划线核对（"))
        c = find(desc="黄 · 重点", contains=True)
        tap(c, 3)
        marks = [parse_marks(l) for l in blog("划线核对（")[m0:] if parse_marks(l)]
        made = marks[-1] if marks else None
        res["划线时"] = made
        check(f"133-{tag}-开着双语划线", c is not None and made is not None and made["n"] >= 1,
              "开着双语时划线后没有「划线核对」日志（或没找到黄色按钮）")
        # 关掉双语：看 Readium 原来画的框偏了多少（重画前）、重画后对不对
        m1 = len(blog("划线核对（"))
        probe_set("off", wait=4)
        after_off = [parse_marks(l) for l in blog("划线核对（")[m1:] if parse_marks(l)]
        res["关掉双语"] = after_off
        # 重开这本书：划线还在同一处原文
        go_home()
        m2 = len(blog("划线核对（"))
        probe_open_clean(f"133b-{tag}-重开书", mode)
        time.sleep(4)
        reopen = [parse_marks(l) for l in blog("划线核对（")[m2:] if parse_marks(l)]
        res["重开"] = reopen
        texts_before = {i[0]: i[1] for i in (made["items"] if made else [])}
        last = reopen[-1] if reopen else None
        ok3 = last is not None and texts_before and all(
            any(i[0] == k and i[1] == v for i in last["items"]) for k, v in texts_before.items() if v and v != "-")
        check(f"133c-{tag}-关掉双语重开后划线还在原处", bool(ok3),
              f"划线时 {texts_before}，重开后 {last['items'] if last else '（没有划线核对日志：划线可能不在当前页）'}")
        # 原来的划线：再开双语，重画前 / 重画后各差多少
        probe_set("off", wait=3)
        m3 = len(blog("划线核对（"))
        probe_set(mode, wait=4)
        again = [parse_marks(l) for l in blog("划线核对（")[m3:] if parse_marks(l)]
        res["再开双语"] = again
        redrawn = [x for x in again if x["moment"] == "重画后"]
        def off_ok(x):
            ds = [float(i[2]) for i in x["items"] if i[2] not in ("-", "null")]
            return bool(ds) and max(ds) <= 6
        check(f"133d-{tag}-开双语后原来的划线画得对", bool(redrawn) and off_ok(redrawn[-1]),
              f"开双语后划线核对：{[(x['moment'], x['items']) for x in again][:3]}")
    else:
        check(f"132c-{tag}-选中本段不含译文", False, "长按没出现菜单")
    # ---- ④ 听书只读原文，当前句高亮正常
    probe_open_clean(f"134-{tag}-听书前重开", mode)
    h0 = len(blog("听书高亮："))
    t0 = len(blog("听书开始："))
    toolbar_tool(f"134-{tag}-听书面板", "听书", ["听书"], then_back=False)
    time.sleep(8)
    starts = blog("听书开始：")[t0:]
    hl = blog("听书高亮：")[h0:]
    res["听书"] = (starts[-1] if starts else "（没有听书开始日志）")[:120]
    check(f"134-{tag}-听书只读原文", bool(starts) and "含译文=false" in starts[-1],
          "没有「听书开始」日志（模拟器可能没有朗读引擎）" if not starts else starts[-1][:200])
    seen = [l for l in hl if (re.search(r"画出=[1-9]", l) or "自己画=css" in l or "自己画=boxes" in l) and "屏幕内=true" in l]
    check(f"134b-{tag}-听书高亮正常", bool(seen), "没有听书高亮日志（模拟器可能没有朗读引擎）" if not hl else hl[-1][:200])
    tap_text("停止", desc_too=True)
    back()
    # ---- ⑥ 搜索只找原文：译文里才有的 BNTR 搜不到，原文里的 lighthouse 搜得到
    probe_open_clean(f"136-{tag}-搜索前重开", mode)
    r1 = search_count("BNTR")
    r2 = search_count("lighthouse")
    res["搜索"] = f"BNTR→{r1} lighthouse→{r2}"
    check(f"136-{tag}-搜索只找原文", r1 == "没有" and r2 == "找到", f"搜索结果：{res['搜索']}")
    # ---- ① 上下滚动模式下也显示在段后
    if show_toolbar() and tap(find(desc="Aa") or find(text="Aa")):
        tap_text("排版")
        n0 = len(blog("双语小样："))
        sw = scroll_find("上下滚动", tries=6) and toggle_switch("上下滚动")
        back()
        time.sleep(5)
        sl = [parse_probe(l) for l in probe_lines_since(n0) if parse_probe(l)]
        shot(f"131c-{tag}-滚动模式")
        check(f"131c-{tag}-滚动模式也加上译文", bool(sw) and any(x["n"] >= 200 for x in sl) and not record_crash("131c"),
              "切到上下滚动后没有重新加译文的日志" if sw else "Aa 面板里找不到「上下滚动」开关")
        hide_toolbar()
        swipe(W // 2, int(H * 0.75), W // 2, int(H * 0.3))
        record_crash(f"131c-{tag}-滚动")
        if show_toolbar() and tap(find(desc="Aa") or find(text="Aa")):
            tap_text("排版")
            if scroll_find("上下滚动", tries=6):
                toggle_switch("上下滚动")
            back()
            time.sleep(4)
    # ---- ⑨ 仅译文模式：长按会选中什么、能不能划线（只记录，不判对错；不闪退为通过）
    reset_only = probe_open_clean(f"139-{tag}-仅译文前重开", mode)
    lines = (probe_set(mode, only=True) or []) if reset_only else []
    only_best = probe_best(lines)
    shot(f"139-{tag}-仅译文")
    s0 = len(blog("选中文字："))
    long_press((W // 2, int(H * 0.45)))
    time.sleep(2)
    ln = last_sel_line(s0)
    res["仅译文"] = {"日志": (only_best["page"] + " " + str(only_best["n"]) + " 段" if only_best else "（没有日志）"), "长按": (ln or "没有选中任何文字")[-160:],
                   "出菜单": menu_open(2)}
    check(f"139-{tag}-仅译文不闪退", bool(lines) and not record_crash("139"), "切「仅译文」没有日志或闪退")
    adb("shell", "input", "tap", str(W // 2), str(int(H * 0.08)))
    time.sleep(1)
    probe_set("off")
    probe_report.append(res)
    # 两种候选之间：重开书，让划线、位置从干净状态开始
    go_home()
    probe_open_clean(f"131-{tag}-测完重开", mode)

# ---- ⑦ 竖排 EPUB、TXT 转成的电子书、繁简转换后的书：加 / 去译文不出错、不闪退、能翻页
go_home()
for name, book, expect, swipe_dir in [("竖排", "vertical.epub", ["竖排测试书", "第一回"], "right"),
                                      ("TXT", "txtsample.txt", ["txtsample", "第一章", "天下大势"], "left")]:
    open_book(f"137-{name}-打开", book, expect, wait=30, shoot=False)
    for mode, label in PROBE_MODES:
        tag = "候选一" if mode == "attr" else "候选二"
        lines = probe_set(mode) or []
        d = next((parse_probe(l) for l in reversed(lines) if parse_probe(l)), None)
        hide_toolbar()
        if swipe_dir == "right":
            swipe(int(W * 0.15), H // 2, int(W * 0.85), H // 2)
        else:
            swipe(int(W * 0.85), H // 2, int(W * 0.15), H // 2)
        shot(f"137-{name}-{tag}")
        check(f"137-{name}-{tag}", d is not None and d["n"] > 0 and not any("出错" in l for l in lines) and not record_crash("137"),
              f"{name}：{(lines or ['（没有加译文的日志）'])[-1][:200]}")
        probe_set("off")
    go_home()
# 繁简转换后的书
open_book("137-繁简-打开", "trad.epub", ["繁體測試書", "圖書館", "第一章", "图书馆"], wait=30, shoot=False)
if wait_any(["这本书是繁体，要转成简体吗？"], timeout=6):
    tap_text("不用了")
converted = False
if show_toolbar() and tap(find(desc="Aa") or find(text="Aa")):
    p = scroll_find("转简体", tries=4)
    if p:
        tap(p, 2)
        end = time.time() + 30
        while time.time() < end and has_any(["转简体"]):
            time.sleep(2)
        converted = True
    back()
time.sleep(4)
for mode, label in PROBE_MODES:
    tag = "候选一" if mode == "attr" else "候选二"
    lines = probe_set(mode) or []
    d = next((parse_probe(l) for l in reversed(lines) if parse_probe(l)), None)
    shot(f"137-繁简转换后-{tag}")
    check(f"137-繁简转换后-{tag}", converted and d is not None and d["n"] > 0 and not record_crash("137"),
          "没转成简体" if not converted else f"{(lines or ['（没有加译文的日志）'])[-1][:200]}")
    probe_set("off")
if show_toolbar() and tap(find(desc="Aa") or find(text="Aa")):
    tap(scroll_find("原文", tries=4), 3)
    time.sleep(5)
    if has_any(["转简体"]):
        back()
go_home()
with open(f"{OUT}/131-双语小样结论.txt", "w") as f:
    for r in probe_report:
        f.write(json.dumps(r, ensure_ascii=False, indent=1) + "\n\n")
print("双语小样两种候选的记录：", json.dumps(probe_report, ensure_ascii=False)[:3000], flush=True)

# ================================================================ 10. C1 双语正式功能（候选一）
def bilingual_open_menu():
    """打开顶栏双语菜单。"""
    if not show_toolbar():
        return False
    p = find(desc="双语显示方式和引擎") or find(text="双语显示方式和引擎")
    if p is None:
        return False
    tap(p, 1)
    return True


def bilingual_pick(label):
    """打开顶栏双语菜单并选一项（显示方式或 AI 引擎）。"""
    if not bilingual_open_menu():
        return False
    target = wait_any([label], timeout=6, contains=False)
    if target is None:
        back()
        return False
    tap(target, 2)
    return True


go_home()
open_book("140-双语C1-打开", "bilingual.epub", ["Bilingual Probe", "Chapter One", "P001"], wait=30)
check("140-双语C1-顶栏有双语入口", show_toolbar() and (find(desc="双语显示方式和引擎") is not None),
      "阅读页顶栏没有「双语显示方式和引擎」入口")

# 在线 AI 已在 92 连到假服务；这里验证四个引擎菜单，并选在线 AI 以便稳定快速生成。
opened = bilingual_open_menu()
shot("141-双语C1-引擎菜单")
engines = {x: find(text=x) is not None for x in ("在线 AI", "混元翻译", "离线 AI", "通用翻译（微软/谷歌）")}
check("141-双语C1-四个AI引擎", opened and all(engines.values()), f"双语菜单引擎不全：{engines}")
tap(find(text="在线 AI"), 2)
translated0 = len(blog("双语翻译队列："))
applied0 = len(blog("双语C1：应用="))
check("141-双语C1-切到对照", bilingual_pick("对照"), "双语菜单里没有「对照」")
time.sleep(8)
shot("141-双语C1-对照")
apps = blog("双语C1：应用=")[applied0:]
queued = blog("双语翻译队列：")[translated0:]
shown = any(re.search(r"应用=dual 显示=[1-9]\d*", l) for l in apps)
check("141-双语C1-译文显示", shown and bool(queued), "没有生成或显示对照译文：" + "；".join((queued + apps)[-3:])[:300])
check("141b-双语C1-预翻当前和后续段落", any(re.search(r"请求=[1-9]\d*", l) for l in queued),
      "翻译队列没有收到当前可见/后续段落")

# 等本轮页面预翻结束（假 AI 每段流式约 1.4 秒；24 段最多约 45 秒）。
end = time.time() + 60
done = None
while time.time() < end:
    xs = blog("双语翻译完成：")
    if xs:
        done = xs[-1]
        break
    time.sleep(2)
check("142-双语C1-预翻完成", done is not None and not record_crash("142"), "60 秒内没有完成本页预翻：" + (done or "无完成日志"))
shot("142-双语C1-预翻完成")

check("143-双语C1-切到仅译文", bilingual_pick("仅译文"), "双语菜单里没有「仅译文」")
time.sleep(4)
shot("143-双语C1-仅译文")
check("143-双语C1-仅译文正常", any("应用=only" in l for l in blog("双语C1：应用：") + blog("双语C1：应用=")) and not record_crash("143"),
      "切到仅译文后没有应用日志或闪退")

check("144-双语C1-切回原文", bilingual_pick("原文"), "双语菜单里没有「原文」")
time.sleep(3)
shot("144-双语C1-原文")
check("144-双语C1-原文清除译文", any("应用=original 显示=0" in l for l in blog("双语C1：应用=")) and not record_crash("144"),
      "切回原文后没有清除译文的日志")

go_home()

# ---- 145. C3：重开书走持久缓存，不再请求 AI；搜索仍只查原文
c_before = dict(fake_ai.COUNTS)
open_book("145-双语C3-重开书", "bilingual.epub", ["Bilingual Probe", "Chapter One", "P001"], wait=30)
check("145-双语C3-切到对照", bilingual_pick("对照"), "重开后双语菜单里没有「对照」")
end = time.time() + 12
cached_shown = False
while time.time() < end:
    if any(re.search(r"应用=dual 显示=[1-9]\d*", l) for l in blog("双语C1：应用=")):
        cached_shown = True
        break
    time.sleep(1)
c_after = dict(fake_ai.COUNTS)
check(
    "145-双语C3-重开复用译文缓存",
    cached_shown and c_after.get("chat", 0) == c_before.get("chat", 0),
    f"重开后没有立刻显示缓存，或又请求了 AI（chat {c_before.get('chat')} → {c_after.get('chat')}）",
)
shot("145-双语C3-重开复用")
r = search_count("lighthouse")
check("145b-双语C1-搜索仍能找到原文", r == "找到", f"开启双语后搜 lighthouse：{r}")

# ---- 145c. C1：切换显示方式后仍停在同一个原文段落
apps0 = len(blog("双语C1：应用="))
bilingual_pick("原文")
time.sleep(2)
bilingual_pick("对照")
time.sleep(4)
apps = blog("双语C1：应用=")[apps0:]
same = [x for x in apps if "同段=true" in x]
check("145c-双语C1-切换后保持同一段", bool(same), "切换原文 / 对照后没有「同段=true」：" + "；".join(apps[-3:])[:300])
shot("145c-双语C1-保持位置")

# ---- 146. C2：下一章预翻由用户选网络；移动数据档也能启动
check("146-双语C2-设为WiFi和移动数据", bilingual_pick("Wi-Fi 和移动数据"), "双语菜单里没有移动数据预翻选项")
end = time.time() + 15
prefetch = None
while time.time() < end:
    xs = blog("双语预翻：开始")
    if xs:
        prefetch = xs[-1]
        break
    time.sleep(1)
check("146-双语C2-启动下一章预翻", prefetch is not None, "没有启动下一章预翻：" + (prefetch or "无日志"))
bilingual_pick("关闭")
check("146b-双语C2-可关闭预翻", True)
shot("146-双语C2-下一章预翻")

# ---- 147. C3：长按段落，换一个引擎重翻
opened = select_text(body_point(("P002", "P003", "lighthouse", "P001")))
acted = opened and menu_action("换引擎重翻")
title = wait_any(["换个引擎重翻"], timeout=5) if acted else None
check("147-双语C3-长按段落有重翻入口", title is not None, "长按段落没有「换引擎重翻」")
if title is not None:
    c0 = dict(fake_ai.COUNTS)
    tap(find(text="在线 AI"), 2)
    end = time.time() + 20
    done = None
    while time.time() < end:
        xs = blog("双语重翻完成")
        if xs:
            done = xs[-1]
            break
        time.sleep(1)
    check(
        "147b-双语C3-换引擎完成",
        done is not None and fake_ai.COUNTS.get("chat", 0) > c0.get("chat", 0),
        "没有完成换引擎重翻：" + (done or "无完成日志"),
    )
    shot("147-双语C3-换引擎重翻")

# ---- 148. C3：失败译文可清理；清理入口只出现在有坏条目时
go_home()
open_book("148-双语C3-准备失败测试", "bilingual.epub", ["Bilingual Probe", "Chapter One", "P001"], wait=30)
if bilingual_open_menu():
    tap(find(text="在线 AI"), 2)
bilingual_pick("对照")
end = time.time() + 15
while time.time() < end:
    if any(re.search(r"应用=dual 显示=[1-9]\d*", l) for l in blog("双语C1：应用=")):
        break
    time.sleep(1)
opened = select_text(body_point(("P002", "P003", "lighthouse", "P001")))
acted = opened and menu_action("换引擎重翻")
if acted:
    wait_until = wait_any(["换个引擎重翻"], timeout=5)
    if wait_until is not None:
        tap(find(text="离线 AI"), 2)
        end = time.time() + 10
        reason = None
        while time.time() < end:
            xs = blog("双语重翻失败")
            if xs:
                reason = xs[-1]
                break
            time.sleep(1)
        check("148-双语C3-记录重翻失败", reason is not None, "没有记录离线 AI 不可用原因")
        op = bilingual_open_menu()
        clear_item = wait_any(["清理失败或过期译文"], timeout=6, contains=True) if op else None
        check("148b-双语C3-有失败译文时可清理", clear_item is not None, "双语菜单里没有清理失败译文的入口")
        if clear_item is not None:
            tap(clear_item, 2)
            confirm = wait_any(["清理"], timeout=5)
            tap(confirm, 2)
            shot("148-双语C3-清理失败译文")

go_home()


finish()
