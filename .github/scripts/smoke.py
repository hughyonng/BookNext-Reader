#!/usr/bin/env python3
"""
BookNext（阅读器）虚拟手机冒烟测试（GitHub Actions，Android 14 模拟器）。
工具函数照搬 BookNext Cloud 的 smoke.py（adb / find / tap / wait_for / check / finish …）。

P1 起（已断开旧云盘）检查：
1. 正式版（混淆，只有打了正式版时才测）：安装、启动，直接进书架、不闪退
2. 测试版：启动直接进书架（不能再出现欢迎页 / 登录页）→ 空书架提示 → 抽屉（不能再有云盘、网上书库、本地文件、登录）
   → 设置（不能再有服务器地址）→ 最近阅读 → 我的分类 → 夜间 → 大字体 → 横屏
3. P2：把示例书（EPUB / PDF / TXT / MOBI，make_samples.py 生成）放进测试版的私有目录，用 debug_import_name 触发
   「导入 → 直接进入阅读器」，每本都检查不闪退、没有报错文字、进了阅读器；再导入一次 EPUB 检查不重复；
   最后切到列表视图核对书架上的书名。真实的「用其他应用打开」（content://）要在真机上配合 BookNext Cloud 测。
4. P3：在 EPUB 阅读器里依次打开 目录 / 书签 / 字体设置 / 阅读设置 / 背景 / 翻译设置 / 朗读面板 / 朗读设置 / 夜间，都不能闪退。
每一步截图到 smoke-out/，任何一步闪退都判失败。
"""
import html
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


def adb(*args, inp=None, timeout=60):
    try:
        r = subprocess.run(["adb", *args], capture_output=True, input=inp, timeout=timeout)
        return r.stdout.decode(errors="replace")
    except subprocess.TimeoutExpired:
        return ""


def crash_log():
    c = adb("logcat", "-d", "-b", "crash")
    return c if PKG in c else ""


def shot(name):
    data = subprocess.run(["adb", "exec-out", "screencap", "-p"], capture_output=True, timeout=30).stdout
    with open(f"{OUT}/{name}.png", "wb") as f:
        f.write(data)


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


