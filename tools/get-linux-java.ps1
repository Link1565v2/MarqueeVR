# Downloads the Java runtime that the Linux version comes with (Eclipse Temurin), into desktop/native-linux, and checks it.
$ErrorActionPreference = 'Stop'
$url = 'https://github.com/adoptium/temurin21-binaries/releases/download/jdk-21.0.13.1%2B2/OpenJDK21U-jre_x64_linux_hotspot_21.0.13.1_2.tar.gz'
$sha256 = '18f44fab9065217f3ba61d0eef8a7b5f3c3713aa7293001b0d4ac10ede3850f0'
$target = Join-Path $PSScriptRoot '../desktop/native-linux'
New-Item -ItemType Directory -Force $target | Out-Null
$archive = Join-Path $target 'jre.tar.gz'

Invoke-WebRequest $url -OutFile $archive
if ((Get-FileHash $archive -Algorithm SHA256).Hash -ne $sha256) {
  Remove-Item $archive
  throw 'The download does not match the expected checksum, so it was deleted.'
}
Write-Host "Java for Linux is in $(Resolve-Path $archive)"
