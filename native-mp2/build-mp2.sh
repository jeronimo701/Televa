#!/usr/bin/env bash
# SPDX-License-Identifier: Apache-2.0
# Builds only FFmpeg's LGPL MP2, AC-3 and E-AC-3 decoders + the AndroidX 1.5.1 JNI wrapper.
set -euo pipefail

src="${1:?Usage: ./build-mp2.sh /path/to/ffmpeg-6.1.7 /path/to/android-ndk [abi [jobs]]}"
ndk="${2:?NDK path required}"
abi="${3:-x86_64}"
jobs="${4:-2}"
root="$(cd "$(dirname "$0")" && pwd)"
src="$(cd "$src" && pwd)"
ndk="$(cd "$ndk" && pwd)"
case "$(uname -s)" in
  MSYS*|MINGW*|CYGWIN*) host=windows-x86_64; ext=.exe ;;
  Darwin*) host=darwin-x86_64; ext= ;;
  Linux*) host=linux-x86_64; ext= ;;
  *) echo "Unsupported build host" >&2; exit 64 ;;
esac
tool="$ndk/toolchains/llvm/prebuilt/$host/bin"
case "$abi" in
  armeabi-v7a) triple=armv7a-linux-androideabi; arch=arm; cpu=armv7-a ;;
  arm64-v8a) triple=aarch64-linux-android; arch=aarch64; cpu=armv8-a ;;
  x86_64) triple=x86_64-linux-android; arch=x86_64; cpu=x86-64 ;;
  x86) triple=i686-linux-android; arch=x86; cpu=i686 ;;
  *) echo "Unsupported Android ABI: $abi" >&2; exit 64 ;;
esac
target="${triple}24"
cc="$tool/clang$ext"
cxx="$tool/clang++$ext"
readelf="$tool/llvm-readelf$ext"
mkdir -p "$root/build/$abi"
build="$(cd "$root/build/$abi" && pwd)"
cd "$build"
"$src/configure" --arch="$arch" --cpu="$cpu" --target-os=android --enable-cross-compile \
  --cc="$cc --target=$target" --cxx="$cxx --target=$target" --ld="$cc --target=$target" \
  --ar="$tool/llvm-ar$ext" --nm="$tool/llvm-nm$ext" --ranlib="$tool/llvm-ranlib$ext" --strip="$tool/llvm-strip$ext" \
  --enable-shared --disable-static --disable-everything --disable-autodetect \
  --disable-programs --disable-doc --disable-debug --disable-avformat --disable-avdevice \
  --disable-swscale --disable-postproc --disable-avfilter --disable-network --disable-symver --disable-asm \
  --enable-avutil --enable-avcodec --enable-swresample --enable-decoder=mp2,ac3,eac3 \
  --extra-ldflags="-Wl,-z,max-page-size=16384"
make -j"$jobs"
mkdir -p apk
for lib in avutil avcodec swresample; do
  cp -L "lib$lib/lib$lib.so" apk/
  "$readelf" -d "apk/lib$lib.so" | grep -q "SONAME.*\[lib$lib.so\]" || {
    echo "Expected Android soname not found in lib$lib.so" >&2
    exit 1
  }
done
"$cxx" --target="$target" -shared -fPIC -O2 -std=c++11 -static-libstdc++ \
  -idirafter "$src" -idirafter "$build" "$root/ffmpeg_jni.cc" -L"$build/apk" \
  -lavcodec -lswresample -lavutil -llog -landroid \
  -Wl,-z,max-page-size=16384 -Wl,-soname,libffmpegJNI.so -o "$build/apk/libffmpegJNI.so"
"$tool/llvm-strip$ext" --strip-unneeded apk/*.so
for f in apk/*.so; do
  "$readelf" -lW "$f" | awk '/ LOAD / { if($NF!="0x4000") exit 1; n++ } END { if(!n) exit 1 }'
done
"$readelf" -d apk/libffmpegJNI.so
grep -q '^#define CONFIG_MP2_DECODER 1$' config_components.h
grep -q '^#define CONFIG_AC3_DECODER 1$' config_components.h
grep -q '^#define CONFIG_EAC3_DECODER 1$' config_components.h
test "$(grep -cE '^#define CONFIG_.*_DECODER 1$' config_components.h)" = 3
grep -q '^#define CONFIG_GPL 0$' config.h
grep -q '^#define CONFIG_NONFREE 0$' config.h
out="$root/../app/src/main/jniLibs/$abi"
mkdir -p "$out"
cp apk/*.so "$out/"
echo "MP2/AC3/EAC3 $abi built, 16 KiB ELF alignment verified; staged in $out"