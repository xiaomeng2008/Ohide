$ErrorActionPreference = 'Stop'

$root  = 'D:\deepseekharrnes\work\mm\zygisk'
$ndk   = 'D:\deepseekharrnes\work\tools\android-ndk-r26d\android-ndk-r26d'
$zip   = 'D:\deepseekharrnes\work\mm\环境伪装-zygisk-v1.0.zip'

if (-not (Test-Path "$ndk\ndk-build.cmd")) { throw "ndk-build not found at $ndk" }

Write-Host "== building zygisk .so =="
& "$ndk\ndk-build.cmd" -C $root -j 8 NDK_PROJECT_PATH=. APP_BUILD_SCRIPT=jni/Android.mk NDK_APPLICATION_MK=jni/Application.mk 2>&1 |
    Select-Object -Last 12

$so = "$root\libs\arm64-v8a\libnormsg_hide.so"
if (-not (Test-Path $so)) { throw "build produced no .so" }
Write-Host ("so size: {0:N0} KB" -f ((Get-Item $so).Length / 1KB))

New-Item -ItemType Directory -Force -Path "$root\module\zygisk" | Out-Null
Copy-Item $so "$root\module\zygisk\arm64-v8a.so" -Force
New-Item -ItemType File -Force -Path "$root\module\skip_mount" | Out-Null

Write-Host "== packaging =="
if (Test-Path $zip) { Remove-Item $zip -Force }
$7z = 'C:\Program Files\7-Zip\7z.exe'
& $7z a -tzip -mx=9 $zip "$root\module\*" | Out-Null
Write-Host ("zip: {0:N0} KB -> {1}" -f ((Get-Item $zip).Length / 1KB), $zip)
