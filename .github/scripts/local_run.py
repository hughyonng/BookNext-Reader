#!/usr/bin/env python3
"""
本机虚拟手机测试（用户电脑上跑，和 GitHub Actions 的 emulator 作业用同一个 smoke.py）。
由仓库根目录的「本机测试.bat」调用，平时不用直接运行。

做的事：
  1. 检查 / 补齐 Android SDK 组件（G:\\Android\\Sdk）：命令行工具、platform-tools、模拟器、Android 14 系统镜像
  2. 第一次运行时建一台和 GitHub 一样的虚拟手机（pixel_6、Android 14、google_apis、x86_64），放在 G:\\Android\\avd
  3. 启动虚拟手机（有窗口，可以看着它点），关动画，卸掉上次装的 App，清掉上次留下的图片和下载
  4. 在 apk\\local\\<时间>\\ 里生成示例书，用 apk\\local\\debug\\BookNext-debug.apk（GitHub 上编译好的测试版）跑 smoke.py
  5. 结果都在 apk\\local\\<时间>\\：progress.log（每测完一项就写一行）、smoke-out\\（截图、界面树、logcat、summary）、
     status.json（running / finished、开始结束时间、通过 / 警告 / 失败数）；apk\\local\\latest.txt 记着最新一次的文件夹

AI 助手直接读这些文件看结果，不用下载。
"""
import glob
import json
import os
import re
import shutil
import subprocess
import sys
import time
import urllib.request
import zipfile
from datetime import datetime

BUILD_TOOLS = r"G:\code\android-build"
SDK = os.environ.get("ANDROID_SDK_ROOT") or r"C:\Users\hyonn\AppData\Local\Android\Sdk"
CMDLINE_TOOLS = os.path.join(SDK, "cmdline-tools", "latest", "bin")
JAVA_HOME = os.path.join(BUILD_TOOLS, "jdk", "jdk-21.0.2+13")
AVD_HOME = r"C:\Users\hyonn\.android\avd"
AVD = "BN_pixel6_api37"
IMAGE = "system-images;android-37.0;google_apis_playstore;x86_64"
PKG = "com.booknext.app"
DEVICE = ""

REPO = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
SCRIPTS = os.path.join(REPO, ".github", "scripts")
LOCAL = os.path.join(REPO, "apk", "local")
DEBUG_APK = os.path.join(LOCAL, "debug", "BookNext-debug.apk")
RELEASE_TEST_APK = os.path.join(LOCAL, "release", "BookNext-x86_64.apk")
SETUP_LOG = os.path.join(LOCAL, "setup.log")

ADB = os.path.join(SDK, "platform-tools", "adb.exe")
EMU = os.path.join(SDK, "emulator", "emulator.exe")
SDKMANAGER = os.path.join(CMDLINE_TOOLS, "sdkmanager.bat")
AVDMANAGER = os.path.join(CMDLINE_TOOLS, "avdmanager.bat")

os.makedirs(LOCAL, exist_ok=True)


def log(msg):
    line = f"{datetime.now():%H:%M:%S} {msg}"
    print(line, flush=True)
    with open(SETUP_LOG, "a", encoding="utf-8") as f:
        f.write(line + "\n")


def env():
    e = dict(os.environ)
    e["ANDROID_HOME"] = SDK
    e["ANDROID_SDK_ROOT"] = SDK
    e["ANDROID_AVD_HOME"] = AVD_HOME
    e["JAVA_HOME"] = JAVA_HOME
    e["PATH"] = os.pathsep.join([os.path.join(SDK, "platform-tools"), os.path.join(SDK, "emulator"),
                                 os.path.join(JAVA_HOME, "bin"), e.get("PATH", "")])
    e["PYTHONUTF8"] = "1"
    e["PYTHONIOENCODING"] = "utf-8"
    e["FAKE_AI_HOST"] = "127.0.0.1"
    if DEVICE:
        e["ANDROID_SERIAL"] = DEVICE
    return e


def run(cmd, inp=None, timeout=3600, check=False):
    r = subprocess.run(cmd, input=inp, capture_output=True, text=True, encoding="utf-8", errors="replace",
                       timeout=timeout, env=env(), shell=False)
    out = (r.stdout or "") + (r.stderr or "")
    if check and r.returncode != 0:
        log(f"命令失败（{r.returncode}）：{' '.join(cmd)}\n{out[-3000:]}")
        sys.exit(1)
    return r.returncode, out


