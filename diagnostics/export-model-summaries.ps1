param(
    [Parameter(Mandatory = $true)]
    [string]$OutputDir
)

$ErrorActionPreference = 'Stop'
New-Item -ItemType Directory -Force -Path $OutputDir | Out-Null

function NumberOrNull([string]$value) {
    if ([string]::IsNullOrWhiteSpace($value) -or $value -eq '-') { return $null }
    return [int]$value
}

function Parse-CallLog([string[]]$paths) {
    $rows = @()
    foreach ($path in $paths) {
        if (-not (Test-Path -LiteralPath $path)) { continue }
        foreach ($line in Get-Content -LiteralPath $path) {
            if ($line -notmatch 'BookNextKnowledgeCall:') { continue }
            $fields = @{}
            foreach ($match in [regex]::Matches($line, '([A-Za-z][A-Za-z0-9_]*)=([^ ]+)')) {
                $fields[$match.Groups[1].Value] = $match.Groups[2].Value
            }
            $timestamp = [regex]::Match($line, '^(\d\d-\d\d \d\d:\d\d:\d\d\.\d+)').Groups[1].Value
            $rows += [pscustomobject]@{
                Time = $timestamp
                Call = [int]$fields.call
                Chapters = $fields.chapters
                Attempt = NumberOrNull $fields.attempt
                InputChars = NumberOrNull $fields.inputChars
                MaxTokens = NumberOrNull $fields.maxTokens
                Http = $fields.http
                PromptTokens = NumberOrNull $fields.promptTokens
                CompletionTokens = NumberOrNull $fields.completionTokens
                FinishReason = $fields.finishReason
                OutputChars = NumberOrNull $fields.outputChars
                DurationSeconds = if ($fields.durationMs -and $fields.durationMs -ne '-') {
                    [math]::Round([int]$fields.durationMs / 1000.0, 1)
                } else { $null }
                SecondsPerChapter = if ($fields.durationPerChapterMs -and $fields.durationPerChapterMs -ne '-') {
                    [math]::Round([int]$fields.durationPerChapterMs / 1000.0, 1)
                } else { $null }
                Result = $fields.result
                DroppedEvents = NumberOrNull $fields.droppedEvents
                DroppedEntities = NumberOrNull $fields.droppedEntities
            }
        }
    }
    return @($rows | Sort-Object Call)
}

function MarkdownTable($rows, [string[]]$columns) {
    if (-not $rows -or $rows.Count -eq 0) { return '_无调用记录。_' }
    $lines = [System.Collections.ArrayList]::new()
    $lines.Add('| ' + ($columns -join ' | ') + ' |') | Out-Null
    $lines.Add('| ' + (($columns | ForEach-Object { '---' }) -join ' | ') + ' |') | Out-Null
    foreach ($row in $rows) {
        $values = foreach ($column in $columns) {
            $value = [string]$row.$column
            $value.Replace('|', '\|').Replace("`r", ' ').Replace("`n", ' ')
        }
        $lines.Add('| ' + ($values -join ' | ') + ' |') | Out-Null
    }
    return $lines -join [Environment]::NewLine
}

function RunStats($calls) {
    $active = @($calls | Where-Object { $_.Result -ne 'cancelled' })
    $canceled = @($calls | Where-Object { $_.Result -eq 'cancelled' })
    $length = @($calls | Where-Object { $_.FinishReason -eq 'length' })
    $empty = @($calls | Where-Object { $_.Result -eq 'empty_response' })
    $dropsE = ($calls | Measure-Object DroppedEvents -Sum).Sum
    $dropsX = ($calls | Measure-Object DroppedEntities -Sum).Sum
    return [pscustomobject]@{
        Calls = $calls.Count
        Active = $active.Count
        Canceled = $canceled.Count
        Truncated = $length.Count
        Empty = $empty.Count
        DropEvents = if ($null -eq $dropsE) { 0 } else { $dropsE }
        DropEntities = if ($null -eq $dropsX) { 0 } else { $dropsX }
    }
}

