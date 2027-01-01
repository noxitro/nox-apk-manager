<#
  APK から package 名 / versionName / versionCode / ラベル を読む共通関数。
  publish-apk.ps1・regen-meta.ps1・prune-apks.ps1 から dot-source して使う。

  aapt2 は Android SDK の build-tools から一番新しいものを選ぶ。
#>

$script:Sdk = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { "$env:LOCALAPPDATA\Android\Sdk" }

function Get-Aapt2 {
    $candidates = Get-ChildItem -Path (Join-Path $script:Sdk "build-tools") -Directory -ErrorAction Stop |
        Sort-Object { [version]($_.Name -replace '[^0-9.].*$', '') } -Descending
    foreach ($dir in $candidates) {
        $exe = Join-Path $dir.FullName "aapt2.exe"
        if (Test-Path $exe) { return $exe }
    }
    throw "aapt2.exe が build-tools に見つかりません: $script:Sdk"
}

<#
  .SYNOPSIS
  APK のマニフェスト情報をハッシュテーブルで返す。
  読めない APK は例外にする(黙って空を返すと meta.json が壊れた状態で配布される)。
#>
function Read-ApkBadging([string]$ApkPath) {
    $aapt = Get-Aapt2
    # aapt2 は UTF-8 で書き出す。コンソールの文字コードが Shift_JIS などだと日本語のアプリ名を読み違えるので、読む間だけ合わせる
    $previousEncoding = [Console]::OutputEncoding
    try {
        [Console]::OutputEncoding = New-Object System.Text.UTF8Encoding $false
        $lines = & $aapt dump badging $ApkPath 2>&1
    } finally {
        [Console]::OutputEncoding = $previousEncoding
    }
    if ($LASTEXITCODE -ne 0) { throw "aapt2 dump badging に失敗: $ApkPath`n$lines" }
    $pkgLine = $lines | Where-Object { $_ -like "package:*" } | Select-Object -First 1
    if (-not $pkgLine) { throw "package 行が無い: $ApkPath" }
    $get = {
        param($key)
        if ($pkgLine -match "$key='([^']*)'") { $Matches[1] } else { $null }
    }
    $label = ($lines | Where-Object { $_ -like "application-label:*" } | Select-Object -First 1)
    $labelValue = if ($label -match "application-label:'([^']*)'") { $Matches[1] } else { $null }
    return @{
        packageName = & $get 'name'
        versionCode = [int](& $get 'versionCode')
        versionName = & $get 'versionName'
        label       = $labelValue
    }
}

function Get-Sha256([string]$Path) {
    (Get-FileHash -Algorithm SHA256 -Path $Path).Hash.ToLowerInvariant()
}

<#
  .SYNOPSIS
  ファイル名 <name>-<version>-<debug|release>.apk から variant を取り出す。
  規約外の名前は $null(呼び出し側で弾く)。
#>
function Get-VariantFromName([string]$FileName) {
    if ($FileName -match '-(debug|release)\.apk$') { return $Matches[1] }
    return $null
}

<#
  .SYNOPSIS
  配布フォルダの規約どおりの名前の APK を、variant・versionCode・package 名つきで返す。
  meta.json に同じ名前・同じサイズの行があればそれを使い、無ければ aapt2 で読む
  (Drive がストリーミング設定だと、aapt2 で読むたびに APK を丸ごと取ってくるため)。
#>
function Get-FolderApks([string]$ProjectDir) {
    $known = @{}
    $metaPath = Join-Path $ProjectDir "meta.json"
    if (Test-Path $metaPath) {
        try {
            $meta = Get-Content -Raw -Encoding UTF8 $metaPath | ConvertFrom-Json
            foreach ($b in @($meta.builds)) {
                if ($b.file -and $meta.packageName) { $known[$b.file] = @{ Size = $b.size; Code = [int]$b.versionCode; Package = $meta.packageName } }
            }
        } catch { $known = @{} }
    }
    foreach ($apk in Get-ChildItem -Path $ProjectDir -Filter *.apk -File) {
        $variant = Get-VariantFromName $apk.Name
        if (-not $variant) { continue }  # 規約外の名前は版が分からないので触らない
        $k = $known[$apk.Name]
        if ($k -and $k.Size -eq $apk.Length) {
            $code = $k.Code; $package = $k.Package
        } else {
            $info = Read-ApkBadging $apk.FullName
            $code = $info.versionCode; $package = $info.packageName
        }
        [pscustomobject]@{ Item = $apk; Variant = $variant; Code = $code; Package = $package }
    }
}

