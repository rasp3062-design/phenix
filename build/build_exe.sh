#!/bin/bash
set -e
echo "============================================"
echo "  Phenix — сборка .exe / бинарника"
echo "============================================"

cd "$(dirname "$0")/../pc"

echo "[1/3] Установка зависимостей..."
pip install -r requirements.txt -q
pip install pyinstaller -q

echo "[2/3] Сборка..."
pyinstaller agent.py \
  --onefile \
  --name Phenix-PC \
  --hidden-import=zeroconf \
  --hidden-import=zeroconf.asyncio \
  --hidden-import=zeroconf._services.info \
  --hidden-import=cryptography.hazmat.primitives.asymmetric.ed25519 \
  --hidden-import=cryptography.hazmat.primitives.asymmetric.x25519 \
  --hidden-import=cryptography.hazmat.primitives.ciphers.aead \
  --collect-submodules=zeroconf \
  --collect-submodules=cryptography \
  --distpath="../build/dist"

echo ""
echo "[3/3] Готово! Файл: build/dist/Phenix-PC"
echo "Первый запуск: ./Phenix-PC --pair"