function AppendRun($sb, $title, [string[]]$paths, [string]$note) {
    $calls = Parse-CallLog $paths
    $stats = RunStats $calls
    $sb.AppendLine("### $title") | Out-Null
    if ($note) { $sb.AppendLine($note) | Out-Null; $sb.AppendLine() | Out-Null }
    $sb.AppendLine("- 调用记录：$($stats.Calls)") | Out-Null
    $sb.AppendLine("- 有效请求：$($stats.Active)") | Out-Null
    $sb.AppendLine("- 暂停取消：$($stats.Canceled)") | Out-Null
    $sb.AppendLine("- 输出截断：$($stats.Truncated)") | Out-Null
    $sb.AppendLine("- 空响应：$($stats.Empty)") | Out-Null
    $sb.AppendLine("- 丢弃事件：$($stats.DropEvents)") | Out-Null
    $sb.AppendLine("- 丢弃实体：$($stats.DropEntities)") | Out-Null
    $sb.AppendLine() | Out-Null
    $sb.AppendLine((MarkdownTable $calls @(
        'Call', 'Time', 'Chapters', 'Attempt', 'InputChars', 'MaxTokens', 'Http',
        'PromptTokens', 'CompletionTokens', 'FinishReason', 'OutputChars',
        'DurationSeconds', 'SecondsPerChapter', 'Result', 'DroppedEvents', 'DroppedEntities'
    ))) | Out-Null
    $sb.AppendLine() | Out-Null
}

function Write-Document([string]$path, [string]$content) {
    [System.IO.File]::WriteAllText($path, $content, [System.Text.UTF8Encoding]::new($false))
}

$root = 'G:\code\BookNext Reader对话记录\测试书籍\知识库测试日志'

$mimoRuns = @(
    [pscustomobject]@{ Run='01'; Config='2章/单路/固定3600'; Chapters=50; Calls=27; Canceled=2; Truncated=0; SecondsPerChapter=25.01; SummaryAvg=123.0; Facts=523; Events=225; Evidence=754; Mentions=523; ValidOffsets=462; DropEvents=6; DropEntities=19; Valid=$true; Note='固定 3600 输出上限基线；含少量旧逻辑数据' },
    [pscustomobject]@{ Run='02'; Config='2章/单路/固定5000'; Chapters=40; Calls=21; Canceled=0; Truncated=0; SecondsPerChapter=30.55; SummaryAvg=115.7; Facts=428; Events=214; Evidence=643; Mentions=429; ValidOffsets=429; DropEvents=7; DropEntities=37; Valid=$true; Note='固定 5000 输出上限' },
    [pscustomobject]@{ Run='03'; Config='4章/单路/8000/输入12k'; Chapters=23; Calls=15; Canceled=1; Truncated=5; SecondsPerChapter=55.10; SummaryAvg=114.5; Facts=253; Events=174; Evidence=427; Mentions=253; ValidOffsets=253; DropEvents=$null; DropEntities=$null; Valid=$false; Note='旧批次规划、输入预算错误，不能作正式样本' },
    [pscustomobject]@{ Run='03b'; Config='4章/单路/8000/输入24k'; Chapters=30; Calls=$null; Canceled=$null; Truncated=10; SecondsPerChapter=$null; SummaryAvg=114.6; Facts=326; Events=223; Evidence=549; Mentions=475; ValidOffsets=323; DropEvents=$null; DropEntities=$null; Valid=$false; Note='与 03 共用数据库，新旧构建混跑' },
    [pscustomobject]@{ Run='04'; Config='4章/单路/24k/8000'; Chapters=20; Calls=6; Canceled=0; Truncated=0; SecondsPerChapter=37.34; SummaryAvg=105.5; Facts=174; Events=102; Evidence=276; Mentions=174; ValidOffsets=174; DropEvents=3; DropEntities=4; Valid=$true; Note='修复批次规划后的首个干净样本' },
    [pscustomobject]@{ Run='05'; Config='4章/双路/24k/8000'; Chapters=8; Calls=7; Canceled=2; Truncated=1; SecondsPerChapter=$null; SummaryAvg=105.3; Facts=82; Events=53; Evidence=137; Mentions=84; ValidOffsets=84; DropEvents=$null; DropEntities=$null; Valid=$false; Note='提前暂停，仅完成 8 章' },
    [pscustomobject]@{ Run='06'; Config='4章/双路/24k/14k'; Chapters=20; Calls=6; Canceled=0; Truncated=0; SecondsPerChapter=38.01; SummaryAvg=118.8; Facts=245; Events=170; Evidence=417; Mentions=247; ValidOffsets=247; DropEvents=0; DropEntities=3; Valid=$true; Note='App 内调参后的双路样本' },
    [pscustomobject]@{ Run='07'; Config='4章/单路/24k/14k'; Chapters=20; Calls=7; Canceled=0; Truncated=1; SecondsPerChapter=55.73; SummaryAvg=113.0; Facts=240; Events=129; Evidence=369; Mentions=240; ValidOffsets=240; DropEvents=1; DropEntities=2; Valid=$true; Note='与 06 只差并发数' }
)

