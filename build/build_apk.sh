#!/bin/bash
set -e
echo "============================================"
echo "  Phenix — сборка .apk"
echo "============================================"
# Требует: Java 17+, Android SDK (ANDROID_HOME), gradle
cd "$(dirname "$0")/../android"
if ! command -v java &>/dev/null; then echo "[ОШИБКА] Java не найдена. Установите: https://adoptium.net"; exit 1; fi
if [ -z "$ANDROID_HOME" ]; then echo "[ОШИБКА] Задайте ANDROID_HOME=/path/to/android-sdk"; exit 1; fi
echo "[1/2] Сборка debug APK..."
chmod +x gradlew 2>/dev/null || true
./gradlew assembleDebug
echo ""
echo "[2/2] Готово!"
find . -name "*.apk" -newer build.gradle 2>/dev/null | head -3