def run_bat(args, inp=None, timeout=3600):
    """运行 sdkmanager.bat / avdmanager.bat：cmd 会把没加引号的分号当成参数分隔符，
    system-images;android-34;google_apis;x86_64 会被拆成 4 个（10:34 第一次运行就是这样失败的），所以每个参数都加引号"""
    line = " ".join('"%s"' % a for a in args)
    r = subprocess.run(line, input=inp, capture_output=True, text=True, encoding="utf-8", errors="replace",
                       timeout=timeout, env=env(), shell=True)
    return r.returncode, (r.stdout or "") + (r.stderr or "")


def adb(*args, timeout=60):
    try:
        return run([ADB, *args], timeout=timeout)[1]
    except subprocess.TimeoutExpired:
        return ""


def fail(msg):
    log("【停下】" + msg)
    with open(os.path.join(LOCAL, "setup-error.txt"), "w", encoding="utf-8") as f:
        f.write(f"{datetime.now():%Y-%m-%d %H:%M:%S}\n{msg}\n")
    pause()
    sys.exit(1)


def pause():
    if sys.stdin.isatty() and os.environ.get("BOOKNEXT_NONINTERACTIVE") != "1":
        input("\n按回车关闭窗口……")


# ---------------------------------------------------------------- 1. SDK 组件
def install_cmdline_tools():
    """没有命令行工具时，从谷歌的软件源找到 Windows 版下载地址，下载解压到 cmdline-tools\\latest"""
    log("没有找到 Android 命令行工具，开始下载（约 150 MB）……")
    xml = urllib.request.urlopen("https://dl.google.com/android/repository/repository2-3.xml", timeout=60).read().decode()
    pkg = re.search(r'<remotePackage path="cmdline-tools;latest">(.*?)</remotePackage>', xml, re.S)
    if not pkg:
        fail("谷歌软件源里没找到 cmdline-tools;latest")
    url = None
    for a in re.finditer(r"<archive>(.*?)</archive>", pkg.group(1), re.S):
        if "<host-os>windows</host-os>" in a.group(1):
            url = re.search(r"<url>(.*?)</url>", a.group(1)).group(1)
    if not url:
        fail("没找到 Windows 版命令行工具的下载地址")
    url = "https://dl.google.com/android/repository/" + url
    tmp = os.path.join(LOCAL, "cmdline-tools.zip")
    log("下载 " + url)
    urllib.request.urlretrieve(url, tmp)
    dst = os.path.join(SDK, "cmdline-tools")
    os.makedirs(dst, exist_ok=True)
    with zipfile.ZipFile(tmp) as z:
        z.extractall(dst)
    # 压缩包里是 cmdline-tools\\...，要改名成 latest
    src = os.path.join(dst, "cmdline-tools")
    latest = os.path.join(dst, "latest")
    if os.path.exists(latest):
        shutil.rmtree(latest)
    os.rename(src, latest)
    os.remove(tmp)
    log("命令行工具已装好")


def ensure_sdk():
    if not os.path.isdir(SDK):
        fail(f"找不到 Android SDK：{SDK}。请在 Android Studio 的 SDK Manager 里确认位置")
    if not os.path.exists(os.path.join(JAVA_HOME, "bin", "java.exe")):
        fail(f"找不到 Android Studio 自带的 Java：{JAVA_HOME}")
    if not os.path.exists(SDKMANAGER):
        install_cmdline_tools()
    need = []
    if not os.path.exists(ADB):
        need.append("platform-tools")
    if not os.path.exists(EMU):
        need.append("emulator")
    img_dir = os.path.join(SDK, *IMAGE.split(";"))
    if not os.path.isdir(img_dir):
        need.append(IMAGE)
    if need:
        log("要下载的组件：" + "、".join(need) + "（系统镜像约 1.5 GB，第一次要等十几分钟）")
        run_bat([SDKMANAGER, f"--sdk_root={SDK}", "--licenses"], inp="y\n" * 30, timeout=600)
        code, out = run_bat([SDKMANAGER, f"--sdk_root={SDK}", "--install", *need], inp="y\n" * 30, timeout=7200)
        log(out[-2500:])
        if code != 0:
            fail("下载 SDK 组件失败，详见 setup.log")
    # 不能只看退出码（第一次运行时包名被拆开，退出码却是 0）：逐个确认文件真的在
    missing = [n for n, ok in [("platform-tools", os.path.exists(ADB)), ("emulator", os.path.exists(EMU)),
                               (IMAGE, os.path.exists(os.path.join(img_dir, "system.img")))] if not ok]
    if missing:
        fail("这些组件还是没有装上：" + "、".join(missing) + "（详见 setup.log）")
    log("SDK 组件齐全")


