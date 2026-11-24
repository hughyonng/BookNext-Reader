@echo off
chcp 65001 >nul
setlocal
rem BookNext 阅读器：一键安装到手机（手机需开启 USB 调试并用数据线连接电脑）
rem 每次运行的完整输出保存在 apk\install-log.txt，出问题时 AI 可以直接读取
set "ADB=G:\code\android-build\android-sdk\platform-tools\adb.exe"
set "APK=%~dp0apk\BookNext.apk"
set "LOG=%~dp0apk\install-log.txt"

if not exist "%ADB%" (
  echo 找不到 adb：%ADB%
  goto :end
)
if not exist "%APK%" (
  echo 找不到安装包：%APK%
  echo 请等 AI 助手把最新的 APK 下载好再运行。
  goto :end
)

echo ==== %date% %time% ==== > "%LOG%"
echo 正在连接手机……
"%ADB%" start-server >nul 2>&1
"%ADB%" devices -l >> "%LOG%" 2>&1
set "STATE="
for /f "skip=1 tokens=1,2" %%a in ('"%ADB%" devices') do (
  if "%%b"=="device" set "STATE=ok"
  if "%%b"=="unauthorized" if not defined STATE set "STATE=unauthorized"
)
if "%STATE%"=="unauthorized" (
  echo 手机还没有允许这台电脑调试：请在手机上点「允许 USB 调试」，并勾选「始终允许」，然后重新运行本脚本。
  echo STATE=unauthorized >> "%LOG%"
  goto :end
)
if not "%STATE%"=="ok" (
  echo 没有检测到手机。请检查：
  echo   1. 数据线已连接，手机已解锁
  echo   2. 手机「开发者选项」里已打开「USB 调试」
  echo   3. 连接方式选择「传输文件」，不要选「仅充电」
  echo STATE=none >> "%LOG%"
  goto :end
)

echo ---- 手机信息 ---- >> "%LOG%"
"%ADB%" shell getprop ro.product.manufacturer >> "%LOG%" 2>&1
"%ADB%" shell getprop ro.product.model >> "%LOG%" 2>&1
"%ADB%" shell getprop ro.build.version.release >> "%LOG%" 2>&1
echo ---- 已安装的版本 ---- >> "%LOG%"
"%ADB%" shell dumpsys package com.booknext.app | findstr /i "versionCode versionName firstInstallTime lastUpdateTime installerPackageName" >> "%LOG%" 2>&1
echo ---- 安装 ---- >> "%LOG%"

echo 正在安装 BookNext 阅读器（覆盖安装，书架、进度和批注会保留）……
"%ADB%" install -r "%APK%" >> "%LOG%" 2>&1
set "RC=%errorlevel%"
type "%LOG%" | findstr /i "Success Failure INSTALL_ Exception error"
if not "%RC%"=="0" (
  echo.
  echo 安装失败（详细信息已保存到 apk\install-log.txt，告诉 AI「安装失败了」即可，AI 会自己读取）。
  echo 常见原因：
  echo   - 手机上弹出了安装确认，需要点「继续安装」；realme、OPPO、小米、vivo 还要在开发者选项里打开「USB 安装」
  echo   - INSTALL_FAILED_UPDATE_INCOMPATIBLE：手机上装着签名不同的旧版 BookNext，需要先卸载（卸载会清掉旧版里的数据）
  echo   - INSTALL_FAILED_VERSION_DOWNGRADE：手机上的版本比这个新
  goto :end
)
echo.
echo 安装成功，正在打开 App……
"%ADB%" shell monkey -p com.booknext.app -c android.intent.category.LAUNCHER 1 >nul 2>&1

:end
echo.
pause
