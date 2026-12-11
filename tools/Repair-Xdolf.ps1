# Close Minecraft first. Only for the default Minecraft 1.21.10 Forge profile.
[CmdletBinding(SupportsShouldProcess)]
param([string]$GameDir = (Join-Path $env:APPDATA '.minecraft'))
$ErrorActionPreference = 'Stop'
$mods = Join-Path $GameDir 'mods'
$files = @(Get-ChildItem -LiteralPath $mods -File)
$old = @($files | Where-Object { $_.Name -in @('xdolf-4.0.0-dev.14.jar','xdolf-4.0.0-dev.16.jar') })
$iris = @($files | Where-Object Name -eq 'iris-forge-1.7.2+mc1.20.1-forge.jar')
if (!$old.Count -and !$iris.Count) { Write-Host 'None of the reported files remain. No changes.'; return }
$other = @($files | Where-Object { $_.Name -like 'xdolf*.jar' -and $_.Name -notin $old.Name })
if ($old.Count -and $other.Count) { throw 'Multiple Xdolf versions found. Check the mods folder before changing anything.' }
$backup = Join-Path $GameDir ('xdolf-backup-' + [guid]::NewGuid().ToString('N'))
$targets = @($old) + @($iris)
$targets | ForEach-Object { Write-Host "Back up $($_.FullName) to $backup" }
if (!$PSCmdlet.ShouldProcess($mods,'Move reported mods to backup and replace old Xdolf if present')) { return }
New-Item -ItemType Directory -Path $backup | Out-Null
if ($old.Count) {
    $repo = 'x0XP/xdolf-forge-1.21.10'
    $releases = Invoke-RestMethod "https://api.github.com/repos/$repo/releases?per_page=50"
    $assets = foreach ($release in $releases) {
        if ($release.draft -or $release.tag_name -notmatch '^xdolf-4\.0\.0-dev\.(\d+)$') { continue }
        if ([int]$Matches[1] -lt 22) { continue }
        $release.assets | Where-Object { $_.name -eq ($release.tag_name + '.jar') }
    }
    $asset = $assets | Sort-Object { [int]($_.name.Split('.')[-2]) } -Descending | Select-Object -First 1
    if (!$asset -or $asset.digest -notmatch '^sha256:[a-f0-9]{64}$') { throw 'No suitable release with a SHA-256 digest. Mods unchanged.' }
    $stage = Join-Path $backup 'update.download'
    $dest = Join-Path $mods $asset.name
    Invoke-WebRequest -UseBasicParsing -Uri $asset.browser_download_url -OutFile $stage
    if (('sha256:' + (Get-FileHash -LiteralPath $stage -Algorithm SHA256).Hash) -ne $asset.digest) { throw 'Checksum mismatch. Mods unchanged.' }
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    $zip = [IO.Compression.ZipFile]::OpenRead($stage)
    try {
        if (!$zip.GetEntry('META-INF/mods.toml') -or !$zip.GetEntry('xdolf.mixins.json')) { throw 'Invalid archive. Mods unchanged.' }
    } finally { $zip.Dispose() }
}
$moved = @()
try {
    foreach ($file in $targets) {
        [IO.File]::Move($file.FullName,(Join-Path $backup $file.Name))
        $moved += $file
    }
    if ($old.Count) { [IO.File]::Move($stage,$dest) }
} catch {
    foreach ($file in $moved) { [IO.File]::Move((Join-Path $backup $file.Name),$file.FullName) }
    throw
}
Write-Host "Repair complete. Original files saved in $backup"
