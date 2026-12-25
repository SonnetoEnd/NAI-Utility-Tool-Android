# Build with MNN v3.6.2 source (unmodified release zip) and NDK r27d.
$ErrorActionPreference='Stop'
Set-Location (Join-Path $PSScriptRoot '../..')
$cmake=(Resolve-Path .work/mnntool/cmake/data/bin/cmake.exe).Path
$ninja=(Resolve-Path .work/mnntool/bin/ninja.exe).Path.Replace('\','/')
$ndk=(Resolve-Path .work/android-ndk-r27d/build/cmake/android.toolchain.cmake).Path.Replace('\','/')
$src='.work/MNN-3.6.2'
$cpp=(Resolve-Path app/src/main/cpp).Path.Replace('\','/')
$loader="$src/source/core/FileLoader.cpp"
$utf=[Text.UTF8Encoding]::new($false)
$code=Get-Content $loader -Raw
if(!$code.Contains('pixai_reader.hpp')) {
    # Use a service-owned descriptor. Ignore the SAF provider's pathname.
    $code=$code.Replace('#include "core/FileLoader.hpp"', "#include ""core/FileLoader.hpp""\n#include ""$cpp/pixai_reader.hpp""".Replace('\n', [Environment]::NewLine))
    $code=$code.Replace('mFile = _OpenFile(mFilePath.c_str(), true);', 'mFile = mFilePath.find("pixai:")==0 ? fdopen(dup(atoi(mFilePath.c_str()+6)), "rb") : _OpenFile(mFilePath.c_str(), true);')
    $code=$code.Replace('return fseek(mFile, offset, SEEK_SET);','if (mFilePath.find("pixai:")==0) { mTotalSize=offset; return 0; } return fseek(mFile, offset, SEEK_SET);')
    $code=$code.Replace('return fread(buffer, 1, size, mFile) == size;', 'if (mFilePath.find("pixai:")==0) { if (!pixai::read(fileno(mFile),mTotalSize,buffer,size)) { MNN_ERROR("Invalid weight range %zu %lld\n",mTotalSize,(long long)size); _exit(74); } mTotalSize+=size; return true; } return fread(buffer, 1, size, mFile) == size;')
    [IO.File]::WriteAllText((Resolve-Path $loader).Path,$code,$utf)
}
if (!(Select-String -Path "$src/CMakeLists.txt" -SimpleMatch '/pixai.cpp')) {
    [IO.File]::AppendAllText((Resolve-Path "$src/CMakeLists.txt").Path, [Environment]::NewLine+"target_sources(MNN PRIVATE ""$cpp/pixai.cpp"")"+[Environment]::NewLine,$utf)
}
if (!(Select-String -Path "$src/CMakeLists.txt" -SimpleMatch 'MNN PRIVATE c++_static')) {
    [IO.File]::AppendAllText((Resolve-Path "$src/CMakeLists.txt").Path, [Environment]::NewLine+'target_link_libraries(MNN PRIVATE c++_static c++abi)'+[Environment]::NewLine,$utf)
}
& $cmake -G Ninja -S $src -B .work/mnnbuild "-DCMAKE_TOOLCHAIN_FILE=$ndk" "-DCMAKE_MAKE_PROGRAM=$ninja" -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-28 -DANDROID_STL=c++_static -DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON -DCMAKE_BUILD_TYPE=Release -DMNN_BUILD_TOOLS=OFF -DMNN_OPENCL=ON -DMNN_SEP_BUILD=OFF -DMNN_BUILD_SHARED_LIBS=ON -DMNN_USE_LOGCAT=ON -DMNN_BUILD_DEMO=OFF -DMNN_BUILD_TEST=OFF -DMNN_BUILD_BENCHMARK=OFF -DMNN_BUILD_CONVERTER=OFF -DMNN_SUPPORT_BF16=OFF
if ($LASTEXITCODE) { throw 'MNN configure failed' }
& $cmake --build .work/mnnbuild --target MNN -j 10
if ($LASTEXITCODE) { throw 'MNN compile failed' }
Copy-Item (Get-ChildItem .work/mnnbuild -Recurse -Filter libMNN.so | Select-Object -First 1).FullName app/src/main/jniLibs/arm64-v8a/
& .work/android-ndk-r27d/toolchains/llvm/prebuilt/windows-x86_64/bin/llvm-strip.exe --strip-unneeded app/src/main/jniLibs/arm64-v8a/libMNN.so
if ($LASTEXITCODE) { throw 'Strip failed' }
