param(
    [Parameter(Mandatory = $true)]
    [int]$SchemaVersion,
    [Parameter(Mandatory = $true)]
    [string]$AppVersion
)

$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent $PSScriptRoot
$migrationRoot = Join-Path $projectRoot 'src/main/resources/db/migration'
$baselineRoot = Join-Path $projectRoot 'src/main/resources/db/baseline'
$outputPath = Join-Path $baselineRoot ("B{0}__app_{1}_full_schema.sql" -f $SchemaVersion, $AppVersion.Replace('.', '_'))

# 完整基线一经发布就和普通迁移一样冻结；脚本拒绝覆盖，避免重新生成已经被正式数据库记录校验和的资源。
if (Test-Path -LiteralPath $outputPath) {
    throw "完整数据库基线已经存在，禁止覆盖：$outputPath"
}

$migrationPaths = 1..$SchemaVersion | ForEach-Object {
    $prefix = "V${_}__"
    $matches = @(Get-ChildItem -LiteralPath $migrationRoot -File | Where-Object { $_.Name.StartsWith($prefix) })
    if ($matches.Count -ne 1) {
        throw "数据库迁移 V$_ 必须且只能匹配一个脚本，实际为 $($matches.Count) 个。"
    }
    $matches[0].FullName
}

New-Item -ItemType Directory -Path $baselineRoot -Force | Out-Null
$header = @"
-- ============================================================================
-- B${SchemaVersion} 完整初始化基线（首次随 AI Sync Tool $AppVersion 发布）
--
-- 仅允许空数据库使用；已有正式数据库必须继续执行 V<N> 连续迁移。该文件发布后永久冻结。
-- 当前基线由截至 V${SchemaVersion} 的纯新增结构迁移机械汇总；发布检查必须用结构指纹证明它与
-- V1 -> V${SchemaVersion} 增量路径完全一致。后续若迁移包含数据转换，应人工整理最终 DDL，不能
-- 把已淘汰的历史转换继续拼入新基线。
-- ============================================================================

"@
$body = $migrationPaths | ForEach-Object {
    "`n-- 来源：$(Split-Path -Leaf $_)`n" + [System.IO.File]::ReadAllText($_, [System.Text.Encoding]::UTF8).Trim() + "`n"
}
[System.IO.File]::WriteAllText($outputPath, $header + ($body -join "`n"), [System.Text.UTF8Encoding]::new($false))
Write-Output $outputPath
