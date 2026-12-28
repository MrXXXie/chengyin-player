#!/usr/bin/env bash
# Offline, Linux/WSL or macOS, using a matching host NDK. No system install.
set -euo pipefail
root=$(cd "$(dirname "$0")/.." && pwd)
abi=${1:?arm64-v8a or x86_64}
ndk=${ANDROID_NDK_ROOT:?Set ANDROID_NDK_ROOT}
case "$abi" in
  arm64-v8a) arch=aarch64; target=aarch64-linux-android ;;
  x86_64) arch=x86_64; target=x86_64-linux-android ;;
  *) exit 2 ;;
esac
case "$(uname -s)" in
  Linux) host=linux-x86_64 ;;
  Darwin) host=darwin-x86_64 ;;
  *) exit 2 ;;
esac
ndk=$(cd "$ndk" && pwd)
tc="$ndk/toolchains/llvm/prebuilt/$host"
test -x "$tc/bin/${target}34-clang"
work=$(mktemp -d)
trap 'rm -rf -- "$work"' EXIT
cd "$work"
tar -xOf "$root/third_party/usbdac-0.2.6-source.tar.gz" usbdac-0.2.6/native/ffmpeg/vendor/ffmpeg-9.1.tar.xz > source.tar.xz
python3 - <<'PY'
import hashlib
if hashlib.sha256(open('source.tar.xz','rb').read()).hexdigest() != '1a4d394ae63d190a526cd052eb4415c156b5c5e2df37efab41a7de0b8fde2433':
    raise SystemExit('Unexpected FFmpeg archive')
PY
tar -xJf source.tar.xz
cd ffmpeg-9.1
./configure --prefix="$work/install" --arch="$arch" --target-os=android --enable-cross-compile \
  --cc="$tc/bin/${target}34-clang" --ar="$tc/bin/llvm-ar" --ranlib="$tc/bin/llvm-ranlib" \
  --strip="$tc/bin/llvm-strip" --sysroot="$tc/sysroot" --enable-pic --enable-static --disable-shared \
  --disable-everything --disable-network --disable-autodetect --disable-x86asm --disable-programs \
  --disable-doc --disable-avdevice --disable-avfilter --disable-swscale --disable-swresample \
  --enable-avcodec --enable-avformat --enable-avutil --enable-zlib \
  --enable-demuxer=mov,ape --enable-decoder=alac,ape,dst
make -j"${JOBS:-4}"
make install
for macro in ALAC_DECODER APE_DECODER DST_DECODER MOV_DEMUXER APE_DEMUXER; do
  grep -qx "#define CONFIG_$macro 1" config_components.h
done
dest="$root/.lossless/$abi"
mkdir -p "$dest"
cp -R "$work/install/include" "$work/install/lib" "$dest/"
cp config.h config_components.h COPYING.LGPLv2.1 "$dest/"
