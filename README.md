# LAN Hub HTTPS

Локальный чат, обмен файлами и WebRTC-звонки для устройств в одной сети. HTTPS работает на порту `8080`.

## Требования

- Android 8.0 (API 26) или новее.
- Для APK: Android Studio/SDK локально либо GitHub Actions.
- Для доступа к файлам `/sdcard` на Android 11+ выдайте приложению специальное разрешение «Доступ ко всем файлам».
- Активная локальная Wi-Fi/Ethernet сеть с IPv4.

Termux для Android APK не требуется. Репозиторий также сохраняет `local_hub.py` и скрипт ручного запуска для отдельного Termux-сценария.

## Быстрый старт

1. Установите APK на Android планшет или телефон.
2. Откройте LAN Hub и нажмите «Доступ к /sdcard», затем разрешите доступ в системных настройках.
3. Нажмите «Запустить» и дождитесь зелёного статуса `RUNNING`.
4. Подключите клиент к той же сети и откройте показанный `https://<IPv4>:8080` либо отсканируйте QR-код.
5. В браузере подтвердите самоподписанный сертификат.

Кнопка «Остановить» завершает встроенный сервер. APK хранит HTTPS-сертификат в `filesDir/cert` и пересоздаёт его, если изменился IPv4.

Для ручного запуска Python-сервера в Termux:

```bash
pkg install python openssl iproute2
termux-setup-storage
bash scripts/start_termux.sh
```

## Структура

| Путь | Назначение |
| --- | --- |
| `local_hub.py` | Python HTTPS сервер и эталон HTML/API контрактов |
| `scripts/start_termux.sh` | Отдельный ручной запуск Python сервера в Termux |
| `android/` | Автономное Android-приложение со встроенным HTTPS-сервером |
| `docs/audit_before.md` | Снимок исходных ID, маршрутов и функций медиа-рендера |
| `.github/workflows/build-apk.yml` | Сборка APK и публикация GitHub Release для тегов `v*` |

## Эндпоинты

Встроенный Kotlin сервер обслуживает следующие контракты:

| Путь | Метод | Контракт |
| --- | --- | --- |
| `/` и `/index.html` | GET | Встроенный HTML интерфейс чата |
| `/api/state` | GET | `dir`, `messages`, `files`; `device` и `systemEvents`; `dir` — путь относительно `/sdcard` |
| `/api/msg` | POST | JSON `{ "author": "...", "text": "..." }`; ответ `{ "ok": true }` |
| `/api/signal` | GET | Query `room`, `after`; выдаёт накопленные сигналы комнаты |
| `/api/signal` | POST | JSON `{ "room": "...", "from": "...", "payload": {...} }` |
| `/api/upload` | POST | multipart/form-data; обычная загрузка в `/sdcard/Download` |
| `/api/voice` | POST | multipart `author`, `duration`, `file`; сохраняет в `/sdcard/Download/Voice` и добавляет `voice_path`/`duration` |
| `/api/chat-media` | POST | multipart `author`, `kind` (`image` или `video`), `file`; сохраняет в `/sdcard/Download/ChatMedia` и добавляет `media_path`/`media_kind` |
| `/files/<path>` | GET | Файл внутри `/sdcard`; `?inline=1` разрешает inline показ известных MIME типов |

Файловые пути canonicalize-ятся и проверяются на нахождение внутри `/sdcard`.

## Android-приложение

APK запускает встроенный Kotlin HTTP-сервер NanoHTTPD с TLS через `SSLContext`; Termux, Python и отдельный процесс не используются. Реализованы `/`, `/index.html`, `/api/state`, `/api/msg`, GET/POST `/api/signal`, `/api/upload`, `/api/voice`, `/api/chat-media` и `/files/*`. Чат, файлы, голосовые/медиа загрузки и WebRTC signaling обрабатываются внутри APK.

`HubService` — foreground service с `START_STICKY`, `PARTIAL_WAKE_LOCK` и Wi-Fi lock. Сертификат PKCS12 генерируется в приватной папке приложения `filesDir/cert`; SAN включает текущий IPv4, `127.0.0.1` и `localhost`. Состояние `RUNNING` показывается только после успешного HTTPS запроса `https://127.0.0.1:8080/api/state` с HTTP 200.

Экран планшета использует ландшафтную двухкарточную раскладку: управление и URL слева, офлайн QR справа. Часы отображаются в формате `HH:mm`. Кнопка «WebView» открывает встроенный просмотрщик; он принимает самоподписанный сертификат только для локального IPv4, который показан приложением.

## Ограничения Android

- Клиенты должны находиться в одной Wi-Fi/Ethernet сети.
- Для доступа из другой сети настройте VPN или проброс порта на маршрутизаторе.
- APK должен иметь системное разрешение на работу с `/sdcard`.
- После смены сети перезапустите сервер: сертификат обновится для нового IPv4.
- Сообщения и signaling хранятся в памяти процесса; файлы сохраняются в `/sdcard/Download`.

## Безопасность

Сертификат самоподписанный. Браузер покажет предупреждение о неизвестном издателе; проверьте IPv4 и порт `8080` перед продолжением. Приватный ключ находится в закрытом каталоге приложения. Не открывайте порт в Интернет без VPN или дополнительной защиты.

## Сборка APK

GitHub Actions запускает сборку при push в `main`, push тега `v*` и вручную через `workflow_dispatch`. Workflow публикует debug/release APK как artifact и добавляет их в GitHub Release для тегов `v*`.

Если установлены Java и Android SDK, локальную debug-сборку можно запустить так:

```bash
cd android
./gradlew :app:assembleDebug
```

Release variant собирается без подписи релизным ключом; для публикации в магазин настройте собственную подпись отдельно.

## Новое устройство

При первом запросе `/api/state` сервер читает cookie `device_id`; для отладки принимает также `X-Device-Id` или query `device_id`. Если ID неизвестен, создаёт UUID, сохраняет его в `/sdcard/Download/.lanhub/devices.json` и ставит cookie на год. Только в первом ответе `device.is_new` равно `true`, а `systemEvents` содержит «Новое устройство подключено». Браузер открывает вкладку чата и добавляет строку в ленту. При следующих запросах с тем же cookie `is_new` равно `false`, `systemEvents` пуст. Событие не сохраняется в истории сообщений и не отправляется через `/api/msg`, `/api/voice` или `/api/chat-media`.

`device_id` идентифицирует профиль браузера через cookie; очистка cookie или приватное окно создаёт новое устройство.
