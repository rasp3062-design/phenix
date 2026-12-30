#!/usr/bin/env bash
# Phenix: свой сервер для связи вне дома — одной командой на VPS с Ubuntu или Debian.
#   curl -fsSL https://raw.githubusercontent.com/rasp3062-design/phenix/main/server/install.sh | sudo bash
# Свой домен (необязательно):  ... | sudo DOMAIN=relay.example.com bash
# Повторный запуск обновляет сервер. Нужны свободные порты 80 и 443.
set -euo pipefail

RAW="https://raw.githubusercontent.com/rasp3062-design/phenix/main/server"
APP=/opt/phenix-relay
say() { printf '\n\033[1;32m%s\033[0m\n' "$*"; }
# сеть иногда моргает: три попытки, прежде чем сдаться
retry() { local i; for i in 1 2 3; do "$@" && return 0; [ "$i" = 3 ] || { echo "Не получилось, пробую ещё раз…"; sleep 5; }; done; return 1; }
die() { printf '\n\033[1;31m%s\033[0m\n' "$*" >&2; exit 1; }

[ "$(id -u)" = 0 ] || die "Запустите от администратора: добавьте sudo перед bash."

if ! command -v docker >/dev/null; then
  command -v apt-get >/dev/null || die "Нужна Ubuntu или Debian (или уже установленный Docker)."
  say "Ставлю Docker…"
  export DEBIAN_FRONTEND=noninteractive
  retry apt-get update -q || die "Не удалось обновить список пакетов. Причина в сообщении выше."
  retry apt-get install -yq docker.io curl ca-certificates || die "Не удалось поставить Docker. Причина в сообщении выше."
fi
command -v systemctl >/dev/null && systemctl enable --now docker >/dev/null 2>&1 || true

# без своего домена адрес делается из IP: 1.2.3.4 → 1-2-3-4.sslip.io (бесплатно, регистрация не нужна)
if [ -z "${DOMAIN:-}" ]; then
  ip="$(curl -4fsS -m 15 https://api.ipify.org || curl -4fsS -m 15 https://ifconfig.me/ip)" || die "Не удалось узнать IP сервера. Укажите DOMAIN=ваш.домен."
  DOMAIN="${ip//./-}.sslip.io"
fi

say "Загружаю сервер Phenix…"
mkdir -p "$APP"
here="$(cd "$(dirname "${BASH_SOURCE[0]:-/nonexistent}")" 2>/dev/null && pwd || true)"
for f in server.js package.json; do
  if [ -n "$here" ] && [ -f "$here/install.sh" ] && [ -f "$here/$f" ]; then cp "$here/$f" "$APP/$f"; else retry curl -fsSL "$RAW/$f" -o "$APP/$f" || die "Не удалось скачать $f с GitHub."; fi
done
for image in node:22-alpine caddy:2-alpine; do retry docker pull -q "$image" >/dev/null || die "Не удалось скачать $image. Причина в сообщении выше."; done
retry docker run --rm -v "$APP:/app" -w /app node:22-alpine npm install --omit=dev --no-audit --no-fund --loglevel=error \
  || die "Не удалось установить зависимости сервера. Причина в сообщении выше."

say "Запускаю…"
docker network inspect phenix >/dev/null 2>&1 || docker network create phenix >/dev/null
docker rm -f phenix-relay phenix-caddy >/dev/null 2>&1 || true
docker run -d --name phenix-relay --restart unless-stopped --network phenix --user node --read-only --cap-drop ALL \
  --security-opt no-new-privileges --memory 512m --log-opt max-size=5m \
  -e TOKEN="${TOKEN:-}" -v "$APP:/app:ro" -w /app node:22-alpine node server.js >/dev/null
docker run -d --name phenix-caddy --restart unless-stopped --network phenix -p 80:80 -p 443:443 --log-opt max-size=5m \
  -v phenix-caddy:/data caddy:2-alpine caddy reverse-proxy --from "$DOMAIN" --to phenix-relay:8080 >/dev/null \
  || die "Не запустилось, причина в сообщении выше. Если там «port is already allocated» или «address already in use», порт 80 или 443 занят другой программой."

say "Получаю сертификат и проверяю связь (до 2 минут)…"
k=""; [ "$DOMAIN" = localhost ] && k="-k"
for _ in $(seq 1 40); do
  if curl -fsS $k -m 5 "https://$DOMAIN/health" >/dev/null 2>&1; then
    say "Готово! Адрес сервера:  wss://$DOMAIN"
    echo "Впишите его в Phenix на компьютере: «Связь вне дома» → Сохранить."
    echo "Телефон узнает адрес сам, когда подключится к компьютеру по домашнему Wi‑Fi."
    exit 0
  fi
  sleep 3
done
docker logs --tail 15 phenix-caddy 2>&1 || true
die "Сервер запущен, но https://$DOMAIN не отвечает. Откройте порты 80 и 443 в панели хостинга и запустите команду ещё раз."
