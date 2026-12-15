<#
  .SYNOPSIS
  ビルド済み APK を Google Drive の配布フォルダへ置き、meta.json を更新する。

  .DESCRIPTION
  各プロジェクトの README に書いてあった手打ちの copy コマンドの置き換え。
  - 配布先は $env:NOX_BUILDS_ROOT\<Project>\<Project>-<versionName>-<variant>.apk
    (NOX_BUILDS_ROOT が無ければ止まる。古い G: へは黙って置かない)
  - versionName / variant は APK 自身から読む(引数で嘘を書けない)
  - ビルド出力先を Drive に直接向けない(Drive Desktop の同期と Gradle の書き込みが競合する)
  - 同名の APK が既にあれば上書きする(同じ versionName の再ビルド)
  - Drive の容量節約のため、置いたあと同じ variant の古い版を消す(versionCode が最大のものだけ残す)。
    残したいときは -KeepOld
  - 配布フォルダに別のアプリがあるとき、同じ variant により新しい versionCode があるときは、置かずに止まる
    (後者は -KeepOld なら置ける)

  .EXAMPLE
  .\publish-apk.ps1 -Project photo-viewer -Apk ..\..\photo-viewer\app\build\outputs\apk\release\app-release.apk
  .\publish-apk.ps1 -Project photo-viewer -Apk ...\app-debug.apk -Description "写真ビューア"
  .\publish-apk.ps1 -Project photo-viewer -Apk ...\app-release.apk -Notes "写真を回して保存できるようにした"

  -Notes は「この版で変わること」を利用者向けに 1〜2 文で。meta.json の history に版ごとに残り、
  端末のアプリは、入っている版より新しい版の文を行と詳細に出す。古い APK を消しても文は残る。
#>
param(
    [Parameter(Mandatory)][string]$Project,
    [Parameter(Mandatory)][string]$Apk,
    [string]$Description = $null,
    [string]$Notes = $null,
    [ValidateSet("", "debug", "release")][string]$Variant = "",
    [switch]$KeepOld
)

$ErrorActionPreference = "Stop"
. (Join-Path $PSScriptRoot "apk-meta.ps1")

$root = if ($env:NOX_BUILDS_ROOT) { $env:NOX_BUILDS_ROOT } else { throw "環境変数 NOX_BUILDS_ROOT が無い(配布ルート。例: H:\マイドライブ\builds)。配布しない環境なら置かずに終える" }
if (-not (Test-Path $root)) { throw "配布ルートが無い(Google Drive Desktop は起動している?): $root" }

if (-not (Test-Path $Apk)) { throw "APK が無い: $Apk" }
$apkItem = Get-Item $Apk

if (-not $Variant) {
    # Gradle の既定出力名 app-debug.apk / app-release.apk から推定する
    if ($apkItem.Name -match '(debug|release)') { $Variant = $Matches[1] }
    else { throw "-Variant を指定してください(ファイル名から debug/release を判別できない): $($apkItem.Name)" }
}

$info = Read-ApkBadging $apkItem.FullName
$dest = Join-Path $root $Project
New-Item -ItemType Directory -Force -Path $dest | Out-Null
$destName = "$Project-$($info.versionName)-$Variant.apk"
$destPath = Join-Path $dest $destName

# 置く前に確かめる(置いてから止まると、コピー済みで meta.json が古いままになる)
# meta.json が読めなければここで止める(作り直すと版ごとの紹介文と説明が消える)
$null = Read-ProjectMeta $dest
$others = @(Get-FolderApks $dest | Where-Object { $_.Item.Name -ne $destName })
$foreign = $others | Where-Object { $_.Package -ne $info.packageName } | Select-Object -First 1
if ($foreign) {
    throw "配布フォルダ $Project には別のアプリ($($foreign.Package))がある。置く APK は $($info.packageName)。-Project を確かめる"
}
$newer = $others | Where-Object { $_.Variant -eq $Variant -and $_.Code -gt $info.versionCode } |
    Sort-Object Code -Descending | Select-Object -First 1
if ($newer -and -not $KeepOld) {
    throw "置く版(code $($info.versionCode))より新しい $($newer.Item.Name)(code $($newer.Code))がある。版を上げ忘れていないか確かめる。古い版を並べて置くなら -KeepOld"
}

Copy-Item -Path $apkItem.FullName -Destination $destPath -Force
Write-Output "copied: $destPath ($($info.packageName) v$($info.versionName) code $($info.versionCode))"

if (-not $KeepOld) { Remove-OlderApks -ProjectDir $dest -Keep $destPath }

Write-ProjectMeta -ProjectDir $dest -Description $Description -Notes $Notes -NotesFor $destName
