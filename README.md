# Телефон ⇄ ПК: защищённая связь

Протокол один для локальной сети и интернета: Ed25519 (подлинность) + X25519 (одноразовые ключи)
+ HKDF-SHA256 + ChaCha20-Poly1305. Реле видит только шифротекст.

## ПК
cd pc && pip install -r requirements.txt
python agent.py --pair          # QR для сопряжения (один раз)
python agent.py                 # дальше обычный запуск
Для удалённого режима задайте SYNC_SERVER=wss://sync.example.com и SYNC_TOKEN (токен реле).

## Реле (только для режима «далеко»)
cd server && npm i && TOKEN="длинный-секрет" node server.js   # за HTTPS (Caddy / Cloudflare Tunnel)

## Android
android/SecureLink.kt — ядро: connect(ctx, identity, pairing) -> Session; session.send('J', json) / recv().

## Связь через интернет (сервер с комнатами)
У каждой пары «телефон + компьютер» своя комната; сервер видит только хеш комнаты и шифротекст.
Свой сервер — любой VPS с Ubuntu или Debian (порты 80 и 443 открыты), одна команда:

    curl -fsSL https://raw.githubusercontent.com/rasp3062-design/phenix/main/server/install.sh | sudo bash

В конце она покажет адрес `wss://…` — впишите его в Phenix на ПК («Связь вне дома»), телефон узнает его сам.
Та же команда обновляет сервер. Свой домен: `sudo DOMAIN=relay.example.com bash`.

Бесплатно, для начала (около 10 человек) — Cloudflare Workers, папка `server/cloudflare`:

    cd server/cloudflare && npm install && npx wrangler login && npx wrangler deploy

Адрес `https://phenix-relay.….workers.dev` впишите туда же. Бесплатный лимит — 100 000 запросов в сутки
(20 сообщений = 1 запрос), за трафик не платят. Если лимит кончился, связь вне дома вернётся на следующий день.

Чтобы адрес был у всех сразу, впишите его в `DEFAULT_RELAY` в `pc/agent.py` и выпустите версию.

## Ключ подписи Android
Секреты репозитория (Settings → Secrets and variables → Actions):
`PHENIX_KEYSTORE_B64` — ключ в base64, `PHENIX_KS_PASS` — пароль. Создать ключ: `powershell -ExecutionPolicy Bypass -File android/make-key.ps1`.
Ключ один навсегда: с другим ключом телефоны не обновятся. Без секретов релиз не выпускается, а пробная сборка подписывается временным ключом.