<#
  .SYNOPSIS
  1 つの配布フォルダで、variant ごとに versionCode が最大の APK だけを残し、ほかを消す。
  Drive の容量を節約するため、配布フォルダには最新ビルドだけを置く運用にしている。
  Drive の同期フォルダ上で消したファイルは Drive のゴミ箱に入る(空にするまで容量は戻らない)。
  -Keep は置いたばかりの APK のパス。versionCode が同じ APK があれば、これを残す。
  これより大きい versionCode が同じ variant にあれば、その variant は何も消さずに警告する。
  別 package の APK が混ざっていれば、何も消さずに止める。
  -DryRun なら消さずに対象を表示するだけ。
#>
function Remove-OlderApks([string]$ProjectDir, [string]$Keep = $null, [switch]$DryRun) {
    $apks = @(Get-FolderApks $ProjectDir)
    $packages = @($apks | ForEach-Object Package | Sort-Object -Unique)
    if ($packages.Count -gt 1) {
        throw "同じフォルダに別 package の APK が混ざっているので、何も消さない: $ProjectDir ($($packages -join ' / '))"
    }
    $keepName = if ($Keep) { Split-Path -Leaf $Keep } else { $null }
    $targets = @(foreach ($group in $apks | Group-Object Variant) {
        $sorted = @($group.Group | Sort-Object @{ e = { $_.Code }; Descending = $true },
            @{ e = { $_.Item.Name -eq $keepName }; Descending = $true },
            @{ e = { $_.Item.LastWriteTime }; Descending = $true })
        $kept = $group.Group | Where-Object { $_.Item.Name -eq $keepName }
        if ($kept -and $sorted[0].Item.Name -ne $keepName) {
            Write-Warning "置いた版($keepName, code $($kept.Code))より新しい版がある($($sorted[0].Item.Name), code $($sorted[0].Code))ので、$($group.Name) の古い版は消さない"
            continue
        }
        $sorted | Select-Object -Skip 1 | ForEach-Object { $_.Item.FullName }
    })
    if ($DryRun) { $targets | ForEach-Object { Write-Output "would remove: $_" }; return }

    # Drive Desktop はまとめて消すと一部を黙って復元する(2026-10-01 実測で 2 割ほど)。消えたか確かめて消し直す
    $pending = $targets
    for ($try = 1; $pending -and $try -le 5; $try++) {
        $pending | ForEach-Object { Remove-Item -LiteralPath $_ -ErrorAction SilentlyContinue }
        Start-Sleep -Seconds 10
        $pending = @($pending | Where-Object { Test-Path -LiteralPath $_ })
    }
    $targets | Where-Object { $pending -notcontains $_ } | ForEach-Object { Write-Output "removed: $_" }
    if ($pending) { Write-Warning "消せなかった(Drive が復元し続ける): $($pending -join ', ')" }
}

<#
  .SYNOPSIS
  配布フォルダの meta.json を読む。無いか空なら $null。
  あるのに JSON として読めなければ止める。黙って作り直すと、APK から作り直せない history(版ごとの紹介文)と
  説明が消えるため。APK を置いたり消したりする前に呼んで、置きかけで止まらないようにする。
#>
function Read-ProjectMeta([string]$ProjectDir) {
    $metaPath = Join-Path $ProjectDir "meta.json"
    if (-not (Test-Path -LiteralPath $metaPath)) { return $null }
    $text = Get-Content -LiteralPath $metaPath -Raw -Encoding UTF8
    if (-not $text -or -not $text.Trim()) { return $null }
    try { return $text | ConvertFrom-Json }
    catch { throw "meta.json が JSON として読めないので止める(作り直すと版ごとの紹介文と説明が消える)。手で直してから実行し直す: $metaPath`n$($_.Exception.Message)" }
}

<#
  .SYNOPSIS
  1 つの配布フォルダ(builds/<project>/)を走査して meta.json を書く。
  既存の meta.json の description と label(手で直した分)、各行の手で足したキー(notes など)は引き継ぐ。
  既存の meta.json が JSON として読めなければ、書かずに止める(Read-ProjectMeta)。
  history(版ごとの紹介文)は APK と別に持ち、APK が消えても落とさない。-Notes を渡すと、
  -NotesFor(置いた APK のファイル名)の版の紹介文として足す(同じ版があれば置き換える)。
  各行に手で書いてあった notes は、history に同じ版が無ければ history に移す。
