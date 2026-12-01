#!/bin/bash
# HyperBoom 构建助手（Linux / macOS / Termux）
#   ./build.sh          出正式包（release）
#   ./build.sh verify   跑单元测试
#   ./build.sh debug    出 debug 包
#   ./build.sh install  出正式包并用 adb 装到设备
#   ./build.sh clean    清理构建产物
#
# 环境要求：JDK 25、Android SDK（build-tools 36.0.0 + platforms android-37）。
# JAVA_HOME 和 ANDROID_HOME 按你自己的安装位置设置，或用 gradle.properties。
set -e
cd "$(dirname "$0")"

GRADLE="./gradlew"
if [ -n "$HB_GRADLE_BIN" ] && [ -x "$HB_GRADLE_BIN/gradle" ]; then
  GRADLE="$HB_GRADLE_BIN/gradle"
fi

case "${1:-release}" in
  release)
    exec $GRADLE :app:assembleRelease --console=plain
    ;;
  verify|test)
    exec $GRADLE :app:testDebugUnitTest --console=plain
    ;;
  debug)
    exec $GRADLE :app:assembleDebug --console=plain
    ;;
  install)
    $GRADLE :app:assembleRelease --console=plain
    adb install -r -d app/build/outputs/apk/release/app-release.apk
    ;;
  clean)
    exec $GRADLE clean --console=plain
    ;;
  *)
    echo "用法: ./build.sh [release|verify|debug|install|clean]"
    exit 1
    ;;
esac
