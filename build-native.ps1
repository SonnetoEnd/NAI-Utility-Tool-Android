# Rebuild the bundled Android JNI bridge with the official NCNN Vulkan distribution.
param([string]$Ndk = ".work/android-ndk-r27d",
      [string]$Ncnn = ".work/ncnn-20261020-android-vulkan-shared",
      [string[]]$Abis = @("arm64-v8a"))
$ErrorActionPreference = 'Stop'
Set-Location -LiteralPath $PSScriptRoot
$targets = @{"arm64-v8a"="aarch64"; "armeabi-v7a"="armv7a"; "x86_64"="x86_64"; "x86"="i686"}
$compiler = Join-Path $Ndk "toolchains/llvm/prebuilt/windows-x86_64/bin/clang++.exe"
foreach ($abi in $Abis) {
    if (!$targets.ContainsKey($abi)) { throw "Unsupported ABI" }
    $target = $targets[$abi] + "-linux-android" + $(if ($abi -eq "armeabi-v7a") { "eabi" }) + "28"
    $dest = "app/src/main/jniLibs/$abi"
    New-Item -ItemType Directory -Path $dest -Force | Out-Null
    & $compiler "--target=$target" -O3 -std=c++17 -fPIC -shared -static-libstdc++ -fvisibility=hidden '-Wl,-z,max-page-size=16384' '-Wl,--no-undefined' '-Wl,-s' "-I$Ncnn/$abi/include/ncnn" app/src/main/cpp/upscale.cpp "-L$Ncnn/$abi/lib" -lncnn -landroid -ljnigraphics -o "$dest/libnai_sr.so"
    if ($LASTEXITCODE) { throw "Native compile failed" }
    Copy-Item -LiteralPath "$Ncnn/$abi/lib/libncnn.so" -Destination $dest -Force
}
