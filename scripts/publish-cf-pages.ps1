param(
    [string]$BaseUrl = 'https://car.otrong.com',
    [string]$OutputDir,
    [string]$ArtifactsDir,
    [string]$CompanionTag,
    [string]$InstallerTag,
    [string[]]$ArchiveTags = @()
)

$ErrorActionPreference = 'Stop'
$project = Split-Path -Parent $PSScriptRoot
if (!$ArtifactsDir) { $ArtifactsDir = Join-Path $project 'artifacts' }
if (!$CompanionTag) {
    $manifest = Get-Content -LiteralPath (Join-Path $project 'band\src\manifest.json') -Raw | ConvertFrom-Json
    $CompanionTag = 'v' + $manifest.versionName
}
if ($CompanionTag -notmatch '^v\d{1,6}\.\d{1,6}\.\d{1,6}$') { throw 'Invalid companion release tag.' }
$installerName = 'wrist-car-control-installer.apk'
if (!$InstallerTag) {
    $bundledInstaller = Join-Path $ArtifactsDir "$CompanionTag/$installerName"
    if (!(Test-Path -LiteralPath $bundledInstaller -PathType Leaf)) {
        throw 'Set -InstallerTag to the separately published installer release.'
    }
    $InstallerTag = $CompanionTag
}
if ($InstallerTag -notmatch '^(installer-)?v\d{1,6}\.\d{1,6}\.\d{1,6}$') { throw 'Invalid installer release tag.' }
$tag = $CompanionTag
$version = $tag.Substring(1)

if (!$OutputDir) {
    $OutputDir = Join-Path $project 'artifacts\cf-pages'
}
$base = $BaseUrl.TrimEnd('/')
function Copy-VerifiedRelease([string]$ReleaseTag, [string[]]$Required) {
    $artifacts = Join-Path $ArtifactsDir $ReleaseTag
    $versionDir = Join-Path $OutputDir $ReleaseTag
    $checksumFile = Join-Path $artifacts 'SHA256SUMS.txt'
    New-Item -ItemType Directory -Path $versionDir -Force | Out-Null
    $assets = foreach ($line in Get-Content -LiteralPath $checksumFile) {
        if ($line -notmatch '^([a-fA-F0-9]{64})\s+([a-zA-Z0-9][a-zA-Z0-9_.-]+\.(apk|rpk|zip))$') {
            throw "Invalid checksum line in $checksumFile"
        }
        $digest = $Matches[1].ToLowerInvariant()
        $name = $Matches[2]
        $file = Get-Item -LiteralPath (Join-Path $artifacts $name)
        if ((Get-FileHash -LiteralPath $file.FullName -Algorithm SHA256).Hash -ine $digest) {
            throw "Checksum mismatch for $ReleaseTag/$name"
        }
        Copy-Item -LiteralPath $file.FullName -Destination $versionDir -Force
        [ordered]@{
            name = $name
            size = [int64]$file.Length
            state = 'uploaded'
            digest = 'sha256:' + $digest
            browser_download_url = "$base/$ReleaseTag/$name"
        }
    }
    foreach ($name in $Required) {
        if ($name -notin @($assets | ForEach-Object { $_.name })) { throw "Missing $ReleaseTag/$name" }
    }
    Copy-Item -LiteralPath $checksumFile -Destination $versionDir -Force
    return $assets
}

$companionNames = @('pocket-car-control.apk','wrist-car-control-watch.apk','wrist-car-control.rpk','wrist-car-control-lite.rpk')
$assets = @(Copy-VerifiedRelease $tag $companionNames)
$iconLink = ''
if ('vela-icon-variants.zip' -in $assets.name) {
    $iconLink = "<li><a href=`"./$tag/vela-icon-variants.zip`">Vela 可选桌面图标</a></li>"
    $assets = @($assets | Where-Object { $_.name -ne 'vela-icon-variants.zip' })
}
if ($InstallerTag -eq $tag) {
    $installerAssets = @($assets | Where-Object { $_.name -eq $installerName })
    if ($installerAssets.Count -ne 1) { throw "Missing $InstallerTag/$installerName" }
} else {
    $assets = @($assets | Where-Object { $_.name -in $companionNames })
    $installerAssets = @(Copy-VerifiedRelease $InstallerTag @($installerName) | Where-Object { $_.name -eq $installerName })
}
$channelReleases = @()
foreach ($archiveTag in ($ArchiveTags | Select-Object -Unique)) {
    if ($archiveTag -eq $tag -or $archiveTag -eq $InstallerTag) { continue }
    if ($archiveTag -notmatch '^(installer-|phone-|wear-)?v\d{1,6}\.\d{1,6}\.\d{1,6}$') { throw 'Invalid archive release tag.' }
    $required = switch -Regex ($archiveTag) {
        '^installer-' { $installerName }
        '^phone-' { $companionNames[0] }
        '^v' { $companionNames }
    }
    $archivedAssets = @(Copy-VerifiedRelease $archiveTag $required)
    if ($archiveTag -match '^(phone|wear)-') {
        $targetNames = if ($archiveTag.StartsWith('phone-')) { $companionNames[0] } else { $companionNames[1..3] }
        $channelAssets = @($archivedAssets | Where-Object { $_.name -in $targetNames })
        if ($channelAssets.Count -eq 0) { throw "No compatible packages in $archiveTag" }
        $notesFile = Join-Path (Join-Path $ArtifactsDir $archiveTag) 'RELEASE-NOTES.md'
        $channelNotes = if (Test-Path -LiteralPath $notesFile -PathType Leaf) {
            Get-Content -LiteralPath $notesFile -Raw
        } else { '' }
        $channelReleases += [ordered]@{
            tag_name = $archiveTag
            name = $archiveTag
            draft = $false
            prerelease = $false
            body = $channelNotes
            assets = $channelAssets
        }
    }
}

$notes = ''
$changelogPath = Join-Path $project 'CHANGELOG.md'
if (Test-Path -LiteralPath $changelogPath -PathType Leaf) {
    $changelog = Get-Content -LiteralPath $changelogPath -Raw
    $pattern = "(?ms)^## $([regex]::Escape($version))\r?\n\r?\n(.*?)(?=\r?\n## |\z)"
    if ($changelog -match $pattern) {
        $notes = $Matches[1].Trim()
    }
}

$release = [ordered]@{
    tag_name = $tag
    name = $tag
    draft = $false
    prerelease = $false
    body = $notes
    assets = $assets
}
$latestJson = $release | ConvertTo-Json -Depth 5
[IO.File]::WriteAllText((Join-Path $OutputDir 'latest.json'), $latestJson, (New-Object System.Text.UTF8Encoding($false)))

$updateDir = Join-Path $OutputDir 'updates'
New-Item -ItemType Directory -Path $updateDir -Force | Out-Null
$byVersion = @(@($release) + $channelReleases | Sort-Object `
    @{Expression = { [version]($_.tag_name -replace '^(phone-|wear-)?v', '') }; Descending = $true},
    @{Expression = { $_.tag_name -notmatch '^v' }; Descending = $false})
