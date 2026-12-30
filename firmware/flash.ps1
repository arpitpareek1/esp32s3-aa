# Builds a firmware (aa_esp32 by default) and uploads it to the ESP32-S3.
# Compiled files are kept in a fixed folder, so after the first (slow) build
# only changed files are recompiled. Progress is shown and saved to build.log.
#
#   powershell -ExecutionPolicy Bypass -File firmware\flash.ps1            # build + upload
#   powershell -ExecutionPolicy Bypass -File firmware\flash.ps1 -NoUpload  # build only
#   powershell -ExecutionPolicy Bypass -File firmware\flash.ps1 -Port COM6
param([string]$Port = "", [switch]$NoUpload, [string]$Firmware = "aa_esp32")

$cli = "$env:LOCALAPPDATA\arduino-cli\arduino-cli.exe"
$sketch = Join-Path $PSScriptRoot $Firmware
$build = "$env:LOCALAPPDATA\navtools\build\$Firmware"
$log = "$env:LOCALAPPDATA\navtools\build\build.log"
$fqbn = "esp32:esp32:esp32s3:FlashSize=16M,PSRAM=opi,PartitionScheme=app3M_fat9M_16MB"

# The version shown to the app comes from the VERSION file in the project folder.
$version = (Get-Content (Join-Path $PSScriptRoot "..\VERSION") -Raw).Trim()
$header = Join-Path $PSScriptRoot "aa_esp32\version.h"
$text = "#pragma once`n// Written by firmware/flash.ps1 from the VERSION file; do not edit.`n#define FW_VERSION `"$version`"`n"
if ((Get-Content $header -Raw -ErrorAction SilentlyContinue) -replace "`r", "" -ne $text) { [IO.File]::WriteAllText($header, $text) }

New-Item -ItemType Directory -Force $build | Out-Null
$cliArgs = @("compile", "-v", "--fqbn", $fqbn, "--build-path", $build)
if (-not $NoUpload) {
    if (-not $Port) {
        $Port = [System.IO.Ports.SerialPort]::GetPortNames() | Where-Object { $_ -in "COM5", "COM6" } | Select-Object -First 1
    }
    if (-not $Port) { Write-Error "ESP32 not found on COM5 or COM6. Is it plugged in?"; exit 1 }
    $cliArgs += @("--upload", "-p", $Port)
}

$start = Get-Date
& $cli @cliArgs $sketch 2>&1 | Tee-Object -FilePath $log
$ok = $LASTEXITCODE -eq 0
$secs = [int]((Get-Date) - $start).TotalSeconds
if ($ok) { Write-Host "`nDone in $secs s." -ForegroundColor Green }
else { Write-Host "`nFAILED after $secs s (log: $log)" -ForegroundColor Red; exit 1 }
