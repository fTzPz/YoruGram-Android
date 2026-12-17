#!/usr/bin/env bash
# Standalone JNI build for low-memory hosts, separate from the Gradle release.
set -euo pipefail
cd "$(dirname "$0")/.."
abi=${1:-arm64-v8a}
case "$abi" in arm64-v8a|armeabi-v7a|x86|x86_64) ;; *) exit 2;; esac
dest=${2:-"$PWD/.native/$abi"}
export PATH="$ANDROID_HOME/cmake/3.22.1/bin:$PATH"
cmake -S upstream/TMessagesProj/jni -B "$dest" -G Ninja \
 -DCMAKE_TOOLCHAIN_FILE="$ANDROID_HOME/ndk/27.2.12479018/build/cmake/android.toolchain.cmake" \
 -DANDROID_ABI="$abi" -DANDROID_PLATFORM=android-24 \
 -DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON -DCMAKE_BUILD_TYPE=Release \
 -DCMAKE_C_FLAGS_RELEASE="-Os -DNDEBUG -g0 -fno-lto" \
 -DCMAKE_CXX_FLAGS_RELEASE="-Os -DNDEBUG -g0 -fno-lto"
cmake --build "$dest" --target tmessages.49 twidget --parallel "${JOBS:-4}"
mkdir -p "$dest/stripped"
for lib in libtmessages.49.so libtwidget.so; do
 "$ANDROID_HOME/ndk/27.2.12479018/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-strip" --strip-unneeded "$dest/$lib" -o "$dest/stripped/$lib"
done