$deepseekRuns = @(
    [pscustomobject]@{ Run='10'; Config='4章/单路/24k/14k'; Chapters=26; Calls=9; Canceled=1; Truncated=0; SecondsPerChapter=4.33; SummaryAvg=133.8; Facts=330; Events=200; Evidence=531; Mentions=331; ValidOffsets=331; DropEvents=2; DropEntities=8; Valid=$true; Note='单路' },
    [pscustomobject]@{ Run='11'; Config='4章/双路/24k/14k'; Chapters=30; Calls=11; Canceled=2; Truncated=0; SecondsPerChapter=2.58; SummaryAvg=123.4; Facts=386; Events=235; Evidence=624; Mentions=389; ValidOffsets=389; DropEvents=3; DropEntities=11; Valid=$true; Note='双路；速度和质量综合最佳' }
)

$stepfunRuns = @(
    [pscustomobject]@{ Run='15-1'; Config='4章/单路/24k/14k'; Chapters=30; Calls=9; Canceled=0; Truncated=0; SecondsPerChapter=15.73; SummaryAvg=104.0; Facts=247; Events=19; Evidence=266; Mentions=247; ValidOffsets=247; DropEvents=5; DropEntities=62; Valid=$true; Note='单路' },
    [pscustomobject]@{ Run='15-2'; Config='4章/双路/24k/14k'; Chapters=30; Calls=10; Canceled=0; Truncated=0; SecondsPerChapter=9.27; SummaryAvg=104.9; Facts=241; Events=24; Evidence=265; Mentions=241; ValidOffsets=241; DropEvents=2; DropEntities=47; Valid=$true; Note='双路' },
    [pscustomobject]@{ Run='15-3'; Config='4章/三路/24k/14k'; Chapters=30; Calls=10; Canceled=0; Truncated=1; SecondsPerChapter=6.88; SummaryAvg=111.4; Facts=207; Events=23; Evidence=230; Mentions=207; ValidOffsets=207; DropEvents=4; DropEntities=44; Valid=$true; Note='三路' },
    [pscustomobject]@{ Run='15-4'; Config='4章/四路/24k/14k'; Chapters=30; Calls=9; Canceled=0; Truncated=0; SecondsPerChapter=5.33; SummaryAvg=122.8; Facts=263; Events=28; Evidence=291; Mentions=263; ValidOffsets=263; DropEvents=2; DropEntities=56; Valid=$true; Note='四路' }
)

