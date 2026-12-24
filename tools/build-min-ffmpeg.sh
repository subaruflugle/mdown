#!/usr/bin/env bash
# Builds a small static ffmpeg + ffprobe for one Android ABI.
#
# The app only ever asks ffmpeg to put a picture and its sound into one file, and to remux what
# yt-dlp already downloaded. That needs containers and bitstream filters, not codecs, filters or
# network support, so everything else is switched off: the result is a couple of megabytes instead
# of the 30 MB FFmpeg package this app used to ship.
set -euo pipefail

abi="${1:?usage: build-min-ffmpeg.sh <armeabi-v7a|arm64-v8a|x86_64> <out-dir>}"
out="${2:?usage: build-min-ffmpeg.sh <abi> <out-dir>}"
version="${FFMPEG_VERSION:-7.1.1}"

ndk="${ANDROID_NDK_LATEST_HOME:-${ANDROID_NDK_HOME:-${ANDROID_NDK_ROOT:-}}}"
if [ -z "$ndk" ] && [ -n "${ANDROID_SDK_ROOT:-}" ]; then
  for candidate in "$ANDROID_SDK_ROOT"/ndk/*; do
    [ -d "$candidate" ] && ndk="$candidate"
  done
fi
[ -n "$ndk" ] || { echo "Android NDK not found" >&2; exit 1; }
toolchain="$ndk/toolchains/llvm/prebuilt/linux-x86_64"
[ -d "$toolchain" ] || { echo "NDK toolchain missing: $toolchain" >&2; exit 1; }
api=24

case "$abi" in
  armeabi-v7a) arch=arm;     cpu=armv7-a; triple=armv7a-linux-androideabi; extra=(--enable-neon) ;;
  arm64-v8a)   arch=aarch64; cpu=armv8-a; triple=aarch64-linux-android;     extra=() ;;
  x86_64)      arch=x86_64;  cpu=x86-64;  triple=x86_64-linux-android;      extra=(--disable-x86asm) ;;
  *) echo "unknown abi: $abi" >&2; exit 1 ;;
esac

# The build happens in a temporary directory, so the output has to be pinned down first.
mkdir -p "$out"
out="$(cd "$out" && pwd)"

work="$(mktemp -d)"
cd "$work"
curl -fsSL "https://ffmpeg.org/releases/ffmpeg-$version.tar.xz" -o ffmpeg.tar.xz
tar xf ffmpeg.tar.xz

# libmp3lame, so the song row can produce a real MP3 instead of an m4a file.
lame_version=3.100
curl -fsSL "https://downloads.sourceforge.net/project/lame/lame/$lame_version/lame-$lame_version.tar.gz" \
  -o lame.tar.gz
tar xf lame.tar.gz
(
  cd "lame-$lame_version"
  ./configure --host="$triple" --prefix="$work/lame" \
    CC="$toolchain/bin/${triple}${api}-clang" \
    AR="$toolchain/bin/llvm-ar" RANLIB="$toolchain/bin/llvm-ranlib" \
    CFLAGS="-O2 -fPIC" LDFLAGS="-pie" \
    --disable-shared --enable-static --disable-frontend
  make -j"$(nproc)"
  make install
)

cd "ffmpeg-$version"

./configure \
  --prefix="$work/prefix" \
  --target-os=android --arch="$arch" --cpu="$cpu" \
  --enable-cross-compile --sysroot="$toolchain/sysroot" \
  --cc="$toolchain/bin/${triple}${api}-clang" \
  --cxx="$toolchain/bin/${triple}${api}-clang++" \
  --ar="$toolchain/bin/llvm-ar" --ranlib="$toolchain/bin/llvm-ranlib" \
  --nm="$toolchain/bin/llvm-nm" --strip="$toolchain/bin/llvm-strip" \
  --extra-cflags="-fPIE -I$work/lame/include" \
  --extra-ldflags="-pie -L$work/lame/lib" \
  --enable-libmp3lame --enable-encoder=libmp3lame \
  --enable-decoder=aac,aac_latm,mp3,opus,vorbis,flac,alac \
  --enable-static --disable-shared --disable-doc --disable-debug \
  --disable-autodetect --disable-network --disable-everything \
  --enable-ffmpeg --enable-ffprobe \
  --enable-protocol=file --enable-protocol=pipe \
  --enable-demuxer=mov,matroska,mp3,aac,ogg,flac,wav,mpegts,hls,image2,concat \
  --enable-muxer=mp4,mov,ipod,matroska,webm,mp3,ogg,adts,wav,image2 \
  --enable-parser=h264,hevc,av1,vp9,aac,opus,vorbis,mpegaudio,flac \
  --enable-bsf=aac_adtstoasc,h264_mp4toannexb,hevc_mp4toannexb,vp9_superframe,extract_extradata \
  "${extra[@]}"

make -j"$(nproc)" ffmpeg ffprobe

mkdir -p "$out"
"$toolchain/bin/llvm-strip" -o "$out/ffmpeg" ffmpeg
"$toolchain/bin/llvm-strip" -o "$out/ffprobe" ffprobe
"$toolchain/bin/llvm-readelf" -h "$out/ffmpeg" | grep -E "Class|Machine|Type" || true
ls -l "$out"
