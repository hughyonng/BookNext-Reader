param(
    [Parameter(Mandatory = $true)]
    [string]$OutputDir
)

$ErrorActionPreference = 'Stop'
New-Item -ItemType Directory -Force -Path $OutputDir | Out-Null

$rows = @(
    [pscustomobject]@{ Run='01'; Provider='小米'; Model='MiMo mimo-v2.6-flash'; Block=10; Batch=2; InputChars=12000; OutputPerChapter=$null; OutputLimit=3600; Concurrency=1; Chapters=50; Calls=27; Canceled=2; Mismatch=0; Truncated=0; WallSeconds=1250.4; SummaryAvgChars=123.0; Facts=523; Events=225; Evidence=754; Mentions=523; ValidOffsets=462; DropEvents=6; DropEntities=19; ValidForComparison=$true; Note='固定 3600 上限基线；含少量旧逻辑数据' },
    [pscustomobject]@{ Run='02'; Provider='小米'; Model='MiMo mimo-v2.6-flash'; Block=10; Batch=2; InputChars=12000; OutputPerChapter=$null; OutputLimit=5000; Concurrency=1; Chapters=40; Calls=21; Canceled=0; Mismatch=0; Truncated=0; WallSeconds=1221.9; SummaryAvgChars=115.7; Facts=428; Events=214; Evidence=643; Mentions=429; ValidOffsets=429; DropEvents=7; DropEntities=37; ValidForComparison=$true; Note='固定 5000 上限' },
    [pscustomobject]@{ Run='03'; Provider='小米'; Model='MiMo mimo-v2.6-flash'; Block=10; Batch=4; InputChars=12000; OutputPerChapter=1850; OutputLimit=8000; Concurrency=1; Chapters=23; Calls=15; Canceled=1; Mismatch=2; Truncated=5; WallSeconds=1267.4; SummaryAvgChars=114.5; Facts=253; Events=174; Evidence=427; Mentions=253; ValidOffsets=253; DropEvents=$null; DropEntities=$null; ValidForComparison=$false; Note='旧批次规划构建，4 章上限未真正生效；仅作失败样本' },
    [pscustomobject]@{ Run='03b'; Provider='小米'; Model='MiMo mimo-v2.6-flash'; Block=10; Batch=4; InputChars=24000; OutputPerChapter=1850; OutputLimit=8000; Concurrency=1; Chapters=30; Calls=$null; Canceled=$null; Mismatch=$null; Truncated=10; WallSeconds=$null; SummaryAvgChars=114.6; Facts=326; Events=223; Evidence=549; Mentions=475; ValidOffsets=323; DropEvents=$null; DropEntities=$null; ValidForComparison=$false; Note='与 03 共用数据库，新旧构建混跑，不能作为独立速度样本' },
    [pscustomobject]@{ Run='04'; Provider='小米'; Model='MiMo mimo-v2.6-flash'; Block=10; Batch=4; InputChars=24000; OutputPerChapter=1850; OutputLimit=8000; Concurrency=1; Chapters=20; Calls=6; Canceled=0; Mismatch=0; Truncated=0; WallSeconds=746.9; SummaryAvgChars=105.5; Facts=174; Events=102; Evidence=276; Mentions=174; ValidOffsets=174; DropEvents=3; DropEntities=4; ValidForComparison=$true; Note='批次规划修复后的首个干净样本' },
    [pscustomobject]@{ Run='05'; Provider='小米'; Model='MiMo mimo-v2.6-flash'; Block=10; Batch=4; InputChars=24000; OutputPerChapter=1850; OutputLimit=8000; Concurrency=2; Chapters=8; Calls=7; Canceled=2; Mismatch=1; Truncated=1; WallSeconds=$null; SummaryAvgChars=105.3; Facts=82; Events=53; Evidence=137; Mentions=84; ValidOffsets=84; DropEvents=$null; DropEntities=$null; ValidForComparison=$false; Note='用户提前暂停；只完成 8 章' },
    [pscustomobject]@{ Run='06'; Provider='小米'; Model='MiMo mimo-v2.6-flash'; Block=10; Batch=4; InputChars=24000; OutputPerChapter=3000; OutputLimit=14000; Concurrency=2; Chapters=20; Calls=6; Canceled=0; Mismatch=0; Truncated=0; WallSeconds=760.2; SummaryAvgChars=118.8; Facts=245; Events=170; Evidence=417; Mentions=247; ValidOffsets=247; DropEvents=0; DropEntities=3; ValidForComparison=$true; Note='App 内调参后的双路样本' },
    [pscustomobject]@{ Run='07'; Provider='小米'; Model='MiMo mimo-v2.6-flash'; Block=10; Batch=4; InputChars=24000; OutputPerChapter=3000; OutputLimit=14000; Concurrency=1; Chapters=20; Calls=7; Canceled=0; Mismatch=0; Truncated=1; WallSeconds=1114.7; SummaryAvgChars=113.0; Facts=240; Events=129; Evidence=369; Mentions=240; ValidOffsets=240; DropEvents=1; DropEntities=2; ValidForComparison=$true; Note='与 06 只差并发数' },
    [pscustomobject]@{ Run='09'; Provider='腾讯混元'; Model='hy4-flash'; Block=10; Batch=4; InputChars=24000; OutputPerChapter=3000; OutputLimit=14000; Concurrency=1; Chapters=0; Calls=4; Canceled=0; Mismatch=0; Truncated=4; WallSeconds=$null; SummaryAvgChars=0; Facts=0; Events=0; Evidence=0; Mentions=0; ValidOffsets=0; DropEvents=0; DropEntities=0; ValidForComparison=$false; Note='TokenHub 网关；HTTP 200 但 content 为空，不能建库' },
    [pscustomobject]@{ Run='10'; Provider='DeepSeek'; Model='deepseek-flash'; Block=10; Batch=4; InputChars=24000; OutputPerChapter=3000; OutputLimit=14000; Concurrency=1; Chapters=26; Calls=9; Canceled=1; Mismatch=0; Truncated=0; WallSeconds=112.5; SummaryAvgChars=133.8; Facts=330; Events=200; Evidence=531; Mentions=331; ValidOffsets=331; DropEvents=2; DropEntities=8; ValidForComparison=$true; Note='高速单路' },
    [pscustomobject]@{ Run='11'; Provider='DeepSeek'; Model='deepseek-flash'; Block=10; Batch=4; InputChars=24000; OutputPerChapter=3000; OutputLimit=14000; Concurrency=2; Chapters=30; Calls=11; Canceled=2; Mismatch=0; Truncated=0; WallSeconds=77.5; SummaryAvgChars=123.4; Facts=386; Events=235; Evidence=624; Mentions=389; ValidOffsets=389; DropEvents=3; DropEntities=11; ValidForComparison=$true; Note='极快双路；质量最均衡' },
    [pscustomobject]@{ Run='12'; Provider='硅基流动'; Model='Qwen/Qwen2.5-7B-Instruct'; Block=10; Batch=4; InputChars=24000; OutputPerChapter=3000; OutputLimit=14000; Concurrency=1; Chapters=34; Calls=13; Canceled=1; Mismatch=2; Truncated=0; WallSeconds=242.94; SummaryAvgChars=46.8; Facts=108; Events=13; Evidence=121; Mentions=173; ValidOffsets=108; DropEvents=15; DropEntities=21; ValidForComparison=$true; Note='单路段；旧版 legacy 回填问题仍存在' },
    [pscustomobject]@{ Run='12'; Provider='硅基流动'; Model='Qwen/Qwen2.5-7B-Instruct'; Block=10; Batch=4; InputChars=24000; OutputPerChapter=3000; OutputLimit=14000; Concurrency=2; Chapters=32; Calls=12; Canceled=2; Mismatch=0; Truncated=0; WallSeconds=145.97; SummaryAvgChars=44.4; Facts=103; Events=23; Evidence=126; Mentions=103; ValidOffsets=103; DropEvents=6; DropEntities=7; ValidForComparison=$true; Note='双路段' },
    [pscustomobject]@{ Run='13'; Provider='硅基流动'; Model='Qwen/Qwen3-8B'; Block=10; Batch=4; InputChars=24000; OutputPerChapter=3000; OutputLimit=14000; Concurrency=1; Chapters=23; Calls=7; Canceled=0; Mismatch=0; Truncated=0; WallSeconds=477.53; SummaryAvgChars=65.2; Facts=152; Events=38; Evidence=192; Mentions=243; ValidOffsets=154; DropEvents=26; DropEntities=42; ValidForComparison=$true; Note='单路段；恢复后 legacy 回填污染偏移' },
    [pscustomobject]@{ Run='13'; Provider='硅基流动'; Model='Qwen/Qwen3-8B'; Block=10; Batch=4; InputChars=24000; OutputPerChapter=3000; OutputLimit=14000; Concurrency=2; Chapters=30; Calls=11; Canceled=1; Mismatch=1; Truncated=0; WallSeconds=395.87; SummaryAvgChars=61.6; Facts=163; Events=47; Evidence=211; Mentions=161; ValidOffsets=161; DropEvents=29; DropEntities=53; ValidForComparison=$true; Note='双路段' },
    [pscustomobject]@{ Run='14'; Provider='硅基流动'; Model='THUDM/GLM-4-9B-0414'; Block=10; Batch=4; InputChars=24000; OutputPerChapter=3000; OutputLimit=14000; Concurrency=1; Chapters=30; Calls=10; Canceled=0; Mismatch=1; Truncated=0; WallSeconds=223.71; SummaryAvgChars=71.0; Facts=121; Events=17; Evidence=138; Mentions=121; ValidOffsets=121; DropEvents=9; DropEntities=16; ValidForComparison=$true; Note='修复版；lastError/legacy/offset 均正常' },
    [pscustomobject]@{ Run='14'; Provider='硅基流动'; Model='THUDM/GLM-4-9B-0414'; Block=10; Batch=4; InputChars=24000; OutputPerChapter=3000; OutputLimit=14000; Concurrency=2; Chapters=30; Calls=9; Canceled=0; Mismatch=0; Truncated=0; WallSeconds=99.81; SummaryAvgChars=79.9; Facts=118; Events=8; Evidence=126; Mentions=118; ValidOffsets=118; DropEvents=4; DropEntities=11; ValidForComparison=$true; Note='速度最快；事件抽取偏少' },
    [pscustomobject]@{ Run='15'; Provider='阶跃星辰'; Model='step-3.5-flash'; Block=10; Batch=4; InputChars=24000; OutputPerChapter=3000; OutputLimit=14000; Concurrency=1; Chapters=30; Calls=9; Canceled=0; Mismatch=0; Truncated=0; WallSeconds=471.98; SummaryAvgChars=104.0; Facts=247; Events=19; Evidence=266; Mentions=247; ValidOffsets=247; DropEvents=5; DropEntities=62; ValidForComparison=$true; Note='单路' },
    [pscustomobject]@{ Run='15'; Provider='阶跃星辰'; Model='step-3.5-flash'; Block=10; Batch=4; InputChars=24000; OutputPerChapter=3000; OutputLimit=14000; Concurrency=2; Chapters=30; Calls=10; Canceled=0; Mismatch=1; Truncated=0; WallSeconds=278.09; SummaryAvgChars=104.9; Facts=241; Events=24; Evidence=265; Mentions=241; ValidOffsets=241; DropEvents=2; DropEntities=47; ValidForComparison=$true; Note='双路' },
    [pscustomobject]@{ Run='15'; Provider='阶跃星辰'; Model='step-3.5-flash'; Block=10; Batch=4; InputChars=24000; OutputPerChapter=3000; OutputLimit=14000; Concurrency=3; Chapters=30; Calls=10; Canceled=0; Mismatch=1; Truncated=1; WallSeconds=206.29; SummaryAvgChars=111.4; Facts=207; Events=23; Evidence=230; Mentions=207; ValidOffsets=207; DropEvents=4; DropEntities=44; ValidForComparison=$true; Note='三路' },
    [pscustomobject]@{ Run='15'; Provider='阶跃星辰'; Model='step-3.5-flash'; Block=10; Batch=4; InputChars=24000; OutputPerChapter=3000; OutputLimit=14000; Concurrency=4; Chapters=30; Calls=9; Canceled=0; Mismatch=0; Truncated=0; WallSeconds=159.85; SummaryAvgChars=122.8; Facts=263; Events=28; Evidence=291; Mentions=263; ValidOffsets=263; DropEvents=2; DropEntities=56; ValidForComparison=$true; Note='四路' }
)

