#Requires -Version 7
<#
  .SYNOPSIS
  配布の決まり(agent-rules/distribution.md)を、各アプリの AGENTS.md の目印の間へ写し直す。

  .DESCRIPTION
  - 写し先は、このチェックアウト(worktree でも)と、同じ親フォルダ(-Root)の直下にあるフォルダのうち、
    AGENTS.md の行頭に start の目印があるもの。一覧は持たない(公開リポジトリに非公開リポジトリの名前を載せないため)。
    同じリポジトリの別の worktree も目印があれば写す(出力にブランチ名を出す)
  - 差し替えるのは、行頭にある次の 2 行の間だけ。外側(そのアプリ固有の値など)には触らない
      <!-- nox-apk-manager:distribution:start ... -->
      <!-- nox-apk-manager:distribution:end -->
  - 目印が無い・二重にある AGENTS.md は書き換えずに知らせる(最初の 1 回は手で目印を入れる)
  - 改行コード(CRLF / LF)と BOM の有無は、写し先のファイルのものを保つ
  - コミットはしない。写したあと、各リポジトリでそれぞれの決まりに沿ってコミットする

  終了コード: 0 = 全部同じか写し直した / 1 = -Check でずれがあった / 2 = 目印が 1 組にならない対象があった・写し先が 1 つも無かった

  .EXAMPLE
  pwsh scripts\sync-agent-rules.ps1          # 写し直す
  pwsh scripts\sync-agent-rules.ps1 -Check   # 写しがずれていないかだけ見る
#>
param(
    # 各リポジトリの親フォルダ。既定はこのリポジトリの親
    [string]$Root = $null,
    [switch]$Check
)

$ErrorActionPreference = "Stop"
$repo = Split-Path -Parent $PSScriptRoot
$Root = if ($Root) { (Resolve-Path -LiteralPath $Root).Path } else { Split-Path -Parent $repo }

$startPrefix = "<!-- nox-apk-manager:distribution:start"
$startLine = "$startPrefix(nox-apk-manager の agent-rules/distribution.md から写した部分。ここは直接直さず、正本を直して scripts/sync-agent-rules.ps1 で写し直す) -->"
$endLine = "<!-- nox-apk-manager:distribution:end -->"
$startPattern = "(?m)^" + [regex]::Escape($startPrefix) + "[^\r\n]*"
$endPattern = "(?m)^" + [regex]::Escape($endLine) + "[ \t]*(?=\r?$)"

$source = [IO.File]::ReadAllText((Join-Path $repo "agent-rules\distribution.md"))
$body = ($source -replace "`r`n", "`n").TrimEnd("`n")

# 写し先は一覧に持たず、その場で探す(公開リポジトリに非公開リポジトリの名前を載せないため)。
# このチェックアウト自身と、$Root 直下のフォルダのうち、AGENTS.md の行頭に start の目印があるもの。
$repoFull = (Resolve-Path -LiteralPath $repo).Path
$dirs = @($repoFull) + @(Get-ChildItem -LiteralPath $Root -Directory |
    Where-Object { $_.FullName -ne $repoFull } |
    Sort-Object Name |
    ForEach-Object { $_.FullName })
$targets = @(foreach ($d in $dirs) {
    $p = Join-Path $d "AGENTS.md"
    if ((Test-Path -LiteralPath $p) -and [regex]::IsMatch([IO.File]::ReadAllText($p), $startPattern)) { $d }
})
if ($targets.Count -eq 0) { Write-Warning "目印のある AGENTS.md が 1 つも見つからない ($Root)"; exit 2 }

$utf8NoBom = New-Object System.Text.UTF8Encoding($false)
$utf8Bom = New-Object System.Text.UTF8Encoding($true)
$problems = 0
$stale = 0

foreach ($dir in $targets) {
    $name = Split-Path -Leaf $dir
    $path = Join-Path $dir "AGENTS.md"

    $bytes = [IO.File]::ReadAllBytes($path)
    $hasBom = $bytes.Length -ge 3 -and $bytes[0] -eq 0xEF -and $bytes[1] -eq 0xBB -and $bytes[2] -eq 0xBF
    $offset = if ($hasBom) { 3 } else { 0 }
    $text = $utf8NoBom.GetString($bytes, $offset, $bytes.Length - $offset)
    $eol = if ($text.Contains("`r`n")) { "`r`n" } else { "`n" }

    $starts = [regex]::Matches($text, $startPattern)
    $ends = [regex]::Matches($text, $endPattern)
    if ($starts.Count -ne 1 -or $ends.Count -ne 1 -or $ends[0].Index -lt $starts[0].Index) {
        Write-Warning "${name}: 行頭の目印が 1 組ちょうどにならない(start $($starts.Count) / end $($ends.Count))。手で直す"
        $problems++
        continue
    }

    $head = $text.Substring(0, $starts[0].Index)
    $tail = $text.Substring($ends[0].Index + $ends[0].Length)
    $block = (@($startLine) + ($body -split "`n") + @($endLine)) -join $eol
    $new = $head + $block + $tail

    if ($new -ceq $text) {
        Write-Output "${name}: 同じ"
        continue
    }
    if ($Check) {
        Write-Output "${name}: ずれている"
        $stale++
        continue
    }
    $enc = if ($hasBom) { $utf8Bom } else { $utf8NoBom }
    [IO.File]::WriteAllText($path, $new, $enc)
    $branch = git -C $dir branch --show-current 2>$null
    Write-Output "${name}: 写し直した(ブランチ $branch)"
}

if ($problems -gt 0) { exit 2 }
if ($stale -gt 0) { exit 1 }
exit 0