foreach ($item in @(
    @{ Name='MiMo'; Runs=$mimoRuns; Intro='MiMo 测试跨越早期固定 token 基线和后续 24k/14k 调参阶段。01–03b 属于旧过程样本，04–07 为后续可比较样本。' },
    @{ Name='DeepSeek'; Runs=$deepseekRuns; Intro='DeepSeek 使用相同的知识块、批次、输入和输出参数，仅比较单路与双路。' },
    @{ Name='StepFun'; Runs=$stepfunRuns; Intro='阶跃星辰在同一本书上连续测试 1 路到 4 路，每段 30 章。' }
)) {
    $sb = [System.Text.StringBuilder]::new()
    $sb.AppendLine("# $($item.Name) 知识库测试汇总") | Out-Null
    $sb.AppendLine() | Out-Null
    $sb.AppendLine($item.Intro) | Out-Null
    $sb.AppendLine() | Out-Null
    $sb.AppendLine('## 性能与质量汇总') | Out-Null
    $sb.AppendLine() | Out-Null
    $qualityRows = foreach ($run in $item.Runs) {
        [pscustomobject]@{
            Run = $run.Run
            Config = $run.Config
            Chapters = $run.Chapters
            Calls = $run.Calls
            SecondsPerChapter = $run.SecondsPerChapter
            SummaryAvgChars = $run.SummaryAvg
            Facts = $run.Facts
            FactsPerChapter = if ($run.Chapters) { [math]::Round($run.Facts / $run.Chapters, 2) } else { 0 }
            Events = $run.Events
            EventsPerChapter = if ($run.Chapters) { [math]::Round($run.Events / $run.Chapters, 2) } else { 0 }
            Evidence = $run.Evidence
            EvidencePerChapter = if ($run.Chapters) { [math]::Round($run.Evidence / $run.Chapters, 2) } else { 0 }
            Mentions = $run.Mentions
            ValidOffsets = $run.ValidOffsets
            DropEvents = $run.DropEvents
            DropEntities = $run.DropEntities
            Valid = $run.Valid
            Note = $run.Note
        }
    }
    $sb.AppendLine((MarkdownTable $qualityRows @(
        'Run', 'Config', 'Chapters', 'Calls', 'SecondsPerChapter', 'SummaryAvgChars',
        'Facts', 'FactsPerChapter', 'Events', 'EventsPerChapter', 'Evidence',
        'EvidencePerChapter', 'Mentions', 'ValidOffsets', 'DropEvents',
        'DropEntities', 'Valid', 'Note'
    ))) | Out-Null
    $sb.AppendLine() | Out-Null
    $sb.AppendLine('## 逐次调用日志') | Out-Null
    $sb.AppendLine() | Out-Null

    if ($item.Name -eq 'MiMo') {
        AppendRun $sb '01 · 基准 2章/单路/3600' @("$root\baseline-miMo-2ch-1c-3600\knowledge-calls.log") '早期固定输出上限基线。'
        AppendRun $sb '02 · 2章/单路/5000' @("$root\02-miMo-2ch-1c-5000\knowledge-calls.log") '固定 5000 输出上限。'
        AppendRun $sb '03 · 4章/单路/8000（无效构建）' @("$root\03-miMo-4ch-1c-8000\knowledge-calls.log") '旧批次规划与旧输入预算，存在截断。'
        AppendRun $sb '03b · 4章/单路/24k输入（混跑）' @("$root\03b-miMo-4ch-1c-8000-input24k\knowledge-calls-live.log") '与 03 共用数据库，仅作诊断。'
        AppendRun $sb '04 · 4章/单路/24k/8000' @("$root\04-clean-miMo-4ch-1c-24k\knowledge-calls-live.log") '清理缓存后的首个干净单路样本。'
        AppendRun $sb '05 · 4章/双路/24k/8000（提前暂停）' @("$root\05-miMo-4ch-2c-24k\knowledge-calls-live.log") '只完成 8 章。'
        AppendRun $sb '06 · 4章/双路/24k/14k' @("$root\06-miMo-runtime-tuning\knowledge-calls-live.log") 'Runtime 参数版本。'
        AppendRun $sb '07 · 4章/单路/24k/14k' @("$root\07-miMo-4ch-1c-14k-baseline\knowledge-calls-live.log") 'Runtime 参数下的单路基准。'
    } elseif ($item.Name -eq 'DeepSeek') {
        AppendRun $sb '10 · 4章/单路/24k/14k' @("$root\10-deepseek-4ch-1c-14k\knowledge-calls-live.log") 'DeepSeek 单路。'
        AppendRun $sb '11 · 4章/双路/24k/14k' @("$root\11-deepseek-4ch-2c-14k\knowledge-calls-live.log") 'DeepSeek 双路。'
    } else {
        AppendRun $sb '15 · 1–4 路完整调用日志' @("$root\15-stepfun-3.5-flash\knowledge-calls-live.log") '同一日志中按调用顺序切分：1–9 为单路，11–20 为双路，23–32 为三路，36–44 为四路。'
    }

    $sb.AppendLine('## 关键结论与异常') | Out-Null
    $sb.AppendLine() | Out-Null
    if ($item.Name -eq 'MiMo') {
        $sb.AppendLine('- MiMo 的单次生成速度波动很大，20 章测试通常在 12～19 分钟。') | Out-Null
        $sb.AppendLine('- 4 章批次和双路并未稳定带来收益，部分批次达到 token 上限。') | Out-Null
        $sb.AppendLine('- 04、06、07 可用于正式比较；03、03b、05 不应参与排名。') | Out-Null
        $sb.AppendLine('- MiMo 的事件和事实密度较好，但速度比 DeepSeek 慢约一个数量级。') | Out-Null
    } elseif ($item.Name -eq 'DeepSeek') {
        $sb.AppendLine('- 单路约 4.33 秒/章，双路约 2.58 秒/章。') | Out-Null
        $sb.AppendLine('- 两组均无截断和失败，双路明显缩短墙钟时间。') | Out-Null
        $sb.AppendLine('- 摘要约 123～134 字，事件约 7.7～7.8 个/章，证据约 20～21 条/章。') | Out-Null
        $sb.AppendLine('- 综合速度和抽取密度，DeepSeek 是当前最优候选。') | Out-Null
    } else {
        $sb.AppendLine('- 1 路到 4 路的速度持续提升：15.73 → 9.27 → 6.88 → 5.33 秒/章。') | Out-Null
        $sb.AppendLine('- 四路摘要约 122.8 字，已接近 DeepSeek，但事件密度只有约 0.93/章。') | Out-Null
        $sb.AppendLine('- 实体丢弃较多；双路和三路各出现一次章节集合缺失，之后逐章补齐。') | Out-Null
        $sb.AppendLine('- 三路出现一次 finishReason=length，但最终成功解析。') | Out-Null
        $sb.AppendLine('- 适合摘要型知识库；事件、伏笔和时间线能力不足。') | Out-Null
    }

    Write-Document (Join-Path $OutputDir "$($item.Name)-知识库测试汇总.md") $sb.ToString()
}

Get-ChildItem -LiteralPath $OutputDir -Filter '*-知识库测试汇总.md' |
    Select-Object FullName, Length, LastWriteTime
