param(
    [string]$OutputDir = 'G:\code\BookNext Reader对话记录\测试书籍\知识库测试日志',
    [string]$BookId = '',
    [int]$IntervalSeconds = 30,
    [int]$SnapshotMinutes = 5,
    [int]$MaxMinutes = 240
)

$ErrorActionPreference = 'Continue'
[Console]::OutputEncoding = [System.Text.UTF8Encoding]::new($false)
$OutputEncoding = [System.Text.UTF8Encoding]::new($false)
$adb = 'G:\code\android-build\android-sdk\platform-tools\adb.exe'
$sqlite = 'G:\code\android-build\android-sdk\platform-tools\sqlite3.exe'
$serial = 'bdc9f62'
$package = 'com.booknext.app'
$snapshotRoot = Join-Path $OutputDir 'db-snapshots'
$workRoot = 'C:\Users\hyonn\AppData\Local\Temp\booknext-knowledge-monitor'
$latestDir = Join-Path $workRoot 'latest'
$monitorFile = Join-Path $OutputDir 'monitor.csv'
$stopFile = Join-Path $OutputDir 'STOP_MONITOR'

New-Item -ItemType Directory -Force -Path $OutputDir, $snapshotRoot, $workRoot, $latestDir | Out-Null
if (-not (Test-Path -LiteralPath $monitorFile)) {
    'timestamp,pid,state,phase,currentChapter,doneChapters,failedChapters,l1DoneBlocks,l1TotalBlocks,v2SummaryChapters,facts,events,evidence,blocksCompleted,blocksStale,lastError' |
        Set-Content -LiteralPath $monitorFile -Encoding UTF8
}

function Pull-AppFile([string]$remote, [string]$local) {
    $err = "$local.stderr.txt"
    Start-Process -FilePath $adb -ArgumentList @('-s', $serial, 'exec-out', 'run-as', $package, 'cat', $remote) `
        -RedirectStandardOutput $local -RedirectStandardError $err -WindowStyle Hidden -Wait
}

function Query-Scalar([string]$db, [string]$sql, [string]$fallback = '') {
    if (-not (Test-Path -LiteralPath $db)) { return $fallback }
    try {
        return ((& $sqlite $db $sql 2>$null) -join ' ').Trim()
    } catch {
        return $fallback
    }
}

$bookWhere = if ($BookId) { "bookId='$BookId'" } else { '1=1' }
$started = Get-Date
$lastSnapshot = [DateTime]::MinValue
while ((((Get-Date) - $started).TotalMinutes -lt $MaxMinutes) -and -not (Test-Path -LiteralPath $stopFile)) {
    $now = Get-Date
    $pidText = ((& $adb -s $serial shell pidof $package 2>$null) -join '').Trim()

    # 每次只维护一份 latest，统计读它；完整历史快照按 SnapshotMinutes 复制一份。
    Pull-AppFile 'databases/booknext.db' (Join-Path $latestDir 'booknext.db')
    Pull-AppFile 'databases/booknext.db-wal' (Join-Path $latestDir 'booknext.db-wal')
    Pull-AppFile 'databases/booknext.db-shm' (Join-Path $latestDir 'booknext.db-shm')
    Pull-AppFile 'files/knowledge_search.db' (Join-Path $latestDir 'knowledge_search.db')

    $db = Join-Path $latestDir 'booknext.db'
    $state = Query-Scalar $db "SELECT status||'|'||phase||'|'||currentChapterIndex||'|'||doneChapters||'|'||failedChapters||'|'||l1DoneBlocks||'|'||l1TotalBlocks||'|'||COALESCE(lastError,'') FROM book_knowledge_state WHERE $bookWhere LIMIT 1;"
    $parts = @($state -split '\|', 8) + @('', '', '', '', '', '', '', '')
    $v2 = Query-Scalar $db "SELECT COUNT(DISTINCT chapterIndex) FROM chapter_facts WHERE $bookWhere AND factType='SUMMARY' AND knowledgeType!='LEGACY_UNVERIFIED';" '0'
    $facts = Query-Scalar $db "SELECT COUNT(*) FROM chapter_facts WHERE $bookWhere AND knowledgeType!='LEGACY_UNVERIFIED';" '0'
    $events = Query-Scalar $db "SELECT COUNT(*) FROM knowledge_events WHERE $bookWhere;" '0'
    $evidence = Query-Scalar $db "SELECT COUNT(*) FROM knowledge_evidence WHERE $bookWhere;" '0'
    $completed = Query-Scalar $db "SELECT COUNT(*) FROM knowledge_blocks WHERE $bookWhere AND status='COMPLETED';" '0'
    $stale = Query-Scalar $db "SELECT COUNT(*) FROM knowledge_blocks WHERE $bookWhere AND status='STALE';" '0'

    $row = [pscustomobject]@{
        timestamp = $now.ToString('yyyy-MM-dd HH:mm:ss')
        pid = $pidText
        state = $parts[0]
        phase = $parts[1]
        currentChapter = $parts[2]
        doneChapters = $parts[3]
        failedChapters = $parts[4]
        l1DoneBlocks = $parts[5]
        l1TotalBlocks = $parts[6]
        v2SummaryChapters = $v2
        facts = $facts
        events = $events
        evidence = $evidence
        blocksCompleted = $completed
        blocksStale = $stale
        lastError = $parts[7]
    }
    $row | Export-Csv -LiteralPath $monitorFile -NoTypeInformation -Append -Encoding UTF8

    if (($now - $lastSnapshot).TotalMinutes -ge $SnapshotMinutes) {
        $snapshotDir = Join-Path $snapshotRoot ($now.ToString('yyyyMMdd-HHmmss'))
        New-Item -ItemType Directory -Force -Path $snapshotDir | Out-Null
        Copy-Item -LiteralPath (Join-Path $latestDir 'booknext.db') -Destination $snapshotDir -Force -ErrorAction SilentlyContinue
        Copy-Item -LiteralPath (Join-Path $latestDir 'booknext.db-wal') -Destination $snapshotDir -Force -ErrorAction SilentlyContinue
        Copy-Item -LiteralPath (Join-Path $latestDir 'booknext.db-shm') -Destination $snapshotDir -Force -ErrorAction SilentlyContinue
        Copy-Item -LiteralPath (Join-Path $latestDir 'knowledge_search.db') -Destination $snapshotDir -Force -ErrorAction SilentlyContinue
        $lastSnapshot = $now
    }

    Start-Sleep -Seconds ([Math]::Max(5, $IntervalSeconds))
}
