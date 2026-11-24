#!/usr/bin/env python3
"""
BookNext（阅读器）虚拟手机冒烟测试（GitHub Actions，Android 14 模拟器）。
工具函数照搬 BookNext Cloud 的 smoke.py（adb / find / tap / wait_for / check / finish …）。

P1 起（已断开旧云盘）检查：
1. 正式版（混淆，只有打了正式版时才测）：安装、启动，直接进书架、不闪退
2. 测试版：启动直接进书架（不能再出现欢迎页 / 登录页）→ 空书架提示 → 抽屉（不能再有云盘、网上书库、本地文件、登录）
   → 设置（不能再有服务器地址）→ 最近阅读 → 我的分类 → 夜间 → 大字体 → 横屏
每一步截图到 smoke-out/，任何一步闪退都判失败。P2 起加示例书的导入和阅读检查。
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
        with open(f"{OUT}/crash.txt", "w") as f:
            f.write(c)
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


SHELF = ["我的书架"]
OLD = ["登录我的云端书库", "离线模式", "服务器地址", "访问密钥"]

# ---------------------------------------------------------------- 0. 模拟器准备
adb("shell", "settings", "put", "global", "hide_error_dialogs", "1")
time.sleep(20)

# ---------------------------------------------------------------- 1. 正式版（混淆）：能启动到书架（只有打了正式版时才测）
if os.path.exists("out/BookNext.apk"):
    print(adb("install", "-r", "out/BookNext.apk", timeout=240))
    adb("logcat", "-c")
    adb("shell", "am", "start", "-W", "-n", f"{PKG}/.MainActivity")
    check("00-正式版-启动", wait_any(SHELF, timeout=45) is not None, fatal=True)
    if failures:
        finish()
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

finish()
