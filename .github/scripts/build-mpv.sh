#!/usr/bin/env bash
# 编译 mpv 原生库 (arm64); 由 workflow 循环调用, 失败 (比如 GitHub 返回 503) 会自动重试
set -e
cd "$(dirname "$0")/../../mpv-native/buildscripts"
chmod +x *.sh include/*.sh scripts/*.sh
export WGET="wget --progress=dot:giga --tries=8 --waitretry=10 --retry-connrefused --retry-on-http-error=429,500,502,503,504"
mkdir -p sdk
ln -sfn "$ANDROID_HOME" sdk/android-sdk-linux
IN_CI=1 ./include/download-sdk.sh
if [ ! -f prefix/arm64/lib/libmpv.so ]; then
  IN_CI=1 ./include/download-deps.sh
  mkdir -p deps/mpv
  $WGET https://github.com/mpv-player/mpv/archive/master.tar.gz -O master.tgz
  tar -xzf master.tgz -C deps/mpv --strip-components=1
  rm master.tgz
  ./buildall.sh --only-deps mpv --arch arm64
fi
mkdir -p deps/mpv
if [ -z "$(ls -A deps/mpv 2>/dev/null)" ]; then
  $WGET https://github.com/mpv-player/mpv/archive/master.tar.gz -O master.tgz
  tar -xzf master.tgz -C deps/mpv --strip-components=1
  rm master.tgz
fi
./buildall.sh -n mpv --arch arm64