def find(text=None, desc=None, contains=False, rid=None):
    root = dump()
    if root is None:
        return None
    for n in root.iter("node"):
        t, d, r = n.get("text", ""), n.get("content-desc", ""), n.get("resource-id", "")
        hit = False
        if text is not None:
            hit = (text in t) if contains else (t == text)
        if not hit and desc is not None:
            hit = (desc in d) if contains else (d == desc)
        if not hit and rid is not None:
            hit = r == rid or r.endswith(":id/" + rid)
        if hit:
            x1, y1, x2, y2 = map(int, re.findall(r"\d+", n.get("bounds", "[0,0][0,0]")))
            return ((x1 + x2) // 2, (y1 + y2) // 2)
    return None


def dismiss_system_dialogs():
    """GitHub 的模拟器负载高时，系统自己会弹「Process system isn't responding」，挡住 App：点「Wait」关掉"""
    root = dump()
    if root is None:
        return False
    texts = [n.get("text", "") for n in root.iter("node")]
    if any("isn't responding" in t or "没有响应" in t or "has stopped" in t for t in texts):
        for label in ("Wait", "等待", "Close app", "关闭应用"):
            for n in root.iter("node"):
                if n.get("text", "") == label:
                    x1, y1, x2, y2 = map(int, re.findall(r"\d+", n.get("bounds", "[0,0][0,0]")))
                    adb("shell", "input", "tap", str((x1 + x2) // 2), str((y1 + y2) // 2))
                    notes.append("关掉了一个系统弹窗（模拟器自身卡顿）")
                    time.sleep(2)
                    return True
    return False


def wait_for(timeout=25, **kw):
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


def tap(p):
    adb("shell", "input", "tap", str(p[0]), str(p[1]))
    time.sleep(1.5)


def long_press(p):
    adb("shell", "input", "swipe", str(p[0]), str(p[1]), str(p[0]), str(p[1]), "1000")
    time.sleep(1.5)


def swipe(x1, y1, x2, y2, ms=400):
    adb("shell", "input", "swipe", str(x1), str(y1), str(x2), str(y2), str(ms))
    time.sleep(1.5)


def scroll_to(text, tries=6):
    """在可滚动页面里往下找某个文字"""
    for _ in range(tries):
        p = find(text=text)
        if p:
            return p
        swipe(540, 1700, 540, 700)
    return find(text=text)


def back():
    adb("shell", "input", "keyevent", "4")
    time.sleep(1.2)


def check(name, ok, fatal=False):
    c = crash_log()
    shot(name)
    if c:
        failures.append(f"{name}：App 闪退")
        with open(f"{OUT}/crash.txt", "a") as f:
            f.write(f"===== {name}\n{c}\n")
        # 记下来以后清掉，免得后面每一步都把同一次闪退再算一遍
        adb("logcat", "-b", "crash", "-c")
        return False
    if not ok:
        (failures if fatal else warnings).append(f"{name}：没有找到预期的界面")
    else:
        notes.append(f"{name}：通过")
    return ok


def finish():
    adb("logcat", "-d") and open(f"{OUT}/logcat.txt", "w").write(adb("logcat", "-d", timeout=120))
    print("\n".join(notes))
    if warnings:
        print("警告：\n  " + "\n  ".join(warnings))
    if failures:
        print("失败：\n  " + "\n  ".join(failures))
        c = crash_log()
        if c:
            print(c[-6000:])
        sys.exit(1)
    print("虚拟手机测试全部通过")
    sys.exit(0)


def wait_any(texts, timeout=25, contains=False):
    """等一组文字中的任意一个出现"""
    end = time.time() + timeout
    while time.time() < end:
        for t in texts:
            p = find(text=t, contains=contains)
            if p:
                return p
        if crash_log():
            return None
        dismiss_system_dialogs()
        time.sleep(1)
    return None


def absent(name, texts):
    """这些文字都不应该出现在当前界面上，出现了就判失败"""
    found = [t for t in texts if find(text=t, contains=True)]
    if found:
        failures.append(f"{name}：不应该再出现 {found}")
        shot(name + "-不应出现")
    return not found


def open_drawer():
    m = find(desc="菜单")
    if not m:
        return False
    tap(m)
    return wait_for(text="设置", timeout=6) is not None


def drawer_go(label):
    if not open_drawer():
        return False
    p = find(text=label)
    if not p:
        back()
        return False
    tap(p)
    return True


def view_via_media(step, name, title, mime="application/epub+zip"):
    """真正走「用其他应用打开」：把书放进手机的「下载」目录，拿到 content:// 地址后用 VIEW 打开。
    虚拟手机上这条路不一定走得通（shell 能不能读媒体库因系统而异），走不通只记警告；闪退照样判失败。"""
    remote = f"/sdcard/Download/{name}"
    adb("push", f"samples/{name}", remote)
    # 让媒体库收录这个文件（不同系统版本做法不同，都试一下）
    adb("shell", "am", "broadcast", "-a", "android.intent.action.MEDIA_SCANNER_SCAN_FILE", "-d", f"file://{remote}")
    uri, out = None, ""
    for _ in range(5):
        time.sleep(3)
        for coll in ("downloads", "file"):
            out = adb("shell", f"content query --uri content://media/external/{coll} --projection _id --where \"_display_name='{name}'\"")
            m = re.search(r"_id=(\d+)", out)
            if m:
                uri = f"content://media/external/{coll}/{m.group(1)}"
                break
        if uri:
            break
    if not uri:
        warnings.append(f"{step}：媒体库里查不到 {name}（{out.strip()[:80]}），跳过")
        return
    adb("logcat", "-c")
    adb("shell", "am", "start", "-a", "android.intent.action.VIEW", "-t", mime, "-d", uri,
        "--grant-read-uri-permission", "-n", f"{PKG}/.MainActivity")
    got = wait_for(text=title, contains=True, timeout=30)
    check(step, got is not None)


SHELF = ["我的书架"]
OLD = ["登录我的云端书库", "离线模式", "服务器地址", "访问密钥"]

# ---------------------------------------------------------------- 0. 模拟器准备
adb("shell", "settings", "put", "global", "hide_error_dialogs", "1")
# 阅读器会进入全屏，系统第一次会弹「Viewing full screen」提示，挡住返回键：直接标记为已确认
adb("shell", "settings", "put", "secure", "immersive_mode_confirmations", "confirmed")
time.sleep(20)

# ---------------------------------------------------------------- 1. 正式版（混淆）：能启动到书架（只有打了正式版时才测）
if os.path.exists("out/BookNext.apk"):
    print(adb("install", "-r", "out/BookNext.apk", timeout=240))
    adb("logcat", "-c")
    adb("shell", "am", "start", "-W", "-n", f"{PKG}/.MainActivity")
    check("00-正式版-启动", wait_any(SHELF, timeout=45) is not None, fatal=True)
    if failures:
        finish()
    # 混淆后的正式版也要能真正打开书（Readium / 文件导入有没有被混淆坏）
    view_via_media("00b-正式版-用其他应用打开EPUB", "sample.epub", "测试电子书")
    back()
    view_via_media("00c-正式版-用其他应用打开MOBI", "sample.mobi", "测试MOBI", "application/x-mobipocket-ebook")
    adb("uninstall", PKG)
else:
    notes.append("00-正式版：这次没打正式版，跳过")

# ---------------------------------------------------------------- 2. 测试版：逐页点开
print(adb("install", "-r", "-g", "debug/BookNext-debug.apk", timeout=240))
adb("logcat", "-c")
adb("shell", "am", "start", "-W", "-n", f"{PKG}/.MainActivity")
check("01-启动直接进书架", wait_any(SHELF, timeout=45) is not None, fatal=True)
if failures:
    finish()
absent("01-启动直接进书架", OLD)
check("02-空书架提示", find(text="书架还是空的", contains=True) is not None)

ok = open_drawer()
check("03-抽屉", ok)
if ok:
    absent("03-抽屉", ["我的云盘", "网上书库", "本地文件", "未登录", "已登录"])
    back()

if drawer_go("设置"):
    check("04-设置", wait_for(text="界面字体", timeout=8) is not None)
    absent("04-设置", OLD + ["退出登录"])
    back()
else:
    warnings.append("04-设置：抽屉里没有「设置」")

if drawer_go("最近阅读"):
    check("05-最近阅读", wait_for(text="阅读统计", timeout=8) is not None)
if drawer_go("我的分类"):
    check("06-我的分类", wait_any(["还没有分类", "新建文件夹"], timeout=8) is not None)
drawer_go("我的书架")
check("06b-回到书架", wait_any(SHELF, timeout=8) is not None)

if open_drawer():
    n = find(text="夜间")
    if n:
        tap(n)
        back()
        check("07-夜间模式书架", wait_any(SHELF, timeout=8) is not None)
        if open_drawer():
            d = find(text="日间")
            if d:
                tap(d)
            back()
    else:
        back()

adb("shell", "settings", "put", "system", "font_scale", "1.3")
time.sleep(4)
check("08-大字体", wait_any(SHELF, timeout=12) is not None)
absent("08-大字体", OLD)
adb("shell", "settings", "put", "system", "font_scale", "1.0")
time.sleep(3)

adb("shell", "settings", "put", "system", "accelerometer_rotation", "0")
adb("shell", "settings", "put", "system", "user_rotation", "1")
time.sleep(5)
check("09-横屏", wait_any(SHELF, timeout=12) is not None)
adb("shell", "settings", "put", "system", "user_rotation", "0")
time.sleep(3)

# ---------------------------------------------------------------- 3. P2：导入与阅读
DEBUG_DIR = f"/data/data/{PKG}/files/debug_import"
ERR_WORDS = ["失败", "找不到这本书", "不支持", "暂不", "无法打开", "DRM", "出错"]
SAMPLES = [("10-导入EPUB", "sample.epub", "测试电子书"), ("11-导入PDF", "pdfsample.pdf", "pdfsample"),
           ("12-导入TXT", "txtsample.txt", "txtsample"), ("13-导入MOBI", "sample.mobi", "测试MOBI")]


def put_sample(name):
    """把示例书写进测试版的私有目录；写完核对大小，不对就重试（exec-in 偶尔会没写进去）"""
    data = open(f"samples/{name}", "rb").read()
    target = f"{DEBUG_DIR}/{name}"

    def size_ok():
        out = adb("shell", f"run-as {PKG} stat -c %s {target}").strip()
        return out == str(len(data))

    for _ in range(4):
        adb("exec-in", f"run-as {PKG} sh -c 'mkdir -p {DEBUG_DIR} && cat > {target}'", inp=data)
        time.sleep(1)
        if size_ok():
            return True
        # 另一种写法：先推到 /data/local/tmp 再用 run-as 复制
        adb("push", f"samples/{name}", f"/data/local/tmp/{name}")
        adb("shell", "chmod", "644", f"/data/local/tmp/{name}")
        adb("shell", f"run-as {PKG} sh -c 'mkdir -p {DEBUG_DIR} && cp /data/local/tmp/{name} {target}'")
        time.sleep(1)
        if size_ok():
            return True
        time.sleep(2)
    warnings.append(f"示例书 {name} 没能放进 App 的目录")
    return False


def back_to_shelf():
    for _ in range(4):
        if find(text="我的书架"):
            return True
        back()
        time.sleep(1)
    return find(text="我的书架") is not None


def import_and_read(step, name, title):
    put_sample(name)
    adb("shell", "am", "start", "-n", f"{PKG}/.MainActivity", "--es", "debug_import_name", name)
    # 等阅读器顶栏出现这本书的书名（最多 25 秒）；第一次打开 MOBI 要先转换，稍慢
    got = wait_for(text=title, contains=True, timeout=25)
    time.sleep(3)
    dismiss_system_dialogs()
    c = crash_log()
    shot(step)
    if c:
        failures.append(f"{step}：App 闪退")
        with open(f"{OUT}/crash.txt", "a") as f:
            f.write(f"===== {step}\n{c}\n")
        adb("logcat", "-b", "crash", "-c")
        return False
    root = dump()
    texts = [n.get("text", "") for n in root.iter("node")] if root is not None else []
    errs = [t for t in texts if any(w in t for w in ERR_WORDS)]
    if errs:
        failures.append(f"{step}：阅读器报错 {errs[:2]}")
        return False
    if find(text="我的书架"):
        failures.append(f"{step}：导入后没有进入阅读器")
        return False
    if got is None:
        failures.append(f"{step}：阅读器里没有显示「{title}」（可能还停在上一本书）")
        return False
    notes.append(f"{step}：通过")
    return True


for step, name, title in SAMPLES:
    import_and_read(step, name, title)
    if not back_to_shelf():
        warnings.append(f"{step}：返回后没有回到书架")
        adb("shell", "am", "start", "-n", f"{PKG}/.MainActivity")
        time.sleep(3)

# 同一本再导入一次：不应该多出一本
import_and_read("14-再次导入EPUB", "sample.epub", "测试电子书")

# ---------------------------------------------------------------- 4. P3：阅读器里的各个工具（都要能打开、不闪退）
def reader_open():
    """确认还在 EPUB 阅读器里；被退回书架就重新打开"""
    if find(text="我的书架"):
        adb("shell", "am", "start", "-n", f"{PKG}/.MainActivity", "--es", "debug_import_name", "sample.epub")
        wait_for(text="测试电子书", contains=True, timeout=20)
        time.sleep(2)


def show_toolbar():
    for _ in range(3):
        if find(desc="更多"):
            return True
        adb("shell", "input", "tap", "540", "1250")  # 点屏幕中间呼出工具栏
        time.sleep(1.5)
    return find(desc="更多") is not None


def tool(step, label, expect=None):
    reader_open()
    if not show_toolbar():
        warnings.append(f"{step}：呼不出阅读器工具栏")
        shot(step)
        return
    tap(find(desc="更多"))
    it = wait_for(text=label, timeout=5)
    if not it:
        warnings.append(f"{step}：更多菜单里没有「{label}」")
        back()
        return
    tap(it)
    ok = True if expect is None else wait_for(text=expect, contains=True, timeout=6) is not None
    check(step, ok)
    back()
    time.sleep(1)


tool("20-目录", "目录", "第一章")
tool("21-书签", "书签")
tool("22-字体设置", "字体设置", "文字大小")
tool("23-阅读设置", "阅读设置")
tool("24-背景", "背景")
tool("25-翻译设置", "翻译设置", "目标语言")

reader_open()
if show_toolbar():
    r = find(text="朗读")
    if r:
        tap(r)
        check("26-朗读面板", wait_for(text="语速", timeout=6) is not None)
        st = find(desc="设置")
        if st:
            tap(st)
            check("27-朗读设置", wait_for(text="打开系统朗读设置", timeout=6) is not None)
            c = find(text="关闭")
            if c:
                tap(c)
        sp_ = find(desc="停止")
        if sp_:
            tap(sp_)
    else:
        warnings.append("26-朗读面板：工具栏上没有「朗读」")

reader_open()
if show_toolbar():
    n = find(text="夜间")
    if n:
        tap(n)
        time.sleep(1.5)
        check("28-阅读器夜间", find(text="日间") is not None or find(desc="更多") is not None)
        d = find(text="日间")
        if d:
            tap(d)

back_to_shelf()

# 列表视图核对书名（网格视图只显示封面）
m = find(desc="布局")
if m:
    tap(m)
    l = wait_for(text="列表", timeout=6)
    if l:
        tap(l)
    time.sleep(2)
    shot("15-书架列表")
    root = dump()
    titles = [n.get("text", "") for n in root.iter("node")] if root is not None else []
    before = len(failures)
    for want in ["测试电子书", "测试MOBI", "pdfsample", "txtsample"]:
        if not any(want in t for t in titles):
            failures.append(f"15-书架列表：没找到「{want}」")
    dup = sum(1 for t in titles if t == "测试电子书")
    if dup > 1:
        failures.append(f"15-书架列表：「测试电子书」重复了 {dup} 次")
    if len(failures) == before:
        notes.append("15-书架列表：4 本书都在，没有重复")
else:
    warnings.append("15-书架列表：找不到布局按钮")

# 真实的「用其他应用打开」（content://）
back_to_shelf()
view_via_media("16-用其他应用打开TXT", "txtsample.txt", "txtsample", "text/plain")

finish()