# ---------------------------------------------------------------- 2. 虚拟手机
def ensure_avd():
    os.makedirs(AVD_HOME, exist_ok=True)
    ini = os.path.join(AVD_HOME, AVD + ".avd", "config.ini")
    if not os.path.exists(ini):
        log(f"新建虚拟手机 {AVD}（pixel_6、Android 14、google_apis、x86_64）")
        code, out = run_bat([AVDMANAGER, "create", "avd", "-n", AVD, "-k", IMAGE, "-d", "pixel_6", "--force"], inp="no\n", timeout=600)
        log(out[-1500:])
        if code != 0 or not os.path.exists(ini):
            fail("新建虚拟手机失败，详见 setup.log")
    # 和 GitHub 上尽量一样；内存 3 GB（用户电脑 16 GB，平时已用 12 GB 左右）；用屏幕键盘（keyboard_shown 靠它判断）
    want = {"hw.ramSize": "3072", "disk.dataPartition.size": "6G", "hw.keyboard": "no", "hw.gpu.enabled": "yes",
            "hw.gpu.mode": "auto", "showDeviceFrame": "no", "hw.audioInput": "no", "hw.camera.back": "none", "hw.camera.front": "none"}
    lines = open(ini, encoding="utf-8").read().splitlines()
    seen = set()
    for i, l in enumerate(lines):
        k = l.split("=", 1)[0].strip()
        if k in want:
            lines[i] = f"{k}={want[k]}"
            seen.add(k)
    lines += [f"{k}={v}" for k, v in want.items() if k not in seen]
    open(ini, "w", encoding="utf-8").write("\n".join(lines) + "\n")


def check_accel():
    code, out = run([EMU, "-accel-check"], timeout=120)
    log("硬件加速：" + out.strip().replace("\n", " | ")[:300])
    if "WHPX" in out and ("not" in out.lower() and "usable" not in out.lower()):
        fail("Windows 虚拟机监控程序平台还没生效：请重启电脑后再运行")
    if code != 0 and "usable" not in out.lower():
        fail("模拟器用不了硬件加速（见上面的说明）。如果刚打开「Windows 虚拟机监控程序平台」，请先重启电脑")


def device_online():
    global DEVICE
    for line in adb("devices").splitlines():
        if "\tdevice" in line and line.startswith("emulator-"):
            DEVICE = line.split()[0]
            return True
    return False


def start_emulator():
    global DEVICE
    if device_online():
        log("虚拟手机已经开着，直接用")
        return
    log("启动虚拟手机（会弹出一个窗口，测试时不要点它）……")
    flags = 0x00000008  # DETACHED_PROCESS：关掉这个命令行窗口也不会把虚拟手机关掉
    subprocess.Popen([EMU, "-avd", AVD, "-no-boot-anim", "-noaudio", "-no-snapshot-save", "-camera-back", "none",
                      "-gpu", "auto"], env=env(), creationflags=flags,
                     stdout=open(os.path.join(LOCAL, "emulator.log"), "w"), stderr=subprocess.STDOUT)
    end = time.time() + 900
    while time.time() < end:
        if device_online() and adb("shell", "getprop", "sys.boot_completed").strip() == "1":
            log("虚拟手机已开机")
            time.sleep(10)
            return
        time.sleep(5)
    fail("虚拟手机 15 分钟内没开机，详见 apk\\local\\emulator.log")


def prepare_device():
    for k in ("window_animation_scale", "transition_animation_scale", "animator_duration_scale"):
        adb("shell", "settings", "put", "global", k, "0")
    adb("shell", "settings", "put", "system", "accelerometer_rotation", "0")
    adb("shell", "settings", "put", "system", "user_rotation", "0")
    adb("shell", "input", "keyevent", "82")  # 解锁
    # 每次从干净的状态开始（GitHub 上每次都是新的虚拟手机）
    adb("uninstall", PKG, timeout=120)
    adb("shell", "rm", "-rf", "/sdcard/Pictures/BookNext", "/sdcard/Download/BookNext", "/sdcard/Download/sample.epub")
    adb("logcat", "-c")
    adb("logcat", "-b", "crash", "-c")