$rows = $rows | ForEach-Object {
    $factsPerChapter = if ($_.Chapters -gt 0) { [math]::Round($_.Facts / $_.Chapters, 2) } else { 0 }
    $eventsPerChapter = if ($_.Chapters -gt 0) { [math]::Round($_.Events / $_.Chapters, 2) } else { 0 }
    $evidencePerChapter = if ($_.Chapters -gt 0) { [math]::Round($_.Evidence / $_.Chapters, 2) } else { 0 }
    $secondsPerChapter = if ($_.Chapters -gt 0 -and $null -ne $_.WallSeconds) {
        [math]::Round($_.WallSeconds / $_.Chapters, 2)
    } else {
        $null
    }
    $_ | Add-Member -NotePropertyName SecondsPerChapter -NotePropertyValue $secondsPerChapter -Force
    $_ | Add-Member -NotePropertyName FactsPerChapter -NotePropertyValue $factsPerChapter -Force
    $_ | Add-Member -NotePropertyName EventsPerChapter -NotePropertyValue $eventsPerChapter -Force
    $_ | Add-Member -NotePropertyName EvidencePerChapter -NotePropertyValue $evidencePerChapter -Force
    $_
}

$rows | Export-Csv -LiteralPath (Join-Path $OutputDir '全模型知识库测试总对比.csv') -NoTypeInformation -Encoding utf8