#>
function Write-ProjectMeta([string]$ProjectDir, [string]$Description = $null, [string]$Notes = $null, [string]$NotesFor = $null) {
    $project = Split-Path -Leaf $ProjectDir
    $metaPath = Join-Path $ProjectDir "meta.json"
    $existing = Read-ProjectMeta $ProjectDir

    $builds = @()
    $packageName = $null
    $label = $null
    foreach ($apk in Get-ChildItem -Path $ProjectDir -Filter *.apk -File | Sort-Object Name) {
        $variant = Get-VariantFromName $apk.Name
        if (-not $variant) {
            Write-Warning "規約外の名前なので meta.json に載せない: $($apk.Name)"
            continue
        }
        $info = Read-ApkBadging $apk.FullName
        if ($packageName -and $info.packageName -ne $packageName) {
            throw "同じフォルダに別 package の APK が混ざっている: $packageName / $($info.packageName) ($($apk.Name))"
        }
        $packageName = $info.packageName
        if ($info.label) { $label = $info.label }
        $build = [ordered]@{
            file        = $apk.Name
            variant     = $variant
            versionName = $info.versionName
            versionCode = $info.versionCode
            size        = $apk.Length
            sha256      = Get-Sha256 $apk.FullName
            builtAt     = $apk.LastWriteTime.ToString("o")
        }
        # 手で足したキー(notes など)は、同じファイル名の行から引き継ぐ
        $old = if ($existing) { @($existing.builds) | Where-Object { $_.file -eq $apk.Name } | Select-Object -First 1 }
        if ($old) {
            foreach ($p in $old.PSObject.Properties) {
                if (-not $build.Contains($p.Name)) { $build[$p.Name] = $p.Value }
            }
        }
        $builds += $build
    }
    if (-not $builds) {
        Write-Warning "APK が無いので meta.json を書かない: $ProjectDir"
        return
    }

    if (-not $Description) {
        $Description = if ($existing -and $existing.description) { $existing.description } else { "" }
    }

    # 説明は版をまたいで残るので、版の話を書くと更新のたびに古びて、一覧に別の版の番号が出続ける
    if ($Description -match '(?<![\d.])\d+\.\d+(\.\d+)?\s*[::]') {
        Write-Warning "説明に版の番号($($Matches[0]))がある。説明には何のアプリかを書き、この版で変わることは -Notes に書く: $Description"
    }

    # 版ごとの紹介文。versionCode で 1 つにまとめ、新しい順に並べる
    $history = [ordered]@{}
    if ($existing -and $existing.history) {
        foreach ($h in @($existing.history)) {
            if ($h.notes -and -not $history.Contains([long]$h.versionCode)) { $history[[long]$h.versionCode] = $h }
        }
    }
    $oldRows = if ($existing) { @($existing.builds) } else { @() }
    foreach ($b in @($oldRows) + @($builds | ForEach-Object { [pscustomobject]$_ })) {
        if ($b -and $b.notes -and -not $history.Contains([long]$b.versionCode)) {
            $history[[long]$b.versionCode] = [ordered]@{
                versionCode = [long]$b.versionCode
                versionName = $b.versionName
                notes       = $b.notes
                # ConvertFrom-Json は ISO の日時を DateTime にして返す。文字列にすると地域の書式になるので、ここで形を決める
                date        = if ($b.builtAt -is [datetime]) { $b.builtAt.ToString("yyyy-MM-dd") }
                              elseif ("$($b.builtAt)".Length -ge 10) { "$($b.builtAt)".Substring(0, 10) } else { $null }
            }
        }
    }
    # 空白だけの -Notes は無いものとして扱う(同じ版の紹介文を空で上書きしない。CI の notes-file と同じ)
    $noteText = if ($Notes) { $Notes.Trim() } else { "" }
    if ($noteText) {
        $target = $builds | Where-Object { $_.file -eq $NotesFor } | Select-Object -First 1
        if (-not $target) { throw "-Notes を付ける APK が meta.json に無い: $NotesFor" }
        $history[[long]$target.versionCode] = [ordered]@{
            versionCode = [long]$target.versionCode
            versionName = $target.versionName
            notes       = $noteText
            date        = (Get-Date).ToString("yyyy-MM-dd")
        }
    }
    $historyList = @($history.Values | Sort-Object @{ e = { [long]$_.versionCode }; Descending = $true })
    if ($existing -and $existing.label -and -not $label) { $label = $existing.label }

    $meta = [ordered]@{
        schema      = 1
        project     = $project
        packageName = $packageName
        label       = $label
        description = $Description
        builds      = $builds
        history     = $historyList
        updatedAt   = (Get-Date).ToString("o")
    }
    # BOM 無し UTF-8。アプリ側は kotlinx.serialization で読むので BOM があると落ちる。
    $json = $meta | ConvertTo-Json -Depth 5
    [System.IO.File]::WriteAllText($metaPath, $json, (New-Object System.Text.UTF8Encoding $false))
    Write-Output "meta.json: $metaPath ($($builds.Count) builds, $packageName)"
}