# ---------------------------------------------------------------- 3. 跑测试
def run_smoke(only=""):
    apk = os.environ.get("BOOKNEXT_DEBUG_APK", "")
    if not apk:
        generated = os.path.join(REPO, "app", "build", "outputs", "apk", "debug")
        candidates = glob.glob(os.path.join(generated, "*.apk"))
        apk = max(candidates, key=os.path.getmtime) if candidates else DEBUG_APK
    if not os.path.exists(apk):
        fail(f"没有测试版安装包：{apk}\n请先运行 gradle assembleDebug，或把 APK 放到 {DEBUG_APK}")
    stamp = datetime.now().strftime("%Y%m%d-%H%M") + ("-只测" + re.sub(r"[^0-9a-z,-]", "", only.replace(" ", ","))[:40] if only else "")
    rd = os.path.join(LOCAL, stamp)
    os.makedirs(os.path.join(rd, "debug"), exist_ok=True)
    shutil.copy(apk, os.path.join(rd, "debug", "BookNext-debug.apk"))
    # 指定单项测试默认只装 debug；完整测试才同时验证 release。可用 INCLUDE_RELEASE=1 强制包含。
    include_release = (not only) or os.environ.get("INCLUDE_RELEASE") == "1"
    if include_release and os.path.exists(RELEASE_TEST_APK):
        os.makedirs(os.path.join(rd, "out"), exist_ok=True)
        shutil.copy(RELEASE_TEST_APK, os.path.join(rd, "out", "BookNext-x86_64.apk"))
    open(os.path.join(LOCAL, "latest.txt"), "w", encoding="utf-8").write(stamp + "\n")
    status = {"state": "running", "only": only or "全部", "start": datetime.now().isoformat(timespec="seconds"),
              "apk_size": os.path.getsize(apk), "apk_time": datetime.fromtimestamp(os.path.getmtime(apk)).isoformat(timespec="seconds")}
    sp = os.path.join(rd, "status.json")
    json.dump(status, open(sp, "w", encoding="utf-8"), ensure_ascii=False, indent=1)

    log(f"生成示例书 → {rd}\\samples")
    r = subprocess.run([sys.executable, os.path.join(SCRIPTS, "make_samples.py")], cwd=rd, env=env(),
                       capture_output=True, text=True, encoding="utf-8", errors="replace", timeout=300)
    if r.returncode != 0:
        fail("生成示例书失败：\n" + (r.stdout + r.stderr)[-2000:])

    log(("开始测试：只测 " + only + "（必跑的安装、启动和依赖项会自动带上）") if only else "开始测试：整套（约 50 分钟，每测完一项写进 progress.log）")
    e = env()
    if only:
        e["SMOKE_ONLY"] = only
    counts = {"通过": 0, "警告": 0, "失败": 0}
    with open(os.path.join(rd, "progress.log"), "w", encoding="utf-8") as plog:
        script = "smoke_select.py" if only else "smoke.py"
        p = subprocess.Popen([sys.executable, "-u", os.path.join(SCRIPTS, script)], cwd=rd, env=e,
                             stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, encoding="utf-8", errors="replace")
        for line in p.stdout:
            plog.write(f"{datetime.now():%H:%M:%S} {line}")
            plog.flush()
            m = re.match(r"\[(通过|警告|失败)\]", line)
            if m:
                counts[m.group(1)] += 1
                print(f"{datetime.now():%H:%M:%S} {line.rstrip()}", flush=True)
        p.wait()
    status.update(state="finished", end=datetime.now().isoformat(timespec="seconds"), exit_code=p.returncode, counts=counts)
    json.dump(status, open(sp, "w", encoding="utf-8"), ensure_ascii=False, indent=1)
    log(f"测试结束：通过 {counts['通过']}、警告 {counts['警告']}、失败 {counts['失败']}（退出码 {p.returncode}）；文件在 {rd}")


def main():
    log("===== 本机测试开始 =====")
    ensure_sdk()
    ensure_avd()
    check_accel()
    if "--setup-only" in sys.argv:
        start_emulator()
        log("准备完成：虚拟手机能开机了。以后双击「本机测试.bat」就直接跑测试")
        pause()
        return
    # 其余参数是要测的项目编号：本机测试.bat 72 124 127  或  本机测试.bat 80-92
    only = ",".join(a for a in sys.argv[1:] if not a.startswith("--"))
    start_emulator()
    prepare_device()
    run_smoke(only)
    if sys.stdin.isatty() and os.environ.get("BOOKNEXT_NONINTERACTIVE") != "1":
        input("\n测试结束，按回车关闭窗口（虚拟手机不会关，下次直接用）……")


if __name__ == "__main__":
    try:
        main()
    except SystemExit:
        raise
    except Exception as e:
        import traceback
        log("出错了：" + "".join(traceback.format_exception(e))[-3000:])
        fail(f"脚本出错：{e}")
