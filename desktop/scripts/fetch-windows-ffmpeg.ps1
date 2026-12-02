# Fetches the official static Windows ffmpeg.exe into src-tauri/bin/ffmpeg.exe
# so the Tauri NSIS/MSI installer ships fully self-contained (zero extra installs).
$ErrorActionPreference = "Stop"

$RepoRoot = Split-Path -Parent $PSScriptRoot
$BinDir = Join-Path $RepoRoot "src-tauri\bin"
$DestExe = Join-Path $BinDir "ffmpeg.exe"

if (Test-Path $DestExe) {
  Write-Host "ffmpeg.exe already present at $DestExe"
  exit 0
}

New-Item -ItemType Directory -Force -Path $BinDir | Out-Null

$ZipUrl = "https://www.gyan.dev/ffmpeg/builds/ffmpeg-release-essentials.zip"
$TmpZip = Join-Path ([System.IO.Path]::GetTempPath()) ("netmirror-ffmpeg-" + [System.Guid]::NewGuid().ToString("N") + ".zip")

Write-Host "Downloading static Windows ffmpeg essentials..."
Invoke-WebRequest -Uri $ZipUrl -OutFile $TmpZip -UseBasicParsing

Write-Host "Extracting ffmpeg.exe..."
Add-Type -AssemblyName System.IO.Compression.FileSystem
$Zip = [System.IO.Compression.ZipFile]::OpenRead($TmpZip)
try {
  $Entry = $Zip.Entries | Where-Object { $_.FullName -like "*/bin/ffmpeg.exe" -or $_.Name -eq "ffmpeg.exe" } | Select-Object -First 1
  if (-not $Entry) {
    throw "ffmpeg.exe was not found inside downloaded archive"
  }
  [System.IO.Compression.ZipFileExtensions]::ExtractToFile($Entry, $DestExe, $true)
} finally {
  $Zip.Dispose()
  Remove-Item -Force -ErrorAction SilentlyContinue $TmpZip
}

$SizeMb = [Math]::Round((Get-Item $DestExe).Length / 1MB, 1)
Write-Host "Bundled ffmpeg.exe ready ($SizeMb MB) at $DestExe"
