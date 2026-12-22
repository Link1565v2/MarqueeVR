# Downloads libmpv, the video engine of the PC version, into desktop/native and checks it.
$ErrorActionPreference = 'Stop'
$name = 'mpv-dev-x86_64-20261210-git-afd386480c.7z'
$url = "https://github.com/shinchiro/mpv-winbuild-cmake/releases/download/20261210/$name"
$sha256 = '9f7cb0c52e4e1297aa5ab2e33fe59273b81646a8d93b9361042d8d4c875d3af5'
$target = Join-Path $PSScriptRoot '..\desktop\native'
$archive = Join-Path ([IO.Path]::GetTempPath()) $name

Invoke-WebRequest $url -OutFile $archive
if ((Get-FileHash $archive -Algorithm SHA256).Hash -ne $sha256) {
  Remove-Item $archive
  throw 'The download does not match the expected checksum, so it was deleted.'
}
New-Item -ItemType Directory -Force $target | Out-Null
& "$env:SystemRoot\System32\tar.exe" -xf $archive -C $target libmpv-2.dll
if ($LASTEXITCODE -ne 0) { throw 'The archive could not be unpacked.' }
Remove-Item $archive
Write-Host "libmpv-2.dll is in $(Resolve-Path $target)"
