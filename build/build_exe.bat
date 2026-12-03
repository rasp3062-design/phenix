@echo off
chcp 65001 >nul
echo ============================================
echo   Phenix — сборка .exe для Windows
echo ============================================

:: Проверяем Python
python --version >nul 2>&1
if errorlevel 1 (
    echo [ОШИБКА] Python не найден. Скачайте: https://python.org/downloads
    pause & exit /b 1
)

:: Переходим в папку pc
cd /d "%~dp0..\pc"

:: Устанавливаем зависимости
echo.
echo [1/3] Установка зависимостей...
pip install -r requirements.txt --quiet
if errorlevel 1 ( echo [ОШИБКА] Не удалось установить зависимости & pause & exit /b 1 )

pip install pyinstaller --quiet

:: Иконка (опционально)
set ICON_OPT=
if exist "..\build\icon.ico" set ICON_OPT=--icon="..\build\icon.ico"

:: Сборка
echo.
echo [2/3] Сборка .exe (может занять 1-2 минуты)...
pyinstaller agent.py ^
  --onefile ^
  --name Phenix-PC ^
  --noconsole ^
  %ICON_OPT% ^
  --hidden-import=zeroconf ^
  --hidden-import=zeroconf.asyncio ^
  --hidden-import=zeroconf._services.info ^
  --hidden-import=cryptography.hazmat.primitives.asymmetric.ed25519 ^
  --hidden-import=cryptography.hazmat.primitives.asymmetric.x25519 ^
  --hidden-import=cryptography.hazmat.primitives.ciphers.aead ^
  --collect-submodules=zeroconf ^
  --collect-submodules=cryptography ^
  --distpath="..\build\dist"

if errorlevel 1 ( echo [ОШИБКА] Сборка не удалась & pause & exit /b 1 )

echo.
echo [3/3] Готово!
echo Файл: build\dist\Phenix-PC.exe
echo.
echo Первый запуск: Phenix-PC.exe --pair  (покажет QR для телефона)
echo Обычный запуск: Phenix-PC.exe
pause