$markdown = @"
# BookNext 知识库模型测试总对比

## 统计口径

- 速度：该测试段首个有效请求开始到最后一个有效请求结束的墙钟时间，不包含切换并发时的取消请求。
- 质量：摘要平均字数、实体事实数、事件数、证据数、实体提及数。
- 03/03b、05、混元 TokenHub 属于无效或未完成样本，不参与正式排名。

## 正式样本

| 编号 | 模型 | 并发 | 章节 | 秒/章 | 摘要字数 | 事实/章 | 事件/章 | 证据/章 |
|---|---|---:|---:|---:|---:|---:|---:|---:|
| 15 | 阶跃星辰 step-3.5-flash | 4 | 30 | 5.33 | 122.8 | 8.77 | 0.93 | 9.70 |
| 15 | 阶跃星辰 step-3.5-flash | 3 | 30 | 6.88 | 111.4 | 6.90 | 0.77 | 7.67 |
| 15 | 阶跃星辰 step-3.5-flash | 2 | 30 | 9.27 | 104.9 | 8.03 | 0.80 | 8.83 |
| 15 | 阶跃星辰 step-3.5-flash | 1 | 30 | 15.73 | 104.0 | 8.23 | 0.63 | 8.87 |
| 14 | GLM-4-9B | 2 | 30 | 3.33 | 79.9 | 3.93 | 0.27 | 4.20 |
| 14 | GLM-4-9B | 1 | 30 | 7.46 | 71.0 | 4.03 | 0.57 | 4.60 |
| 13 | Qwen3-8B | 2 | 30 | 13.20 | 61.6 | 5.43 | 1.57 | 7.03 |
| 13 | Qwen3-8B | 1 | 23 | 20.76 | 65.2 | 6.61 | 1.65 | 8.35 |
| 12 | Qwen2.5-7B | 2 | 32 | 4.56 | 44.4 | 3.22 | 0.72 | 3.94 |
| 12 | Qwen2.5-7B | 1 | 34 | 7.15 | 46.8 | 3.18 | 0.38 | 3.56 |
| 11 | DeepSeek | 2 | 30 | 2.58 | 123.4 | 12.87 | 7.83 | 20.80 |
| 10 | DeepSeek | 1 | 26 | 4.33 | 133.8 | 12.69 | 7.69 | 20.42 |
| 07 | MiMo | 1 | 20 | 55.7 | 113.0 | 12.00 | 6.45 | 18.45 |
| 06 | MiMo | 2 | 20 | 38.0 | 118.8 | 12.25 | 8.50 | 20.85 |
| 04 | MiMo | 1 | 20 | 37.3 | 105.5 | 8.70 | 5.10 | 13.80 |
| 02 | MiMo（固定 5000 上限） | 1 | 40 | 30.55 | 115.7 | 10.70 | 5.35 | 16.08 |
| 01 | MiMo（固定 3600 上限） | 1 | 50 | 25.01 | 123.0 | 10.46 | 4.50 | 15.08 |

