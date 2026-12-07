param(
    [string]$Device = "bdc9f62",
    [string]$Package = "com.booknext.app",
    [string]$Adb = "G:\code\android-build\android-sdk\platform-tools\adb.exe",
    [string]$OutputRoot = (Join-Path (Get-Location).Path "diagnostics\runs")
)

$ErrorActionPreference = "Stop"

if (-not (Test-Path -LiteralPath $Adb)) {
    throw "adb not found: $Adb"
}

$stamp = Get-Date -Format "yyyyMMdd-HHmmss"
$outDir = Join-Path $OutputRoot $stamp
New-Item -ItemType Directory -Force -Path $outDir | Out-Null

function Invoke-AdbText {
    param(
        [string]$OutputFile,
        [string[]]$AdbArgs
    )
    & $Adb -s $Device @AdbArgs 2>&1 |
        ForEach-Object { $_.ToString() } |
        Set-Content -LiteralPath (Join-Path $outDir $OutputFile) -Encoding utf8
}

function Invoke-AdbBinary {
    param(
        [string]$OutputFile,
        [string[]]$AdbArgs
    )
    $target = Join-Path $outDir $OutputFile
    $stderr = "$target.stderr.txt"
    $process = Start-Process `
        -FilePath $Adb `
        -ArgumentList (@("-s", $Device) + $AdbArgs) `
        -RedirectStandardOutput $target `
        -RedirectStandardError $stderr `
        -NoNewWindow `
        -Wait `
        -PassThru
    if ($process.ExitCode -ne 0) {
        Write-Warning "adb command failed ($($process.ExitCode)): $OutputFile"
    }
    if (Test-Path -LiteralPath $stderr) {
        if ((Get-Item -LiteralPath $stderr).Length -eq 0) {
            Remove-Item -LiteralPath $stderr -Force
        }
    }
}

Invoke-AdbText "device.txt" @("shell", "getprop", "ro.product.model")
Invoke-AdbText "android.txt" @("shell", "getprop", "ro.build.version.release")
Invoke-AdbText "package.txt" @("shell", "dumpsys", "package", $Package)
Invoke-AdbText "process.txt" @("shell", "pidof", $Package)
Invoke-AdbText "process-list.txt" @("shell", "ps", "-A")
Invoke-AdbText "window.txt" @("shell", "dumpsys", "window")
Invoke-AdbText "activities.txt" @("shell", "dumpsys", "activity", "activities")
Invoke-AdbText "activity-service.txt" @("shell", "dumpsys", "activity", "service")
Invoke-AdbText "meminfo.txt" @("shell", "dumpsys", "meminfo", $Package)
Invoke-AdbText "gfxinfo.txt" @("shell", "dumpsys", "gfxinfo", $Package)
Invoke-AdbText "exit-info.txt" @("shell", "dumpsys", "activity", "exit-info", $Package)
Invoke-AdbText "last-anr.txt" @("shell", "dumpsys", "activity", "lastanr")
Invoke-AdbText "logcat-full.txt" @("logcat", "-d", "-v", "threadtime")
Invoke-AdbText "logcat-booknext.txt" @("logcat", "-d", "-v", "threadtime", "-s", "BookNext:I", "AndroidRuntime:E", "ActivityManager:I")
Invoke-AdbText "logcat-crash.txt" @("logcat", "-d", "-v", "threadtime", "-b", "crash")
Invoke-AdbText "logcat-events.txt" @("logcat", "-d", "-v", "threadtime", "-b", "events")
Invoke-AdbText "files-manifest.txt" @("shell", "run-as", $Package, "find", ".", "-maxdepth", "3", "-type", "f")

Invoke-AdbBinary "screenshot.png" @("exec-out", "screencap", "-p")
Invoke-AdbBinary "booknext.db" @("exec-out", "run-as", $Package, "cat", "databases/booknext.db")
Invoke-AdbBinary "booknext.db-wal" @("exec-out", "run-as", $Package, "cat", "databases/booknext.db-wal")
Invoke-AdbBinary "booknext.db-shm" @("exec-out", "run-as", $Package, "cat", "databases/booknext.db-shm")
Invoke-AdbBinary "app-state.tar" @("exec-out", "run-as", $Package, "tar", "-cf", "-", "files/ai_chats", "files/datastore", "shared_prefs")

& $Adb -s $Device shell uiautomator dump /sdcard/booknext-ui.xml 2>&1 | Out-Null
& $Adb -s $Device pull /sdcard/booknext-ui.xml (Join-Path $outDir "ui.xml") 2>&1 | Out-Null

$summary = @(
    "captured_at=$((Get-Date).ToString('yyyy-MM-dd HH:mm:ss zzz'))",
    "device=$Device",
    "package=$Package",
    "output=$outDir",
    "notes=Full logcat, BookNext log, crash/events buffers, package/window/activity/memory state, UI XML, screenshot, database plus WAL/SHM, chat/datastore/preferences tar."
)
Set-Content -LiteralPath (Join-Path $outDir "capture-info.txt") -Value $summary -Encoding utf8

Write-Host "Diagnostic capture: $outDir"
