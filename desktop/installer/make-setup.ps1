# Builds MarqueeVR.exe and MarqueeVR-Setup-<version>.exe with the C# compiler that comes with Windows.
# Run after: .\gradlew :desktop:packageApp
# Output: dist\MarqueeVR-Setup-<version>.exe (the installer) and dist\MarqueeVR-PC-<version>.zip (no install).
$ErrorActionPreference = 'Stop'
$version = '0.1.0'
$root = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
$app = Join-Path $root 'desktop\build\MarqueeVR'
$work = Join-Path $root 'desktop\build\setup'
$dist = Join-Path $root 'dist'
$csc = Join-Path $env:WINDIR 'Microsoft.NET\Framework64\v4.0.30319\csc.exe'
if (-not (Test-Path (Join-Path $app 'runtime\bin\java.exe'))) { throw "Build the PC app first: .\gradlew :desktop:packageApp" }
if (-not (Test-Path $csc)) { throw "The .NET Framework 4 C# compiler wasn't found at $csc" }
New-Item -ItemType Directory -Force $work, $dist | Out-Null

Write-Host 'Drawing the icon'
& (Join-Path $app 'runtime\bin\java.exe') (Join-Path $PSScriptRoot 'MakeIcon.java') (Join-Path $work 'marquee.ico')
if ($LASTEXITCODE -ne 0) { throw 'The icon could not be drawn.' }

Write-Host 'Building MarqueeVR.exe'
& $csc -nologo -target:winexe -optimize "-win32icon:$work\marquee.ico" "-out:$app\MarqueeVR.exe" `
    -r:System.Windows.Forms.dll (Join-Path $PSScriptRoot 'Launcher.cs')
if ($LASTEXITCODE -ne 0) { throw 'MarqueeVR.exe could not be built.' }

Write-Host 'Packing the app'
Add-Type -AssemblyName System.IO.Compression.FileSystem
$zip = Join-Path $work 'app.zip'
Remove-Item $zip -ErrorAction SilentlyContinue
[IO.Compression.ZipFile]::CreateFromDirectory($app, $zip, [IO.Compression.CompressionLevel]::Optimal, $false)

Write-Host 'Building the setup'
$setup = Join-Path $dist "MarqueeVR-Setup-$version.exe"
& $csc -nologo -target:winexe -optimize "-win32icon:$work\marquee.ico" "-out:$setup" "-resource:$zip,app.zip" `
    -r:System.Windows.Forms.dll -r:System.Drawing.dll -r:System.IO.Compression.dll -r:System.IO.Compression.FileSystem.dll `
    (Join-Path $PSScriptRoot 'Setup.cs') (Join-Path $PSScriptRoot 'SteamLibrary.cs')
if ($LASTEXITCODE -ne 0) { throw 'The setup could not be built.' }

Write-Host 'Packing the zip, for running without installing'
$portable = Join-Path $dist "MarqueeVR-PC-$version.zip"
Remove-Item $portable -ErrorAction SilentlyContinue
[IO.Compression.ZipFile]::CreateFromDirectory($app, $portable, [IO.Compression.CompressionLevel]::Optimal, $true)

Get-Item $setup, $portable | Select-Object Name, @{ Name = 'MB'; Expression = { [math]::Round($_.Length / 1MB) } }
