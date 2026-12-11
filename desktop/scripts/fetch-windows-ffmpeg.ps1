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

$TmpZip = Join-Path ([System.IO.Path]::GetTempPath()) ("netmirror-ffmpeg-" + [System.Guid]::NewGuid().ToString("N") + ".zip")

$CandidateUrls = New-Object System.Collections.Generic.List[string]
try {
  $ApiHeaders = @{ "User-Agent" = "Mirror-CI" }
  if ($env:GITHUB_TOKEN) {
    $ApiHeaders["Authorization"] = "Bearer $($env:GITHUB_TOKEN)"
  }
  $LatestRelease = Invoke-RestMethod -Uri "https://api.github.com/repos/GyanD/codexffmpeg/releases/latest" -Headers $ApiHeaders -TimeoutSec 20
  $EssentialsAsset = $LatestRelease.assets | Where-Object { $_.name -like "*-essentials_build.zip" } | Select-Object -First 1
  if ($EssentialsAsset -and $EssentialsAsset.browser_download_url) {
    $CandidateUrls.Add([string]$EssentialsAsset.browser_download_url)
  }
} catch {
  Write-Warning "Could not query GyanD/codexffmpeg latest release API: $($_.Exception.Message)"
}

$CandidateUrls.Add("https://github.com/FFmpeg-Builds/FFmpeg-Builds/releases/download/latest/ffmpeg-master-latest-win64-gpl.zip")
$CandidateUrls.Add("https://www.gyan.dev/ffmpeg/builds/ffmpeg-release-essentials.zip")

$Downloaded = $false
foreach ($ZipUrl in $CandidateUrls) {
  for ($Attempt = 1; $Attempt -le 2; $Attempt++) {
    try {
      Write-Host "Downloading static Windows ffmpeg (attempt $Attempt): $ZipUrl"
      Invoke-WebRequest -Uri $ZipUrl -OutFile $TmpZip -UseBasicParsing -TimeoutSec 180
      if ((Test-Path $TmpZip) -and ((Get-Item $TmpZip).Length -gt 10MB)) {
        $Downloaded = $true
        break
      }
      throw "Downloaded archive is missing or unexpectedly small"
    } catch {
      Write-Warning "Download failed from $ZipUrl (attempt $Attempt): $($_.Exception.Message)"
      Remove-Item -Force -ErrorAction SilentlyContinue $TmpZip
      Start-Sleep -Seconds (3 * $Attempt)
    }
  }
  if ($Downloaded) { break }
}

if (-not $Downloaded) {
  throw "Failed to download Windows ffmpeg from all configured mirrors"
}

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
