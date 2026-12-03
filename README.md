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
Разместить на render.com: New → Blueprint → репозиторий phenix (файл `render.yaml`).
Потом впишите адрес вида `wss://phenix-relay.onrender.com` в `DEFAULT_RELAY` в `pc/agent.py` и пересоберите.

## Ключ подписи Android
Секреты репозитория (Settings → Secrets and variables → Actions):
`PHENIX_KEYSTORE_B64` — ключ в base64, `PHENIX_KS_PASS` — пароль. Без них APK подписывается временным ключом.
