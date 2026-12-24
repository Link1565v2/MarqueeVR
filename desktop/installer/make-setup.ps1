# Builds StormLight.exe and StormLight-Setup-<version>.exe with the C# compiler that comes with Windows.
# Run after: .\gradlew :desktop:packageApp
# Output: dist\StormLight-Setup-<version>.exe (the installer) and dist\StormLight-PC-<version>.zip (no install).
$ErrorActionPreference = 'Stop'
$version = '0.2.0'
$root = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
$app = Join-Path $root 'desktop\build\StormLight'
$work = Join-Path $root 'desktop\build\setup'
$dist = Join-Path $root 'dist'
$csc = Join-Path $env:WINDIR 'Microsoft.NET\Framework64\v4.0.30319\csc.exe'
if (-not (Test-Path (Join-Path $app 'runtime\bin\java.exe'))) { throw "Build the PC app first: .\gradlew :desktop:packageApp" }
if (-not (Test-Path $csc)) { throw "The .NET Framework 4 C# compiler wasn't found at $csc" }
New-Item -ItemType Directory -Force $work, $dist | Out-Null

# The icon is drawn from branding\stormlight-mark.svg by: java tools\MakeBrand.java
$icon = Join-Path $PSScriptRoot 'stormlight.ico'
if (-not (Test-Path $icon)) { throw "The icon is missing: $icon" }

# Steam's library pictures, drawn by the same script into desktop\installer\steam.
$art = foreach ($name in 'portrait', 'wide', 'hero', 'logo') {
    $file = Join-Path $PSScriptRoot "steam\$name.png"
    if (-not (Test-Path $file)) { throw "Steam artwork is missing: $file" }
    "-resource:$file,steam-$name.png"
}

Write-Host 'Building StormLight.exe'
& $csc -nologo -target:winexe -optimize "-win32icon:$icon" "-out:$app\StormLight.exe" $art `
    -r:System.Windows.Forms.dll (Join-Path $PSScriptRoot 'Launcher.cs') (Join-Path $PSScriptRoot 'SteamLibrary.cs')
if ($LASTEXITCODE -ne 0) { throw 'StormLight.exe could not be built.' }

Write-Host 'Packing the app'
Add-Type -AssemblyName System.IO.Compression.FileSystem
$zip = Join-Path $work 'app.zip'
Remove-Item $zip -ErrorAction SilentlyContinue
[IO.Compression.ZipFile]::CreateFromDirectory($app, $zip, [IO.Compression.CompressionLevel]::Optimal, $false)

Write-Host 'Building the setup'
$setup = Join-Path $dist "StormLight-Setup-$version.exe"
& $csc -nologo -target:winexe -optimize "-win32icon:$icon" "-out:$setup" "-resource:$zip,app.zip" `
    "-resource:$icon,stormlight.ico" "-resource:$PSScriptRoot\setup-name.png,setup-name.png" $art `
    -r:System.Windows.Forms.dll -r:System.Drawing.dll -r:System.IO.Compression.dll -r:System.IO.Compression.FileSystem.dll `
    (Join-Path $PSScriptRoot 'Setup.cs') (Join-Path $PSScriptRoot 'SteamLibrary.cs')
if ($LASTEXITCODE -ne 0) { throw 'The setup could not be built.' }

Write-Host 'Packing the zip, for running without installing'
$portable = Join-Path $dist "StormLight-PC-$version.zip"
Remove-Item $portable -ErrorAction SilentlyContinue
[IO.Compression.ZipFile]::CreateFromDirectory($app, $portable, [IO.Compression.CompressionLevel]::Optimal, $true)

Get-Item $setup, $portable | Select-Object Name, @{ Name = 'MB'; Expression = { [math]::Round($_.Length / 1MB) } }
