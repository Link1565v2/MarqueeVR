# Builds StormLight.exe and StormLight-Setup-<version>.exe with the C# compiler that comes with Windows.
# Run after: .\gradlew :desktop:packageApp
# Output: dist\StormLight-Setup-<version>.exe (the installer) and dist\StormLight-PC-<version>.zip (no install).
# The version comes from gradle.properties. To build a setup for testing: -App <a copy of the packaged app>
# -Version <its version> -Dist <a folder outside dist>.
# -Test builds StormLight Test instead, which installs beside the real app: dist\StormLight-Test-Setup-<version>.exe.
param([string] $Version, [string] $App, [string] $Dist, [switch] $Test)
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
if (-not $Version) {
    $Version = (Select-String -Path (Join-Path $root 'gradle.properties') -Pattern '^stormlight\.version=(\d+\.\d+\.\d+)\s*$').Matches[0].Groups[1].Value
}
if (-not $App) { $App = Join-Path $root 'desktop\build\StormLight' }
$work = Join-Path $root 'desktop\build\setup'
if (-not $Dist) { $Dist = Join-Path $root 'dist' }
$csc = Join-Path $env:WINDIR 'Microsoft.NET\Framework64\v4.0.30319\csc.exe'
if (-not (Test-Path (Join-Path $app 'runtime\bin\java.exe'))) { throw "Build the PC app first: .\gradlew :desktop:packageApp" }
if (-not (Test-Path $csc)) { throw "The .NET Framework 4 C# compiler wasn't found at $csc" }
New-Item -ItemType Directory -Force $work, $dist | Out-Null

# The icon is drawn from branding\stormlight-mark.svg by: java tools\MakeBrand.java
$name = if ($Test) { 'StormLight Test' } else { 'StormLight' }
$icon = Join-Path $PSScriptRoot $(if ($Test) { 'stormlight-test.ico' } else { 'stormlight.ico' })
if (-not (Test-Path $icon)) { throw "The icon is missing: $icon" }

# Steam's library pictures, drawn by the same script into desktop\installer\steam.
$art = foreach ($picture in 'portrait', 'wide', 'hero', 'logo') {
    $file = Join-Path $PSScriptRoot "steam\$picture.png"
    if (-not (Test-Path $file)) { throw "Steam artwork is missing: $file" }
    "-resource:$file,steam-$picture.png"
}

# The version, for both programs: what Windows shows in their properties, and what the setup says.
$versionFile = Join-Path $work 'Version.cs'
Set-Content $versionFile @"
using System.Reflection;
[assembly: AssemblyVersion("$Version.0")]
[assembly: AssemblyFileVersion("$Version.0")]
static class AppVersion {
  public const string Text = "$Version";
  public const string Name = "$name";
  public const bool Test = $(if ($Test) { 'true' } else { 'false' });
}
"@

# StormLight Test's program is kept out of the packaged app, which both setups are made from.
$exe = Join-Path $(if ($Test) { $work } else { $App }) "$name.exe"
Write-Host "Building $name.exe"
& $csc -nologo -nowarn:162,429 -target:winexe -optimize "-win32icon:$icon" "-out:$exe" $art `
    -r:System.Windows.Forms.dll $versionFile (Join-Path $PSScriptRoot 'Launcher.cs') (Join-Path $PSScriptRoot 'SteamLibrary.cs') (Join-Path $PSScriptRoot 'Previous.cs')
if ($LASTEXITCODE -ne 0) { throw "$name.exe could not be built." }

Write-Host 'Packing the app'
Add-Type -AssemblyName System.IO.Compression.FileSystem
$zip = Join-Path $work 'app.zip'
Remove-Item $zip -ErrorAction SilentlyContinue
[IO.Compression.ZipFile]::CreateFromDirectory($app, $zip, [IO.Compression.CompressionLevel]::Optimal, $false)
if ($Test) {
    $files = [IO.Compression.ZipFile]::Open($zip, 'Update')
    try {
        $real = $files.GetEntry('StormLight.exe')
        if ($real) { $real.Delete() }
        [void] [IO.Compression.ZipFileExtensions]::CreateEntryFromFile($files, $exe, "$name.exe")
    } finally { $files.Dispose() }
}

Write-Host 'Building the setup'
$setup = Join-Path $dist "$(if ($Test) { 'StormLight-Test-Setup' } else { 'StormLight-Setup' })-$version.exe"
& $csc -nologo -nowarn:162,429 -target:winexe -optimize "-win32icon:$icon" "-out:$setup" "-resource:$zip,app.zip" `
    "-resource:$icon,stormlight.ico" "-resource:$PSScriptRoot\setup-name.png,setup-name.png" $art `
    -r:System.Windows.Forms.dll -r:System.Drawing.dll -r:System.IO.Compression.dll -r:System.IO.Compression.FileSystem.dll `
    $versionFile (Join-Path $PSScriptRoot 'Setup.cs') (Join-Path $PSScriptRoot 'SteamLibrary.cs') (Join-Path $PSScriptRoot 'Previous.cs')
if ($LASTEXITCODE -ne 0) { throw 'The setup could not be built.' }

if ($Test) { Get-Item $setup | Select-Object Name; return }

Write-Host 'Packing the zip, for running without installing'
$portable = Join-Path $dist "StormLight-PC-$version.zip"
Remove-Item $portable -ErrorAction SilentlyContinue
[IO.Compression.ZipFile]::CreateFromDirectory($app, $portable, [IO.Compression.CompressionLevel]::Optimal, $true)

Get-Item $setup, $portable | Select-Object Name, @{ Name = 'MB'; Expression = { [math]::Round($_.Length / 1MB) } }
