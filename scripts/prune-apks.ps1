<#
  .SYNOPSIS
  builds/ 配下の全プロジェクトで、variant ごとに最新ビルド(versionCode 最大)以外の APK を消し、meta.json を作り直す。

  .DESCRIPTION
  Drive の容量を節約するため、配布フォルダには最新ビルドだけを置く。
  publish-apk.ps1 も置くたびに同じ整理をするので、普段は使わない(溜まった分を一度に片付ける用)。
  Drive の同期フォルダ上で消したファイルは Drive のゴミ箱に入る。容量を戻すにはゴミ箱を空にする(30 日で自動削除もされる)。
  APK 以外のファイル(icon.png など)と、規約外の名前の APK には触らない。

  .EXAMPLE
  .\prune-apks.ps1 -DryRun     # 消す対象を表示するだけ
  .\prune-apks.ps1
#>
param(
    [string]$Root = $null,
    [switch]$DryRun
)

$ErrorActionPreference = "Stop"
. (Join-Path $PSScriptRoot "apk-meta.ps1")

if (-not $Root) { $Root = if ($env:NOX_BUILDS_ROOT) { $env:NOX_BUILDS_ROOT } else { throw "環境変数 NOX_BUILDS_ROOT が無い(配布ルート。例: H:\マイドライブ\builds)。-Root で指定するか、環境変数を設定する" } }
if (-not (Test-Path $Root)) { throw "配布ルートが無い: $Root" }

foreach ($dir in Get-ChildItem -Path $Root -Directory | Sort-Object Name) {
    # meta.json が読めないフォルダがあれば、APK を消す前に止める(消してから止まると meta.json が消えた APK を指したまま残る)
    $null = Read-ProjectMeta $dir.FullName
    Remove-OlderApks -ProjectDir $dir.FullName -DryRun:$DryRun
    if (-not $DryRun) { Write-ProjectMeta -ProjectDir $dir.FullName }
}
