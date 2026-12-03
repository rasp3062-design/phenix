@echo off
chcp 65001 >nul
echo ============================================
echo   Phenix — сборка .apk
echo ============================================
cd /d "%~dp0..\android"
where java >nul 2>&1 || (echo [ОШИБКА] Java не найдена. https://adoptium.net & pause & exit /b 1)
if "%ANDROID_HOME%"=="" (echo [ОШИБКА] Задайте переменную ANDROID_HOME & pause & exit /b 1)
echo [1/2] Сборка debug APK...
call gradlew.bat assembleDebug
echo [2/2] Готово! APK: app\build\outputs\apk\debug\app-debug.apk
pause