## 速度结论

1. DeepSeek 双路最快：约 2.58 秒/章。
2. GLM 双路第二：约 3.33 秒/章。
3. DeepSeek 单路 4.33 秒/章，Qwen2.5 双路 4.56 秒/章。
4. 阶跃星辰四路 5.33 秒/章，仍慢于 DeepSeek 双路约一倍。
5. MiMo 即使双路，仍在 38 秒/章左右，远慢于其他模型。

## 质量结论

- DeepSeek 在摘要长度、实体事实、事件和证据密度上整体最均衡。
- MiMo 的事件和事实密度也较高，但速度代价过大。
- 阶跃星辰四路的摘要长度已接近 DeepSeek，但事件密度只有约 0.93/章。
- GLM 速度突出，但事件密度仅约 0.27/章，不适合事件、伏笔和时间线问答。
- Qwen2.5 与 Qwen3 的摘要都偏短，事件抽取明显不足。

## 无效样本

- 03/03b：旧构建、新旧批次规划混跑，不能用于公平比较。
- 05：用户提前暂停，仅完成 8 章。
- 09：腾讯混元 TokenHub 可以连通，但返回 200 时 content 为空且耗尽 token，未能建库。
"@

[System.IO.File]::WriteAllText(
    (Join-Path $OutputDir '全模型知识库测试总对比.md'),
    $markdown,
    [System.Text.UTF8Encoding]::new($false)
)

Get-ChildItem -LiteralPath $OutputDir -Filter '全模型知识库测试总对比.*' |
    Select-Object FullName, Length, LastWriteTime