$shownAssets = @{}
foreach ($entry in $byVersion) {
    foreach ($asset in $entry.assets) {
        if (!$shownAssets.ContainsKey($asset.name)) {
            $shownAssets[$asset.name] = @{
                version = $entry.tag_name -replace '^(phone-|wear-)?v', 'v'
                tag = $entry.tag_name
            }
        }
    }
}
$activeTags = @($shownAssets.Values.tag) + @($tag)
$catalog = @{ releases = @($byVersion | Where-Object { $_.tag_name -in $activeTags }) }
[IO.File]::WriteAllText((Join-Path $updateDir 'latest.json'),
    ($catalog | ConvertTo-Json -Depth 8), (New-Object System.Text.UTF8Encoding($false)))

function PackageLink([string]$name, [string]$label) {
    $selected = $shownAssets[$name]
    return "<li><a href=`"./$($selected.tag)/$name`">$label $($selected.version)</a></li>"
}

$installerManifestDir = Join-Path $OutputDir 'installer'
New-Item -ItemType Directory -Path $installerManifestDir -Force | Out-Null
$installerVersion = $InstallerTag -replace '^installer-', ''
$installerRelease = [ordered]@{
    tag_name = $InstallerTag
    name = $installerVersion
    draft = $false
    prerelease = $false
    assets = $installerAssets
}
[IO.File]::WriteAllText((Join-Path $installerManifestDir 'latest.json'), ($installerRelease | ConvertTo-Json -Depth 5), (New-Object System.Text.UTF8Encoding($false)))

$migrationNote = ''
if ([version]$version -ge [version]'0.4.3') {
    $migrationNote = '<p>从旧包名版本升级时，新版会作为新应用安装。请手动下载新版安装助手，并在新版重新绑定小组件、授权车控和连接穿戴设备。<a href="https://github.com/zjs215/pocket-car-control#旧包名迁移与重新授权">查看迁移步骤</a></p>'
}

$indexHtml = @"
<!doctype html>
<html lang="zh-CN">
<head>
  <meta charset="utf-8" />
  <meta name="viewport" content="width=device-width, initial-scale=1" />
  <title>口袋车控与腕上车控 · 下载</title>
  <style>
    body { font-family: system-ui, -apple-system, sans-serif; background: #101318; color: #e8edf2; max-width: 640px; margin: 40px auto; padding: 0 20px; line-height: 1.6; }
    a { color: #75dcc2; text-decoration: none; }
    a:hover { text-decoration: underline; }
    .card { background: #181d24; border: 1px solid #27303c; border-radius: 14px; padding: 18px 20px; margin-top: 16px; }
    li { margin: 8px 0; }
  </style>
</head>
<body>
  <h1>口袋车控与腕上车控</h1>
  <p>Cloudflare Pages 国内加速分发节点。</p>
  $migrationNote
  <div class="card">
    <ul>
      <li id="installer"><a href="./$InstallerTag/$installerName">车控安装助手 $installerVersion</a></li>
      $(PackageLink $companionNames[0] '口袋车控手机端')
      $(PackageLink $companionNames[1] '小米 Watch 5 APK')
      $(PackageLink $companionNames[2] 'Vela 完整版 RPK')
      $(PackageLink $companionNames[3] 'Vela Lite RPK')
      $iconLink
      <li><a href="./$($shownAssets[$companionNames[0]].tag)/SHA256SUMS.txt">手机端 SHA-256</a> · <a href="./$tag/SHA256SUMS.txt">配套版 SHA-256</a> · <a href="./$InstallerTag/SHA256SUMS.txt">安装助手 SHA-256</a></li>
      <li><a href="./latest.json">latest.json</a></li>
    </ul>
  </div>
</body>
</html>
"@
[IO.File]::WriteAllText((Join-Path $OutputDir 'index.html'), $indexHtml, (New-Object System.Text.UTF8Encoding($false)))
Write-Output "Prepared Cloudflare Pages bundle at $OutputDir (companion $tag, installer $InstallerTag)"
